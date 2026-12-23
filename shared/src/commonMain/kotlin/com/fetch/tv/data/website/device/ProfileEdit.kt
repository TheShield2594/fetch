package com.fetch.tv.data.website.device

import com.fetch.tv.core.parental.ApprovedTitle
import com.fetch.tv.core.parental.CertificationLevel
import com.fetch.tv.core.parental.KidsRules
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Instant

/**
 * A profile as the Apple TV's profile editor changes it, the Android TV's profile editor and
 * parental limits dialog: name, colour, whose addons it reads, and its limits. Saved to the
 * website with [DeviceAccount.saveProfile] (`PUT devices/me/profiles/:slot`).
 */
data class ProfileEdit(
    val name: String,
    val avatarColorHex: String? = null,
    /** Reads the main profile's addons rather than its own (never the main profile itself). */
    val usesPrimaryAddons: Boolean = false,
    val isKidsProfile: Boolean = false,
    /** A [CertificationLevel] name; null for no limit. */
    val maxRating: String? = null,
    val allowUnrated: Boolean = true,
    /** Minutes of playback per day; null for no limit. */
    val dailyMinutes: Int? = null,
    /** Bedtime's start, in minutes after midnight; null for none. Bedtime ends at [BEDTIME_END_MINUTE]. */
    val bedtimeStartMinute: Int? = null,
    /** At the limit, stop right away rather than let the title finish. */
    val hardStop: Boolean = false,
    /** Only the titles a parent approved show ([KidsRules.approvedTitlesOnly]). */
    val approvedTitlesOnly: Boolean = false
) {
    /** Whether the profile has limits: the parent's PIN gate guards it ([com.fetch.tv.core.parental.ParentPinGate]). */
    val isRestricted: Boolean get() = isKidsProfile || maxRating != null

    /**
     * Kids mode switched on or off. On, it takes the website's and the Android TV's kids preset
     * (PG, no unrated titles), as `ProfileRestrictions.KidsPreset`; off, the limits stay as they are.
     */
    fun withKids(on: Boolean): ProfileEdit =
        if (on) copy(isKidsProfile = true, maxRating = KIDS_MAX_RATING, allowUnrated = false) else copy(isKidsProfile = false)

    /**
     * The body of `PUT devices/me/profiles/:slot`. [expectedProfileId] is the website profile
     * thought to be in the slot (null for a new one), so an edit never lands on a profile that
     * took the slot meanwhile. The kids rules go with a kids profile, stamped [changedAtMillis]
     * so the website settles them against another writer's; rules this editor doesn't change
     * (the approved titles themselves, the autoplay cap, YouTube Kids) are left out and stay as they are.
     */
    fun body(isPrimary: Boolean, expectedProfileId: String?, changedAtMillis: Long): JsonObject = buildJsonObject {
        put("name", name.trim())
        avatarColorHex?.let { put("avatarColorHex", it) }
        if (!isPrimary) put("usesPrimaryAddons", usesPrimaryAddons)
        if (expectedProfileId == null) put("expectedProfileId", JsonNull) else put("expectedProfileId", expectedProfileId)
        putJsonObject("parental") {
            put("isKidsProfile", isKidsProfile)
            if (maxRating == null) put("maxRating", JsonNull) else put("maxRating", maxRating)
            put("allowUnrated", allowUnrated)
            if (isKidsProfile) {
                putJsonObject("kidsRules") {
                    if (dailyMinutes == null) put("dailyMinutes", JsonNull) else put("dailyMinutes", dailyMinutes)
                    if (bedtimeStartMinute == null) {
                        put("bedtimeStartMinute", JsonNull)
                        put("bedtimeEndMinute", JsonNull)
                    } else {
                        put("bedtimeStartMinute", bedtimeStartMinute)
                        put("bedtimeEndMinute", BEDTIME_END_MINUTE)
                    }
                    put("hardStop", hardStop)
                    put("approvedTitlesOnly", approvedTitlesOnly)
                    put("updatedAt", Instant.fromEpochMilliseconds(changedAtMillis).toString())
                }
            }
        }
    }

    companion object {
        /** The kids preset's limit, as `KIDS_PRESET` on the website. */
        val KIDS_MAX_RATING: String = CertificationLevel.PARENTAL_GUIDANCE.name

        /** Limits offered, strictest first, ending with none: the Android TV's `ProfileLimitChoices`. */
        val RATING_CHOICES: List<String?> = listOf(
            CertificationLevel.ALL_AGES.name,
            CertificationLevel.OLDER_KIDS.name,
            CertificationLevel.PARENTAL_GUIDANCE.name,
            CertificationLevel.TEENS.name,
            CertificationLevel.MATURE.name,
            null
        )

        /** Daily screen time offered, in minutes, starting with no limit: the Android TV's `DailyMinutesChoices`. */
        val DAILY_MINUTE_CHOICES: List<Int?> = listOf(null, 30, 60, 90, 120, 180)

        /** Bedtime starts offered, starting with none: the Android TV's `BedtimeStartChoices`. */
        val BEDTIME_START_CHOICES: List<Int?> = listOf(null, 19 * 60, 20 * 60, 21 * 60, 22 * 60)

        /** Bedtime always ends at 7:00, as on the Android TV. */
        const val BEDTIME_END_MINUTE = 7 * 60

        /**
         * The body that changes only [titles], the kids profile's approved ones, of the website
         * profile [expectedProfileId]. Not stamped: the list was just read, so the website takes
         * it as changed now whatever this device's clock says.
         */
        fun approvalsBody(expectedProfileId: String, titles: List<ApprovedTitle>): JsonObject = buildJsonObject {
            put("expectedProfileId", expectedProfileId)
            putJsonObject("parental") {
                putJsonObject("kidsRules") {
                    put("approvedTitles", approvals.encodeToJsonElement(ListSerializer(ApprovedTitle.serializer()), titles))
                }
            }
        }

        /** With every field: the website refuses a title without its type. */
        private val approvals = Json { encodeDefaults = true }

        /** The editor's starting point for [profile]. */
        fun of(profile: DeviceProfile): ProfileEdit {
            val rules = profile.kidsRules ?: KidsRules.Default
            return ProfileEdit(
                name = profile.name,
                avatarColorHex = profile.avatarColorHex,
                usesPrimaryAddons = profile.usesPrimaryAddons,
                isKidsProfile = profile.isKidsProfile,
                maxRating = profile.maxRating?.let { CertificationLevel.fromName(it)?.name }
                    ?.takeIf { it != CertificationLevel.ADULTS_ONLY.name },
                allowUnrated = profile.allowUnrated,
                dailyMinutes = rules.dailyMinutes,
                bedtimeStartMinute = rules.bedtimeStartMinute,
                hardStop = rules.hardStop,
                approvedTitlesOnly = rules.approvedTitlesOnly
            )
        }
    }
}

/** How a profile change sent to the website went. */
enum class ProfileChange {
    SAVED,
    /** The profile has a PIN that wasn't entered here: enter it (or its current PIN) first. */
    PIN_NEEDED,
    WRONG_PIN,
    /** Too many wrong PINs; the website takes none for a while. */
    LOCKED_OUT,
    /** Only a grown-up's profile may add a profile or loosen a limit. */
    NEEDS_GROWN_UP,
    /** The account's last grown-up profile can't become a kids profile or be deleted. */
    LAST_GROWN_UP,
    /** An account keeps at least one profile. */
    LAST_PROFILE,
    /** A first PIN is set only from the profile itself. */
    NOT_THIS_PROFILE,
    /** Another profile took the slot meanwhile; the profiles were read again. */
    SLOT_CHANGED,
    /** Not signed in to a website, or it couldn't be reached. */
    FAILED
}
