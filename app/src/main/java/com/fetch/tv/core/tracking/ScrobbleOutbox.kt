package com.fetch.tv.core.tracking

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * "Watched" marks a tracker didn't take, kept on disk and sent again later (#619).
 *
 * A stop scrobble that records a play is sent once while the player closes. If the tracker was
 * unreachable, overloaded or the app died before it answered, the play was lost for good: the
 * TV showed the episode as watched and the tracker didn't. Failed marks now wait here and are
 * replayed when a later scrobble gets through and when the app starts.
 *
 * A replay goes through the provider's history writer where it has one (Trakt, Simkl, MDBList,
 * the Fetch website), which keeps the time the title was watched; otherwise (AniList,
 * MyAnimeList) the stop is sent again, which those providers apply as "at least this episode".
 *
 * Marks and unmarks made by hand go through here too when a history writer fails them (#1523):
 * an unmark is replayed as a removal, and a mark or unmark of a title replaces whatever is
 * waiting for it, so the last thing the viewer did is what is sent. While one waits, its writer
 * is asked to show it on this TV ([TrackingHistoryWriter.holdWhileQueued]), so a read from the
 * provider doesn't put the old state back before it lands.
 *
 * A mark is never dropped because it can't be sent right now (#1520). Most history writers act
 * for the active profile only, and a provider's sign-in reads as signed out until it has loaded
 * from disk, so a mark for another profile, or one found before sign-in has loaded, waits without
 * counting an attempt. Only [MAX_AGE_MS] and [MAX_ATTEMPTS] give up on a mark.
 */
@Singleton
class ScrobbleOutbox internal constructor(
    private val prefsProvider: () -> SharedPreferences,
    private val providers: TrackingProviderRegistry,
    private val historyWriters: TrackingHistoryWriterRegistry,
    /** The active profile, or null before it has been read from disk. */
    private val activeProfileId: () -> Int?,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Emits when waiting marks may have become sendable: a profile switch or a sign-in change. */
    drainTriggers: Flow<Any?>? = null
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        providers: TrackingProviderRegistry,
        historyWriters: TrackingHistoryWriterRegistry,
        profileManager: ProfileManager
    ) : this(
        prefsProvider = { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) },
        providers = providers,
        historyWriters = historyWriters,
        activeProfileId = { profileManager.loadedActiveProfileId.value },
        drainTriggers = combine(
            listOf<Flow<Any?>>(profileManager.loadedActiveProfileId) + providers.providers().map { it.isAuthenticated }
        ) { it.toList() }
    )

    private val prefs by lazy(prefsProvider)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val drainMutex = Mutex()

    init {
        drainTriggers?.let { triggers ->
            scope.launch { triggers.distinctUntilChanged().collect { requestDrain() } }
        }
    }

    private enum class Outcome { SENT, FAILED, WAITING }

    data class Entry(
        val provider: TrackingProviderId,
        val event: TrackingScrobbleEvent,
        /** When it was watched, or for a [removal], when it was unmarked. */
        val watchedAtMs: Long,
        val attempts: Int = 0,
        /** When the last counted attempt failed; attempts closer together than [ATTEMPT_SPACING_MS] count once. */
        val lastAttemptAtMs: Long = 0L,
        /** An unmark made by hand, replayed as a history removal (#1523). */
        val removal: Boolean = false,
        /** A mark whose time the viewer doesn't know; [watchedAtMs] only orders it. */
        val dateUnknown: Boolean = false,
        /**
         * The key of the manual write that landed here (#1532), kept through storage and sent on
         * every replay, so a retry after a lost answer is answered rather than counted again.
         * Null on finishes and unmarks.
         */
        val clientWriteId: String? = null,
        /** When it was kept here, which [MAX_AGE_MS] counts from: a mark made by hand can be dated long before. */
        val keptAtMs: Long = watchedAtMs
    )

    /**
     * Keeps [event]'s play for [provider] until a replay gets it through; with [removal], the
     * title's unmark. [atMs] is when it was watched (or unmarked), now by default.
     */
    fun enqueue(
        provider: TrackingProviderId,
        event: TrackingScrobbleEvent,
        atMs: Long = clock(),
        removal: Boolean = false,
        dateUnknown: Boolean = false,
        clientWriteId: String? = null
    ) {
        val entry = Entry(provider, event, watchedAtMs = atMs, removal = removal, dateUnknown = dateUnknown, clientWriteId = clientWriteId, keptAtMs = clock())
        update { entries ->
            // One per title and provider: a second failure for the same play replaces the first,
            // and an unmark replaces a mark waiting for the title (and the other way round).
            (entries.filterNot { it.provider == provider && it.event.sameTitleAs(event) } + entry).takeLast(MAX_ENTRIES)
        }
        hold(entry)
        // Tried again in a while even if nothing else drains first, and held on screen until then.
        scheduleRetry()
        val what = if (removal) "unmark" else "watched mark"
        Log.i(TAG, "Kept a ${provider.storageId} $what to send again: ${event.media.stableKey}")
    }

    /**
     * [provider] has just taken a mark ([removal] false) or an unmark of [media] for [profileId]
     * directly: an opposite one still waiting here is out of date, and must not undo it.
     */
    fun supersede(provider: TrackingProviderId, profileId: Int, media: TrackingMediaReference, removal: Boolean) {
        val event = TrackingScrobbleEvent(media, 100.0, profileId)
        if (entries().none { it.provider == provider && it.removal != removal && it.event.sameTitleAs(event) }) return
        update { entries -> entries.filterNot { it.provider == provider && it.removal != removal && it.event.sameTitleAs(event) } }
    }

    /** Asks [entry]'s writer to keep showing it on this TV while it waits. */
    private fun hold(entry: Entry) {
        val profileId = entry.event.profileId ?: return
        runCatching { historyWriterFor(entry)?.holdWhileQueued(profileId, entry.event.media, entry.removal, entry.watchedAtMs) }
            .onFailure { Log.w(TAG, "Couldn't keep a waiting ${entry.provider.storageId} mark on screen", it) }
    }

    fun entries(): List<Entry> = synchronized(lock) { read() }

    /** Starts a replay in the background, unless one is running or nothing waits. */
    fun requestDrain() {
        scope.launch { if (entries().isNotEmpty()) drain() }
    }

    private var retryJob: Job? = null

    /**
     * While marks wait, tries again every [RETRY_INTERVAL_MS], so a play lost to an outage reaches
     * the tracker once it is back even if the viewer neither plays anything nor reopens the app.
     */
    private fun scheduleRetry() {
        synchronized(lock) {
            if (retryJob?.isActive == true) return
            retryJob = scope.launch {
                delay(RETRY_INTERVAL_MS)
                synchronized(lock) { retryJob = null }
                if (entries().isNotEmpty()) drain()
            }
        }
    }

    /** Sends every waiting mark once; what fails again waits for the next drain, up to a limit. */
    suspend fun drain() {
        if (!drainMutex.tryLock()) return
        try {
            val now = clock()
            entries().forEach { entry ->
                val outcome = when {
                    now - entry.keptAtMs > MAX_AGE_MS || entry.attempts >= MAX_ATTEMPTS -> {
                        Log.w(TAG, "Gave up on a ${entry.provider.storageId} watched mark after ${entry.attempts} attempts")
                        Outcome.SENT
                    }
                    !canSendNow(entry) -> Outcome.WAITING
                    else -> runSuspendCatching { replay(entry) }
                        .onFailure { Log.w(TAG, "Replaying a ${entry.provider.storageId} watched mark failed", it) }
                        .getOrDefault(Outcome.FAILED)
                }
                // Still waiting: kept on screen for another while (a hold expires on its own).
                if (outcome != Outcome.SENT) hold(entry)
                if (outcome == Outcome.WAITING) return@forEach
                update { entries ->
                    if (outcome == Outcome.SENT) {
                        entries.filterNot { it.matches(entry) }
                    } else {
                        // Drains come in bursts (every resume, every scrobble that got through);
                        // counting each would give up on a play within minutes of an outage.
                        entries.map {
                            if (it.matches(entry) && now - it.lastAttemptAtMs >= ATTEMPT_SPACING_MS) {
                                it.copy(attempts = it.attempts + 1, lastAttemptAtMs = now)
                            } else {
                                it
                            }
                        }
                    }
                }
            }
        } finally {
            drainMutex.unlock()
        }
        if (entries().isNotEmpty()) scheduleRetry()
    }

    /** The writer that replays [entry] when it goes through history, see [replay]. */
    private fun historyWriterFor(entry: Entry): TrackingHistoryWriter? =
        historyWriters.writer(entry.provider)?.takeIf { entry.event.profileId != null }

    /**
     * Whether [entry] can be sent now. A writer that acts for the active profile only would skip a
     * mark for another profile without an error, so that mark waits until its profile is active.
     * A provider that reads as signed out (not loaded yet, or the active profile isn't signed in)
     * makes a mark wait too: signing in later still sends it.
     */
    private fun canSendNow(entry: Entry): Boolean {
        val writer = historyWriterFor(entry)
        if (writer != null && !writer.actsForAnyProfile && entry.event.profileId != activeProfileId()) return false
        return providers.isAuthenticated(entry.provider)
    }

    private suspend fun replay(entry: Entry): Outcome {
        val writer = historyWriterFor(entry)
        val profileId = entry.event.profileId
        if (writer != null && profileId != null) {
            // A replay: the first attempt may have been recorded after all, its answer lost.
            val result = if (entry.removal) {
                writer.removeFromHistory(profileId, listOf(entry.event.media))
            } else {
                writer.addToHistory(
                    profileId,
                    listOf(
                        TrackingHistoryItem(
                            entry.event.media,
                            watchedAtEpochMs = entry.watchedAtMs,
                            dateUnknown = entry.dateUnknown,
                            isReplay = true,
                            clientWriteId = entry.clientWriteId
                        )
                    )
                )
            }
            // The profile switched while this ran, and the writer skipped the mark: it waits.
            if (result.attemptedCount == 0 && !writer.actsForAnyProfile && activeProfileId() != profileId) {
                return Outcome.WAITING
            }
            return Outcome.SENT
        }
        // An unmark has nothing to send without a history writer.
        if (entry.removal) return Outcome.SENT
        val scrobbler = providers.provider(entry.provider)?.scrobbler ?: return Outcome.SENT
        scrobbler.scrobble(TrackingScrobbleAction.STOP, entry.event)
        return Outcome.SENT
    }

    private fun Entry.matches(other: Entry) =
        provider == other.provider && watchedAtMs == other.watchedAtMs && removal == other.removal &&
            event.sameTitleAs(other.event)

    private fun TrackingScrobbleEvent.sameTitleAs(other: TrackingScrobbleEvent) =
        profileId == other.profileId && media.stableKey == other.media.stableKey && media.episode == other.media.episode

    private fun update(transform: (List<Entry>) -> List<Entry>) {
        synchronized(lock) {
            prefs.edit().putString(KEY_ENTRIES, encode(transform(read())).toString()).commit()
        }
    }

    private fun read(): List<Entry> {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        return runCatching { (Json.parseToJsonElement(raw) as JsonArray).mapNotNull { decodeEntry(it.jsonObject) } }
            .onFailure { Log.w(TAG, "Unreadable scrobble outbox, starting empty", it) }
            .getOrDefault(emptyList())
    }

    internal companion object {
        private const val TAG = "ScrobbleOutbox"
        private const val PREFS_NAME = "scrobble_outbox"
        private const val KEY_ENTRIES = "entries"
        const val MAX_ENTRIES = 200
        const val MAX_ATTEMPTS = 20
        /** Failures within this of the last counted one don't count again: 20 attempts span a day at least. */
        const val ATTEMPT_SPACING_MS = 60L * 60 * 1000
        const val RETRY_INTERVAL_MS = 15L * 60 * 1000
        const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

        fun encode(entries: List<Entry>): JsonArray = buildJsonArray {
            entries.forEach { entry ->
                add(buildJsonObject {
                    put("provider", entry.provider.storageId)
                    put("watchedAt", entry.watchedAtMs)
                    put("attempts", entry.attempts)
                    if (entry.lastAttemptAtMs > 0L) put("lastAttemptAt", entry.lastAttemptAtMs)
                    if (entry.removal) put("removal", true)
                    if (entry.dateUnknown) put("dateUnknown", true)
                    entry.clientWriteId?.let { put("clientWriteId", it) }
                    if (entry.keptAtMs != entry.watchedAtMs) put("keptAt", entry.keptAtMs)
                    put("progress", entry.event.progressPercent)
                    entry.event.profileId?.let { put("profileId", it) }
                    put("media", encodeMedia(entry.event.media))
                })
            }
        }

        fun decodeEntry(json: JsonObject): Entry? {
            val provider = TrackingProviderId.fromStorage(json.string("provider")) ?: return null
            val media = (json["media"] as? JsonObject)?.let(::decodeMedia) ?: return null
            val watchedAtMs = json["watchedAt"]?.jsonPrimitive?.longOrNull ?: return null
            return Entry(
                provider = provider,
                event = TrackingScrobbleEvent(
                    media = media,
                    progressPercent = json["progress"]?.jsonPrimitive?.doubleOrNull ?: 100.0,
                    profileId = json["profileId"]?.jsonPrimitive?.intOrNull
                ),
                watchedAtMs = watchedAtMs,
                attempts = json["attempts"]?.jsonPrimitive?.intOrNull ?: 0,
                lastAttemptAtMs = json["lastAttemptAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                removal = json["removal"]?.jsonPrimitive?.booleanOrNull ?: false,
                dateUnknown = json["dateUnknown"]?.jsonPrimitive?.booleanOrNull ?: false,
                // Absent on entries kept before #1532, which had no key to keep.
                clientWriteId = json.string("clientWriteId")?.takeIf { it.isNotEmpty() },
                keptAtMs = json["keptAt"]?.jsonPrimitive?.longOrNull ?: watchedAtMs
            )
        }

        internal fun encodeMedia(media: TrackingMediaReference) = buildJsonObject {
            put("kind", media.kind.name)
            media.title?.let { put("title", it) }
            media.year?.let { put("year", it) }
            media.posterUrl?.let { put("poster", it) }
            put("ids", buildJsonObject {
                with(media.ids) {
                    imdb?.let { put("imdb", it) }
                    tmdb?.let { put("tmdb", it) }
                    tvdb?.let { put("tvdb", it) }
                    trakt?.let { put("trakt", it) }
                    simkl?.let { put("simkl", it) }
                    mal?.let { put("mal", it) }
                    anidb?.let { put("anidb", it) }
                    anilist?.let { put("anilist", it) }
                    kitsu?.let { put("kitsu", it) }
                    mdblist?.let { put("mdblist", it) }
                }
            })
            media.episode?.let { episode ->
                put("episode", buildJsonObject {
                    episode.season?.let { put("season", it) }
                    put("number", episode.number)
                    episode.title?.let { put("title", it) }
                    episode.tvdbId?.let { put("tvdbId", it) }
                    put("usesTvdbSeasonMapping", episode.usesTvdbSeasonMapping)
                    episode.tmdbId?.let { put("tmdbId", it) }
                })
            }
            media.catalog?.let { catalog ->
                put("catalog", buildJsonObject {
                    put("contentId", catalog.contentId)
                    put("contentType", catalog.contentType)
                    catalog.videoId?.let { put("videoId", it) }
                })
            }
        }

        internal fun decodeMedia(json: JsonObject): TrackingMediaReference? {
            val kind = runCatching { TrackingMediaKind.valueOf(json.string("kind").orEmpty()) }.getOrNull() ?: return null
            val ids = (json["ids"] as? JsonObject) ?: JsonObject(emptyMap())
            val episode = (json["episode"] as? JsonObject)?.let { e ->
                TrackingEpisode(
                    season = e["season"]?.jsonPrimitive?.intOrNull,
                    number = e["number"]?.jsonPrimitive?.intOrNull ?: return null,
                    title = e.string("title"),
                    tvdbId = e["tvdbId"]?.jsonPrimitive?.longOrNull,
                    usesTvdbSeasonMapping = e["usesTvdbSeasonMapping"]?.jsonPrimitive?.booleanOrNull ?: false,
                    tmdbId = e["tmdbId"]?.jsonPrimitive?.longOrNull
                )
            }
            val catalog = (json["catalog"] as? JsonObject)?.let { c ->
                TrackingCatalogReference(
                    contentId = c.string("contentId") ?: return null,
                    contentType = c.string("contentType") ?: return null,
                    videoId = c.string("videoId")
                )
            }
            return TrackingMediaReference(
                kind = kind,
                title = json.string("title"),
                year = json["year"]?.jsonPrimitive?.intOrNull,
                ids = TrackingExternalIds(
                    imdb = ids.string("imdb"),
                    tmdb = ids["tmdb"]?.jsonPrimitive?.longOrNull,
                    tvdb = ids.string("tvdb"),
                    trakt = ids["trakt"]?.jsonPrimitive?.longOrNull,
                    simkl = ids["simkl"]?.jsonPrimitive?.longOrNull,
                    mal = ids["mal"]?.jsonPrimitive?.longOrNull,
                    anidb = ids["anidb"]?.jsonPrimitive?.longOrNull,
                    anilist = ids["anilist"]?.jsonPrimitive?.longOrNull,
                    kitsu = ids["kitsu"]?.jsonPrimitive?.longOrNull,
                    mdblist = ids.string("mdblist")
                ),
                episode = episode,
                catalog = catalog,
                posterUrl = json.string("poster")
            )
        }

        private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
    }
}
