package com.fetch.tv.data.website.api

import com.fetch.tv.core.util.SyncLock
import com.fetch.tv.core.util.ConcurrentMap
import com.fetch.tv.core.util.currentTimeMillis
import com.fetch.tv.core.util.epochMillisToIsoInstant
import com.fetch.tv.data.website.fetchWebsiteTimestamp
import com.fetch.tv.core.util.secureRandomBytes
import com.fetch.tv.core.util.toLowerHex
import com.fetch.tv.data.history.CaughtUpShow
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.history.WatchHistory
import com.fetch.tv.data.website.FETCH_WEBSITE_COMPLETION_PERCENT
import com.fetch.tv.data.website.FETCH_WEBSITE_PROVIDER_STORAGE_ID
import com.fetch.tv.data.website.FetchWebsiteLibraryProjection
import com.fetch.tv.data.website.FetchWebsiteProgressProjection
import com.fetch.tv.data.website.FetchWebsiteTrackingSnapshot
import com.fetch.tv.data.website.WebsiteWatchedEpisode
import com.fetch.tv.data.website.WebsiteWatchedMovie
import com.fetch.tv.data.website.fetchWebsiteContentId
import com.fetch.tv.data.website.fetchWebsiteItemType
import com.fetch.tv.data.website.fetchWebsiteListId
import com.fetch.tv.data.website.fetchWebsitePlaybackBody
import com.fetch.tv.data.website.isFetchWebsiteImdbId
import com.fetch.tv.data.website.websiteListDescription
import com.fetch.tv.data.website.withListMembership
import com.fetch.tv.domain.model.LibraryEntryInput
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.WatchProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi

// The Fetch website as a tracking provider, as the TV's FetchWebsiteTracking.kt, shared by the
// desktop and Apple TV apps. While a device is paired, plays, scrobbles and watched marks reach
// the profile's website profile, and Continue Watching and Next Up can read from it. The website
// knows a title by its IMDb id, or by a prefixed id (`tmdb:603`, `kitsu:1376`) when it has none;
// only a title with neither stays on the device. The rules are docs/architecture/watch-sync.md's.

/** A title as the website names it: a film by its id, an episode by its series' id and numbers. */
data class WebsiteTitle(val imdbId: String, val season: Int? = null, val episode: Int? = null) {
    val isEpisode: Boolean get() = season != null && episode != null

    companion object {
        /** [target] as the website knows it; null without an id it can key, or for an episode without numbers. */
        fun of(target: PlaybackTarget): WebsiteTitle? {
            val imdb = fetchWebsiteContentId(target.contentId) ?: return null
            val video = target.video
            if (target.contentType == "movie" || video == null) return WebsiteTitle(imdb)
            val season = video.season ?: return null
            val episode = video.episode ?: return null
            return WebsiteTitle(imdb, season, episode)
        }
    }
}

/** What a scrobble tells the website: playback started, paused or stopped. */
enum class WebsiteScrobbleAction { START, PAUSE, STOP }

/** The bodies the website's watch routes take, as the TV sends them. */
object FetchWebsiteBodies {
    /** The `type`, `imdbId` and episode fields every watch and scrobble body starts with. */
    private fun JsonObjectBuilder.describe(title: WebsiteTitle) {
        put("type", if (title.isEpisode) "episode" else "movie")
        put("imdbId", title.imdbId)
        if (title.season != null && title.episode != null) {
            put("seriesImdbId", title.imdbId)
            put("season", title.season)
            put("episode", title.episode)
        }
    }

    fun scrobble(title: WebsiteTitle, percent: Float): JsonObject = buildJsonObject {
        describe(title)
        put("progress", percent.toDouble().coerceIn(0.0, 100.0))
    }

    fun watch(title: WebsiteTitle, watchedAtMs: Long?, dateUnknown: Boolean = false): JsonObject = buildJsonObject {
        describe(title)
        watchedAtMs?.let { put("watchedAt", epochMillisToIsoInstant(it)) }
        if (dateUnknown) put("dateUnknown", true)
    }

    /** A resume point for `PUT /playback`, in whole seconds (the TV's `fetchWebsitePlaybackBody`). */
    fun playback(target: PlaybackTarget, positionMs: Long, durationMs: Long, percent: Float? = null): JsonObject? {
        val title = WebsiteTitle.of(target) ?: return null
        return fetchWebsitePlaybackBody(
            WatchProgress(
                contentId = title.imdbId,
                contentType = if (title.isEpisode) "series" else "movie",
                name = target.name,
                poster = target.poster,
                backdrop = null,
                logo = null,
                videoId = target.videoId,
                season = title.season,
                episode = title.episode,
                episodeTitle = null,
                position = positionMs,
                duration = durationMs,
                lastWatched = 0L,
                progressPercent = percent
            )
        )
    }
}

/**
 * The website's watch state in the progress file's Continue Watching shapes, from the TV's
 * [FetchWebsiteProgressProjection], and the merge that adds it to what is held on the device.
 */
object FetchWebsiteProgress {
    /** The website's resume points as Continue Watching entries (by the second when it has them). */
    fun entries(projection: FetchWebsiteProgressProjection): List<ProgressEntry> = projection.progress.map { p ->
        val exact = p.duration > 0L && p.position > 0L
        ProgressEntry(
            contentId = p.contentId,
            contentType = p.contentType,
            name = p.name,
            poster = p.poster ?: metahub("poster/small", p.contentId),
            backdrop = metahub("background/medium", p.contentId),
            logo = metahub("logo/medium", p.contentId),
            videoId = p.videoId,
            season = p.season,
            episode = p.episode,
            positionMs = if (exact) p.position else 0L,
            durationMs = if (exact) p.duration else 0L,
            lastWatched = p.lastWatched,
            remotePercent = if (exact) null else p.progressPercent,
            source = FETCH_WEBSITE_PROVIDER_STORAGE_ID
        )
    }

    /** Everything watched there, as Cinemeta ids: "tt123" for a film, "tt123:2:5" for an episode. */
    fun watchedIds(projection: FetchWebsiteProgressProjection): Set<String> =
        projection.watchedMovieIds + projection.watchedShowEpisodes.flatMap { (show, eps) -> eps.map { (s, e) -> "$show:$s:$e" } }

    /**
     * Next Up from the website: each show's latest watched episode (the TV's Next Up seeds), as a
     * caught-up show that the episode-list check turns into Next Up for the episode after it.
     */
    fun nextUp(projection: FetchWebsiteProgressProjection, preferFurthest: Boolean): List<CaughtUpShow> =
        projection.nextUp(preferFurthest).map { seed ->
            CaughtUpShow(
                contentId = seed.contentId,
                contentType = "series",
                name = seed.name,
                poster = seed.poster ?: metahub("poster/small", seed.contentId),
                backdrop = metahub("background/medium", seed.contentId),
                logo = metahub("logo/medium", seed.contentId),
                lastVideoId = seed.videoId,
                at = seed.lastWatched
            )
        }

    /**
     * Adds the website's [remote] resume points, [watchedIds] and [nextUp] shows to [file]: newer
     * activity there wins over an entry here, as for Trakt and Simkl, keeping the artwork held
     * here. A show watched there since its entry here becomes caught up, then Next Up. A film
     * watched there ([movieWatchedAt]) since its resume point here was saved leaves Continue
     * Watching: a stop between the website's 80% and this device's own finish line recorded the
     * watch there while the point stayed here, and a film has no Next Up to replace it (#1547).
     * One saved after that watch (a rewatch) stays.
     */
    fun merge(
        file: ProgressFile,
        remote: List<ProgressEntry>,
        watchedIds: Set<String>,
        nextUp: List<CaughtUpShow>,
        movieWatchedAt: Map<String, Long> = emptyMap()
    ): ProgressFile {
        val local = file.entries.associateBy { it.contentId }
        val dressed = remote.map { incoming ->
            val held = local[incoming.contentId] ?: return@map incoming
            incoming.copy(
                poster = held.poster ?: incoming.poster,
                backdrop = held.backdrop ?: incoming.backdrop,
                logo = held.logo ?: incoming.logo,
                episodeTitle = held.episodeTitle.takeIf { held.videoId == incoming.videoId } ?: incoming.episodeTitle
            )
        }
        val merged = WatchHistory.mergeNextUp(WatchHistory.mergeRemote(file, dressed, watchedIds), nextUp)
        return withoutWatchedFilms(merged, movieWatchedAt)
    }

    /** The resume points of films [movieWatchedAt] says were watched since they were saved. */
    fun movieWatchedAt(projection: FetchWebsiteProgressProjection): Map<String, Long> = projection.movieWatchedAt

    private fun withoutWatchedFilms(file: ProgressFile, movieWatchedAt: Map<String, Long>): ProgressFile {
        if (movieWatchedAt.isEmpty()) return file
        val kept = file.entries.filterNot { entry ->
            if (entry.upNext || entry.hidden || entry.season != null || entry.episode != null) return@filterNot false
            val watchedAt = movieWatchedAt[entry.contentId]?.takeIf { it > 0L } ?: return@filterNot false
            // The watch is the website's clock and the point this device's: a device clock up to
            // [CLOCK_SKEW_MS] ahead still reads the stop's watch as the same moment.
            watchedAt >= entry.lastWatched - CLOCK_SKEW_MS
        }
        return if (kept.size == file.entries.size) file else file.copy(entries = kept)
    }

    /** As the website's own tolerance for a client clock (`SAME_FINISH_WINDOW_MS`, 15 min). */
    const val CLOCK_SKEW_MS = 15 * 60_000L

    private fun metahub(kind: String, imdb: String) = "https://images.metahub.space/$kind/$imdb/img"
}

/** The edits a device makes to the held snapshot after a watched mark, which the next read confirms. */
fun FetchWebsiteTrackingSnapshot.withWatched(title: WebsiteTitle, name: String?, poster: String?, atMs: Long): FetchWebsiteTrackingSnapshot {
    val at = epochMillisToIsoInstant(atMs)
    val state = if (title.season == null || title.episode == null) {
        watchState.copy(movies = watchState.movies.filterNot { it.imdbId == title.imdbId } + WebsiteWatchedMovie(title.imdbId, at, name, poster))
    } else {
        val previous = watchState.episodes.firstOrNull { it.imdbId == title.imdbId }
        watchState.copy(episodes = watchState.episodes.filterNot {
            it.imdbId == title.imdbId && it.season == title.season && it.episode == title.episode
        } + WebsiteWatchedEpisode(title.imdbId, title.season, title.episode, at, previous?.name ?: name, previous?.poster ?: poster))
    }
    // Watching a title clears its resume point, as on the website.
    return copy(watchState = state, playback = playback.filterNot { it.imdbId == title.imdbId && it.season == title.season && it.episode == title.episode })
}

fun FetchWebsiteTrackingSnapshot.withoutWatched(title: WebsiteTitle): FetchWebsiteTrackingSnapshot = copy(
    watchState = if (title.season == null || title.episode == null) {
        watchState.copy(movies = watchState.movies.filterNot { it.imdbId == title.imdbId })
    } else {
        watchState.copy(episodes = watchState.episodes.filterNot {
            it.imdbId == title.imdbId && it.season == title.season && it.episode == title.episode
        })
    }
)

/**
 * The device's sign-in to a website, as the tracker needs it: whether it is paired, the client,
 * and which website profile a profile slot is.
 */
interface WebsiteProfileAccess {
    val isPaired: Boolean
    val client: FetchWebsiteClient

    /** The website profile in [slot], asking the website when it isn't known yet; null when there is none. */
    suspend fun profileFor(slot: Int): WebsiteProfile?

    /** The website profile in [slot] as far as the device knows without asking. */
    fun knownProfileId(slot: Int): String?

    /** The PIN token for [profileId] while it is trusted; null for a profile without a PIN, or before it is entered. */
    fun profileToken(profileId: String): String?
}

/**
 * The website's watch state and lists for one profile ([slot]), as the TV's
 * `FetchWebsiteTrackingRepository` keeps them, and what this profile sends it.
 *
 * Read whole (a handful of requests) and kept in memory: by the app when it comes to the front
 * and every [POLL_INTERVAL_MS] while it is there, so a change made on the website arrives within
 * a minute. Writes from here land in the held snapshot straight away and are confirmed by the
 * next read; a read that raced a write is thrown away and tried again shortly. Nothing happens
 * while the device isn't paired, or the slot has no website profile. [onChange] runs after
 * anything shown from here changed, on whichever thread changed it.
 */
@OptIn(ExperimentalAtomicApi::class)
class WebsiteWatchTracker(
    private val website: WebsiteProfileAccess?,
    private val slot: Int,
    private val scope: CoroutineScope,
    private val now: () -> Long = ::currentTimeMillis,
    private val conflictRetryMs: Long = CONFLICT_RETRY_MS,
    /**
     * Whether a refresh reads the profile's lists too. The Apple TV shows none, so it doesn't,
     * and a list that fails to load can't hold its watch state back.
     */
    private val readLists: Boolean = true,
    private val onChange: () -> Unit = {}
) {
    private var held: FetchWebsiteTrackingSnapshot? = null
        set(value) {
            field = value
            onChange()
        }

    /** A read is running. */
    var refreshing: Boolean = false
        private set(value) {
            field = value
            onChange()
        }

    private val refreshMutex = Mutex()
    private val mutationGeneration = AtomicLong(0L)

    private var lastFailureAtMs = 0L

    /** When each title's resume point was last sent, so a save a second doesn't become a request a second. */
    private val positionSentAt = ConcurrentMap<String, Long>()

    val paired: Boolean get() = website?.isPaired == true

    /** This profile's snapshot; null when not paired or not read yet. */
    val snapshot: FetchWebsiteTrackingSnapshot? get() = held?.takeIf { paired && it.slot == slot }

    private var progressCache: Pair<FetchWebsiteTrackingSnapshot?, FetchWebsiteProgressProjection> = null to FetchWebsiteProgressProjection.Empty
    private var libraryCache: Pair<FetchWebsiteTrackingSnapshot?, FetchWebsiteLibraryProjection> = null to FetchWebsiteLibraryProjection.Empty

    /** Continue Watching, watched titles and Next Up as the website has them. */
    val progress: FetchWebsiteProgressProjection
        get() {
            val current = snapshot
            if (progressCache.first !== current) progressCache = current to FetchWebsiteProgressProjection(current)
            return progressCache.second
        }

    val library: FetchWebsiteLibraryProjection
        get() {
            val current = snapshot
            if (libraryCache.first !== current) libraryCache = current to FetchWebsiteLibraryProjection(current)
            return libraryCache.second
        }

    /**
     * Reads the website again; true when a new snapshot came in. Without [force] the read is
     * skipped while the last one is younger than [POLL_INTERVAL_MS], and for a while after a failure.
     */
    suspend fun refresh(force: Boolean = false): Boolean {
        val web = website
        if (web == null || !web.isPaired) {
            held = null
            return false
        }
        sendUnsent()
        return refreshMutex.withLock {
            val started = now()
            if (!force) {
                val current = snapshot
                if (current != null && started - current.fetchedAtMs in 0 until POLL_INTERVAL_MS) return@withLock false
                if (started - lastFailureAtMs in 0 until ERROR_RETRY_MS) return@withLock false
            }
            refreshing = true
            try {
                val generation = mutationGeneration.load()
                val read = read(web)
                if (mutationGeneration.load() != generation) {
                    // A write from here landed while reading; what was read may predate it.
                    held = held?.copy(fetchedAtMs = 0L)
                    scope.launch {
                        delay(conflictRetryMs)
                        refresh()
                    }
                    return@withLock false
                }
                // A mark or unmark the website hasn't taken yet stays on screen over what it says.
                held = read?.let(::withUnsent)
                lastFailureAtMs = 0L
                read != null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // What was read last stays until the website answers again.
                lastFailureAtMs = started
                false
            } finally {
                refreshing = false
            }
        }
    }

    private suspend fun read(web: WebsiteProfileAccess): FetchWebsiteTrackingSnapshot? {
        val profile = web.profileFor(slot) ?: return null
        val token = web.profileToken(profile.id)
        val client = web.client
        return try {
            coroutineScope {
                val playback = async { client.playback(profile.id, token) }
                val watchState = async { client.watchState(profile.id, token) }
                val lists = if (readLists) client.lists(profile.id, token) else emptyList()
                val items = lists.map { list -> async { list.id to client.listItems(profile.id, token, list.id) } }
                FetchWebsiteTrackingSnapshot(
                    slot = slot,
                    websiteProfileId = profile.id,
                    playback = playback.await(),
                    watchState = watchState.await(),
                    lists = lists,
                    listItems = items.awaitAll().toMap(),
                    fetchedAtMs = now()
                )
            }
        } catch (e: FetchWebsiteException) {
            // A PIN-protected profile nobody has unlocked here: there is nothing to show.
            if (!e.isProfileLocked) throw e
            FetchWebsiteTrackingSnapshot(slot, profile.id, fetchedAtMs = now(), locked = true)
        }
    }

    /** After a write: what is held is changed by [transform] now and read back on the next refresh. */
    private fun mutate(transform: (FetchWebsiteTrackingSnapshot) -> FetchWebsiteTrackingSnapshot) {
        mutationGeneration.addAndFetch(1L)
        held = held?.let(transform)?.copy(fetchedAtMs = 0L)
    }

    /** Something changed on the website because of this device; read it again now. */
    private fun invalidate() {
        mutate { it }
        scope.launch { refresh() }
    }

    /** Runs [block] as this profile's website profile; null when there is none to reach. */
    private suspend fun <T> asProfile(block: suspend FetchWebsiteClient.(profileId: String, profileToken: String?) -> T): T? {
        val web = website?.takeIf { it.isPaired } ?: return null
        val profile = web.profileFor(slot) ?: return null
        return web.client.block(profile.id, web.profileToken(profile.id))
    }

    // --- Watch state ---

    /**
     * Tells the website what is playing; a pause or stop moves its resume point or records the watch.
     * True when the website took it, or when it is a finish kept to send again; false when it was
     * lost. The player's calls don't need the answer.
     */
    suspend fun scrobble(target: PlaybackTarget, action: WebsiteScrobbleAction, percent: Float): Boolean {
        val title = WebsiteTitle.of(target) ?: return false
        // A resume point saved earlier in this playback goes up first (#1547): one landing after
        // the pause or stop would move the resume point back, or bring one back after the watch
        // the stop recorded (the website's own guard only covers points at 80% and past).
        if (action != WebsiteScrobbleAction.START) positionsOnTheirWay[target.videoId]?.join()
        // The website profile this playback belongs to: the one the stop goes to, else the one in
        // the slot when it was sent. A sync that gives the slot to another profile while the stop
        // is out doesn't send its retry to that one (#1547).
        val playedAs = websiteProfileId()
        var sentAs: String? = null
        val sent = quietly {
            asProfile { id, token ->
                sentAs = id
                scrobble(id, token, action.name.lowercase(), FetchWebsiteBodies.scrobble(title, percent))
            }
        }
        val kept = sent == null && action == WebsiteScrobbleAction.STOP && percent >= FETCH_WEBSITE_COMPLETION_PERCENT
        if (kept) {
            // The play didn't reach the website: kept, and sent again as a watch with its time.
            // `replay`: the stop may have been recorded after all, its answer lost; the website
            // then answers that play instead of counting another.
            keep(UnsentWrite(sentAs ?: playedAs, title, target, now(), replay = true))
        }
        if (action != WebsiteScrobbleAction.START) invalidate()
        return sent != null || kept
    }

    /**
     * A write the website hasn't taken yet: a watch ([unwatch] false: a finished play's stop, or a
     * mark made here) or an unmark. One per title, the last thing done to it.
     */
    private data class UnsentWrite(
        /** The website profile it was made for: a write for another one (after pairing with another account) is dropped. */
        val websiteProfileId: String?,
        val title: WebsiteTitle,
        val target: PlaybackTarget,
        val atMs: Long,
        val unwatch: Boolean = false,
        val dateUnknown: Boolean = false,
        val replay: Boolean = false,
        /**
         * This write's own key, sent on every attempt of it (#1532). A retry after a lost answer
         * is the same write, so the website answers the row it already took instead of counting a
         * second play; a new mark (a new [setWatched] call) gets a new one, so a deliberate
         * rewatch still counts. Null on finishes, which keep [replay].
         */
        val clientWriteId: String? = null
    )

    /**
     * Writes that didn't reach the website, sent again before each read while this runs and held
     * on every read meanwhile ([withUnsent]), so the website's older state doesn't undo them on
     * screen (#1523). In memory: lost if the app quits first.
     */
    private val unsent = mutableListOf<UnsentWrite>()
    private val unsentLock = SyncLock()

    private fun keep(write: UnsentWrite) = unsentLock.withLock {
        // Two finishes of a title are two plays (#1547): an earlier one waiting stays. Anything
        // else done to the title replaces what waits for it.
        unsent.removeAll { it.title == write.title && !(it.replay && write.replay) }
        unsent += write
    }

    private fun withUnsent(snapshot: FetchWebsiteTrackingSnapshot): FetchWebsiteTrackingSnapshot =
        unsentLock.withLock { unsent.toList() }.fold(snapshot) { held, write -> held.with(write) }

    private fun FetchWebsiteTrackingSnapshot.with(write: UnsentWrite): FetchWebsiteTrackingSnapshot =
        if (write.unwatch) withoutWatched(write.title) else withWatched(write.title, write.target.name, write.target.poster, write.atMs)

    private suspend fun sendUnsent() {
        val waiting = unsentLock.withLock { unsent.toList() }
        waiting.forEach { write ->
            // The website can't be reached: the rest wait for the next read too.
            val sent = deliverCurrent(write) ?: return
            if (sent) mutate { it.with(write) }
        }
    }

    /**
     * One write goes to the website at a time, so a newer write to a title can't be overtaken by
     * an older one already on its way.
     */
    private val deliverLock = Mutex()

    /**
     * [deliver]s [write] while it is still the title's waiting write, and drops it once sent or
     * refused for good. False too when replaced by something done to the title since (and maybe
     * sent already): it isn't sent, and the newer write shows over every read.
     */
    private suspend fun deliverCurrent(write: UnsentWrite): Boolean? = deliverLock.withLock {
        if (unsentLock.withLock { unsent.none { it === write } }) return@withLock false
        val sent = deliver(write) ?: return@withLock null
        // Replaced while on its way: sent, but the newer write is what shows.
        val replaced = unsentLock.withLock { !unsent.removeAll { it === write } }
        sent && !replaced
    }

    /**
     * Sends [write]: true when the website took it, false when it refused it for good (a title it
     * doesn't know, say), which drops it; null when it couldn't be reached, answered with a
     * server error, or the profile is locked here, which keeps it for the next try.
     */
    private suspend fun deliver(write: UnsentWrite): Boolean? = try {
        asProfile { id, token ->
            if (write.websiteProfileId != null && write.websiteProfileId != id) return@asProfile false
            val title = write.title
            when {
                !write.unwatch -> {
                    var body = FetchWebsiteBodies.watch(title, write.atMs, write.dateUnknown)
                    // Sent on every attempt of this write (#1532): the website answers the row
                    // it already took under this key instead of counting a second play.
                    write.clientWriteId?.let { body = JsonObject(body + ("clientWriteId" to JsonPrimitive(it))) }
                    recordWatch(id, token, if (write.replay) JsonObject(body + ("replay" to JsonPrimitive(true))) else body)
                }
                title.season != null && title.episode != null -> unwatchEpisode(id, token, title.imdbId, title.season, title.episode)
                else -> unwatchMovie(id, token, title.imdbId)
            }
            true
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: FetchWebsiteException) {
        if (e.status in 400..499 && e.status !in RETRYABLE && !e.isProfileLocked) false else null
    } catch (_: Exception) {
        null
    }

    /**
     * Marks [target] (a film or one episode) watched or unwatched on the website, watched at
     * [atMs] or now ([dateUnknown] when the viewer doesn't know when). Shown at once; one the
     * website doesn't take now is kept and sent again before each read, and shown meanwhile (#1523).
     * True when the website took it or it is kept to send again; false when it is refused for good
     * or the website can't key it (an import counts its marks by this).
     */
    suspend fun setWatched(target: PlaybackTarget, watched: Boolean, atMs: Long? = null, dateUnknown: Boolean = false): Boolean {
        val title = WebsiteTitle.of(target) ?: return false
        // The website unmarks episodes of numbered seasons only.
        if (!watched && title.season == 0) return false
        // A mark's own key (#1532): made here, kept across every retry of this write, so a
        // lost answer counts once. The write below (unmark) has none to send.
        val clientWriteId = if (watched) newClientWriteId() else null
        val write = UnsentWrite(websiteProfileId(), title, target, atMs ?: now(), unwatch = !watched, dateUnknown = dateUnknown, clientWriteId = clientWriteId)
        keep(write)
        mutate { it.with(write) }
        val sent = deliverCurrent(write) ?: return true
        // A read that started before this landed is thrown away; one refused for good is read
        // again, so what the website holds shows instead.
        if (sent) mutationGeneration.addAndFetch(1L) else invalidate()
        return sent
    }

    /** The website profile in this slot now, as far as this device knows without asking. */
    private fun websiteProfileId(): String? = website?.takeIf { it.isPaired }?.knownProfileId(slot)

    /**
     * Moves the website's resume point for [target] to [positionMs], at most every
     * [POSITION_INTERVAL_MS] per title, so a device switched off mid-film resumes where it was.
     * A title that isn't started, or is nearly done, is left to the scrobbles.
     */
    fun savePosition(target: PlaybackTarget, positionMs: Long, durationMs: Long) {
        if (!paired || durationMs <= 0L) return
        val fraction = positionMs.toFloat() / durationMs
        if (fraction < WatchProgress.STARTED_THRESHOLD || fraction * 100 >= FETCH_WEBSITE_COMPLETION_PERCENT) return
        val body = FetchWebsiteBodies.playback(target, positionMs, durationMs) ?: return
        val at = now()
        val last = positionSentAt[target.videoId]
        if (last != null && at - last in 0 until POSITION_INTERVAL_MS) return
        positionSentAt[target.videoId] = at
        val previous = positionsOnTheirWay[target.videoId]
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            // In the order they were saved, and before the playback's pause or stop ([scrobble]).
            previous?.join()
            try {
                quietly { asProfile { id, token -> putPlayback(id, token, body) } }
            } finally {
                positionsOnTheirWay.remove(target.videoId, job)
            }
        }
        positionsOnTheirWay[target.videoId] = job
        job.start()
    }

    /**
     * Saves [point], an import's resume point for [target], on the website: a point of its own, not
     * a pause, which the website only takes for a title that is playing (and would pause it there).
     * False when it didn't land, or the website left it for a finish just recorded; it isn't kept to send again. The caller reads the website again.
     */
    suspend fun importPosition(target: PlaybackTarget, point: WatchProgress): Boolean {
        val placed = point.position > 0L && point.duration > 0L
        val body = FetchWebsiteBodies.playback(
            target,
            positionMs = if (placed) point.position else 0L,
            durationMs = if (placed) point.duration else 0L,
            percent = point.progressPercentage * 100f
        ) ?: return false
        return quietly { asProfile { id, token -> putPlayback(id, token, body) } } == true
    }

    /** Each title's latest resume point still on its way, which its pause or stop waits for. */
    private val positionsOnTheirWay = ConcurrentMap<String, Job>()

    /**
     * Drops the website's resume points for [contentId] (every episode's without [season] and
     * [episode]), as the TV's "Remove from Continue Watching" does. Asks the website for its
     * points first, so one saved since the last read goes too. With [beforeMs] (a removal sent
     * again later), only points the website dates up to [FetchWebsiteProgress.CLOCK_SKEW_MS]
     * after it go: one saved since by watching the title again stays. With [forProfileId], it is
     * dropped unsent once another website profile has the slot.
     *
     * True when the website has none left for it, false when there is nothing this device can
     * ask it to drop (unpaired, no website profile, a title the website can't key, refused for
     * good), null when the website couldn't be reached (or answered with a server error, or the
     * profile is locked here): try again later.
     */
    suspend fun forgetPosition(
        contentId: String,
        season: Int?,
        episode: Int?,
        beforeMs: Long? = null,
        forProfileId: String? = null
    ): Boolean? {
        if (!paired) return false
        val key = fetchWebsiteContentId(contentId) ?: return false
        var dropped = emptySet<String>()
        val done = try {
            asProfile { id, token ->
                if (forProfileId != null && forProfileId != id) return@asProfile false
                val points = playback(id, token).filter { point ->
                    point.imdbId.equals(key, ignoreCase = true) &&
                        (season == null || episode == null || point.season == season && point.episode == episode) &&
                        (beforeMs == null || fetchWebsiteTimestamp(point.pausedAt) <= beforeMs + FetchWebsiteProgress.CLOCK_SKEW_MS)
                }
                points.forEach { point ->
                    try {
                        deletePlayback(id, token, point.id)
                    } catch (e: FetchWebsiteException) {
                        // Already gone is what was asked for.
                        if (e.status != 404) throw e
                    }
                }
                dropped = points.mapTo(mutableSetOf()) { it.id }
                true
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: FetchWebsiteException) {
            if (e.status in 400..499 && e.status !in RETRYABLE && !e.isProfileLocked) false else null
        } catch (_: Exception) {
            null
        }
        if (dropped.isNotEmpty()) mutate { s -> s.copy(playback = s.playback.filterNot { it.id in dropped }) }
        return done
    }

    // --- Lists ---

    /** Puts [preview] on or off the website list [key]. Throws when the website can't take it. */
    suspend fun setMember(key: String, preview: MetaPreview, on: Boolean) {
        val listId = fetchWebsiteListId(key) ?: return
        val imdb = preview.imdbId?.let(::fetchWebsiteContentId)?.takeIf(::isFetchWebsiteImdbId)
            ?: fetchWebsiteContentId(preview.id)
            ?: throw IllegalStateException("The Fetch website can't keep this title in a list: it has no id the website knows")
        val type = fetchWebsiteItemType(preview.apiType)
        if ((key in library.membership(imdb, type)) == on) return
        asProfile { id, token ->
            if (on) addListItem(id, token, listId, type, imdb, preview.name) else removeListItem(id, token, listId, type, imdb)
        } ?: throw IllegalStateException(SIGN_IN_FIRST)
        val input = LibraryEntryInput(itemId = imdb, itemType = type, title = preview.name, year = yearOf(preview.releaseInfo), imdbId = imdb, poster = preview.poster)
        mutate { it.withListMembership(listOfNotNull(listId.takeIf { on }), listOfNotNull(listId.takeIf { !on }), type, imdb, input) }
        scope.launch { refresh() }
    }

    /** Makes a list of the profile's own on the website. */
    suspend fun createList(name: String, description: String? = null) {
        val created = asProfile { id, token -> createList(id, token, name.trim(), description) } ?: throw IllegalStateException(SIGN_IN_FIRST)
        mutate { it.copy(lists = it.lists + created, listItems = it.listItems + (created.id to emptyList())) }
        refresh(force = true)
    }

    /** Renames one of the profile's lists and sets its description (null or blank clears it). */
    suspend fun updateList(key: String, name: String, description: String?) {
        val listId = fetchWebsiteListId(key) ?: throw IllegalArgumentException("Not a Fetch website list")
        asProfile { id, token -> updateList(id, token, listId, name.trim(), description) } ?: throw IllegalStateException(SIGN_IN_FIRST)
        val saved = websiteListDescription(description)?.ifEmpty { null }
        mutate { s -> s.copy(lists = s.lists.map { if (it.id == listId) it.copy(name = name.trim(), description = saved) else it }) }
        refresh(force = true)
    }

    suspend fun deleteList(key: String) {
        val listId = fetchWebsiteListId(key) ?: throw IllegalArgumentException("Not a Fetch website list")
        try {
            asProfile { id, token -> deleteList(id, token, listId) } ?: throw IllegalStateException(SIGN_IN_FIRST)
        } catch (e: FetchWebsiteException) {
            // The profile's watchlist and collection can't be deleted; the website says why.
            throw IllegalStateException(e.message, e)
        }
        mutate { s -> s.copy(lists = s.lists.filterNot { it.id == listId }, listItems = s.listItems - listId) }
        refresh(force = true)
    }

    /** A failed scrobble or watched mark isn't worth interrupting anything for, as on TV; null when it failed. */
    private suspend fun <T> quietly(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        const val POLL_INTERVAL_MS = 60_000L
        private const val ERROR_RETRY_MS = 30_000L
        private const val CONFLICT_RETRY_MS = 2_000L
        const val POSITION_INTERVAL_MS = 30_000L
        private const val SIGN_IN_FIRST = "Sign in to the Fetch website first"

        /** Answers that say "not now" rather than "never": a sign-in that will be renewed, a timeout, a rate limit. */
        private val RETRYABLE = setOf(401, 408, 425, 429)

        private val YEAR = Regex("(19|20)\\d{2}")

        private fun yearOf(releaseInfo: String?): Int? = releaseInfo?.let { YEAR.find(it)?.value?.toIntOrNull() }

        /**
         * A mark's `clientWriteId`: a random UUID (version 4), as the desktop's `UUID.randomUUID()`
         * was, within the website's 8–64 characters of `[A-Za-z0-9_-]`.
         */
        fun newClientWriteId(): String {
            val bytes = secureRandomBytes(16)
            bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x40).toByte()
            bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
            val hex = bytes.toLowerHex()
            return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
        }
    }
}
