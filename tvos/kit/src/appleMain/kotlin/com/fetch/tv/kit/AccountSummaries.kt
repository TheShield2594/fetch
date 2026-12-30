package com.fetch.tv.kit

import com.fetch.tv.data.website.device.DeviceProfile
import com.fetch.tv.data.website.device.PairingStep

/** One of the device's profiles, for the profile picker. */
class ProfileSummary(
    val slot: Int,
    val name: String,
    /** Needs its PIN before it opens (unless it was entered here lately). */
    val hasPin: Boolean,
    /** `#RRGGBB`, the website's colour for it; null for the app's own. */
    val avatarColorHex: String?,
    val isKidsProfile: Boolean,
    val isPrimary: Boolean,
    /** A Simple profile on this Apple TV ([FetchKit.isSimpleProfile]); never a kids profile. */
    val isSimple: Boolean
) {
    /** The letter shown in its avatar. */
    val initial: String get() = name.trim().let { if (it.firstOrNull()?.isHighSurrogate() == true) it.take(2) else it.take(1) }.uppercase().ifEmpty { "?" }
}

internal fun DeviceProfile.toSummary() = ProfileSummary(slot, name, hasPin, avatarColorHex, isKidsProfile, isPrimary, isSimple && !isKidsProfile)

/** A pairing code to show, with where to confirm it. */
class PairingCode(
    val code: String,
    /** The page that confirms it, for a QR code; null when there is none. */
    val link: String?,
    val expiresInSeconds: Int,
    /** Confirmed on any Fetch website through watchfetch.tv, rather than on one address. */
    val viaHub: Boolean,
    /** Set once the website's address was accepted and the sign-in is being collected from it. */
    val connectingTo: String?,
    /**
     * Set once a website confirmed the code: the address watchfetch.tv gave for it, to show and
     * have answered with [FetchKit.answerPairing]. Nothing is sent to it before that.
     */
    val confirmAddress: String? = null
)

internal fun PairingStep.toCode(nowMs: Long, previous: PairingCode?): PairingCode = when (this) {
    is PairingStep.ShowCode -> PairingCode(code, link, ((expiresAtMs - nowMs) / 1000).coerceAtLeast(0).toInt(), viaHub, null)
    is PairingStep.ConfirmAddress -> PairingCode(previous?.code.orEmpty(), previous?.link, 0, previous?.viaHub ?: true, null, apiUrl)
    is PairingStep.Connecting -> PairingCode(previous?.code.orEmpty(), previous?.link, 0, previous?.viaHub ?: true, apiUrl)
}

/** How pairing ended. On success [deviceName] is the name the website gave this Apple TV. */
class PairingResult(
    val paired: Boolean,
    val deviceName: String?,
    val expired: Boolean,
    /** watchfetch.tv couldn't be reached: offer pairing by the website's address. */
    val hubUnavailable: Boolean,
    val message: String?,
    /** The website's address was turned down here ([FetchKit.answerPairing]). */
    val refused: Boolean = false
)

/** How a PIN went. */
class UnlockResultSummary(
    val opened: Boolean,
    val wrongPin: Boolean,
    /** More than 0: too many wrong PINs, try again after this long. */
    val retryAfterSeconds: Int,
    /** The website is out of reach and this PIN was never entered on this Apple TV. */
    val cantCheck: Boolean
)

/** What a sync changed, so the app reloads only what it must. */
class SyncSummary(
    val profilesChanged: Boolean,
    val addonsChanged: Boolean,
    val homeChanged: Boolean,
    /** The open profile is gone from the website; the app goes back to the profile picker. */
    val profileGone: Boolean,
    /** Why the sync stopped after [addonsChanged] was already true: the new list still loads. */
    val error: String? = null,
    /**
     * The open profile reads the main profile's addons, which are locked: they didn't sync, and
     * the list held here is used until the main profile's PIN is entered ([FetchKit.addonsPinProfile]).
     */
    val addonsNeedPin: Boolean = false
)
