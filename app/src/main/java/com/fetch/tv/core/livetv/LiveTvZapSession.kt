package com.fetch.tv.core.livetv

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The lineup the player zaps through (#751), set by the guide. */
object LiveTvZapSession {
    private val _lineup = MutableStateFlow<LiveTvLineup?>(null)
    val lineup: StateFlow<LiveTvLineup?> = _lineup.asStateFlow()

    /** The guide tuned [channel] from [channels]: the player can now step through them. */
    fun start(channels: List<LiveTvChannel>, channel: LiveTvChannel, programs: Map<String, List<LiveTvProgram>>) {
        val previous = _lineup.value?.takeIf { lineup -> lineup.channels.any { it.key == lineup.currentKey } }
            ?.currentKey?.takeIf { key -> key != channel.key && channels.any { it.key == key } }
        _lineup.value = LiveTvLineup(channels, channel.key, previous, programs)
    }

    /** The player moved to [channel] of the lineup. */
    fun tuned(channel: LiveTvChannel) {
        _lineup.value = _lineup.value?.tunedTo(channel)
    }

    /** The lineup, if what's playing ([videoId]) is its current channel; otherwise there's nothing to zap. */
    fun lineupFor(videoId: String?): LiveTvLineup? =
        _lineup.value?.takeIf { lineup -> videoId != null && lineup.current?.videoId == videoId }

    internal fun clearForTest() {
        _lineup.value = null
    }
}
