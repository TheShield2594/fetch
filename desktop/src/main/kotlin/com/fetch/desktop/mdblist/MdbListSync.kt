package com.fetch.desktop.mdblist

import com.fetch.tv.core.tracking.TrackingImportSnapshot
import com.fetch.tv.core.tracking.TrackingImportSnapshots
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.mdblist.sync.toMdbListTarget
import com.fetch.tv.data.mdblist.sync.toProgressEntry
import com.fetch.tv.data.tracking.HistoryMark
import com.fetch.tv.data.tracking.OutboxEntry
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.tracking.WatchProgressSourceOption
import kotlinx.coroutines.CancellationException

// MDBList's sync client and its models live in :shared (com.fetch.tv.data.mdblist.sync), where
// the Apple TV uses them too; these names keep the desktop's code as it was.
typealias MdbListIds = com.fetch.tv.data.mdblist.sync.MdbListIds
typealias MdbListTarget = com.fetch.tv.data.mdblist.sync.MdbListTarget
typealias MdbListPlayback = com.fetch.tv.data.mdblist.sync.MdbListPlayback
typealias MdbListWatchedItem = com.fetch.tv.data.mdblist.sync.MdbListWatchedItem
typealias MdbListDropped = com.fetch.tv.data.mdblist.sync.MdbListDropped
typealias MdbListWatched = com.fetch.tv.data.mdblist.sync.MdbListWatched
typealias MdbListActivities = com.fetch.tv.data.mdblist.sync.MdbListActivities
typealias MdbListJournalEntry = com.fetch.tv.data.mdblist.sync.MdbListJournalEntry
typealias MdbListJournalExpired = com.fetch.tv.data.mdblist.sync.MdbListJournalExpired
typealias MdbListSyncClient = com.fetch.tv.data.mdblist.sync.MdbListSyncClient

/** At or past this percent a session counts as watched, as on TV. */
const val MDBLIST_COMPLETION_PERCENT = com.fetch.tv.data.mdblist.sync.MDBLIST_COMPLETION_PERCENT

/**
 * MDBList as a tracking service for the profile's connected account: what you play is
 * scrobbled, Mark watched goes to its history, and its resume points and history come back
 * with each tracking sync. Nothing happens while no account is connected.
 *
 * Syncs are incremental, as on TV: [MdbListSyncEngine] asks what changed since the last one and
 * keeps the result in [cache] (when given), so only what changed is fetched again.
 */
class MdbListTracker(
    private val account: MdbListAccountState,
    private val client: MdbListSyncClient,
    private val cache: MdbListSyncCacheStore? = null,
    private val engine: MdbListSyncEngine = MdbListSyncEngine(client)
) {
    val connected: Boolean get() = account.connected

    /** Which account it is, so a write kept for later never reaches another. */
    val accountId: String? get() = account.account?.userId?.toString()

    /** False when MDBList couldn't be reached or refused it; a title it can't name counts as sent. */
    suspend fun scrobble(target: PlaybackTarget, action: ScrobbleAction, percent: Float): Boolean {
        val item = MdbListTarget.of(target) ?: return true
        return attempt { account.withAuth { auth -> client.scrobble(auth, action, item, percent.toDouble()) } }
    }

    suspend fun setWatched(target: PlaybackTarget, watched: Boolean, atMs: Long? = null): Boolean {
        val item = MdbListTarget.of(target) ?: return true
        return attempt { account.withAuth { auth -> client.setWatched(auth, listOf(item), watched, atMs ?: System.currentTimeMillis()) } }
    }

    /** Adds a finished play kept in the outbox to the history, at the time it was watched. */
    suspend fun recordPlay(entry: OutboxEntry): Boolean {
        val ids = MdbListIds.fromContentId(entry.contentId) ?: return true
        val isMovie = entry.contentType == "movie"
        val target = MdbListTarget(ids, isMovie, entry.season.takeIf { !isMovie }, entry.episode.takeIf { !isMovie })
        if (!target.isMovie && !target.isEpisode) return true
        return attempt { account.withAuth { auth -> client.setWatched(auth, listOf(target), true, entry.atMs) } }
    }

    /**
     * Drops the resume points of [contentId], every episode's (Remove from Continue Watching),
     * except one saved after the removal at [atMs] by watching it again.
     */
    suspend fun forget(contentId: String, atMs: Long): Boolean {
        val ids = MdbListIds.fromContentId(contentId) ?: return true
        return attempt {
            account.withAuth { auth ->
                client.playback(auth)
                    .filter { it.ids.matches(ids) && it.updatedAtMs <= atMs + FORGET_CLOCK_SKEW_MS }
                    .forEach { point ->
                        client.clearPlayback(auth, MdbListTarget(point.ids, point.isMovie, point.season.takeIf { !point.isMovie }, point.episode.takeIf { !point.isMovie }, point.title))
                    }
            }
        }
    }

    /**
     * Resume points and watched history, or null when no account is connected. Resume points
     * in shows (or seasons) dropped on MDBList stay out of Continue Watching, as on TV.
     */
    suspend fun pull(): Pair<List<ProgressEntry>, Set<String>>? {
        if (!connected) return null
        val accountId = account.account?.userId ?: 0L
        return account.withAuth { auth ->
            val previous = cache?.load()?.takeIf { it.accountId == accountId }
            val state = engine.synchronize(auth, accountId, previous)
            cache?.save(state)
            state.continueWatching() to state.watchedIds()
        }
    }

    /** Everything MDBList holds for this account, read in full for an import; null when not connected. */
    suspend fun importSnapshot(): TrackingImportSnapshot? = account.withAuth { auth ->
        TrackingImportSnapshots.fromRemote(client.remotePlayback(auth), client.remoteWatched(auth), WatchProgressSourceOption.MDBLIST.key)
    }

    /**
     * Adds an import's [marks] to the history; how many MDBList doesn't know, null when not connected.
     * [guard] runs before each request, signed in again or not, and throws to stop it.
     */
    suspend fun addAllToHistory(marks: List<HistoryMark>, guard: () -> Unit = {}): Int? = account.withAuth { auth ->
        guard()
        client.addAllToHistory(auth, marks)
    }

    /** Leaves an import's resume point for [item] at [percent]; false when not connected. Throws when refused, or by [guard]. */
    suspend fun importResumePoint(item: TrackedItem, percent: Float, guard: () -> Unit = {}): Boolean {
        val target = item.toMdbListTarget() ?: return false
        return account.withAuth { auth ->
            guard()
            client.scrobble(auth, ScrobbleAction.PAUSE, target, percent.toDouble())
        } != null
    }

    /** Whether [block]'s request got through; one that didn't isn't worth interrupting playback for. */
    private suspend fun attempt(block: suspend () -> Any?): Boolean = try {
        block() != null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    private companion object {
        /** The website's own tolerance for a client's clock (15 min). */
        const val FORGET_CLOCK_SKEW_MS = 15 * 60_000L
    }
}
