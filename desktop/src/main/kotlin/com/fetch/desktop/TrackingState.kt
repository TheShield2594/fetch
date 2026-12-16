package com.fetch.desktop

import com.fetch.tv.data.remote.http.OkHttpTransport
import com.fetch.tv.data.tracking.DeviceCode
import com.fetch.tv.data.tracking.RemoteListItem
import com.fetch.tv.data.tracking.RemotePlayback
import com.fetch.tv.data.tracking.RemoteWatched
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.tracking.TokenPoll
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.tracking.TraktClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fetch.tv.data.history.CaughtUpShow
import com.fetch.desktop.data.LibraryEntry
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.desktop.tracking.SimklClient
import com.fetch.desktop.tracking.TrackingAccount
import com.fetch.desktop.tracking.TrackingAccounts
import com.fetch.desktop.tracking.TrackingCredentials
import com.fetch.desktop.tracking.TrackingStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.fetch.tv.core.tracking.selectPreferredTrackingNextUpSeeds
import com.fetch.tv.domain.model.WatchProgress
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

enum class TrackingService(val label: String, val activateUrl: String, val watchlistName: String) {
    TRAKT("Trakt", "https://trakt.tv/activate", "Trakt watchlist"),
    SIMKL("Simkl", "https://simkl.com/pin", "Simkl Plan to Watch")
}

/** A sign-in waiting for the user to enter [code] on the service's site. */
data class PendingSignIn(val service: TrackingService, val code: DeviceCode, val status: String? = null)

/** What a sync brought back, for [AppState] to merge into Continue Watching and the Library. */
data class TrackingSnapshot(
    /** Every service's resume points, each with its `source`; a title can have one per service. */
    val playback: List<ProgressEntry>,
    val watchedIds: Set<String>,
    val watchlists: Map<TrackingService, List<LibraryEntry>>,
    /**
     * The services whose sync completed, with what each has watched: their Next Up seeds, and
     * the go-ahead to drop their resume points that are gone there.
     */
    val synced: Map<TrackingService, RemoteWatched> = emptyMap()
)

/**
 * Trakt and Simkl for one profile: sign-in with a code (as on the TV app), scrobbling what mpv
 * plays, and pulling Continue Watching, watched history and the watchlist. Tokens are kept in
 * the profile's `tracking.json` and refreshed before they expire.
 */
class TrackingState(
    private val scope: CoroutineScope,
    private val store: TrackingStore,
    val credentials: TrackingCredentials = TrackingCredentials.load(),
    http: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build(),
    private val trakt: TraktClient = TraktClient(OkHttpTransport(http), credentials.trakt, appVersion = AppInfo.version),
    /** Settings › Tracking › Simkl anime id. */
    animeIdPreference: () -> com.fetch.desktop.tracking.SimklAnimeIdOption = { com.fetch.desktop.tracking.SimklAnimeIdOption.IMDB },
    private val simkl: SimklClient = SimklClient(http, credentials, animeIdPreference = animeIdPreference),
    private val onMessage: (String) -> Unit = {},
    /** MDBList's account, a tracking service too as on TV: scrobbles, history and resume points. */
    private val mdbList: () -> com.fetch.desktop.mdblist.MdbListTracker? = { null },
    /** The paired Fetch website, a tracking service too as on TV: scrobbles, history and resume points. */
    private val website: () -> com.fetch.desktop.website.FetchWebsiteTracker? = { null },
    /** A service was disconnected, by the user or because it refused the sign-in. */
    private val onSignedOut: (TrackingService) -> Unit = {}
) {
    var accounts: TrackingAccounts by mutableStateOf(store.load())
        private set
    var pending: PendingSignIn? by mutableStateOf(null)
        private set
    var syncing by mutableStateOf(false)
        private set
    var lastSyncedAt: Long? by mutableStateOf(null)
        private set
    private var signInJob: Job? = null

    /** One sync at a time; a request during one runs once more after it ([sync]). */
    private val syncRunning = AtomicBoolean(false)
    private val syncQueued = AtomicBoolean(false)

    /** One Trakt token refresh at a time: a refresh token works once. */
    private val refreshMutex = Mutex()

    fun available(service: TrackingService): Boolean = when (service) {
        TrackingService.TRAKT -> credentials.traktAvailable
        TrackingService.SIMKL -> credentials.simklAvailable
    }

    fun account(service: TrackingService): TrackingAccount? = when (service) {
        TrackingService.TRAKT -> accounts.trakt
        TrackingService.SIMKL -> accounts.simkl
    }

    val connected: List<TrackingService> get() = TrackingService.entries.filter { account(it) != null }

    // --- Sign-in ---

    /** Asks the service for a code, shows it, and polls until the user enters it. */
    fun signIn(service: TrackingService, onSignedIn: () -> Unit) {
        signInJob?.cancel()
        signInJob = scope.launch {
            try {
                val code = when (service) {
                    TrackingService.TRAKT -> trakt.startDeviceAuth()
                    TrackingService.SIMKL -> simkl.startPinAuth()
                }
                pending = PendingSignIn(service, code)
                var interval = code.intervalSec.coerceAtLeast(1) * 1000L
                val deadline = System.currentTimeMillis() + code.expiresInSec * 1000L
                while (System.currentTimeMillis() < deadline) {
                    delay(interval)
                    val poll = when (service) {
                        TrackingService.TRAKT -> trakt.pollDeviceToken(code.deviceCode)
                        TrackingService.SIMKL -> simkl.pollPin(code.userCode)
                    }
                    when (poll) {
                        TokenPoll.Pending -> Unit
                        TokenPoll.SlowDown -> interval += 1000
                        TokenPoll.Expired -> return@launch fail("The code expired. Try again.")
                        TokenPoll.Denied -> return@launch fail("Sign-in was declined.")
                        is TokenPoll.Failed -> return@launch fail(poll.message)
                        is TokenPoll.Success -> {
                            val name = runCatching { userName(service, poll.tokens) }.getOrNull()
                            setAccount(service, TrackingAccount(poll.tokens, name))
                            pending = null
                            onMessage("Connected to ${service.label}${name?.let { " as $it" } ?: ""}")
                            onSignedIn()
                            return@launch
                        }
                    }
                }
                fail("The code expired. Try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("Couldn't reach ${service.label}: ${e.message}")
            }
        }
    }

    private fun fail(message: String) {
        pending = null
        onMessage(message)
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        pending = null
    }

    fun signOut(service: TrackingService) {
        val tokens = account(service)?.tokens
        setAccount(service, null)
        if (service == TrackingService.TRAKT && tokens != null) scope.launch { runCatching { trakt.revoke(tokens) } }
        onMessage("Disconnected ${service.label}")
        onSignedOut(service)
    }

    /**
     * The service refused the sign-in made with [failed] for good: forget that account (once) and
     * say so. An account connected since (the user disconnected it and signed in again while the
     * request was out) is kept.
     */
    private fun signedOutBy(service: TrackingService, failed: TrackingTokens) {
        if (account(service)?.tokens != failed) return
        setAccount(service, null)
        onMessage("${service.label} signed you out. Connect it again in Settings › Tracking.")
        onSignedOut(service)
    }

    private suspend fun userName(service: TrackingService, tokens: TrackingTokens): String = when (service) {
        TrackingService.TRAKT -> trakt.userName(tokens)
        TrackingService.SIMKL -> simkl.userName(tokens)
    }

    internal fun setAccount(service: TrackingService, account: TrackingAccount?) {
        accounts = when (service) {
            TrackingService.TRAKT -> accounts.copy(trakt = account)
            TrackingService.SIMKL -> accounts.copy(simkl = account)
        }
        runCatching { store.save(accounts) }
    }

    /**
     * Runs [block] with valid tokens: refreshes a Trakt token that expires soon, and once more on
     * a 401. Only a refresh Trakt rejects signs the account out; a network or server error while
     * refreshing is thrown, with the account kept. Null when not connected (or signed out).
     */
    private suspend fun <T> withTokens(service: TrackingService, block: suspend (TrackingTokens) -> T): T? {
        val account = account(service) ?: return null
        var tokens = account.tokens
        if (service == TrackingService.TRAKT && tokens.expiresSoon() && tokens.refreshToken != null) {
            val refreshed = try {
                refreshTrakt(tokens)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Trakt unreachable: a token that hasn't expired yet still works; refresh next time.
                if (tokens.expiresSoon(marginSec = 0)) throw e else tokens
            }
            if (refreshed == null) {
                signedOutBy(service, tokens)
                return null
            }
            tokens = refreshed
        }
        return try {
            block(tokens)
        } catch (e: TrackingAuthException) {
            if (service != TrackingService.TRAKT || tokens.refreshToken == null) {
                signedOutBy(service, tokens)
                return null
            }
            val refreshed = refreshTrakt(tokens)
            if (refreshed == null) {
                signedOutBy(service, tokens)
                return null
            }
            block(refreshed)
        }
    }

    /** Runs [block] with Trakt and a fresh token; null when Trakt isn't connected (or signed out). */
    suspend fun <T> withTrakt(block: suspend TraktClient.(TrackingTokens) -> T): T? = withTokens(TrackingService.TRAKT) { trakt.block(it) }

    /**
     * Runs [block] with Trakt for public data (collection folders' Trakt lists): with your token
     * when Trakt is connected, else with the client id alone. Null when this build has no Trakt.
     */
    suspend fun <T> withTraktPublic(block: suspend TraktClient.(TrackingTokens?) -> T): T? {
        if (!credentials.traktAvailable) return null
        if (account(TrackingService.TRAKT) == null) return trakt.block(null)
        return withTrakt { trakt.block(it) }
    }

    /** Simkl's recommendations next to [imdb] (public, no sign-in needed). */
    suspend fun simklRelated(imdb: String) = simkl.related(imdb)

    /** Runs [block] with Simkl and its token; null when Simkl isn't connected. */
    suspend fun <T> withSimkl(block: suspend SimklClient.(TrackingTokens) -> T): T? = withTokens(TrackingService.SIMKL) { simkl.block(it) }

    /**
     * New Trakt tokens in place of [used], one refresh at a time: a caller that waited while
     * another refreshed gets the tokens that refresh saved, without spending the refresh token
     * again. Null when Trakt rejects the refresh token (or the account is gone); a network or
     * server error is thrown.
     */
    internal suspend fun refreshTrakt(used: TrackingTokens): TrackingTokens? = refreshMutex.withLock {
        val current = accounts.trakt ?: return@withLock null
        if (current.tokens != used) return@withLock current.tokens
        try {
            trakt.refresh(current.tokens).also { setAccount(TrackingService.TRAKT, current.copy(tokens = it)) }
        } catch (_: TrackingAuthException) {
            null
        }
    }

    // --- Scrobbling ---

    /**
     * Tells every connected service, and the paired Fetch website, what is playing and how far
     * along it is (0–100). Returns the requests sent, so closing the app can wait for a STOP.
     */
    fun scrobble(target: PlaybackTarget, action: ScrobbleAction, percent: Float): List<Job> {
        val jobs = mutableListOf<Job>()
        mdbList()?.takeIf { it.connected }?.let { tracker -> jobs += scope.launch { tracker.scrobble(target, action, percent) } }
        website()?.takeIf { it.paired }?.let { tracker -> jobs += scope.launch { tracker.scrobble(target, action, percent) } }
        val item = trackedItem(target) ?: return jobs
        connected.forEach { service ->
            jobs += scope.launch {
                runCatching {
                    withTokens(service) { tokens ->
                        when (service) {
                            TrackingService.TRAKT -> trakt.scrobble(tokens, action, item, percent)
                            TrackingService.SIMKL -> simkl.scrobble(tokens, action, item, percent)
                        }
                    }
                }
            }
        }
        return jobs
    }

    // --- Watched history ---

    /** Marks [target] (a movie or one episode) watched or unwatched on every connected service and the Fetch website. */
    /**
     * Marks [target] watched or unwatched on every connected service, watched at [time] or now.
     * Only the Fetch website can record an unknown date; the others get [WatchTime.atMs] as given.
     */
    fun setWatched(target: PlaybackTarget, watched: Boolean, time: WatchTime? = null) {
        mdbList()?.takeIf { it.connected }?.let { tracker -> scope.launch { tracker.setWatched(target, watched, time?.atMs) } }
        website()?.takeIf { it.paired }?.let { tracker -> scope.launch { tracker.setWatched(target, watched, time) } }
        val item = trackedItem(target) ?: return
        connected.forEach { service ->
            scope.launch {
                runCatching {
                    withTokens(service) { tokens ->
                        when (service) {
                            TrackingService.TRAKT -> if (watched) trakt.addToHistory(tokens, item, time?.atMs) else trakt.removeFromHistory(tokens, item)
                            TrackingService.SIMKL -> if (watched) simkl.addToHistory(tokens, item, time?.atMs) else simkl.removeFromHistory(tokens, item)
                        }
                    }
                }
            }
        }
    }

    // --- Resume points ---

    /**
     * Saves where [target] is now with the Fetch website, the watch progress source that keeps
     * positions (the TV's `applyOptimisticProgress`); throttled per title by the website tracker.
     */
    fun savePosition(target: PlaybackTarget, positionMs: Long, durationMs: Long) {
        website()?.takeIf { it.paired }?.savePosition(target, positionMs, durationMs)
    }

    /** Drops the Fetch website's resume points for a title leaving Continue Watching. */
    fun forgetPosition(contentId: String, season: Int?, episode: Int?) {
        website()?.takeIf { it.paired }?.let { tracker -> scope.launch { tracker.forgetPosition(contentId, season, episode) } }
    }

    // --- Watchlist ---

    /**
     * Adds to (or removes from) each connected watchlist. Simkl only ever gets additions: its
     * "remove" also wipes the title's watch history there, so Fetch leaves that to Simkl's site.
     */
    fun setWatchlisted(preview: com.fetch.tv.domain.model.MetaPreview, on: Boolean) {
        val imdb = preview.imdbId ?: preview.id.takeIf { it.startsWith("tt") } ?: return
        val item = TrackedItem(imdb, if (preview.apiType == "movie") TrackedItem.TYPE_MOVIE else TrackedItem.TYPE_SERIES, title = preview.name)
        connected.filter { on || it == TrackingService.TRAKT }.forEach { service ->
            scope.launch {
                runCatching {
                    withTokens(service) { tokens ->
                        when (service) {
                            TrackingService.TRAKT -> trakt.setWatchlisted(tokens, item, on)
                            TrackingService.SIMKL -> simkl.setWatchlisted(tokens, item, on)
                        }
                    }
                }
            }
        }
    }

    // --- Sync ---

    /**
     * Pulls Continue Watching, watched history and watchlists from every connected service. Null
     * when nothing is connected, or when a sync is already running: that one then runs once more
     * when it's done and brings back the newer snapshot, so no request is lost.
     */
    suspend fun sync(): TrackingSnapshot? {
        if (connected.isEmpty() && mdbList()?.connected != true) return null
        if (!syncRunning.compareAndSet(false, true)) {
            syncQueued.set(true)
            return null
        }
        syncing = true
        try {
            var snapshot: TrackingSnapshot
            do {
                syncQueued.set(false)
                snapshot = pull()
            } while (syncQueued.get())
            return snapshot
        } finally {
            syncing = false
            syncRunning.set(false)
        }
    }

    private suspend fun pull(): TrackingSnapshot {
        val mdb = mdbList()?.takeIf { it.connected }
        val playback = mutableListOf<ProgressEntry>()
        val watched = mutableSetOf<String>()
        val lists = mutableMapOf<TrackingService, List<LibraryEntry>>()
        val synced = mutableMapOf<TrackingService, RemoteWatched>()
        for (service in connected) {
            try {
                withTokens(service) { tokens ->
                    val remotePlayback = when (service) {
                        TrackingService.TRAKT -> trakt.playback(tokens)
                        TrackingService.SIMKL -> simkl.playback(tokens)
                    }
                    val remoteWatched = when (service) {
                        TrackingService.TRAKT -> trakt.watched(tokens)
                        TrackingService.SIMKL -> simkl.watched(tokens)
                    }
                    val list = when (service) {
                        TrackingService.TRAKT -> trakt.watchlist(tokens)
                        TrackingService.SIMKL -> simkl.watchlist(tokens)
                    }
                    playback += remotePlayback.mapNotNull { it.toProgressEntry(service) }
                    watched += remoteWatched.videoIds()
                    lists[service] = list.map { it.toLibraryEntry() }
                    synced[service] = remoteWatched
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage("Couldn't sync ${service.label}: ${e.message}")
            }
        }
        if (mdb != null) {
            try {
                mdb.pull()?.let { (remotePlayback, remoteWatched) ->
                    playback += remotePlayback
                    watched += remoteWatched
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage("Couldn't sync MDBList: ${e.message}")
            }
        }
        lastSyncedAt = System.currentTimeMillis()
        return TrackingSnapshot(playback, watched, lists, synced)
    }

    companion object {
        /** IMDb-keyed titles only: that's how Trakt and Simkl match. */
        fun trackedItem(target: PlaybackTarget): TrackedItem? {
            val imdb = target.contentId.takeIf { it.startsWith("tt") } ?: return null
            val video = target.video
            return if (target.contentType == "movie" || video == null) {
                TrackedItem(imdb, TrackedItem.TYPE_MOVIE, title = target.name)
            } else {
                TrackedItem(imdb, TrackedItem.TYPE_SERIES, season = video.season, episode = video.episode, title = target.name)
            }
        }

        /** Cinemeta's ids: "tt123" for a movie, "tt123:2:5" for an episode. */
        fun RemoteWatched.videoIds(): Set<String> =
            movies + episodes.flatMap { (show, eps) -> eps.map { (s, e) -> "$show:$s:$e" } }

        /**
         * Next Up from a service's watched history, as the TV seeds it: each show's last watched
         * episode (or, with [preferFurthest], its furthest; specials never count), as a caught-up
         * show that the episode-list check turns into Next Up for the episode after it.
         */
        fun RemoteWatched.nextUp(preferFurthest: Boolean): List<CaughtUpShow> {
            val seeds = episodes.flatMap { (show, eps) ->
                eps.filter { (s, _) -> s > 0 }.mapNotNull { (s, e) ->
                    val videoId = "$show:$s:$e"
                    val at = watchedAt[videoId] ?: return@mapNotNull null
                    WatchProgress(
                        contentId = show, contentType = "series", name = showTitles[show] ?: show,
                        poster = null, backdrop = null, logo = null, videoId = videoId,
                        season = s, episode = e, episodeTitle = null,
                        position = 0L, duration = 0L, lastWatched = at,
                        source = WatchProgress.SOURCE_REMOTE_HISTORY
                    )
                }
            }
            return selectPreferredTrackingNextUpSeeds(seeds, preferFurthest).map { seed ->
                CaughtUpShow(
                    contentId = seed.contentId,
                    contentType = "series",
                    name = seed.name,
                    poster = "https://images.metahub.space/poster/small/${seed.contentId}/img",
                    backdrop = "https://images.metahub.space/background/medium/${seed.contentId}/img",
                    logo = "https://images.metahub.space/logo/medium/${seed.contentId}/img",
                    lastVideoId = seed.videoId,
                    at = seed.lastWatched
                )
            }
        }

        fun RemotePlayback.toProgressEntry(service: TrackingService): ProgressEntry? {
            val imdb = item.imdbId.takeIf { it.startsWith("tt") } ?: return null
            val isEpisode = item.isEpisode
            return ProgressEntry(
                contentId = imdb,
                contentType = if (isEpisode || item.type == TrackedItem.TYPE_SERIES) "series" else "movie",
                name = showTitle ?: item.title ?: imdb,
                poster = "https://images.metahub.space/poster/small/$imdb/img",
                backdrop = "https://images.metahub.space/background/medium/$imdb/img",
                logo = "https://images.metahub.space/logo/medium/$imdb/img",
                videoId = if (isEpisode) "$imdb:${item.season}:${item.episode}" else imdb,
                season = item.season.takeIf { isEpisode },
                episode = item.episode.takeIf { isEpisode },
                episodeTitle = episodeTitle,
                positionMs = 0,
                durationMs = 0,
                lastWatched = pausedAtEpochMs,
                remotePercent = progressPercent,
                source = service.name.lowercase()
            )
        }

        fun RemoteListItem.toLibraryEntry() = LibraryEntry(
            id = imdbId,
            type = if (type == TrackedItem.TYPE_MOVIE) "movie" else "series",
            name = title,
            poster = if (imdbId.startsWith("tt")) "https://images.metahub.space/poster/small/$imdbId/img" else poster,
            background = if (imdbId.startsWith("tt")) "https://images.metahub.space/background/medium/$imdbId/img" else null,
            releaseInfo = year?.toString(),
            addedAt = addedAtEpochMs ?: 0L
        )
    }
}

/** When a hand-marked watch happened ("Mark as watched on…"); without one it is now. */
data class WatchTime(val atMs: Long, val dateUnknown: Boolean = false)
