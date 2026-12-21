package com.fetch.tv.data.website

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

@Serializable
data class WebsitePairingStart(
    val code: String,
    val pollSecret: String,
    val expiresAt: String,
    val intervalSec: Int = 3,
    /** The website's confirm page with the code filled in; null when the server doesn't know its own address. */
    val confirmUrl: String? = null
)

@Serializable
internal data class WebsitePairingPollBody(
    val status: String,
    val token: String? = null,
    val device: WebsiteDevice? = null
)

@Serializable
data class WebsiteDevice(
    val id: String,
    val name: String
)

sealed interface WebsitePairingPoll {
    data object Pending : WebsitePairingPoll
    data object Expired : WebsitePairingPoll
    data class Approved(val token: String, val deviceName: String) : WebsitePairingPoll
}

@Serializable
data class WebsiteParental(
    val isKidsProfile: Boolean = false,
    val maxRating: String? = null,
    val allowUnrated: Boolean = true,
    /** Null when neither a TV nor the website has set any, or from a website that doesn't carry them. */
    val kidsRules: WebsiteKidsRules? = null
)

/**
 * A kids profile's rules as the website carries them: the TV's [com.fetch.tv.data.local.KidsRules]
 * without the TV's own list choices, plus the profile's always-allowed titles. The screen time
 * used today isn't here; each TV counts its own. [updatedAt] is when they last changed, and the
 * newer of the website's copy and a TV's wins.
 */
@Serializable
data class WebsiteKidsRules(
    val autoplayEpisodeCap: Int? = com.fetch.tv.data.local.KidsRules.DEFAULT_AUTOPLAY_EPISODE_CAP,
    val approvedTitlesOnly: Boolean = false,
    val dailyMinutes: Int? = null,
    val bedtimeStartMinute: Int? = null,
    val bedtimeEndMinute: Int? = null,
    val hardStop: Boolean = false,
    /** Absent from an older website, which reads as off. */
    val youTubeKids: Boolean = false,
    val approvedTitles: List<WebsiteApprovedTitle> = emptyList(),
    val updatedAt: String? = null
)

/** An always-allowed title. [ids] are content ids from any addon, not only IMDb's. */
@Serializable
data class WebsiteApprovedTitle(
    val ids: List<String>,
    val type: String,
    val name: String = "",
    val poster: String? = null,
    val background: String? = null
)

/** A website profile as `/devices/me/profiles` reports it: in the slot it occupies on this TV. */
@Serializable
data class WebsiteSlottedProfile(
    val slot: Int,
    val id: String,
    val name: String,
    val hasPin: Boolean = false,
    val avatarColorHex: String? = null,
    val avatarId: String? = null,
    val profileBackgroundId: String? = null,
    val usesPrimaryAddons: Boolean = false,
    val parental: WebsiteParental = WebsiteParental()
)

@Serializable
internal data class WebsiteSlottedProfiles(val profiles: List<WebsiteSlottedProfile> = emptyList())

@Serializable
internal data class WebsiteVerifyBody(val profileToken: String? = null)

@Serializable
internal data class WebsiteCollectionsBody(
    val collections: JsonArray = JsonArray(emptyList()),
    val updatedAt: String? = null,
    /** 0 when the website has none stored, and from a website older than collection versions. */
    val version: Int = 0
)

/** One title from a website list, in the Stremio meta-preview shape the API answers with. */
@Serializable
internal data class WebsiteMeta(
    val id: String,
    val type: String = "movie",
    val name: String,
    val poster: String? = null,
    val year: Int? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    val rating: Double? = null
)

@Serializable
internal data class WebsiteMetasBody(val metas: List<WebsiteMeta> = emptyList())

@Serializable
internal data class WebsiteErrorBody(
    val error: String? = null,
    @SerialName("code") val code: String? = null,
    val retryAfterSec: Int? = null,
    /** With `tv_app_too_old`: the oldest TV app the server serves. */
    val minTvApp: String? = null
)

/** An addon in a profile's list on the website, as much of it as the TV reads. */
@Serializable
data class WebsiteAddon(
    val manifestUrl: String,
    val enabled: Boolean = true,
    val name: String? = null
)

@Serializable
data class WebsiteAddonsBody(
    val addons: List<WebsiteAddon> = emptyList(),
    /** Null when nobody has ever set this profile's addons on the website. */
    val updatedAt: String? = null,
    /** What a whole-list replace names in `If-Match` (#1522); 0 from a server without versions. */
    val version: Int = 0
)

/** One Home row on the website. [source] is only read, never sent back. */
@Serializable
data class WebsiteHomeRow(
    val key: String,
    val hidden: Boolean = false,
    /** The name shown for the row: a name given on a device or the website, else [defaultTitle]. */
    val title: String? = null,
    val source: String? = null,
    /** The name the row's catalog, list or folder gives it; only read, never sent. */
    val defaultTitle: String? = null,
    /** False for a row nobody has arranged yet, listed where it goes by default; only read, never sent. */
    val placed: Boolean = true
)

@Serializable
data class WebsiteHomeLayout(
    val rows: List<WebsiteHomeRow> = emptyList(),
    val version: Int = 0
)

@Serializable
data class WebsiteTvSettings(
    val settings: JsonObject = JsonObject(emptyMap()),
    val version: Int = 0
)

/**
 * A profile's API keys as the website keeps them, by name, with their version for `If-Match`.
 * [readable] is false when the website couldn't decrypt what it holds.
 */
@Serializable
data class WebsiteProviderKeys(
    val keys: Map<String, String> = emptyMap(),
    val readable: Boolean = true,
    val version: Int = 0
)

// ─── Watch state and lists, for the website as a tracking provider ───
//
// The models themselves are in :shared (FetchWebsiteTrackingModels.kt), with the desktop app.

@Serializable
internal data class WebsitePlaybackBody(val playback: List<WebsitePlayback> = emptyList())

@Serializable
internal data class WebsiteListsBody(val lists: List<WebsiteList> = emptyList())

@Serializable
internal data class WebsiteCreatedListBody(val list: WebsiteList)

@Serializable
internal data class WebsiteListItemsBody(
    val items: List<WebsiteListItem> = emptyList(),
    val nextCursor: String? = null
)

// ─── Stats and calendar ───
//
// The website's own stats page and calendar, read as they are: the TV shows the same numbers the
// website does rather than working its own out from a different history.

/** `/watch/stats`: totals over the profile's whole history. */
@Serializable
data class WebsiteWatchStats(
    val totalMovies: Int = 0,
    val totalEpisodes: Int = 0,
    val totalPlays: Int = 0,
    val playsThisWeek: Int = 0
)

/** One calendar month of plays; [month] is `YYYY-MM`. */
@Serializable
data class WebsiteMonthlyCount(
    val month: String,
    val movies: Int = 0,
    val episodes: Int = 0
) {
    val total: Int get() = movies + episodes
}

@Serializable
data class WebsiteGenreCount(
    val genre: String,
    val count: Int = 0
)

/**
 * A watched or rated title. [rating] is out of ten: the community score in the detailed stats,
 * the profile's own rating (shown as stars, `rating / 2`) in a year in review.
 */
@Serializable
data class WebsiteRatedTitle(
    val imdbId: String,
    val name: String? = null,
    val type: String = "movie",
    val rating: Double? = null,
    val poster: String? = null
)

/** `/watch/stats/detailed`: the last twelve months, streaks, genres and top-rated titles. */
@Serializable
data class WebsiteDetailedStats(
    val monthly: List<WebsiteMonthlyCount> = emptyList(),
    val genreDistribution: List<WebsiteGenreCount> = emptyList(),
    val currentStreak: Int = 0,
    val longestStreak: Int = 0,
    val topRated: List<WebsiteRatedTitle> = emptyList()
)

/** `/watch/stats/year/:year`. [busiestMonth] is 0-based, January being 0. */
@Serializable
data class WebsiteYearInReview(
    val year: Int,
    val totalMovies: Int = 0,
    val totalEpisodes: Int = 0,
    val totalRuntimeMinutes: Int = 0,
    val topGenres: List<WebsiteGenreCount> = emptyList(),
    val topRated: List<WebsiteRatedTitle> = emptyList(),
    val busiestMonth: Int? = null,
    val busiestMonthCount: Int = 0
)

/**
 * One dated thing on the website's calendar. [airDate] is `YYYY-MM-DD`.
 *
 * Named for the episode it started as: for a [kind] of `"movie"` (a watchlist film's release),
 * [seriesImdbId] and [seriesName] are the film's own, and [season], [episode] and [episodeName]
 * are null. An older website sends no [kind]; its entries are always episodes.
 *
 * [still] is the episode's own 16:9 frame (null where spoiler protection hides it) and
 * [backdrop] the title's 16:9 backdrop, its fallback. An older website sends neither.
 *
 * [airsAt] is the instant it airs (ISO 8601), where the source knows it: Trakt, for a profile
 * that has connected it. Where set, it places the entry on the viewer's local day.
 *
 * [watched] says whether the profile has already watched it, for the days that have passed.
 *
 * [finale] is `"season"`, `"series"` or `"mid_season"` for an episode that ends one; null otherwise.
 */
@Serializable
data class WebsiteCalendarEntry(
    val seriesImdbId: String,
    val seriesName: String,
    val poster: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeName: String? = null,
    val airDate: String,
    val overview: String? = null,
    val kind: String? = null,
    val still: String? = null,
    val backdrop: String? = null,
    val airsAt: String? = null,
    val watched: Boolean = false,
    val finale: String? = null
) {
    /** A film's release rather than an episode. */
    val isMovie: Boolean
        get() = kind == "movie" || (season == null && episode == null)
}

@Serializable
internal data class WebsiteCalendarBody(val calendar: List<WebsiteCalendarEntry> = emptyList())

/** What `POST /devices/me/help` answers: the code to read out, and where the helper types it. */
@Serializable
data class WebsiteHelpStart(
    val id: String,
    val code: String,
    val expiresAt: String,
    val helpUrl: String? = null,
    val helper: WebsiteHelper? = null,
    val pollIntervalSec: Int = 5
)

/** An open help session as the TV sees it. [changedAt] moves each time the helper changes something. */
@Serializable
data class WebsiteHelpSession(
    val id: String,
    val expiresAt: String,
    val helper: WebsiteHelper? = null,
    val changedAt: String? = null,
    val pollIntervalSec: Int = 5
)

@Serializable
data class WebsiteHelper(val name: String)

@Serializable
internal data class WebsiteHelpSessionBody(val session: WebsiteHelpSession? = null)

/** The Check everything screen in this TV's own words, for the helper's page. */
@Serializable
data class WebsiteHelpReport(
    val rows: List<WebsiteHelpReportRow>,
    val addons: List<WebsiteHelpReportAddon> = emptyList(),
    val appVersion: String? = null
)

@Serializable
data class WebsiteHelpReportRow(
    val key: String,
    /** "good", "attention" or "checking". */
    val tone: String,
    val title: String,
    val detail: String
)

@Serializable
data class WebsiteHelpReportAddon(
    val name: String,
    val enabled: Boolean,
    /** "ok", "slow", "failing" or "unknown". */
    val status: String,
    /**
     * The manifest address, so the website can tell which of its addons this is. The website keeps
     * only its own id for the addon, never this address.
     */
    val manifestUrl: String? = null
)
