package com.fetch.tv.core.parental

import kotlinx.serialization.Serializable

/**
 * A title a parent approved for a kids profile, as the website carries it with the profile
 * (`ApprovedTitle` in the API's `kids-rules.ts`): every id it is known by, so any addon's id
 * matches it.
 */
@Serializable
data class ApprovedTitle(
    val ids: List<String> = emptyList(),
    val type: String = "movie",
    val name: String = "",
    val poster: String? = null,
    val background: String? = null
)

/**
 * A kids profile's rules as the website carries them with the profile (`parental.kidsRules`),
 * the Android TV's `KidsRules` without its TV-local list choices. Null on the profile until a
 * TV or the website sets them; a kids profile then follows [Default].
 */
@Serializable
data class KidsRules(
    /** Episodes that autoplay in a row before a button press is needed; null for no cap. */
    val autoplayEpisodeCap: Int? = DEFAULT_AUTOPLAY_EPISODE_CAP,
    /** Only [approvedTitles] show, whatever their rating. */
    val approvedTitlesOnly: Boolean = false,
    /** Playback allowed per day, in minutes; null for no limit. */
    val dailyMinutes: Int? = null,
    /** Start of the no-watching window, in minutes after midnight; null for no bedtime. */
    val bedtimeStartMinute: Int? = null,
    /** End of the no-watching window, in minutes after midnight. */
    val bedtimeEndMinute: Int? = null,
    /** At the limit, stop right away instead of letting the episode or movie finish. */
    val hardStop: Boolean = false,
    val youTubeKids: Boolean = false,
    /** Titles shown whatever their rating, and the only ones in "approved titles only" mode. */
    val approvedTitles: List<ApprovedTitle> = emptyList()
) {
    /** The Android TV's `KidsRules.isBedtime`: a window that may run past midnight; equal ends mean none. */
    fun isBedtime(minuteOfDay: Int): Boolean {
        val start = bedtimeStartMinute ?: return false
        val end = bedtimeEndMinute ?: return false
        return when {
            start == end -> false
            start < end -> minuteOfDay in start until end
            else -> minuteOfDay >= start || minuteOfDay < end
        }
    }

    /** Whether [ids] (a title's ids, any addon's) name an approved title. */
    fun isApproved(ids: Collection<String>): Boolean {
        val wanted = ids.mapNotNull { approvalKey(it) }.toSet()
        if (wanted.isEmpty()) return false
        return approvedTitles.any { title -> title.ids.any { approvalKey(it) in wanted } }
    }

    /**
     * These approvals with [title] approved, or with it [approved] no longer. A title is the same
     * by any of its ids, so approving one again leaves one entry, with every id known for it.
     */
    fun withApproval(title: ApprovedTitle, approved: Boolean): List<ApprovedTitle> {
        val wanted = title.ids.mapNotNull { approvalKey(it) }.toSet()
        if (wanted.isEmpty()) return approvedTitles
        val (same, others) = approvedTitles.partition { held -> held.ids.any { approvalKey(it) in wanted } }
        if (!approved) return others
        val ids = (title.ids.mapNotNull { approvalKey(it) } + same.flatMap { it.ids }).distinct().take(MAX_IDS)
        return others + title.copy(ids = ids)
    }

    companion object {
        /** As many ids as the website keeps for one title. */
        private const val MAX_IDS = 20
        const val DEFAULT_AUTOPLAY_EPISODE_CAP = 3
        val Default = KidsRules()

        /** A title's id without an episode's season and number: "tt1:2:3" and "tt1" match. */
        internal fun approvalKey(id: String): String? =
            id.trim().takeIf { it.isNotEmpty() }?.let { trimmed ->
                if (trimmed.startsWith("tt")) trimmed.substringBefore(':') else trimmed
            }
    }
}

/** One profile's screen time for one local day. A new day starts from nothing. */
@Serializable
data class KidsScreenTimeDay(
    /** Local date, as `yyyy-MM-dd`. */
    val date: String,
    val watchedMs: Long = 0L,
    /** Minutes a parent added to today's allowance. */
    val extraMinutes: Int = 0,
    /** Bedtime is lifted until this wall-clock time, after a parent added time during it. */
    val bedtimeLiftedUntilMs: Long = 0L,
    /** A parent lifted every limit for the rest of the day. */
    val unlockedForDay: Boolean = false
) {
    /**
     * Today's record, or a fresh one when this is from an earlier day. A record from a later day
     * means the clock went backwards; it is kept, so setting the clock back gives no new allowance.
     */
    fun forDate(today: String): KidsScreenTimeDay = takeIf { it.date >= today } ?: KidsScreenTimeDay(today)
}

sealed interface KidsScreenTimeStatus {
    /** Watching is allowed; [remainingMs] is what's left of today's allowance, if there is one. */
    data class Allowed(val remainingMs: Long?) : KidsScreenTimeStatus
    data object DailyLimitReached : KidsScreenTimeStatus
    data object Bedtime : KidsScreenTimeStatus

    val isBlocked: Boolean get() = this !is Allowed
}

/** The Android TV's rule: whether a kids profile with [rules] may watch at [minuteOfDay], given [day]'s use. */
fun kidsScreenTimeStatus(rules: KidsRules?, day: KidsScreenTimeDay, minuteOfDay: Int, nowMs: Long): KidsScreenTimeStatus {
    if (rules == null || day.unlockedForDay) return KidsScreenTimeStatus.Allowed(null)
    if (rules.isBedtime(minuteOfDay) && nowMs >= day.bedtimeLiftedUntilMs) return KidsScreenTimeStatus.Bedtime
    val daily = rules.dailyMinutes ?: return KidsScreenTimeStatus.Allowed(null)
    val remaining = (daily + day.extraMinutes) * 60_000L - day.watchedMs
    return if (remaining > 0) KidsScreenTimeStatus.Allowed(remaining) else KidsScreenTimeStatus.DailyLimitReached
}
