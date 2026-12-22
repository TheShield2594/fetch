package com.fetch.tv.core.tracking

import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.mdblist.MdbListException
import com.fetch.tv.data.tracking.HistoryMark
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.tracking.TrackingException
import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.domain.model.WatchedItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** What an import did: how many of each it copied and left, and how many the target refused. */
data class HistoryImportResult(
    val watchedImported: Int,
    val watchedSkipped: Int,
    val progressImported: Int,
    val progressSkipped: Int,
    val failed: Int,
    /** Series whose watched episodes the source holds but couldn't be read out. */
    val unreadable: Int = 0
)

/** Where an import writes: a profile's source of truth. Each write answers how many it took. */
interface HistoryImportTarget {
    suspend fun read(): TrackingImportSnapshot
    suspend fun writeWatched(items: List<WatchedItem>): Int
    suspend fun writeProgress(points: List<WatchProgress>): Int

    /** After the last write: read again what was written. */
    suspend fun finish() {}
}

/**
 * Copies [source] into [target] by [planTrackingImport]'s rules: marks are only added, and a
 * resume point is copied unless the target has something at least as recent. Fails only when
 * the target can't be read; what it doesn't take is counted in [HistoryImportResult.failed].
 */
suspend fun importHistory(source: TrackingImportSnapshot, target: HistoryImportTarget): HistoryImportResult {
    val plan = planTrackingImport(source, target.read())
    val watched = if (plan.watched.isEmpty()) 0 else target.writeWatched(plan.watched)
    val progress = if (plan.progress.isEmpty()) 0 else target.writeProgress(plan.progress)
    if (watched + progress > 0) target.finish()
    return HistoryImportResult(
        watchedImported = watched,
        watchedSkipped = plan.watchedSkipped,
        progressImported = progress,
        progressSkipped = plan.progressSkipped,
        failed = plan.watched.size + plan.progress.size - watched - progress,
        unreadable = source.unreadable
    )
}

/**
 * Trakt, Simkl or MDBList as an import's target. Watched marks go [BATCH_SIZE] to a request, as
 * the services limit how often they are written to; a resume point has no batch call and goes as
 * a pause at its percentage. A write refused for coming too soon (429) waits and is sent again.
 *
 * [snapshot] reads the service, null when it isn't connected. [addToHistory] answers how many of
 * the marks it doesn't know, null when the service signed the profile out. [pause] is false then.
 * Nothing more is written once [sameAccount] is false: the plan was made for the account it began with.
 */
class TrackerImportTarget(
    private val snapshot: suspend () -> TrackingImportSnapshot?,
    private val addToHistory: suspend (List<HistoryMark>) -> Int?,
    private val pause: suspend (TrackedItem, Float) -> Boolean,
    private val sameAccount: () -> Boolean = { true }
) : HistoryImportTarget {
    override suspend fun read(): TrackingImportSnapshot = snapshot() ?: error("That service isn't connected")

    override suspend fun writeWatched(items: List<WatchedItem>): Int {
        val marks = items.mapNotNull { item ->
            TrackingImportSnapshots.trackedItem(item)
                ?.takeIf { it.isMovie || it.isEpisode }
                ?.let { HistoryMark(it, item.watchedAt.takeIf { at -> at > 0L }) }
        }
        return marks.chunked(BATCH_SIZE).sumOf { batch ->
            val unknown = attempt { addToHistory(batch) } ?: batch.size
            (batch.size - unknown).coerceIn(0, batch.size)
        }
    }

    override suspend fun writeProgress(points: List<WatchProgress>): Int = points.count { point ->
        val item = TrackingImportSnapshots.trackedItem(point)?.takeIf { it.isMovie || it.isEpisode }
        item != null && attempt { pause(item, point.progressPercentage * 100f) } == true
    }

    /** [block]'s answer, or null when it fails; one refused for coming too soon is tried again. */
    private suspend fun <T> attempt(block: suspend () -> T): T? {
        for (wait in RETRY_DELAYS_MS + 0L) {
            if (!sameAccount()) return null
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val status = (e as? TrackingException)?.status ?: (e as? MdbListException)?.status
                if (status != TOO_MANY_REQUESTS || wait == 0L) return null
            }
            delay(wait)
        }
        return null
    }

    companion object {
        /** Marks sent in one request, as the Android TV sends them. */
        const val BATCH_SIZE = 50
        private const val TOO_MANY_REQUESTS = 429

        /** Trakt takes one write a second; the longer waits are for a service that is stricter. */
        private val RETRY_DELAYS_MS = listOf(1_000L, 5_000L, 20_000L)
    }
}

/** A movie or episode an import writes to the Fetch website, by its IMDb id; null without one. */
fun importPlaybackTarget(contentId: String, type: String, name: String, poster: String?, season: Int?, episode: Int?): PlaybackTarget? {
    val imdb = parseTrackingExternalIds(contentId).imdb ?: contentId.substringBefore(':').takeIf { it.startsWith("tt") } ?: return null
    val isMovie = type.lowercase().let { it == "movie" || it == "film" }
    val video = if (!isMovie && season != null && episode != null) {
        Video("$imdb:$season:$episode", "", null, null, season = season, episode = episode, overview = null)
    } else null
    if (!isMovie && video == null) return null
    return PlaybackTarget(imdb, if (isMovie) "movie" else "series", name.ifBlank { imdb }, poster, null, null, video)
}
