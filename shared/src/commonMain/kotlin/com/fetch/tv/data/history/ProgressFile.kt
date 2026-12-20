package com.fetch.tv.data.history

import com.fetch.tv.domain.model.WatchProgress
import kotlinx.serialization.Serializable

// The desktop app's saved watch progress (progress.json), which the Apple TV app keeps too.
// WatchHistory reads and changes it; each app stores it in its own place.

@Serializable
data class ProgressEntry(
    val contentId: String,
    val contentType: String,
    val name: String,
    val poster: String? = null,
    val backdrop: String? = null,
    val logo: String? = null,
    val videoId: String,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val positionMs: Long,
    val durationMs: Long,
    val lastWatched: Long,
    /** Set when the user removed the title from Continue Watching; cleared by watching again. */
    val hidden: Boolean = false,
    /** The next episode after one watched to the end, not started yet ("Next Up"). */
    val upNext: Boolean = false,
    /** 0–100 from Trakt or Simkl, which report a percentage, not a position. */
    val remotePercent: Float? = null,
    /** "trakt" or "simkl" when the entry came from that account. */
    val source: String? = null,
    /** For Next Up: when that episode airs (or aired), from the addon's episode list. */
    val airDate: String? = null,
    /** The episode's still, from the addon's episode list, for a Continue Watching card that shows it. */
    val episodeThumbnail: String? = null
) {
    fun toWatchProgress() = WatchProgress(
        contentId = contentId,
        contentType = contentType,
        name = name,
        poster = poster,
        backdrop = backdrop,
        logo = logo,
        videoId = videoId,
        season = season,
        episode = episode,
        episodeTitle = episodeTitle,
        position = positionMs,
        duration = durationMs,
        lastWatched = lastWatched
    )
}

@Serializable
data class ProgressFile(
    /** The latest position per title (movie or show), one entry each. */
    val entries: List<ProgressEntry> = emptyList(),
    /** Videos watched to the end, so series know which episode comes next. */
    val watched: List<String> = emptyList(),
    /** Titles finished most recently, newest first, for "Because you watched". */
    val finished: List<FinishedTitle> = emptyList(),
    /** Shows watched up to their last known episode; they return when a new one airs. */
    val caughtUp: List<CaughtUpShow> = emptyList()
)

/** A show you've watched all of so far, checked now and then for a new episode. */
@Serializable
data class CaughtUpShow(
    val contentId: String,
    val contentType: String,
    val name: String,
    val poster: String? = null,
    val backdrop: String? = null,
    val logo: String? = null,
    val lastVideoId: String,
    val at: Long
)

/** A movie or show finished (or an episode of it), with its name for row titles. */
@Serializable
data class FinishedTitle(val contentId: String, val contentType: String, val name: String, val at: Long)
