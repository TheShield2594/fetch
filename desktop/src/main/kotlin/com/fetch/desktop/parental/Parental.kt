package com.fetch.desktop.parental

import com.fetch.desktop.data.JsonFile
import com.fetch.desktop.data.ProfileLimits
import com.fetch.tv.core.parental.CertificationLevel
import com.fetch.tv.core.parental.ContentRestriction
import com.fetch.tv.core.parental.KidsRules
import com.fetch.tv.core.parental.PinAttemptPolicy
import com.fetch.tv.core.parental.ProfilePinHasher
import kotlinx.serialization.Serializable
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Why playback can't start on a limited profile right now. */
enum class ScreenTimeBlock(val title: String, val body: String) {
    DAILY("That’s all for today", "Today’s screen time is used up. See you tomorrow!"),
    BEDTIME("That’s all for today", "It’s bedtime. See you tomorrow!")
}

/** Minutes watched on one day, plus any extra time a parent added. */
@Serializable
data class ScreenTimeDay(
    val date: String,
    val watchedMs: Long = 0,
    val extraMinutes: Int = 0, val unlimited: Boolean = false,
    /** Bedtime waits until this time, after a parent added time during it. */
    val bedtimeLiftedUntilMs: Long = 0
)

/** The TV app's limit rules, on the desktop's saved state. Pure, so they're testable. */
object Parental {
    const val BEDTIME_END_MINUTE = 7 * 60

    val RatingChoices: List<CertificationLevel?> = listOf(
        null, CertificationLevel.ALL_AGES, CertificationLevel.OLDER_KIDS, CertificationLevel.PARENTAL_GUIDANCE,
        CertificationLevel.TEENS, CertificationLevel.MATURE
    )

    fun ratingLabel(level: CertificationLevel?): String = when (level) {
        null -> "No limit"
        CertificationLevel.ALL_AGES -> "All ages (G, TV-Y, TV-G)"
        CertificationLevel.OLDER_KIDS -> "Older kids (TV-Y7)"
        CertificationLevel.PARENTAL_GUIDANCE -> "PG, TV-PG"
        CertificationLevel.TEENS -> "PG-13, TV-14"
        CertificationLevel.MATURE -> "R, TV-MA"
        CertificationLevel.ADULTS_ONLY -> "Adults only"
    }

    fun restriction(limits: ProfileLimits) =
        ContentRestriction(CertificationLevel.fromName(limits.maxRating), limits.allowUnrated)

    /** Whether a title rated [certification] (e.g. "PG-13", "TV-MA") may be shown. */
    fun allows(limits: ProfileLimits, certification: String?, country: String? = null): Boolean =
        restriction(limits).allowsCertification(certification, country)

    fun isBedtime(limits: ProfileLimits, now: LocalDateTime): Boolean {
        val start = limits.bedtimeStartMinute ?: return false
        val minute = now.hour * 60 + now.minute
        return minute >= start || minute < BEDTIME_END_MINUTE
    }

    /**
     * Null when playback may start; otherwise why not. The limits set here and the website's
     * [rules] both apply, so the stricter of the two decides.
     */
    fun block(limits: ProfileLimits, day: ScreenTimeDay, now: LocalDateTime, rules: KidsRules? = null): ScreenTimeBlock? {
        if (day.unlimited) return null
        val nowMs = now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val bedtime = isBedtime(limits, now) || rules?.isBedtime(now.hour * 60 + now.minute) == true
        if (bedtime && nowMs >= day.bedtimeLiftedUntilMs) return ScreenTimeBlock.BEDTIME
        val daily = strictest(limits.dailyMinutes, rules?.dailyMinutes) ?: return null
        val allowedMs = (daily + day.extraMinutes) * 60_000L
        return if (day.watchedMs >= allowedMs) ScreenTimeBlock.DAILY else null
    }

    /** The lower of two caps, either of which may be unset. */
    fun strictest(first: Int?, second: Int?): Int? = listOfNotNull(first, second).minOrNull()

    /** [day] with a parent's [minutes] added (they also hold off bedtime), or no limit for the rest of it. */
    fun withMoreTime(day: ScreenTimeDay, minutes: Int?, nowMs: Long): ScreenTimeDay =
        if (minutes == null) day.copy(unlimited = true)
        else day.copy(
            extraMinutes = day.extraMinutes + minutes,
            bedtimeLiftedUntilMs = maxOf(day.bedtimeLiftedUntilMs, nowMs) + minutes * 60_000L
        )

    /**
     * Whether a title may show: never one the parent hid, only approved ones in the website's
     * "Approved titles only" mode, always an allowed or approved one, otherwise by its rating
     * ([byRating], asked only when it decides).
     */
    fun mayShow(
        limits: ProfileLimits,
        lists: ProfileTitleLists,
        rules: KidsRules?,
        contentId: String,
        imdbId: String?,
        type: String?,
        byRating: () -> Boolean
    ): Boolean {
        if (lists.isHidden(contentId, imdbId, type)) return false
        val approved = lists.isAllowed(contentId, imdbId, type) ||
            rules?.approvedTitles.orEmpty().any { it.toParentalTitle().matches(contentId, imdbId, type) }
        return when {
            approved -> true
            rules?.approvedTitlesOnly == true -> false
            limits.maxRating == null -> true
            else -> byRating()
        }
    }

    /** Today's record: yesterday's resets at midnight. */
    fun today(day: ScreenTimeDay?, now: LocalDate): ScreenTimeDay =
        day?.takeIf { it.date == now.toString() } ?: ScreenTimeDay(now.toString())

    fun minutesLeft(limits: ProfileLimits, day: ScreenTimeDay, rules: KidsRules? = null): Int? {
        val daily = strictest(limits.dailyMinutes, rules?.dailyMinutes) ?: return null
        if (day.unlimited) return null
        return ((daily + day.extraMinutes) - (day.watchedMs / 60_000L).toInt()).coerceAtLeast(0)
    }
}

/** Today's screen time for one profile, in its folder. */
fun screenTimeFile(dir: File) = JsonFile(File(dir, "screen-time.json"), ScreenTimeDay.serializer()) { ScreenTimeDay(LocalDate.now().toString()) }

/**
 * Checks PINs with the TV app's lockout: a few free tries, then waits that double. Kept in
 * memory, per profile id.
 */
class PinGate(private val now: () -> Long = System::currentTimeMillis) {
    private val failures = mutableMapOf<Int, Int>()
    private val lockedUntil = mutableMapOf<Int, Long>()

    sealed interface Result {
        data object Ok : Result
        data class Wrong(val message: String) : Result
        data class Locked(val seconds: Int) : Result
    }

    fun check(profileId: Int, pinHash: String?, pin: String): Result {
        val wait = PinAttemptPolicy.retryAfterSeconds(lockedUntil[profileId] ?: 0, now())
        if (wait > 0) return Result.Locked(wait)
        if (pinHash == null || ProfilePinHasher.verify(pin, pinHash)) {
            failures.remove(profileId)
            return Result.Ok
        }
        val count = (failures[profileId] ?: 0) + 1
        failures[profileId] = count
        val lockout = PinAttemptPolicy.lockoutAfterFailures(count)
        if (lockout > 0) {
            lockedUntil[profileId] = now() + lockout
            return Result.Locked(PinAttemptPolicy.retryAfterSeconds(now() + lockout, now()))
        }
        return Result.Wrong("Incorrect PIN. Try again.")
    }
}
