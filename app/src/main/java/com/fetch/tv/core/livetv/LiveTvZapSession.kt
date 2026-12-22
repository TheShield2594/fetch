package com.fetch.tv.core.livetv

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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
        _lineup.update { it?.tunedTo(channel) }
    }

    /** Adds programmes read since the lineup was handed over (#1688), whichever channel plays now. */
    fun addPrograms(loaded: List<LiveTvProgram>, nowMs: Long) {
        _lineup.update { it?.withPrograms(loaded, nowMs) }
    }

    /**
     * The rest of the channels around the one playing, for a lineup that started with it alone
     * (restored, or opened from a reminder). Left as it is when the player has moved on meanwhile.
     */
    fun widen(channels: List<LiveTvChannel>, around: LiveTvChannel) {
        _lineup.update { lineup ->
            if (lineup == null || lineup.currentKey != around.key || channels.none { it.key == around.key }) lineup
            else lineup.copy(channels = channels)
        }
    }

    /** The lineup, if what's playing ([videoId]) is its current channel; otherwise there's nothing to zap. */
    fun lineupFor(videoId: String?): LiveTvLineup? =
        _lineup.value?.takeIf { lineup -> videoId != null && lineup.current?.videoId == videoId }

    internal fun clearForTest() {
        _lineup.value = null
    }
}
