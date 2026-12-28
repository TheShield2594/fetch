package com.fetch.tv.data.tracking

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

// The rules of a device's outbox of tracker writes that didn't get through, as the Android TV's
// ScrobbleOutbox keeps them (#619, #1520): kept on disk, tried again later, and given up on only
// after MAX_AGE_MS or MAX_ATTEMPTS. Platform-free; the Apple TV keeps one file per profile and
// does the sending (tvos/kit FetchKit's outbox). The rules are docs/architecture/watch-sync.md's.

/** What waits: a finished play to record, or a resume point to remove ("Remove from Continue Watching"). */
@Serializable
enum class OutboxKind { PLAY, FORGET }

/** How one attempt at an [OutboxEntry] went. */
enum class OutboxOutcome {
    /** Taken: it leaves the outbox. */
    SENT,

    /** Refused for good (an account that isn't the one it was made for, a title the service can't key): it leaves. */
    DROPPED,

    /** Tried and failed (unreachable, a server error): it stays, and the attempt counts. */
    FAILED,

    /** Couldn't be tried now (the service is signed out on this profile): it stays, and no attempt counts. */
    WAITING
}

/**
 * One write waiting for [provider] (a tracker's key: "trakt", "simkl", "mdblist", "anilist",
 * "mal", or "fetch_website"). [contentId] is the title as the device plays it, [imdbId] as the
 * trackers know it; [season] and [episode] the episode's numbers (as the service numbers them,
 * where the device knew that when it was kept). A device that keeps its own numbers there puts the
 * service's, once known, in [serviceSeason] and [serviceEpisode] (the desktop, for Trakt). [atMs] is when it was watched, or removed.
 * [account] is the account (or website profile) it was made for: a different one connected
 * later never gets it.
 */
@Serializable
data class OutboxEntry(
    val id: String,
    val provider: String,
    val kind: OutboxKind,
    val contentId: String,
    val contentType: String,
    val imdbId: String? = null,
    val videoId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val title: String? = null,
    val year: Int? = null,
    val atMs: Long,
    val account: String? = null,
    val keptAtMs: Long = atMs,
    val attempts: Int = 0,
    val lastAttemptAtMs: Long = 0L,
    val serviceSeason: Int? = null,
    val serviceEpisode: Int? = null
) {
    /** The same title and kind of write for the same service: the newer replaces it. */
    fun sameWriteAs(other: OutboxEntry): Boolean =
        provider == other.provider && kind == other.kind && contentId == other.contentId &&
            (kind == OutboxKind.FORGET || season == other.season && episode == other.episode)
}

object TrackingOutbox {
    const val MAX_ENTRIES = 200
    const val MAX_ATTEMPTS = 20

    /** Failed attempts closer together than this count as one (a device offline for an hour isn't 4 attempts). */
    const val ATTEMPT_SPACING_MS = 60L * 60 * 1000

    /** While entries wait, they are tried again this often. */
    const val RETRY_INTERVAL_MS = 15L * 60 * 1000

    /** Counted from when an entry was kept, not when it was watched. */
    const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(OutboxEntry.serializer())

    /**
     * [entries] with [entry] kept: one per title, kind and service, so a second failure of the
     * same write replaces the first. The oldest go past [MAX_ENTRIES].
     */
    fun keep(entries: List<OutboxEntry>, entry: OutboxEntry): List<OutboxEntry> =
        (entries.filterNot { it.sameWriteAs(entry) } + entry).takeLast(MAX_ENTRIES)

    /** Past its age or attempts: given up on. */
    fun expired(entry: OutboxEntry, nowMs: Long): Boolean =
        nowMs - entry.keptAtMs > MAX_AGE_MS || entry.attempts >= MAX_ATTEMPTS

    /**
     * [entries] after an attempt at [entry] went [outcome]: sent or dropped, it leaves; failed,
     * its attempt counts (once an [ATTEMPT_SPACING_MS]); waiting, nothing changes. An entry
     * replaced while it was being tried (a newer write for the title) is left as the newer one.
     */
    fun after(entries: List<OutboxEntry>, entry: OutboxEntry, outcome: OutboxOutcome, nowMs: Long): List<OutboxEntry> = when (outcome) {
        OutboxOutcome.SENT, OutboxOutcome.DROPPED -> entries.filterNot { it.id == entry.id }
        OutboxOutcome.WAITING -> entries
        OutboxOutcome.FAILED -> entries.map {
            if (it.id != entry.id) it
            else if (it.attempts > 0 && nowMs - it.lastAttemptAtMs in 0 until ATTEMPT_SPACING_MS) it
            else it.copy(attempts = it.attempts + 1, lastAttemptAtMs = nowMs)
        }
    }

    /** [entries] without those [expired] now. */
    fun withoutExpired(entries: List<OutboxEntry>, nowMs: Long): List<OutboxEntry> = entries.filterNot { expired(it, nowMs) }

    fun encode(entries: List<OutboxEntry>): String = json.encodeToString(serializer, entries)

    /** What [text] holds; nothing for no file or one this version can't read. */
    fun decode(text: String?): List<OutboxEntry> {
        if (text.isNullOrBlank()) return emptyList()
        return try {
            json.decodeFromString(serializer, text)
        } catch (_: Exception) {
            emptyList()
        }
    }
}
