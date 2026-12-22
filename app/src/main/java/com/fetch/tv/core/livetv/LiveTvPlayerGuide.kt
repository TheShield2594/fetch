package com.fetch.tv.core.livetv

import android.os.SystemClock
import android.util.Log
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.domain.livetv.LiveGuideWindow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the player's lineup ([LiveTvZapSession]) current while a channel plays (#1688): now and
 * next are read from the guide again once the copy taken at tuning runs out, and the lineup is
 * rebuilt when the system closed the app and restored the player without it.
 */
@Singleton
class LiveTvPlayerGuide internal constructor(
    private val repository: LiveTvRepository,
    private val settings: LiveTvSettingsDataStore,
    private val elapsedMs: () -> Long,
    private val nowMs: () -> Long
) {
    @Inject
    constructor(repository: LiveTvRepository, settings: LiveTvSettingsDataStore) :
        this(repository, settings, SystemClock::elapsedRealtime, System::currentTimeMillis)

    private val mutex = Mutex()

    /** When each channel was last asked for: one whose guide has nothing more isn't asked every time. */
    private val askedAt = HashMap<String, Long>()

    /** Reads the guide of those of [channels] whose now or next isn't known. Quiet on failure. */
    suspend fun refresh(channels: List<LiveTvChannel>) {
        val now = nowMs()
        val lineup = LiveTvZapSession.lineup.value ?: return
        val needed = mutex.withLock {
            val asked = elapsedMs()
            channels.filter { channel ->
                !lineup.hasNowAndNext(channel, now) &&
                    askedAt[channel.key]?.let { asked - it in 0 until ASK_AGAIN_MS } != true
            }.onEach { askedAt[it.key] = asked }
        }
        needed.groupBy { it.sourceKey }.forEach { (key, ofSource) ->
            runSuspendCatching {
                val source = repository.source(key) ?: return@runSuspendCatching
                val loaded = repository.programs(source, ofSource, now, now + LiveGuideWindow.WIDTH_MS)
                LiveTvZapSession.addPrograms(loaded, now)
            }.onFailure { Log.d(TAG, "Couldn't read what's on: ${it.message}") }
        }
    }

    /**
     * Makes sure there is a lineup for [videoId], which is playing: one kept from the guide is left
     * alone. Otherwise it is rebuilt from the last channel, when that is what plays, and one of a
     * single channel (a reminder's, or that one) gets the rest of its source's channels.
     */
    suspend fun restoreLineup(videoId: String) {
        if (LiveTvZapSession.lineupFor(videoId) == null) {
            val last = settings.lastChannel.first()?.takeIf { it.videoId == videoId } ?: return
            LiveTvChannels.markLive(last.videoId)
            LiveTvZapSession.start(listOf(last), last, emptyMap())
        }
        val lineup = LiveTvZapSession.lineupFor(videoId)?.takeIf { it.channels.size == 1 } ?: return
        val current = lineup.current ?: return
        runSuspendCatching {
            val source = repository.source(current.sourceKey) ?: return@runSuspendCatching
            val genre = settings.genre(source.key)
            val channels = repository.channels(source, genre).takeIf { list -> list.any { it.key == current.key } }
                ?: repository.channels(source, null).takeUnless { genre == null }
                ?: return@runSuspendCatching
            channels.forEach { LiveTvChannels.markLive(it.videoId) }
            LiveTvZapSession.widen(channels, current)
        }.onFailure { Log.d(TAG, "Couldn't list the channel's neighbours: ${it.message}") }
    }

    private companion object {
        const val TAG = "LiveTvPlayerGuide"
        const val ASK_AGAIN_MS = 2L * 60L * 1000L
    }
}
