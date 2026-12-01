package com.fetch.tv.core.player

import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.StreamAutoPlayMode

object StreamAutoPlayPolicy {
    fun isEffectivelyEnabled(playerSettings: PlayerSettings): Boolean {
        if (playerSettings.streamReuseLastLinkEnabled) return true
        if (playerSettings.streamAutoPlayReuseBingeGroup &&
            playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode) return true

        return when (playerSettings.streamAutoPlayMode) {
            StreamAutoPlayMode.MANUAL -> false
            StreamAutoPlayMode.FIRST_STREAM,
            StreamAutoPlayMode.BEST_MATCH -> true
            StreamAutoPlayMode.REGEX_MATCH -> isRegexSelectionConfigured(playerSettings.streamAutoPlayRegex)
        }
    }

    /** Whether the pattern is one auto-play can run: the same compile it matches with. */
    fun isRegexSelectionConfigured(regexPattern: String): Boolean =
        AutoPlayPattern.compile(regexPattern) != null
}
