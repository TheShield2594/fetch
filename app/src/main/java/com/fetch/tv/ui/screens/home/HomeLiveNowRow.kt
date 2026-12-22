package com.fetch.tv.ui.screens.home

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import com.fetch.tv.core.livetv.LiveSports
import com.fetch.tv.core.livetv.LiveSportsProgram
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvChannels
import com.fetch.tv.core.livetv.LiveTvProgram
import com.fetch.tv.core.livetv.LiveTvReminder
import com.fetch.tv.core.livetv.LiveTvRepository
import com.fetch.tv.core.livetv.LiveTvSettingsDataStore
import com.fetch.tv.core.livetv.LiveTvSource
import com.fetch.tv.core.livetv.LiveTvZapSession
import com.fetch.tv.core.livetv.SportsLeague
import com.fetch.tv.core.parental.ParentalControls
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.util.runSuspendCatching
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** How long the games found are reused before Home looks again. */
internal const val LIVE_NOW_CACHE_TTL_MS = 3L * 60L * 1000L

/**
 * How long the channels an addon was found to have are reused. Listing them can be dozens of
 * pages, and they hardly change; what is on them is read again every [LIVE_NOW_CACHE_TTL_MS] (#1674).
 */
internal const val LIVE_NOW_CHANNELS_TTL_MS = 60L * 60L * 1000L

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
 * How far ahead each guide is read: what is on now picks the games, and the rest is the player's
 * "next" line once a game is opened (a guide is read whole or per channel either way).
 */
internal const val LIVE_NOW_GUIDE_WINDOW_MS = 3L * 60L * 60L * 1000L

/** How far ahead games coming up are looked for (#1679): today, and tomorrow whatever the time. */
internal const val LIVE_NEXT_WINDOW_MS = 36L * 60L * 60L * 1000L

/** How long the games coming up are reused: a guide for tomorrow hardly changes. */
internal const val LIVE_NEXT_CACHE_TTL_MS = 30L * 60L * 1000L

/** What is on now is read first; the day ahead is a bigger read, so it starts after a moment. */
private const val LIVE_NEXT_DELAY_MS = 5_000L

/** What Home's Live Now row shows. */
@Immutable
data class LiveNowGames(
    val onNow: List<LiveSportsProgram> = emptyList(),
    /** Games coming up (#1679), after the ones on now. */
    val upcoming: List<LiveSportsProgram> = emptyList(),
    /** The leagues to narrow the row to (#1678); empty unless there are two or more. */
    val leagues: List<SportsLeague> = emptyList(),
    /** The league picked; null is all, also when the one picked has no game now. */
    val league: SportsLeague? = null
)

/** What the profile set for the row: its favourite channels, its teams (#1677) and the league picked. */
internal data class LiveNowPreferences(
    val favourites: Set<String> = emptySet(),
    val teams: List<String> = emptyList(),
    val league: SportsLeague? = null
)

/** Picks the row's games from what the guides hold at [nowMs]. */
internal fun liveNowGames(candidates: List<LiveSports.Candidate>, nowMs: Long, preferences: LiveNowPreferences): LiveNowGames {
    val all = Int.MAX_VALUE
    val onNow = LiveSports.onNow(candidates, nowMs, preferences.favourites, max = all, teams = preferences.teams)
    val upcoming = LiveSports.upcoming(
        candidates, nowMs, nowMs + LIVE_NEXT_WINDOW_MS, preferences.favourites, preferences.teams, max = all
    )
    val leagues = LiveSports.leaguesIn(onNow + upcoming).takeIf { it.size > 1 }.orEmpty()
    val league = preferences.league?.takeIf { it in leagues }
    fun List<LiveSportsProgram>.shown() =
        (if (league == null) this else filter { it.league == league }).take(LiveSports.MAX_ITEMS)
    return LiveNowGames(onNow.shown(), upcoming.shown(), leagues, league)
}

/**
 * What one look at the guides found: the [candidates] Live Now picks its games from, and each
 * source's channels with their guide ([lineups], by source key), so a game opened from Home zaps
 * through its source's channels as one opened from the guide does.
 */
internal class LiveNowLook(
    val candidates: List<LiveSports.Candidate>,
    val lineups: Map<String, LiveNowSourceLineup>
)

/** A source's channels as Live Now read them, and their guide by channel key. */
internal class LiveNowSourceLineup(
    val channels: List<LiveTvChannel>,
    val programs: Map<String, List<LiveTvProgram>>
)

/**
 * The channels of one source Live Now looks up: [channels] are asked for their programmes,
 * [lineup] is what the player zaps through, and [sportsGenreKeys] are those from a sports genre.
 */
internal class LiveNowPicks(
    val channels: List<LiveTvChannel>,
    val lineup: List<LiveTvChannel>,
    val sportsGenreKeys: Set<String>
)

/**
 * Each addon source's [LiveNowPicks], kept for [LIVE_NOW_CHANNELS_TTL_MS] so a look at what is on
 * doesn't list the addon's channels again (#1674). A listing that failed in part or found nothing
 * isn't kept: the next look tries again. A media server lists its channels in one request, and its
 * list says what is on, so a server is always asked.
 */
internal class LiveNowChannelPicks(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private class Kept(val picks: LiveNowPicks, val listedAtMs: Long)

    private val kept = ConcurrentHashMap<String, Kept>()

    suspend fun of(repository: LiveTvRepository, source: LiveTvSource, kind: LiveTvRepository.GuideKind): LiveNowPicks {
        if (source !is LiveTvSource.AddonCatalog) return listPicks(repository, source, kind).first
        // The kind of guide decides which channels are picked, and it changes when a guide file is set.
        val key = "$kind|${source.key}"
        val now = clock()
        kept[key]?.takeIf { now - it.listedAtMs in 0 until LIVE_NOW_CHANNELS_TTL_MS }?.let { return it.picks }
        val (picks, complete) = listPicks(repository, source, kind)
        if (complete && picks.channels.isNotEmpty()) kept[key] = Kept(picks, now) else kept.remove(key)
        return picks
    }

    /** Forgets the channels of sources other than [sources]: an addon taken out or turned off. */
    fun keepOnly(sources: List<LiveTvSource>) {
        val keys = sources.mapTo(HashSet()) { it.key }
        kept.keys.removeAll { it.substringAfter('|') !in keys }
    }

    fun clear() = kept.clear()
}

/** Lists [source]'s channels and picks those to look up; false when some of them couldn't be listed. */
private suspend fun listPicks(
    repository: LiveTvRepository,
    source: LiveTvSource,
    kind: LiveTvRepository.GuideKind
): Pair<LiveNowPicks, Boolean> {
    val addon = source as? LiveTvSource.AddonCatalog
    val sportsGenres = addon?.genreOptions.orEmpty().filter(LiveSports::isSportsGenre).take(LIVE_NOW_MAX_SPORTS_GENRES)
    val sportsGenreChannels = LinkedHashMap<String, LiveTvChannel>()
    var complete = true
    sportsGenres.forEach { genre ->
        val listing = runSuspendCatching { repository.channelListing(source, genre) }.getOrNull()
        if (listing?.complete != true) complete = false
        listing?.channels.orEmpty().forEach { sportsGenreChannels.putIfAbsent(it.key, it) }
    }
    // A catalog that can't list without a genre has no "every channel" to read.
    val everyChannel = if (addon?.genreRequired == true) {
        emptyList()
    } else {
        repository.channelListing(source, null).also { if (!it.complete) complete = false }.channels
    }
    val whole = kind == LiveTvRepository.GuideKind.WHOLE
    val channels = if (whole) {
        (sportsGenreChannels.values + everyChannel).distinctBy { it.key }
    } else {
        (sportsGenreChannels.values + everyChannel.filter { LiveSports.isSportsChannelName(it.name) })
            .distinctBy { it.key }
            .take(LIVE_NOW_MAX_PER_CHANNEL_LOOKUPS)
    }
    // The player's lineup: every channel listed when the guide is read whole, as the guide shows
    // them; otherwise the channels looked up.
    val lineup = if (whole && everyChannel.isNotEmpty()) everyChannel else channels
    return LiveNowPicks(channels, lineup, sportsGenreChannels.keys.toSet()) to complete
}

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
    timeoutMs: Long = LIVE_NOW_SOURCE_TIMEOUT_MS,
    picks: LiveNowChannelPicks = LiveNowChannelPicks { 0L }
): List<LiveSports.Candidate> = liveNowLook(repository, sources, nowMs, timeoutMs, picks).candidates

/** [liveNowCandidates], with each source's channels and guide kept for the player. */
internal suspend fun liveNowLook(
    repository: LiveTvRepository,
    sources: List<LiveTvSource>,
    nowMs: Long,
    timeoutMs: Long = LIVE_NOW_SOURCE_TIMEOUT_MS,
    picks: LiveNowChannelPicks = LiveNowChannelPicks { 0L },
    windowMs: Long = LIVE_NOW_GUIDE_WINDOW_MS
): LiveNowLook = coroutineScope {
    val looks = sources.map { source ->
        async {
            runSuspendCatching {
                withTimeoutOrNull(timeoutMs) { sourceLook(repository, source, nowMs, picks, windowMs) }
            }.onFailure { Log.d(TAG, "Live Now skipped ${source.label}: ${it.message}") }.getOrNull()
        }
    }.awaitAll()
    LiveNowLook(
        candidates = looks.flatMap { it?.second.orEmpty() },
        lineups = sources.zip(looks).mapNotNull { (source, look) -> look?.first?.let { source.key to it } }.toMap()
    )
}

private suspend fun sourceLook(
    repository: LiveTvRepository,
    source: LiveTvSource,
    nowMs: Long,
    picks: LiveNowChannelPicks,
    windowMs: Long
): Pair<LiveNowSourceLineup, List<LiveSports.Candidate>>? {
    val kind = repository.guideKind(source)
    if (kind == LiveTvRepository.GuideKind.NONE) return null
    val picked = picks.of(repository, source, kind)
    val channels = picked.channels
    if (channels.isEmpty()) return null
    val byKey = channels.associateBy { it.key }
    val programs = repository.programs(
        source = source,
        channels = channels,
        fromMs = nowMs,
        toMs = nowMs + windowMs,
        metaLookups = kind == LiveTvRepository.GuideKind.PER_CHANNEL
    )
    // Every programme read is a candidate; LiveSports.onNow keeps only what is on now.
    val candidates = programs.mapNotNull { program ->
        val channel = byKey[program.channelKey] ?: return@mapNotNull null
        LiveSports.Candidate(channel, program, inSportsGenre = channel.key in picked.sportsGenreKeys)
    }
    return LiveNowSourceLineup(picked.lineup, programs.groupBy { it.channelKey }) to candidates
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

    private class Cached(val profileId: Int, val loadedAtMs: Long, val look: LiveNowLook)

    private val cacheMutex = Mutex()
    @Volatile
    private var cached: Cached? = null
    private val channelPicks = LiveNowChannelPicks()

    private class CachedNext(val profileId: Int, val loadedAtMs: Long, val candidates: List<LiveSports.Candidate>)

    private val nextMutex = Mutex()
    private var cachedNext: CachedNext? = null

    // Bumped when Home comes back, so games older than the cache time are looked for again.
    private val homeVisits = MutableStateFlow(0)

    private val preferences: Flow<LiveNowPreferences> =
        combine(settings.favourites, settings.favouriteTeams, settings.league, ::LiveNowPreferences).distinctUntilChanged()

    /** The games for the row, empty when it shouldn't show. Starts empty so Home never waits on it. */
    val games: Flow<LiveNowGames> = combine(
        settings.enabled,
        parentalControls.activeRestrictions.map { it.isRestricted }.distinctUntilChanged(),
        profileManager.activeProfileId
    ) { enabled, restricted, profileId ->
        Gate(liveNowRowAllowed(enabled, restricted), profileId)
    }
        .distinctUntilChanged()
        .flatMapLatest { gate ->
            if (!gate.show) {
                cacheMutex.withLock {
                    cached = null
                    channelPicks.clear()
                }
                nextMutex.withLock { cachedNext = null }
                flowOf(LiveNowGames())
            } else {
                combine(
                    homeVisits,
                    readinessTicks(LIVE_NOW_TICK_MS),
                    preferences,
                    nextCandidates(gate.profileId)
                ) { _, _, preferences, next ->
                    liveNowGames(candidates(gate.profileId) + next, System.currentTimeMillis(), preferences)
                }
            }
        }
        .onStart { emit(LiveNowGames()) }
        // A broken guide ends the row, never Home, which combines this flow.
        .catch { error ->
            Log.w(TAG, "Live Now stopped: ${error.message}")
            emit(LiveNowGames())
        }
        .distinctUntilChanged()

    /** Home is showing again; looks again if what was found is older than the cache time. */
    fun onHomeVisible() {
        homeVisits.value += 1
    }

    /**
     * Readies the player for [item]'s channel, as the guide does when a channel is opened: it
     * plays as live, and Channel Up and Down step through its source's channels with their guide
     * (the row's channels when the source's weren't kept).
     */
    fun onPlay(item: LiveSportsProgram, row: List<LiveSportsProgram>) {
        val kept = cached?.look?.lineups?.get(item.channel.sourceKey)
        val (channels, programs) = liveNowZapLineup(item, row, kept)
        channels.forEach { LiveTvChannels.markLive(it.videoId) }
        LiveTvChannels.markLive(item.channel.videoId)
        LiveTvZapSession.start(channels, item.channel, programs)
    }

    /** Narrows the row to [league], or null for all of them; kept for the profile (#1678). */
    suspend fun setLeague(league: SportsLeague?) = settings.setLeague(league)

    /** Keys of the programmes with a reminder set, by [LiveTvReminder.keyOf]. */
    val reminders: Flow<Set<String>> = settings.reminders.map { list -> list.mapTo(HashSet()) { it.key } }

    /** Sets a reminder for [item], or takes it out (#1679). */
    suspend fun toggleReminder(item: LiveSportsProgram) =
        settings.toggleReminder(LiveTvReminder.of(item.channel, item.program))

    /** The sports programmes of the day ahead: none at first, so what is on now never waits on them. */
    private fun nextCandidates(profileId: Int): Flow<List<LiveSports.Candidate>> = flow {
        emit(emptyList())
        delay(LIVE_NEXT_DELAY_MS)
        emitAll(combine(homeVisits, readinessTicks(LIVE_NOW_TICK_MS)) { _, _ -> loadNext(profileId) })
    }.distinctUntilChanged()

    private suspend fun loadNext(profileId: Int): List<LiveSports.Candidate> = nextMutex.withLock {
        val now = SystemClock.elapsedRealtime()
        cachedNext?.let { kept ->
            // Nothing found may be a guide that failed: that is asked again sooner.
            val ttl = if (kept.candidates.isEmpty()) LIVE_NOW_CACHE_TTL_MS else LIVE_NEXT_CACHE_TTL_MS
            if (kept.profileId == profileId && now - kept.loadedAtMs in 0 until ttl) return@withLock kept.candidates
        }
        val sources = runSuspendCatching { repository.sources() }.getOrDefault(emptyList())
        val look = liveNowLook(repository, sources, System.currentTimeMillis(), picks = channelPicks, windowMs = LIVE_NEXT_WINDOW_MS)
        // Only the games are kept: a day and a half of every channel is a lot to hold on to.
        look.candidates.filter { LiveSports.isLiveSports(it.program, it.channel, it.inSportsGenre) }
            .also { cachedNext = CachedNext(profileId, now, it) }
    }

    private suspend fun candidates(profileId: Int): List<LiveSports.Candidate> = cacheMutex.withLock {
        val now = SystemClock.elapsedRealtime()
        cached?.takeIf { it.profileId == profileId && now - it.loadedAtMs in 0 until LIVE_NOW_CACHE_TTL_MS }
            ?.let { return@withLock it.look.candidates }
        repository.probeServers()
        val sources = runSuspendCatching { repository.sources() }.getOrDefault(emptyList())
        channelPicks.keepOnly(sources)
        val found = liveNowLook(repository, sources, System.currentTimeMillis(), picks = channelPicks)
        cached = Cached(profileId, now, found)
        found.candidates
    }
}

/**
 * The channels and guide the player zaps through for [item] opened from Home: its source's
 * channels and guide as Live Now read them ([kept]), when they hold its channel; otherwise the
 * row's channels. The row's games are kept in the guide either way.
 */
internal fun liveNowZapLineup(
    item: LiveSportsProgram,
    row: List<LiveSportsProgram>,
    kept: LiveNowSourceLineup?
): Pair<List<LiveTvChannel>, Map<String, List<LiveTvProgram>>> {
    val rowPrograms = row.groupBy({ it.channel.key }, { it.program })
    if (kept != null && kept.channels.any { it.key == item.channel.key }) {
        val programs = (kept.programs.keys + rowPrograms.keys).associateWith { key ->
            (kept.programs[key].orEmpty() + rowPrograms[key].orEmpty()).distinctBy { it.startMs to it.title }
        }
        return kept.channels to programs
    }
    val channels = row.map { it.channel }.distinctBy { it.key }.ifEmpty { listOf(item.channel) }
    return channels to rowPrograms
}
