package com.fetch.tv.kit

import com.fetch.tv.data.skip.IntroDbSegments

// Skip markers from the player (#1634), as on the Android TV: a wrong AniSkip marker is reported,
// and with an IntroDB API key the Mark button sends an intro (or a movie's end credits) to IntroDB.

/**
 * This Apple TV's community marker settings (the Android TV's Player › Skip markers), kept on the
 * device, not the profile: [server] is the IntroDB server set ("" for the public one,
 * [defaultServer]); the API key lives in the Keychain and is never handed back, only [hasApiKey].
 */
class SkipMarkerSettingsSummary(val server: String, val hasApiKey: Boolean) {
    val defaultServer: String get() = IntroDbSegments.DEFAULT_URL
}

/** The player's Mark button can send this video's markers: an episode's intro, or a movie's end credits ([isMovie]). */
class SkipMarkingSummary(val isMovie: Boolean)
