package com.fetch.tv.core.tracking

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.fetch.tv.core.parental.ParentalControls
import com.fetch.tv.core.profile.ProfileManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** How a rating from the TV went (#652). */
enum class TitleRatingResult {
    /** Every connected tracker has it. */
    SAVED,

    /** At least one tracker couldn't be reached; the rating is kept and sent when it can be. */
    QUEUED,

    /** No tracker could find the title. */
    REJECTED,

    /** The profile is restricted and the parent PIN is locked, as for settings changes. */
    BLOCKED,

    /** Neither Trakt nor Simkl is connected to this profile. */
    NOT_CONNECTED,

    /** The title has no IMDb, TMDB or tracker id to rate it by. */
    NOT_RATABLE
}

/**
 * Rates titles on whichever of Trakt and Simkl the profile is connected to (#652).
 *
 * A rating a tracker couldn't take (offline, rate-limited, down) is kept on disk, like the watched
 * marks of #619, and sent again when the app comes back or the next rating gets through. The
 * newest rating of a title replaces any older one still waiting, so a clear after an offline
 * rating doesn't send the rating later.
 */
@Singleton
class TitleRatingRepository internal constructor(
    private val prefsProvider: () -> SharedPreferences,
    private val providers: TrackingProviderRegistry,
    private val writers: TrackingRatingWriterRegistry,
    private val activeProfileId: () -> Int,
    private val ratingBlocked: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Where background drains run; tests pass their own so sends happen only when they ask. */
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        providers: TrackingProviderRegistry,
        writers: TrackingRatingWriterRegistry,
        profileManager: ProfileManager,
        parentalControls: ParentalControls
    ) : this(
        { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) },
        providers,
        writers,
        { profileManager.activeProfileId.value },
        // A restricted profile under a locked parent PIN can't change settings; a rating changes
        // the tracker account's recommendations, so it is held to the same rule.
        { parentalControls.needsGate() }
    )

    private val prefs by lazy(prefsProvider)
    private val lock = Any()
    private val drainMutex = Mutex()

    data class PendingRating(
        val provider: TrackingProviderId,
        val profileId: Int,
        val media: TrackingMediaReference,
        /** Null for a removal. */
        val rating: Int?,
        val ratedAtMs: Long,
        val attempts: Int = 0
    )

    /** The trackers a rating from this profile goes to. */
    fun connectedProviders(): List<TrackingProviderId> =
        writers.writers().map { it.providerId }.filter(providers::isAuthenticated)

    fun canRate(): Boolean = connectedProviders().isNotEmpty()

    fun isBlocked(): Boolean = ratingBlocked()

    /**
     * The profile's rating of [media]: one still waiting to be sent wins, then the first connected
     * tracker that has one (Trakt before Simkl). Null when unrated or unknown.
     */
    suspend fun currentRating(media: TrackingMediaReference): Int? {
        val title = media.forRating()
        if (!title.isRatable) return null
        val profileId = activeProfileId()
        val connected = connectedProviders()
        // A profile's queued ratings only drain while it is active; opening a title after a
        // profile switch is the first chance to send them.
        requestDrain()
        pending().lastOrNull { it.profileId == profileId && it.provider in connected && it.media.sameTitleAs(title) }
            ?.let { return it.rating }
        connected.forEach { id ->
            val rating = try {
                writers.writer(id)?.currentRating(profileId, title)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Reading the ${id.storageId} rating failed", error)
                null
            }
            if (rating != null) return rating
        }
        return null
    }

    /** Rates [media] [rating] (1 to 10) on every connected tracker, or removes the rating when null. */
    suspend fun rate(media: TrackingMediaReference, rating: Int?): TitleRatingResult {
        require(rating.isValidTrackingRating()) { "A rating is 1 to 10" }
        if (ratingBlocked()) return TitleRatingResult.BLOCKED
        val title = media.forRating()
        if (!title.isRatable) return TitleRatingResult.NOT_RATABLE
        val connected = connectedProviders()
        if (connected.isEmpty()) return TitleRatingResult.NOT_CONNECTED
        val profileId = activeProfileId()
        val now = clock()
        // Holding the drain's lock orders this send after any drain already under way, so an older
        // waiting rating of the same title can't reach the tracker after this newer one.
        val outcomes = drainMutex.withLock { sendNow(connected, profileId, title, rating, now) }
        if (TrackingRatingWriteOutcome.SAVED in outcomes) requestDrain()
        return when {
            TrackingRatingWriteOutcome.RETRY_LATER in outcomes -> TitleRatingResult.QUEUED
            outcomes.all { it == TrackingRatingWriteOutcome.REJECTED } -> TitleRatingResult.REJECTED
            else -> TitleRatingResult.SAVED
        }
    }

    private suspend fun sendNow(
        connected: List<TrackingProviderId>,
        profileId: Int,
        title: TrackingMediaReference,
        rating: Int?,
        now: Long
    ): List<TrackingRatingWriteOutcome> =
        connected.map { id ->
            val outcome = send(id, profileId, title, rating)
            update { entries ->
                val others = entries.filterNot { it.provider == id && it.profileId == profileId && it.media.sameTitleAs(title) }
                if (outcome == TrackingRatingWriteOutcome.RETRY_LATER) {
                    (others + PendingRating(id, profileId, title, rating, now)).takeLast(MAX_ENTRIES)
                } else {
                    others
                }
            }
            outcome
        }

    fun pending(): List<PendingRating> = synchronized(lock) { read() }

    /** Starts sending waiting ratings in the background, unless a send is running or none waits. */
    fun requestDrain() {
        scope.launch { if (pending().isNotEmpty()) drain() }
    }

    /**
     * Sends the active profile's waiting ratings once; what fails again waits for the next drain,
     * up to a limit. Another profile's ratings wait, without using up attempts, until that profile
     * is active again: sign-in state and the tracker writers only ever speak for the active profile.
     */
    suspend fun drain() {
        if (!drainMutex.tryLock()) return
        try {
            val now = clock()
            val profileId = activeProfileId()
            pending().forEach { entry ->
                val tooOld = now - entry.ratedAtMs > MAX_AGE_MS
                if (entry.profileId != profileId && !tooOld) return@forEach
                val done = when {
                    tooOld || entry.attempts >= MAX_ATTEMPTS -> {
                        Log.w(TAG, "Gave up on a ${entry.provider.storageId} rating after ${entry.attempts} attempts")
                        true
                    }
                    // Signed out meanwhile: the rating has no account to go to.
                    !providers.isAuthenticated(entry.provider) -> true
                    else -> send(entry.provider, entry.profileId, entry.media, entry.rating) != TrackingRatingWriteOutcome.RETRY_LATER
                }
                update { entries ->
                    if (done) {
                        entries.filterNot { it.matches(entry) }
                    } else {
                        entries.map { if (it.matches(entry)) it.copy(attempts = it.attempts + 1) else it }
                    }
                }
            }
        } finally {
            drainMutex.unlock()
        }
    }

    private suspend fun send(
        id: TrackingProviderId,
        profileId: Int,
        media: TrackingMediaReference,
        rating: Int?
    ): TrackingRatingWriteOutcome {
        val writer = writers.writer(id) ?: return TrackingRatingWriteOutcome.REJECTED
        return try {
            writer.setRating(profileId, media, rating)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Sending a ${id.storageId} rating failed", error)
            TrackingRatingWriteOutcome.RETRY_LATER
        }
    }

    private fun PendingRating.matches(other: PendingRating) =
        provider == other.provider && profileId == other.profileId && ratedAtMs == other.ratedAtMs &&
            media.sameTitleAs(other.media)

    private fun TrackingMediaReference.sameTitleAs(other: TrackingMediaReference) =
        kind == other.kind && stableKey == other.stableKey

    private fun update(transform: (List<PendingRating>) -> List<PendingRating>) {
        synchronized(lock) {
            prefs.edit().putString(KEY_ENTRIES, encode(transform(read())).toString()).commit()
        }
    }

    private fun read(): List<PendingRating> {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        return runCatching { (Json.parseToJsonElement(raw) as JsonArray).mapNotNull { decode(it.jsonObject) } }
            .onFailure { Log.w(TAG, "Unreadable rating outbox, starting empty", it) }
            .getOrDefault(emptyList())
    }

    internal companion object {
        private const val TAG = "TitleRatingRepository"
        private const val PREFS_NAME = "rating_outbox"
        private const val KEY_ENTRIES = "entries"
        const val MAX_ENTRIES = 200
        const val MAX_ATTEMPTS = 20
        const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

        fun encode(entries: List<PendingRating>): JsonArray = buildJsonArray {
            entries.forEach { entry ->
                add(buildJsonObject {
                    put("provider", entry.provider.storageId)
                    put("profileId", entry.profileId)
                    put("rating", entry.rating)
                    put("ratedAt", entry.ratedAtMs)
                    put("attempts", entry.attempts)
                    put("media", ScrobbleOutbox.encodeMedia(entry.media))
                })
            }
        }

        fun decode(json: JsonObject): PendingRating? {
            val provider = TrackingProviderId.fromStorage(json["provider"]?.jsonPrimitive?.contentOrNull) ?: return null
            val media = (json["media"] as? JsonObject)?.let(ScrobbleOutbox::decodeMedia) ?: return null
            val rating = (json["rating"] as? JsonPrimitive)?.intOrNull
            if (!rating.isValidTrackingRating()) return null
            return PendingRating(
                provider = provider,
                profileId = json["profileId"]?.jsonPrimitive?.intOrNull ?: return null,
                media = media,
                rating = rating,
                ratedAtMs = json["ratedAt"]?.jsonPrimitive?.longOrNull ?: return null,
                attempts = json["attempts"]?.jsonPrimitive?.intOrNull ?: 0
            )
        }
    }
}
