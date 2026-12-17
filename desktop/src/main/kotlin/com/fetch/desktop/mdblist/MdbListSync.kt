package com.fetch.desktop.mdblist

import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.mdblist.sync.toProgressEntry
import com.fetch.tv.data.tracking.ScrobbleAction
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

    suspend fun scrobble(target: PlaybackTarget, action: ScrobbleAction, percent: Float) {
        val item = MdbListTarget.of(target) ?: return
        quietly { account.withAuth { auth -> client.scrobble(auth, action, item, percent.toDouble()) } }
    }

    suspend fun setWatched(target: PlaybackTarget, watched: Boolean, atMs: Long? = null) {
        val item = MdbListTarget.of(target) ?: return
        quietly { account.withAuth { auth -> client.setWatched(auth, listOf(item), watched, atMs ?: System.currentTimeMillis()) } }
    }

    /** Drops [entry]'s resume point on MDBList (Remove from Continue Watching). */
    suspend fun clear(entry: ProgressEntry) {
        val ids = MdbListIds.fromContentId(entry.contentId) ?: return
        val target = if (entry.season != null && entry.episode != null) MdbListTarget(ids, false, entry.season, entry.episode)
        else MdbListTarget(ids, isMovie = entry.contentType == "movie")
        if (!target.isMovie && !target.isEpisode) return
        quietly { account.withAuth { auth -> client.clearPlayback(auth, target) } }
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

    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A failed scrobble or history change isn't worth interrupting playback for, as on TV.
        }
    }
}
