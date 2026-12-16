package com.fetch.tv.data.tracking

import com.fetch.tv.core.sync.TvSyncDefaults
import com.fetch.tv.core.tracking.selectPreferredTrackingNextUpSeeds
import com.fetch.tv.data.history.CaughtUpShow
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.domain.model.WatchProgress
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Trakt's and Simkl's watch state as Continue Watching takes it, on the desktop and the Apple TV:
 * which service's resume points count, and how a service's playback and watched history become
 * resume points and Next Up.
 */

/** Whose resume points fill Continue Watching (the TV's `WatchProgressSource`, by the same names). */
enum class WatchProgressSourceOption(val label: String) {
    TRAKT("Trakt"), SIMKL("Simkl"), MDBLIST("MDBList"),
    /** The paired Fetch website's resume points, watch history and Next Up. */
    FETCH_WEBSITE("Fetch website");

    /** The `source` of the [ProgressEntry]s this service fills. */
    val key: String get() = name.lowercase()

    companion object {
        /** By the TV's stored name; anything this build doesn't know is the TV's default, Trakt. */
        fun fromName(name: String?): WatchProgressSourceOption = entries.firstOrNull { it.name == name } ?: TRAKT
    }
}

/**
 * The watch progress source in use: the stored [stored] while it is among the [available]
 * (connected) sources, else the first available one, as Settings › Tracking shows it. With
 * nothing connected, [stored] as it is.
 */
fun effectiveProgressSource(stored: WatchProgressSourceOption, available: Set<WatchProgressSourceOption>): WatchProgressSourceOption =
    if (stored in available || available.isEmpty()) stored else WatchProgressSourceOption.entries.first { it in available }

/**
 * The resume points from Trakt, Simkl, MDBList or the Fetch website that Continue Watching takes,
 * by the chosen [source]: only that service's when it's connected (entries whose `source` is its
 * name in lower case). When the chosen service isn't connected, everything connected counts, as before there was a choice.
 */
fun playbackForSource(playback: List<ProgressEntry>, source: WatchProgressSourceOption, connected: Set<WatchProgressSourceOption>): List<ProgressEntry> {
    if (source !in connected) return playback
    val key = source.key
    return playback.filter { it.source == key }
}

/**
 * The website-synced `trakt_settings` this device follows: whose resume points fill Continue
 * Watching, how many days back it goes (0: all), and where Next Up starts from. Read from the
 * profile's settings document (`features.trakt_settings` and `layout_settings`, as the TV writes
 * them); a key it lacks keeps the TV's default.
 */
data class SyncedTrackingOptions(
    val watchProgressSource: WatchProgressSourceOption = WatchProgressSourceOption.TRAKT,
    val continueWatchingDays: Int = TvSyncDefaults.TraktSettings.CONTINUE_WATCHING_DAYS_CAP,
    /** Next Up from each show's furthest watched episode rather than its last (`layout_settings`). */
    val nextUpFromFurthest: Boolean = TvSyncDefaults.TraktSettings.NEXT_UP_FROM_FURTHEST_EPISODE
) {
    companion object {
        const val FEATURE = "trakt_settings"

        fun from(settings: JsonObject): SyncedTrackingOptions {
            val features = settings["features"] as? JsonObject
            fun value(feature: String, key: String) =
                (((features?.get(feature) as? JsonObject)?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive)
            val source = value(FEATURE, "watch_progress_source")?.takeIf { it.isString }?.contentOrNull
            val days = value(FEATURE, "continue_watching_days_cap")?.intOrNull
            val furthest = value("layout_settings", "next_up_from_furthest_episode")?.booleanOrNull
            return SyncedTrackingOptions(
                nextUpFromFurthest = furthest ?: TvSyncDefaults.TraktSettings.NEXT_UP_FROM_FURTHEST_EPISODE,
                watchProgressSource = WatchProgressSourceOption.fromName(source),
                // The TV's bounds: 0 (all), else 7 to 365 days.
                continueWatchingDays = days?.let { if (it == 0) 0 else it.coerceIn(7, 365) }
                    ?: TvSyncDefaults.TraktSettings.CONTINUE_WATCHING_DAYS_CAP
            )
        }
    }
}

/**
 * IMDb-keyed titles only: that's how Trakt and Simkl match. A show's episode the metadata no
 * longer lists (no [PlaybackTarget.video]) is left out rather than sent as a movie by the show's id.
 */
fun trackedItem(target: PlaybackTarget): TrackedItem? {
    val imdb = target.contentId.takeIf { it.startsWith("tt") } ?: return null
    val video = target.video
    if (target.contentType == "movie") return TrackedItem(imdb, TrackedItem.TYPE_MOVIE, title = target.name)
    if (video == null) {
        val isShow = target.contentType == "series" || target.episodes.isNotEmpty()
        return if (isShow) null else TrackedItem(imdb, TrackedItem.TYPE_MOVIE, title = target.name)
    }
    return TrackedItem(imdb, TrackedItem.TYPE_SERIES, season = video.season, episode = video.episode, title = target.name)
}

/** Cinemeta's ids: "tt123" for a movie, "tt123:2:5" for an episode. */
fun RemoteWatched.videoIds(): Set<String> =
    movies + episodes.flatMap { (show, eps) -> eps.map { (s, e) -> "$show:$s:$e" } }

/**
 * Next Up from a service's watched history, as the TV seeds it: each show's last watched
 * episode (or, with [preferFurthest], its furthest; specials never count), as a caught-up
 * show that the episode-list check turns into Next Up for the episode after it.
 */
fun RemoteWatched.nextUp(preferFurthest: Boolean): List<CaughtUpShow> {
    val seeds = episodes.flatMap { (show, eps) ->
        eps.filter { (s, _) -> s > 0 }.mapNotNull { (s, e) ->
            val videoId = "$show:$s:$e"
            val at = watchedAt[videoId] ?: return@mapNotNull null
            WatchProgress(
                contentId = show, contentType = "series", name = showTitles[show] ?: show,
                poster = null, backdrop = null, logo = null, videoId = videoId,
                season = s, episode = e, episodeTitle = null,
                position = 0L, duration = 0L, lastWatched = at,
                source = WatchProgress.SOURCE_REMOTE_HISTORY
            )
        }
    }
    return selectPreferredTrackingNextUpSeeds(seeds, preferFurthest).map { seed ->
        CaughtUpShow(
            contentId = seed.contentId,
            contentType = "series",
            name = seed.name,
            poster = "https://images.metahub.space/poster/small/${seed.contentId}/img",
            backdrop = "https://images.metahub.space/background/medium/${seed.contentId}/img",
            logo = "https://images.metahub.space/logo/medium/${seed.contentId}/img",
            lastVideoId = seed.videoId,
            at = seed.lastWatched
        )
    }
}

/** A service's resume point as a Continue Watching entry, with [source] (`trakt`, `simkl`) as its `source`. */
fun RemotePlayback.toProgressEntry(source: String): ProgressEntry? {
    val imdb = item.imdbId.takeIf { it.startsWith("tt") } ?: return null
    val isEpisode = item.isEpisode
    return ProgressEntry(
        contentId = imdb,
        contentType = if (isEpisode || item.type == TrackedItem.TYPE_SERIES) "series" else "movie",
        name = showTitle ?: item.title ?: imdb,
        poster = "https://images.metahub.space/poster/small/$imdb/img",
        backdrop = "https://images.metahub.space/background/medium/$imdb/img",
        logo = "https://images.metahub.space/logo/medium/$imdb/img",
        videoId = if (isEpisode) "$imdb:${item.season}:${item.episode}" else imdb,
        season = item.season.takeIf { isEpisode },
        episode = item.episode.takeIf { isEpisode },
        episodeTitle = episodeTitle,
        positionMs = 0,
        durationMs = 0,
        lastWatched = pausedAtEpochMs,
        remotePercent = progressPercent,
        source = source
    )
}
