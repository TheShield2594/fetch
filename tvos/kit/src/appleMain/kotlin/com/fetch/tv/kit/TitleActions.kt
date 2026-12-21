package com.fetch.tv.kit

import com.fetch.tv.data.history.NextToWatch

/**
 * The episode a show's Play starts on its page when Continue Watching has nothing for it
 * ([FetchKit.nextToWatch]), as the Android TV's next-to-watch: [kind] is "resume" (part-watched),
 * "next" (after the episode watched last) or "play" (a show not started, or watched to the end).
 */
class NextToWatchSummary(val videoId: String, val season: Int, val episode: Int, val kind: String) {
    val isResume: Boolean get() = kind == KIND_RESUME
    val isNext: Boolean get() = kind == KIND_NEXT

    companion object {
        const val KIND_PLAY = "play"
        const val KIND_NEXT = "next"
        const val KIND_RESUME = "resume"
    }
}

internal fun NextToWatch.Pick.toSummary() = NextToWatchSummary(
    videoId = video.id,
    season = video.season ?: 0,
    episode = video.episode ?: 0,
    kind = when (kind) {
        NextToWatch.Kind.PLAY -> NextToWatchSummary.KIND_PLAY
        NextToWatch.Kind.NEXT -> NextToWatchSummary.KIND_NEXT
        NextToWatch.Kind.RESUME -> NextToWatchSummary.KIND_RESUME
    }
)

/**
 * The open profile's rating of a title ([FetchKit.titleRating]): 1 to 10, or 0 when it has none,
 * and the trackers a rating goes to ("Trakt", "Simkl"), as the Android TV's rating picker says them.
 */
class TitleRatingSummary(val rating: Int, val providers: List<String>)

/** What the Android TV says when a rating can't be made (its `rating_*` strings). */
internal object RatingMessages {
    const val NOT_CONNECTED = "Connect Trakt or Simkl to rate titles."
    const val NOT_RATABLE = "This title can't be rated: it has no IMDb or TMDB id."
    const val BLOCKED = "Ask a parent to unlock this profile to rate titles."
    const val REJECTED = "Your tracker couldn't find this title, so the rating wasn't saved."
}

/**
 * A studio or network on a title's page ([FetchKit.titleCompanies]), which opens its titles on
 * TMDB ([FetchKit.companyPage]): [kind] "network" or "company", with TMDB's [logo] when it has one.
 */
class CompanySummary(val kind: String, val tmdbId: Int, val name: String, val logo: String?) {
    val isNetwork: Boolean get() = kind == KIND_NETWORK

    companion object {
        const val KIND_NETWORK = "network"
        const val KIND_COMPANY = "company"
    }
}

/** "Mark as watched on…" choices for [FetchKit.setWatchedOn]. */
object WatchedOnChoice {
    /** Each video's release date. */
    const val RELEASE = "release"

    /** Watched, nobody knows when. */
    const val UNKNOWN = "unknown"

    /** A day picked (`yyyy-MM-dd`). */
    const val DAY = "day"
}

/**
 * One episode's IMDb rating in a show's Ratings section ([FetchKit.episodeRatings]): [text] as
 * the chip shows it ("8.4"), with the Android TV grid's chip colours ([color], [textColor], ARGB).
 */
class EpisodeRatingSummary(
    val season: Int,
    val episode: Int,
    val rating: Double,
    val text: String,
    val color: Long,
    val textColor: Long
)

/** How long ago a New episodes card's episode aired ([FetchKit.recentEpisodeAirDay]). */
object NewEpisodeAirDay {
    const val UNKNOWN = 0
    const val TODAY = 1
    const val YESTERDAY = 2
    /** Earlier this week: the card names the weekday. */
    const val WEEKDAY = 3
}
