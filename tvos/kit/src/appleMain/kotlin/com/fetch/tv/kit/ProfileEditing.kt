package com.fetch.tv.kit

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
    val hardStop: Boolean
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
                hardStop = edit.hardStop
            )
        }
    }
}
