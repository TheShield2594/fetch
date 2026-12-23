package com.fetch.tv.kit

import com.fetch.tv.data.history.ViewingActivityEntry
import com.fetch.tv.data.website.device.DeviceProfile
import com.fetch.tv.data.website.device.ProfileEdit

/**
 * A profile as the profile editor shows it ([FetchKit.profileEditor]), or a new one
 * ([FetchKit.blankProfileEditor]). Numbers that may be unset use a sentinel rather than null, so
 * Swift reads plain integers: [dailyMinutes] 0 for no limit, [bedtimeStartMinute] -1 for none;
 * [maxRating] null is no limit.
 */
class ProfileEditorSummary(
    val slot: Int,
    val isNew: Boolean,
    val isPrimary: Boolean,
    /** The profile open here: a first PIN can be set only on it, and it isn't deleted from here. */
    val isOpen: Boolean,
    val hasPin: Boolean,
    val name: String,
    val avatarColorHex: String?,
    val usesPrimaryAddons: Boolean,
    val isKidsProfile: Boolean,
    val maxRating: String?,
    val allowUnrated: Boolean,
    val dailyMinutes: Int,
    val bedtimeStartMinute: Int,
    val hardStop: Boolean,
    /** A kids profile shows only the titles a parent approved. */
    val approvedTitlesOnly: Boolean = false
) {
    internal companion object {
        fun of(profile: DeviceProfile, isOpen: Boolean): ProfileEditorSummary {
            val edit = ProfileEdit.of(profile)
            return ProfileEditorSummary(
                slot = profile.slot,
                isNew = false,
                isPrimary = profile.isPrimary,
                isOpen = isOpen,
                hasPin = profile.hasPin,
                name = edit.name,
                avatarColorHex = edit.avatarColorHex,
                usesPrimaryAddons = edit.usesPrimaryAddons,
                isKidsProfile = edit.isKidsProfile,
                maxRating = edit.maxRating,
                allowUnrated = edit.allowUnrated,
                dailyMinutes = edit.dailyMinutes ?: 0,
                bedtimeStartMinute = edit.bedtimeStartMinute ?: -1,
                hardStop = edit.hardStop,
                approvedTitlesOnly = edit.approvedTitlesOnly
            )
        }
    }
}

/** A kids profile, and whether a title is approved for it whatever its rating. */
class TitleApprovalSummary(val slot: Int, val name: String, val approved: Boolean)

/** One line of a profile's viewing activity; [percentWatched] is -1 for a title finished or marked watched. */
class ViewingActivityRow(
    val key: String,
    val title: String,
    val season: Int,
    val episode: Int,
    val episodeTitle: String?,
    val watchedAtMs: Long,
    val percentWatched: Int
) {
    /** An episode's row; [season] and [episode] say nothing otherwise. */
    val isEpisode: Boolean get() = season >= 0 && episode >= 0

    internal companion object {
        fun of(entry: ViewingActivityEntry) = ViewingActivityRow(
            key = "${entry.contentId}:${entry.season}:${entry.episode}",
            title = entry.title,
            season = entry.season ?: -1,
            episode = entry.episode ?: -1,
            episodeTitle = entry.episodeTitle?.takeIf { it.isNotBlank() },
            watchedAtMs = entry.watchedAt,
            percentWatched = entry.percentWatched ?: -1
        )
    }
}

/** A profile's viewing activity, newest first; [change] is a `ProfileChange` name, SAVED when it was read. */
class ViewingActivityResult(val change: String, val rows: List<ViewingActivityRow>)
