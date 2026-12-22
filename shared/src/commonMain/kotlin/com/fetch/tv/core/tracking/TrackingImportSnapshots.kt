package com.fetch.tv.core.tracking

import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.tracking.RemotePlayback
import com.fetch.tv.data.tracking.RemoteWatched
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.website.FetchWebsiteTrackingSnapshot
import com.fetch.tv.data.website.fetchWebsiteTimestamp
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.domain.model.WatchedItem

/**
 * What an import ([planTrackingImport]) reads from each source the Apple TV has, in the Android
 * TV's shapes, and how it writes into this device's own progress: Trakt's, Simkl's and MDBList's
 * resume points and watched history, the Fetch website's, and the profile's progress here.
 */
object TrackingImportSnapshots {

    /** A tracker's resume points (a percentage each) and watched history. */
    fun fromRemote(playback: List<RemotePlayback>, watched: RemoteWatched, source: String): TrackingImportSnapshot {
        val resume = playback.map { point ->
            val item = point.item
            WatchProgress(
                contentId = item.imdbId,
                contentType = if (item.isMovie) "movie" else "series",
                name = point.showTitle ?: item.title.orEmpty(),
                poster = null, backdrop = null, logo = null,
                videoId = if (item.isEpisode) "${item.imdbId}:${item.season}:${item.episode}" else item.imdbId,
                season = item.season,
                episode = item.episode,
                episodeTitle = point.episodeTitle,
                position = 0L,
                duration = 0L,
                lastWatched = point.pausedAtEpochMs,
                progressPercent = point.progressPercent,
                source = source
            )
        }
        val movies = watched.movies.map { id ->
            WatchedItem(contentId = id, contentType = "movie", title = "", watchedAt = watched.watchedAt[id] ?: 0L)
        }
        val episodes = watched.episodes.flatMap { (show, pairs) ->
            pairs.map { (season, episode) ->
                WatchedItem(
                    contentId = show,
                    contentType = "series",
                    title = watched.showTitles[show].orEmpty(),
                    season = season,
                    episode = episode,
                    watchedAt = watched.watchedAt["$show:$season:$episode"] ?: 0L
                )
            }
        }
        return TrackingImportSnapshot(watched = movies + episodes, inProgress = resume.filter { it.isInProgress() })
    }

    /** The Fetch website's resume points and watch history, as last read. */
    fun fromWebsite(snapshot: FetchWebsiteTrackingSnapshot): TrackingImportSnapshot {
        val resume = snapshot.playback.map { point ->
            val isEpisode = point.season != null && point.episode != null
            WatchProgress(
                contentId = point.imdbId,
                contentType = if (point.type == "movie") "movie" else "series",
                name = point.name.orEmpty(),
                poster = point.poster, backdrop = null, logo = null,
                videoId = if (isEpisode) "${point.imdbId}:${point.season}:${point.episode}" else point.imdbId,
                season = point.season,
                episode = point.episode,
                episodeTitle = null,
                position = (point.positionSeconds ?: 0L) * 1000L,
                // A percentage saved on its own keeps the length but not the place in it.
                duration = if (point.positionSeconds == null) 0L else (point.durationSeconds ?: 0L) * 1000L,
                lastWatched = fetchWebsiteTimestamp(point.pausedAt),
                progressPercent = point.progress.toFloat(),
                source = WatchProgress.SOURCE_REMOTE_PLAYBACK
            )
        }
        val movies = snapshot.watchState.movies.map {
            WatchedItem(it.imdbId, "movie", it.name.orEmpty(), watchedAt = fetchWebsiteTimestamp(it.watchedAt), poster = it.poster)
        }
        val episodes = snapshot.watchState.episodes.map {
            WatchedItem(it.imdbId, "series", it.name.orEmpty(), it.season, it.episode, fetchWebsiteTimestamp(it.watchedAt), it.poster)
        }
        return TrackingImportSnapshot(watched = movies + episodes, inProgress = resume.filter { it.isInProgress() })
    }

    /**
     * The profile's progress on this device: its resume points, and the movies and episodes it
     * marked watched (by their `tt…` and `tt…:season:episode` ids; other ids can't be told apart
     * from an addon's own and are left out). A mark here has no time of its own.
     */
    fun fromProgress(progress: ProgressFile): TrackingImportSnapshot {
        val finishedAt = progress.finished.associate { it.contentId to it.at }
        val watched = progress.watched.mapNotNull { id ->
            val parts = id.split(':')
            when {
                !parts[0].startsWith("tt") -> null
                parts.size == 1 -> WatchedItem(id, "movie", "", watchedAt = finishedAt[id] ?: 0L)
                parts.size == 3 -> {
                    val season = parts[1].toIntOrNull() ?: return@mapNotNull null
                    val episode = parts[2].toIntOrNull() ?: return@mapNotNull null
                    WatchedItem(parts[0], "series", "", season, episode, watchedAt = 0L)
                }
                else -> null
            }
        }
        val resume = progress.entries
            // Its own points only: those read from a tracker or the website are theirs.
            // One imported earlier may be a percentage without a position.
            .filter { !it.upNext && !it.hidden && (it.positionMs > 0 || (it.remotePercent ?: 0f) > 0f) && it.source == null }
            .map { it.toWatchProgress().copy(progressPercent = it.remotePercent) }
            .filter { it.isInProgress() }
        return TrackingImportSnapshot(watched = watched, inProgress = resume)
    }

    /**
     * [progress] with [watched] marked watched (only `tt…` ids, as [fromProgress] reads them) and
     * [resume] as resume points, each replacing the title's entry only when newer. Nothing is
     * removed. Returns the progress and how many of each it took.
     */
    fun intoProgress(progress: ProgressFile, watched: List<WatchedItem>, resume: List<WatchProgress>): Triple<ProgressFile, Int, Int> {
        val marks = progress.watched.toMutableList()
        val known = marks.toHashSet()
        var marked = 0
        for (item in watched) {
            val base = item.contentId.substringBefore(':').takeIf { it.startsWith("tt") } ?: continue
            val id = if (item.season != null && item.episode != null) "$base:${item.season}:${item.episode}" else base
            if (known.add(id)) {
                marks += id
                marked++
            }
        }
        val entries = progress.entries.toMutableList()
        var resumed = 0
        for (point in resume) {
            val base = point.contentId.substringBefore(':').takeIf { it.startsWith("tt") } ?: continue
            val at = entries.indexOfFirst { it.contentId == base }
            if (at >= 0 && entries[at].lastWatched >= point.lastWatched) continue
            val percent = point.progressPercentage * 100f
            val entry = ProgressEntry(
                contentId = base,
                contentType = point.contentType,
                name = point.name.ifBlank { entries.getOrNull(at)?.name ?: base },
                poster = point.poster ?: entries.getOrNull(at)?.poster,
                videoId = point.videoId,
                season = point.season,
                episode = point.episode,
                episodeTitle = point.episodeTitle,
                positionMs = point.position,
                durationMs = point.duration,
                lastWatched = point.lastWatched,
                // A position without a length is kept as the percentage the player turns into a time.
                remotePercent = if (point.duration > 0) null else percent
            )
            if (at >= 0) entries[at] = entry else entries += entry
            resumed++
        }
        return Triple(progress.copy(watched = marks, entries = entries), marked, resumed)
    }

    /** A planned watched mark as a tracker hears it; null for a title it can't know (no IMDb id). */
    fun trackedItem(item: WatchedItem): TrackedItem? {
        val imdb = parseTrackingExternalIds(item.contentId).imdb ?: item.contentId.substringBefore(':').takeIf { it.startsWith("tt") } ?: return null
        val isMovie = item.contentType.lowercase().let { it == "movie" || it == "film" }
        return TrackedItem(imdb, if (isMovie) TrackedItem.TYPE_MOVIE else TrackedItem.TYPE_SERIES, item.season, item.episode, item.title.ifBlank { null })
    }

    /** A planned resume point as a tracker hears it; null without an IMDb id. */
    fun trackedItem(point: WatchProgress): TrackedItem? =
        trackedItem(WatchedItem(point.contentId, point.contentType, point.name, point.season, point.episode, point.lastWatched))
}
