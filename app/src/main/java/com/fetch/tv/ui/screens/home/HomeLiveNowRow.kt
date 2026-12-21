package com.fetch.tv.ui.screens.home

import android.os.SystemClock
import android.util.Log
import com.fetch.tv.core.livetv.LiveSports
import com.fetch.tv.core.livetv.LiveSportsProgram
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvChannels
import com.fetch.tv.core.livetv.LiveTvRepository
import com.fetch.tv.core.livetv.LiveTvSettingsDataStore
import com.fetch.tv.core.livetv.LiveTvSource
import com.fetch.tv.core.livetv.LiveTvZapSession
import com.fetch.tv.core.parental.ParentalControls
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.util.runSuspendCatching
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** How long the games found are reused before Home looks again. */
internal const val LIVE_NOW_CACHE_TTL_MS = 3L * 60L * 1000L

/** How often the row is checked while Home is up: a game that ended leaves, and the cache ages. */
internal const val LIVE_NOW_TICK_MS = 60L * 1000L

/** Longest one source may take; a slow one is left out of this look, not waited on. */
internal const val LIVE_NOW_SOURCE_TIMEOUT_MS = 20_000L

/**
 * At most this many channels of an addon whose guide is one request per channel are looked up:
 * those in its sports genres and those named like sports channels.
 */
internal const val LIVE_NOW_MAX_PER_CHANNEL_LOOKUPS = 40

/** At most this many of a catalog's sports genres are listed. */
internal const val LIVE_NOW_MAX_SPORTS_GENRES = 4

/**
 * Whether Home may show Live Now at all: Live TV is on, and the profile has no limits. Live TV is
 * behind the parent's PIN for a limited profile, and a channel carries no rating to check.
 */
internal fun liveNowRowAllowed(liveTvEnabled: Boolean, restrictedProfile: Boolean): Boolean =
    liveTvEnabled && !restrictedProfile

/**
 * The programmes on now that Live Now picks its games from, for each source:
 * - a whole guide (a server, an addon with an XMLTV file): every channel, read at once;
 * - a guide per channel (an addon's channel metas): only the channels in its sports genres and
 *   those named like sports channels, up to [LIVE_NOW_MAX_PER_CHANNEL_LOOKUPS];
 * - no guide: nothing, as nothing says what is on.
 * A source that fails or is slow is left out; the others still count.
 */
internal suspend fun liveNowCandidates(
    repository: LiveTvRepository,
    sources: List<LiveTvSource>,
    nowMs: Long,
    timeoutMs: Long = LIVE_NOW_SOURCE_TIMEOUT_MS
): List<LiveSports.Candidate> = coroutineScope {
    sources.map { source ->
        async {
            runSuspendCatching {
                withTimeoutOrNull(timeoutMs) { sourceCandidates(repository, source, nowMs) }
            }.onFailure { Log.d(TAG, "Live Now skipped ${source.label}: ${it.message}") }.getOrNull().orEmpty()
        }
    }.awaitAll().flatten()
}

private suspend fun sourceCandidates(
    repository: LiveTvRepository,
    source: LiveTvSource,
    nowMs: Long
): List<LiveSports.Candidate> {
    val kind = repository.guideKind(source)
    if (kind == LiveTvRepository.GuideKind.NONE) return emptyList()
    val addon = source as? LiveTvSource.AddonCatalog
    val sportsGenres = addon?.genreOptions.orEmpty().filter(LiveSports::isSportsGenre).take(LIVE_NOW_MAX_SPORTS_GENRES)
    val sportsGenreChannels = LinkedHashMap<String, LiveTvChannel>()
    sportsGenres.forEach { genre ->
        runSuspendCatching { repository.channels(source, genre) }.getOrNull().orEmpty()
            .forEach { sportsGenreChannels.putIfAbsent(it.key, it) }
    }
    // A catalog that can't list without a genre has no "every channel" to read.
    val everyChannel = if (addon?.genreRequired == true) emptyList() else repository.channels(source, null)
    val channels: List<LiveTvChannel> = when (kind) {
        LiveTvRepository.GuideKind.WHOLE -> (sportsGenreChannels.values + everyChannel).distinctBy { it.key }
        else -> (sportsGenreChannels.values + everyChannel.filter { LiveSports.isSportsChannelName(it.name) })
            .distinctBy { it.key }
            .take(LIVE_NOW_MAX_PER_CHANNEL_LOOKUPS)
    }
    if (channels.isEmpty()) return emptyList()
    val byKey = channels.associateBy { it.key }
    // A minute's window: only what is on now overlaps it.
    val programs = repository.programs(
        source = source,
        channels = channels,
        fromMs = nowMs,
        toMs = nowMs + 60_000L,
        metaLookups = kind == LiveTvRepository.GuideKind.PER_CHANNEL
    )
    return programs.mapNotNull { program ->
        val channel = byKey[program.channelKey] ?: return@mapNotNull null
        LiveSports.Candidate(channel, program, inSportsGenre = channel.key in sportsGenreChannels)
    }
}

private const val TAG = "HomeLiveNowRow"

/**
 * Loads Home's Live Now row: sports being played now on the profile's Live TV channels, found
 * from their guides ([LiveSports]). Home never waits on it, and a failure only leaves the row out.
 * It looks again every few minutes while Home is up, and drops a game once its slot ends.
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class HomeLiveNowRow @Inject constructor(
    private val repository: LiveTvRepository,
    private val settings: LiveTvSettingsDataStore,
    private val parentalControls: ParentalControls,
    private val profileManager: ProfileManager
) {
    private data class Gate(val show: Boolean, val profileId: Int)

    private class Cached(val profileId: Int, val loadedAtMs: Long, val candidates: List<LiveSports.Candidate>)

    private val cacheMutex = Mutex()
    private var cached: Cached? = null

    // Bumped when Home comes back, so games older than the cache time are looked for again.
    private val homeVisits = MutableStateFlow(0)

    /** The games for the row, empty when it shouldn't show. Starts empty so Home never waits on it. */
    val programs: Flow<List<LiveSportsProgram>> = combine(
        settings.enabled,
        parentalControls.activeRestrictions.map { it.isRestricted }.distinctUntilChanged(),
        profileManager.activeProfileId
    ) { enabled, restricted, profileId ->
        Gate(liveNowRowAllowed(enabled, restricted), profileId)
    }
        .distinctUntilChanged()
        .flatMapLatest { gate ->
            if (!gate.show) {
                cacheMutex.withLock { cached = null }
                flowOf(emptyList())
            } else {
                combine(homeVisits, readinessTicks(LIVE_NOW_TICK_MS), settings.favourites) { _, _, favourites ->
                    val candidates = candidates(gate.profileId)
                    LiveSports.onNow(candidates, System.currentTimeMillis(), favourites)
                }
            }
        }
        .onStart { emit(emptyList()) }
        // A broken guide ends the row, never Home, which combines this flow.
        .catch { error ->
            Log.w(TAG, "Live Now stopped: ${error.message}")
            emit(emptyList())
        }
        .distinctUntilChanged()

    /** Home is showing again; looks again if what was found is older than the cache time. */
    fun onHomeVisible() {
        homeVisits.value += 1
    }

    /**
     * Readies the player for [item]'s channel, as the guide does when a channel is opened: it
     * plays as live, and Channel Up and Down step through the row's channels.
     */
    fun onPlay(item: LiveSportsProgram, row: List<LiveSportsProgram>) {
        val lineup = row.map { it.channel }.distinctBy { it.key }.ifEmpty { listOf(item.channel) }
        lineup.forEach { LiveTvChannels.markLive(it.videoId) }
        LiveTvChannels.markLive(item.channel.videoId)
        val programs = row.groupBy({ it.channel.key }, { it.program })
        LiveTvZapSession.start(lineup, item.channel, programs)
    }

    private suspend fun candidates(profileId: Int): List<LiveSports.Candidate> = cacheMutex.withLock {
        val now = SystemClock.elapsedRealtime()
        cached?.takeIf { it.profileId == profileId && now - it.loadedAtMs in 0 until LIVE_NOW_CACHE_TTL_MS }
            ?.let { return@withLock it.candidates }
        repository.probeServers()
        val sources = runSuspendCatching { repository.sources() }.getOrDefault(emptyList())
        val found = liveNowCandidates(repository, sources, System.currentTimeMillis())
        cached = Cached(profileId, now, found)
        found
    }
}
