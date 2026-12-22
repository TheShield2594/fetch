package com.fetch.desktop.website

import com.fetch.tv.data.tracking.ScrobbleAction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.fetch.desktop.LibraryList
import com.fetch.desktop.ListProvider
import com.fetch.desktop.WatchTime
import com.fetch.desktop.data.LibraryEntry
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.website.FetchWebsiteLibraryProjection
import com.fetch.tv.data.website.FetchWebsiteProgressProjection
import com.fetch.tv.data.website.FetchWebsiteTrackingSnapshot
import com.fetch.tv.data.website.api.WebsiteScrobbleAction
import com.fetch.tv.data.website.api.WebsiteWatchTracker
import com.fetch.tv.data.website.fetchWebsiteListKey
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.WatchProgress
import kotlinx.coroutines.CoroutineScope

// The Fetch website as a tracking provider, next to Trakt, Simkl and MDBList, as the TV's
// FetchWebsiteTracking.kt. The work is the shared WebsiteWatchTracker's (also the Apple TV's),
// with the rules in docs/architecture/watch-sync.md; this file maps it to the desktop's types
// and Compose state. WebsiteTitle, FetchWebsiteBodies, FetchWebsiteProgress and the snapshot
// edits are in :shared (com.fetch.tv.data.website.api).

/** The website's lists as the Library's tabs, from the TV's [FetchWebsiteLibraryProjection]. */
object FetchWebsiteLibrary {
    fun lists(snapshot: FetchWebsiteTrackingSnapshot?): List<LibraryList> {
        val projection = FetchWebsiteLibraryProjection(snapshot)
        val kinds = snapshot?.lists.orEmpty().associate { fetchWebsiteListKey(it.id) to it.kind }
        return projection.tabs.map { tab ->
            LibraryList(
                key = tab.key,
                provider = ListProvider.FETCH_WEBSITE,
                title = tab.title,
                items = projection.entries
                    .filter { tab.key in it.listKeys }
                    .sortedBy { it.listRanks[tab.key] ?: Int.MAX_VALUE }
                    .map(::toEntry),
                description = tab.description,
                // The profile's watchlist and collection stay; its own lists are renamed and deleted here.
                editable = kinds[tab.key] == "custom",
                types = setOf("movie", "series")
            )
        }
    }

    private fun toEntry(entry: com.fetch.tv.domain.model.LibraryEntry) = LibraryEntry(
        id = entry.id,
        type = entry.type,
        name = entry.name,
        poster = entry.poster ?: "https://images.metahub.space/poster/small/${entry.id}/img",
        background = "https://images.metahub.space/background/medium/${entry.id}/img",
        releaseInfo = entry.releaseInfo,
        imdbRating = entry.imdbRating,
        genres = entry.genres,
        addedAt = entry.listedAt
    )
}

/**
 * The website's watch state and lists for one profile ([slot]): the shared [WebsiteWatchTracker],
 * read by the desktop's screens. Every read of it goes through [changes], so Compose redraws
 * whatever showed it when a read, a write or a mark changes what is held.
 */
class FetchWebsiteTracker(
    private val access: FetchWebsiteState?,
    private val slot: Int,
    scope: CoroutineScope,
    now: () -> Long = System::currentTimeMillis,
    conflictRetryMs: Long = CONFLICT_RETRY_MS
) {
    private var changes by mutableIntStateOf(0)

    /** The website profile this one is; null while unpaired. */
    val websiteProfileId: String? get() = access?.takeIf { it.isPaired }?.knownProfileId(slot)

    private val shared = WebsiteWatchTracker(access, slot, scope, now, conflictRetryMs) { changes++ }

    /** A read is running. */
    val refreshing: Boolean get() = changes.let { shared.refreshing }

    val paired: Boolean get() = changes.let { shared.paired }

    /** This profile's snapshot; null when not paired or not read yet. */
    val snapshot: FetchWebsiteTrackingSnapshot? get() = changes.let { shared.snapshot }

    /** Continue Watching, watched titles and Next Up as the website has them. */
    val progress: FetchWebsiteProgressProjection get() = changes.let { shared.progress }

    val library: FetchWebsiteLibraryProjection get() = changes.let { shared.library }

    /** The website's lists as Library tabs. */
    fun libraryLists(): List<LibraryList> = if (!paired) emptyList() else FetchWebsiteLibrary.lists(snapshot)

    /** See [WebsiteWatchTracker.refresh]. */
    suspend fun refresh(force: Boolean = false): Boolean = shared.refresh(force)

    /** Tells the website what is playing; a pause or stop moves its resume point or records the watch. */
    suspend fun scrobble(target: PlaybackTarget, action: ScrobbleAction, percent: Float) =
        shared.scrobble(target, WebsiteScrobbleAction.valueOf(action.name), percent)

    /** Marks [target] watched or unwatched on the website, at [time] or now; see [WebsiteWatchTracker.setWatched]. */
    suspend fun setWatched(target: PlaybackTarget, watched: Boolean, time: WatchTime? = null) =
        shared.setWatched(target, watched, time?.atMs, time?.dateUnknown == true)

    /** Saves an import's resume point; whether it landed. See [WebsiteWatchTracker.importPosition]. */
    suspend fun importPosition(target: PlaybackTarget, point: WatchProgress): Boolean = shared.importPosition(target, point)

    fun savePosition(target: PlaybackTarget, positionMs: Long, durationMs: Long) = shared.savePosition(target, positionMs, durationMs)

    suspend fun forgetPosition(contentId: String, season: Int?, episode: Int?, beforeMs: Long? = null, forProfileId: String? = null) =
        shared.forgetPosition(contentId, season, episode, beforeMs, forProfileId)

    suspend fun setMember(key: String, preview: MetaPreview, on: Boolean) = shared.setMember(key, preview, on)

    suspend fun createList(name: String, description: String? = null) = shared.createList(name, description)

    suspend fun updateList(key: String, name: String, description: String?) = shared.updateList(key, name, description)

    suspend fun deleteList(key: String) = shared.deleteList(key)

    companion object {
        const val POLL_INTERVAL_MS = WebsiteWatchTracker.POLL_INTERVAL_MS
        const val POSITION_INTERVAL_MS = WebsiteWatchTracker.POSITION_INTERVAL_MS
        private const val CONFLICT_RETRY_MS = 2_000L
    }
}
