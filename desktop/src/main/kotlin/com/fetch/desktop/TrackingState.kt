package com.fetch.desktop

import com.fetch.tv.data.remote.http.OkHttpTransport
import com.fetch.tv.data.tracking.DeviceCode
import com.fetch.tv.data.tracking.RemoteListItem
import com.fetch.tv.data.tracking.RemotePlayback
import com.fetch.tv.data.tracking.RemoteWatched
import com.fetch.tv.data.tracking.OutboxEntry
import com.fetch.tv.data.tracking.OutboxKind
import com.fetch.tv.data.tracking.OutboxOutcome
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.website.api.WebsiteWatchTracker
import com.fetch.desktop.tracking.TrackerOutbox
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
import com.fetch.desktop.tracking.AnimeService
import com.fetch.desktop.tracking.AnimeTrackingState
import com.fetch.desktop.tracking.NextUpWindow
import com.fetch.desktop.tracking.SimklClient
import com.fetch.desktop.tracking.TraktNumbering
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
import com.fetch.tv.data.tracking.nextUp as sharedNextUp
import com.fetch.tv.data.tracking.toProgressEntry as sharedToProgressEntry
import com.fetch.tv.data.tracking.videoIds as sharedVideoIds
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
    private val simkl: SimklClient = SimklClient(OkHttpTransport(http), credentials.simkl, appVersion = AppInfo.version, animeIdPreference = animeIdPreference),
    private val onMessage: (String) -> Unit = {},
    /** MDBList's account, a tracking service too as on TV: scrobbles, history and resume points. */
    private val mdbList: () -> com.fetch.desktop.mdblist.MdbListTracker? = { null },
    /** The paired Fetch website, a tracking service too as on TV: scrobbles, history and resume points. */
    private val website: () -> com.fetch.desktop.website.FetchWebsiteTracker? = { null },
    /** A service was disconnected, by the user or because it refused the sign-in. */
    private val onSignedOut: (TrackingService) -> Unit = {},
    outboxFile: com.fetch.desktop.data.JsonFile<List<OutboxEntry>>? = null,
    /** A show's episodes as the addons it plays from list them, for Trakt's numbering; null when none could say. */
    addonEpisodes: suspend (contentId: String, contentType: String) -> List<com.fetch.tv.domain.model.Video>? = { _, _ -> null },
    /** A show's episodes as its open page lists them, saving a question to the addons; null when it isn't open. */
    openEpisodes: (contentId: String) -> List<com.fetch.tv.domain.model.Video>? = { null },
    /** Whether a show's page lists only the episodes a media server has, which can't be matched to Trakt's by position. */
    private val partialEpisodes: (contentId: String) -> Boolean = { false },
    /** Which shows Next Up can offer: only those are read from Trakt in the addon's numbering. */
    private val nextUpWindow: () -> NextUpWindow = { NextUpWindow() },
    /** AniList and MyAnimeList, which only hear finished episodes; null without them (tests). */
    private val anime: AnimeTrackingState? = null
) {
    private val numbering = TraktNumbering(
        { id, type -> openEpisodes(id)?.takeIf { it.isNotEmpty() && !partialEpisodes(id) } ?: addonEpisodes(id, type) },
        trakt::showEpisodes
    )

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
                            val saveError = setAccount(service, TrackingAccount(poll.tokens, name))
                            pending = null
                            val connected = "Connected to ${service.label}${name?.let { " as $it" } ?: ""}"
                            onMessage(
                                if (saveError == null) connected
                                else "$connected, but couldn't save the sign-in: $saveError. Connect again after a restart."
                            )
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
        val saveError = setAccount(service, null)
        if (service == TrackingService.TRAKT && tokens != null) scope.launch { runCatching { trakt.revoke(tokens) } }
        onMessage(
            if (saveError == null) "Disconnected ${service.label}"
            else "Disconnected ${service.label}, but couldn't save that: $saveError. It may be back after a restart."
        )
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

    /** Check everything: whether [service]'s sign-in still works, asked of the service itself; null when not connected. */
    suspend fun check(service: TrackingService): com.fetch.desktop.checks.TrackerProbe? {
        if (account(service) == null) return null
        return try {
            withTokens(service) { userName(service, it) }?.let { com.fetch.desktop.checks.TrackerProbe.OK }
                ?: com.fetch.desktop.checks.TrackerProbe.SIGNED_OUT
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            com.fetch.desktop.checks.TrackerProbe.UNREACHABLE
        }
    }

    private val connections = java.util.concurrent.ConcurrentHashMap<TrackingService, Int>()

    /** Counts [service]'s sign-ins and sign-outs: the same number is the same account, its tokens refreshed or not. */
    fun connection(service: TrackingService): Int = connections[service] ?: 0

    /** Answers why the change couldn't be saved, or null when it was. */
    internal fun setAccount(service: TrackingService, account: TrackingAccount?): String? {
        // Before the account itself: whoever holds the new tokens sees the new number.
        connections.merge(service, 1, Int::plus)
        return replaceAccount(service, account)
    }

    private fun replaceAccount(service: TrackingService, account: TrackingAccount?): String? {
        accounts = when (service) {
            TrackingService.TRAKT -> accounts.copy(trakt = account)
            TrackingService.SIMKL -> accounts.copy(simkl = account)
        }
        return runCatching { store.save(accounts) }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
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
            trakt.refresh(current.tokens).also { tokens ->
                // The old refresh token no longer works, so a sign-in left on disk with it is lost.
                replaceAccount(TrackingService.TRAKT, current.copy(tokens = tokens))?.let {
                    onMessage("Couldn't save your Trakt sign-in: $it. You may have to connect again after a restart.")
                }
            }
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
        val at = System.currentTimeMillis()
        val finished = action == ScrobbleAction.STOP && percent >= WATCHED_PERCENT
        mdbList()?.takeIf { it.connected }?.let { tracker ->
            val account = tracker.accountId
            jobs += scope.launch { heard(MDBLIST, account, target, tracker.scrobble(target, action, percent), finished, at) }
        }
        website()?.takeIf { it.paired }?.let { tracker -> jobs += scope.launch { tracker.scrobble(target, action, percent) } }
        if (finished) anime?.connected?.forEach { service ->
            val account = anime.account(service)?.identity
            val connection = anime.connection(service)
            jobs += scope.launch {
                val sent = attempt { anime.finished(service, target, connection) }
                // Disconnected, or connected to another account, meanwhile: not theirs to hear later.
                if (sent || anime.connection(service) == connection) heard(service.key, account, target, sent, true, at)
            }
        }
        val item = trackedItem(target) ?: return jobs
        connected.forEach { service ->
            val account = account(service)?.userName
            jobs += scope.launch {
                var mapped: TraktNumbering.OnTrakt? = null
                val sent = attempt {
                    withTokens(service) { tokens ->
                        when (service) {
                            TrackingService.TRAKT -> {
                                mapped = onTrakt(tokens, target, item)
                                trakt.scrobble(tokens, action, mapped?.item ?: item, percent)
                            }
                            TrackingService.SIMKL -> simkl.scrobble(tokens, action, item, percent)
                        }
                    }
                }
                heard(service.key, account, target, sent, finished, at, mapped)
            }
        }
        return jobs
    }

    /** [item], [target]'s, by Trakt's episode numbers; null when the addons can't list the show's episodes now. */
    private suspend fun onTrakt(tokens: TrackingTokens, target: PlaybackTarget, item: TrackedItem): TraktNumbering.OnTrakt? =
        numbering.toTrakt(tokens, item, target.contentType, target.video?.id, if (partialEpisodes(target.contentId)) emptyList() else target.episodes)

    /** The profile's addons changed, and with them perhaps how shows are numbered. */
    fun addonsChanged() = numbering.forgetAddonLists()

    /** After a scrobble: one that got through tries what waits; a finish that didn't waits too. */
    private fun heard(provider: String, account: String?, target: PlaybackTarget, sent: Boolean, finished: Boolean, at: Long, mapped: TraktNumbering.OnTrakt? = null) {
        if (sent) outbox?.drain() else if (finished) outbox?.keep(playEntry(provider, account, target, at, mapped))
    }

    /** Whether [block]'s request got through; null from it means the service has signed the profile out. */
    private suspend fun attempt(block: suspend () -> Any?): Boolean = try {
        block() != null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    // --- Writes that wait (the outbox) ---

    /** What didn't get through, kept on disk; none when this profile has no folder (tests). */
    val outbox: TrackerOutbox? = outboxFile?.let { file ->
        TrackerOutbox(
            file, scope,
            onSaveFailed = {
                onMessage("Couldn't save the updates waiting for your trackers: ${it.message ?: it.javaClass.simpleName}. Some may be lost or sent again after a restart.")
            },
            send = ::sendWaiting
        )
    }

    /** [mapped] is the episode on Trakt, where that is known already: other addons may number the show by the time it is sent. */
    private fun playEntry(provider: String, account: String?, target: PlaybackTarget, at: Long, mapped: TraktNumbering.OnTrakt? = null) = OutboxEntry(
        id = WebsiteWatchTracker.newClientWriteId(),
        provider = provider,
        kind = OutboxKind.PLAY,
        contentId = target.contentId,
        contentType = target.contentType,
        imdbId = trackedItem(target)?.imdbId,
        videoId = target.video?.id,
        season = target.video?.season,
        episode = target.video?.episode,
        serviceSeason = mapped?.takeIf { it.sure }?.item?.season,
        serviceEpisode = mapped?.takeIf { it.sure }?.item?.episode,
        title = target.name,
        atMs = at,
        account = account,
        keptAtMs = System.currentTimeMillis()
    )

    /**
     * Sends one waiting write: a service that isn't signed in now waits, and one signed in to
     * another account than the write was made for never gets it.
     */
    private suspend fun sendWaiting(entry: OutboxEntry): OutboxOutcome {
        fun otherAccount(now: String?) = entry.account != null && now != null && entry.account != now
        if (entry.provider == WEBSITE) {
            // Only removals wait here: its finishes and marks wait in its tracker (watch-sync.md).
            val tracker = website()?.takeIf { it.paired } ?: return OutboxOutcome.WAITING
            return when (tracker.forgetPosition(entry.contentId, null, null, beforeMs = entry.atMs, forProfileId = entry.account)) {
                true -> OutboxOutcome.SENT
                false -> OutboxOutcome.DROPPED
                null -> OutboxOutcome.FAILED
            }
        }
        if (entry.provider == MDBLIST) {
            val tracker = mdbList()?.takeIf { it.connected } ?: return OutboxOutcome.WAITING
            if (otherAccount(tracker.accountId)) return OutboxOutcome.DROPPED
            val sent = when (entry.kind) {
                OutboxKind.PLAY -> tracker.recordPlay(entry)
                OutboxKind.FORGET -> tracker.forget(entry.contentId, entry.atMs)
            }
            return if (sent) OutboxOutcome.SENT else OutboxOutcome.FAILED
        }
        AnimeService.entries.firstOrNull { it.key == entry.provider }?.let { service ->
            val signedIn = anime?.account(service) ?: return OutboxOutcome.WAITING
            if (entry.kind != OutboxKind.PLAY) return OutboxOutcome.DROPPED
            // Sent only to the account it was made under. One whose name couldn't be read may be that one: it waits.
            if (entry.account == null || entry.account != signedIn.identity) {
                return if (signedIn.userName.isNullOrBlank()) OutboxOutcome.WAITING else OutboxOutcome.DROPPED
            }
            return if (anime.finished(service, entry) != null) OutboxOutcome.SENT else OutboxOutcome.WAITING
        }
        val service = TrackingService.entries.firstOrNull { it.key == entry.provider } ?: return OutboxOutcome.DROPPED
        val signedIn = account(service) ?: return OutboxOutcome.WAITING
        if (otherAccount(signedIn.userName)) return OutboxOutcome.DROPPED
        val imdb = entry.imdbId ?: return OutboxOutcome.DROPPED
        val done = withTokens(service) { tokens ->
            when (entry.kind) {
                OutboxKind.PLAY -> {
                    val item = TrackedItem(imdb, if (entry.contentType == "movie") TrackedItem.TYPE_MOVIE else TrackedItem.TYPE_SERIES, entry.season, entry.episode, entry.title)
                    when (service) {
                        // By Trakt's numbers if they were known when it was kept, else mapped now. Without
                        // the addon's episode list they still aren't: it waits, uncounted, as nothing was sent.
                        TrackingService.TRAKT -> (
                            if (entry.serviceEpisode != null) item.copy(season = entry.serviceSeason, episode = entry.serviceEpisode)
                            else numbering.toTrakt(tokens, item, entry.contentType, entry.videoId)?.item
                        )?.let { trakt.addToHistory(tokens, it, entry.atMs) }
                        TrackingService.SIMKL -> simkl.addToHistory(tokens, item, entry.atMs)
                    }
                }
                OutboxKind.FORGET -> {
                    val points = when (service) {
                        TrackingService.TRAKT -> trakt.playback(tokens)
                        TrackingService.SIMKL -> simkl.playback(tokens)
                    }
                    // A point saved since, by watching the title again, stays.
                    points.filter { it.item.imdbId == imdb && it.pausedAtEpochMs <= entry.atMs + FORGET_CLOCK_SKEW_MS }
                        .mapNotNull { it.playbackId }.distinct()
                        .forEach { id ->
                            when (service) {
                                TrackingService.TRAKT -> trakt.deletePlayback(tokens, id)
                                TrackingService.SIMKL -> simkl.deletePlayback(tokens, id)
                            }
                        }
                }
            }
        }
        return if (done != null) OutboxOutcome.SENT else OutboxOutcome.WAITING
    }

    // --- Watched history ---

    /**
     * Marks [target] (a movie or one episode) watched or unwatched on every connected service and
     * the Fetch website, watched at [time] or now. Only the website can record an unknown date;
     * the others get [WatchTime.atMs] as given. A mark Trakt, Simkl or MDBList doesn't take waits
     * in the [outbox]; an unmark takes back one still waiting.
     */
    fun setWatched(target: PlaybackTarget, watched: Boolean, time: WatchTime? = null) {
        val at = time?.atMs ?: System.currentTimeMillis()
        fun settle(provider: String, account: String?, sent: Boolean, mapped: TraktNumbering.OnTrakt? = null) {
            if (!sent && watched) outbox?.keep(playEntry(provider, account, target, at, mapped))
        }
        if (!watched) outbox?.drop { with(TrackerOutbox) { it.isPlayOf(it.provider, target.contentId, target.video?.season, target.video?.episode) } }
        mdbList()?.takeIf { it.connected }?.let { tracker ->
            val account = tracker.accountId
            scope.launch { settle(MDBLIST, account, tracker.setWatched(target, watched, time?.atMs)) }
        }
        website()?.takeIf { it.paired }?.let { tracker -> scope.launch { tracker.setWatched(target, watched, time) } }
        val item = trackedItem(target) ?: return
        connected.forEach { service ->
            val account = account(service)?.userName
            scope.launch {
                var mapped: TraktNumbering.OnTrakt? = null
                val sent = attempt {
                    withTokens(service) { tokens ->
                        when (service) {
                            TrackingService.TRAKT -> {
                                mapped = onTrakt(tokens, target, item)
                                (mapped?.item ?: item).let {
                                    if (watched) trakt.addToHistory(tokens, it, time?.atMs) else trakt.removeFromHistory(tokens, it)
                                }
                            }
                            TrackingService.SIMKL -> if (watched) simkl.addToHistory(tokens, item, time?.atMs) else simkl.removeFromHistory(tokens, item)
                        }
                    }
                }
                settle(service.key, account, sent, mapped)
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

    /**
     * [contentId] was removed from Continue Watching: its resume points, every episode's, leave the
     * paired website and every connected service, as the TV's `removeProgress` does. Kept in the
     * [outbox] first, so closing Fetch can't lose them, and sent after [undoMs]. Returns what
     * [keepPositions] takes to undo it.
     */
    fun forgetPositions(contentId: String, contentType: String, undoMs: Long): Set<String> {
        val box = outbox ?: return emptySet()
        val at = System.currentTimeMillis()
        val imdb = contentId.takeIf { it.startsWith("tt") }
        val providers = buildList {
            website()?.takeIf { it.paired }?.let { add(WEBSITE to it.websiteProfileId) }
            mdbList()?.takeIf { it.connected }?.let { add(MDBLIST to it.accountId) }
            if (imdb != null) connected.forEach { add(it.key to account(it)?.userName) }
        }
        return providers.map { (provider, account) ->
            OutboxEntry(
                id = WebsiteWatchTracker.newClientWriteId(), provider = provider, kind = OutboxKind.FORGET,
                contentId = contentId, contentType = contentType, imdbId = imdb, atMs = at, account = account
            ).also { box.holdFor(it, undoMs) }.id
        }.toSet()
    }

    /** Undo for [forgetPositions]: those removals aren't sent. */
    fun keepPositions(removals: Set<String>) {
        outbox?.drop { it.id in removals }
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
                    val (remotePlayback, remoteWatched) = when (service) {
                        // By the addon's episode numbers, so a mark and Next Up land on the episode that plays.
                        TrackingService.TRAKT -> numbering.toAddon(tokens, trakt.playback(tokens), trakt.watched(tokens), nextUpWindow())
                        TrackingService.SIMKL -> simkl.playback(tokens) to simkl.watched(tokens)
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

    private val TrackingService.key: String get() = name.lowercase()

    companion object {
        private const val MDBLIST = "mdblist"
        private const val WEBSITE = com.fetch.tv.data.website.FETCH_WEBSITE_PROVIDER_STORAGE_ID

        /** A stop at or past this is a finish the services record as watched (watch-sync.md's trackers' line). */
        private const val WATCHED_PERCENT = 80f

        /** The website's own tolerance for a client's clock (15 min). */
        private const val FORGET_CLOCK_SKEW_MS = 15 * 60_000L

        // Shared with the Apple TV (com.fetch.tv.data.tracking.TrackingProgress).
        fun trackedItem(target: PlaybackTarget): TrackedItem? = com.fetch.tv.data.tracking.trackedItem(target)

        fun RemoteWatched.videoIds(): Set<String> = sharedVideoIds()

        fun RemoteWatched.nextUp(preferFurthest: Boolean): List<CaughtUpShow> = sharedNextUp(preferFurthest)

        fun RemotePlayback.toProgressEntry(service: TrackingService): ProgressEntry? = sharedToProgressEntry(service.name.lowercase())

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
