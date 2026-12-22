package com.fetch.desktop.livetv

import com.fetch.tv.core.livetv.LiveStreamMemory
import com.fetch.tv.domain.model.Stream
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Plays a channel until it is left, as the Android TV does (#1686, #1682): the stream picked, or
 * the one that last played on it, is tried first while the sources are asked, then each playable
 * answer in turn. A stream that drops is picked up again after 1, 2 and 4 seconds before the next
 * one is tried. A channel has no end, so a file that "ends" has dropped too.
 */
class LiveTuner(
    private val memory: LiveStreamMemory,
    /** Plays one stream until it ends; [startTimeoutMs] is how long it may take to show a picture. */
    private val play: suspend (stream: Stream, startTimeoutMs: Long) -> Played,
    /** The stream's address when it can be played here; null leaves it out. */
    private val urlOf: (Stream) -> String?,
    /** The remembered stream didn't: it isn't tried first again. */
    private val onRememberedFailed: (Stream) -> Unit = {}
) {
    /** How one try went: whether it showed a picture, and for how long it played. */
    data class Played(val started: Boolean, val playedMs: Long)

    /** Returns when nothing is left to try. */
    suspend fun run(picked: Stream?, remembered: Stream?, sources: Flow<List<Stream>>) {
        val tried = HashSet<String>()
        if (picked != null) urlOf(picked)?.let { tried += it; keepPlaying(picked, SOURCE_TIMEOUT_MS) }
        coroutineScope {
            val found = Channel<Stream>(Channel.UNLIMITED)
            // Asked while the remembered stream tries, so its failing costs no more than its own wait.
            val asking = launch {
                try {
                    sources.collect { streams -> streams.forEach { found.trySend(it) } }
                } finally {
                    found.close()
                }
            }
            val last = remembered?.let(urlOf)?.takeIf { it !in tried && memory.worthTrying(it) }
            if (remembered != null && last != null) {
                tried += last
                if (!keepPlaying(remembered, LiveStreamMemory.START_TIMEOUT_MS)) {
                    memory.failed(last)
                    onRememberedFailed(remembered)
                }
            }
            for (stream in found) {
                val url = urlOf(stream) ?: continue
                if (tried.add(url)) keepPlaying(stream, SOURCE_TIMEOUT_MS)
            }
            asking.cancel()
        }
    }

    /** Plays [stream] through its drops; false when it never showed a picture. */
    private suspend fun keepPlaying(stream: Stream, startTimeoutMs: Long): Boolean {
        var started = false
        var reconnects = 0
        while (true) {
            val played = play(stream, startTimeoutMs)
            if (played.started && !started) {
                started = true
                urlOf(stream)?.let(memory::played)
            }
            if (!started) return false
            // A channel that ran for a while and dropped starts its count again.
            if (played.playedMs >= STEADY_MS) reconnects = 0
            delay(LiveStreamMemory.RECONNECT_DELAYS_MS.getOrNull(reconnects) ?: return true)
            reconnects++
        }
    }

    companion object {
        const val SOURCE_TIMEOUT_MS = 20_000L
        const val STEADY_MS = 60_000L
    }
}
