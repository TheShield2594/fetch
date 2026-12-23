package com.fetch.tv.kit

import com.fetch.tv.data.website.device.DeviceHomeRows
import com.fetch.tv.core.sync.SyncedLayoutSettings
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.ContinueWatchingCardStyle
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape

/**
 * How the profile lays Home and the title page out, from its synced settings as the Android TV
 * reads them (`layout_settings`, see [SyncedLayoutSettings]). What the kit applies itself (hidden
 * unreleased titles, custom posters, row names and order, Continue Watching's order, Trakt's
 * comments, where a title page's details come from) isn't here; this is what the screens draw.
 */
class LayoutSummary(
    /** Home shows Continue Watching. */
    val continueWatching: Boolean,
    /** Continue Watching's cards: [ContinueWatchingCardStyles]. */
    val continueWatchingCardStyle: String,
    /** A Continue Watching card shows the episode's still rather than the show's art. */
    val episodeThumbnails: Boolean,
    /** A Next Up episode's still is blurred, so it gives nothing away. */
    val blurNextUp: Boolean,
    /** On the title page, an episode not watched yet has its still blurred, its title as "Episode N" and no plot. */
    val blurUnwatchedEpisodes: Boolean,
    /** A movie shows its full release date (on its page and in Home's hero), not only the year. */
    val fullReleaseDate: Boolean,
    /** Titles and years under posters. */
    val posterLabels: Boolean,
    /** Home's catalog rows use landscape cards. */
    val landscapePosters: Boolean,
    /** A landscape card is always the backdrop with the title's logo over it, never the addon's landscape art. */
    val alwaysLandscapeLogo: Boolean,
    /** IMDb ratings show on Home's hero and the title page. */
    val imdbRatings: Boolean,
    /** How wide posters are, against the usual width: 1 for the Android TV's default size. */
    val cardScale: Double,
    /** How round a poster's corners are, as a part of the usual width; negative for tvOS's own card. */
    val cardCorners: Double,
    /** The Discover and Library tabs show. */
    val discoverTab: Boolean,
    val libraryTab: Boolean,
)

/** The Android TV's sizes run from 104 to 140 dp; anything stored beyond that still leaves whole cards on screen. */
private val CARD_SCALES = 0.6..1.6

/**
 * One of the rows Home can show, for choosing which show (Settings › Home rows), as the Android
 * TV's catalog list: an addon's catalog or one of the profile's collections. [key] is the row's
 * key on the website's Home layout, which hides it there for every device of the profile.
 */
class HomeRowChoice(
    val key: String,
    /** The row's name as Home shows it: the name the profile gave it, else its own. */
    val name: String,
    /**
     * What it is, in English for the screen to translate: the catalog's type ("Movie"), "Folder
     * row" for a collection, or what a built-in row holds. A built-in row's [name] is English too.
     */
    val kind: String,
    /** The catalog's addon; null for a collection or a built-in row. */
    val addonName: String?,
    val shown: Boolean,
    /** Live now, Watchlist or New episodes ([DeviceHomeRows]). */
    val builtIn: Boolean = false,
    /** Pinned to the top of Home. */
    val pinned: Boolean = false,
    /** Whether it can be pinned: a folder shown above the catalogs already is on top. */
    val canPin: Boolean = true,
    val canMoveUp: Boolean = false,
    val canMoveDown: Boolean = false,
)

/**
 * One place in Home, top to bottom ([FetchKit.homeSections]): a [row], a [collection], a built-in
 * row ([key] is its [HomeSectionKeys] name), or [HomeSectionKeys.SUGGESTIONS], where the rows with
 * no place in the layout (YouTube, "Because you watched") go.
 */
class HomeSection(val key: String, val row: CatalogRow? = null, val collection: CollectionSummary? = null)

object HomeSectionKeys {
    val LIVE_NOW = DeviceHomeRows.LIVE_NOW
    val WATCHLIST = DeviceHomeRows.WATCHLIST
    val NEW_EPISODES = DeviceHomeRows.NEW_EPISODES
    val SUGGESTIONS = "suggestions"
}

/** [LayoutSummary.continueWatchingCardStyle]'s values, as the Android TV stores them. */
object ContinueWatchingCardStyles {
    /** Landscape cards (the default). */
    val CARD = ContinueWatchingCardStyle.CARD.name

    /** A poster strip with the title and progress beside it. */
    val WIDE = ContinueWatchingCardStyle.WIDE.name

    /** Posters, as the catalog rows' ones. */
    val POSTER = ContinueWatchingCardStyle.POSTER.name
}

/** Without what only the screens draw by, the cards' size and corners and the tabs: Home's rows don't load again for those. */
internal fun SyncedLayoutSettings.rowsOnly(): SyncedLayoutSettings = SyncedLayoutSettings().let { d ->
    copy(posterWidthDp = d.posterWidthDp, posterCornerRadiusDp = d.posterCornerRadiusDp, discoverShown = d.discoverShown, libraryShown = d.libraryShown)
}

internal fun SyncedLayoutSettings.toSummary() = LayoutSummary(
    continueWatching = continueWatchingEnabled,
    continueWatchingCardStyle = continueWatchingCardStyle.name,
    // A poster card has no room for a still, as on the Android TV.
    episodeThumbnails = episodeThumbnailsInContinueWatching && continueWatchingCardStyle != ContinueWatchingCardStyle.POSTER,
    blurNextUp = blurContinueWatchingNextUp,
    blurUnwatchedEpisodes = blurUnwatchedEpisodes,
    fullReleaseDate = showFullReleaseDate,
    posterLabels = posterLabels,
    landscapePosters = landscapePosters,
    alwaysLandscapeLogo = alwaysShowLandscapeLogo,
    imdbRatings = homeRatings.showRatings,
    cardScale = (posterWidthDp.toDouble() / SyncedLayoutSettings.DEFAULT_POSTER_WIDTH_DP).coerceIn(CARD_SCALES),
    // Against the default width, not the picked one: a bigger card doesn't get rounder corners.
    cardCorners = if (posterCornerRadiusDp < 0) -1.0 else posterCornerRadiusDp.toDouble() / SyncedLayoutSettings.DEFAULT_POSTER_WIDTH_DP,
    discoverTab = discoverShown,
    libraryTab = libraryShown,
)

/** Just enough of a [MetaPreview] to ask the shared release rule whether [this] is out yet. */
internal fun MetaSummary.toReleaseProbe() = MetaPreview(
    id = id,
    type = ContentType.fromString(type),
    rawType = type,
    name = name,
    poster = null,
    posterShape = PosterShape.POSTER,
    background = null,
    logo = null,
    description = null,
    releaseInfo = releaseInfo,
    imdbRating = null,
    genres = emptyList(),
    released = released,
)

/**
 * The catalog type after a row's name with the type suffix on ("Popular - Movie"), as the
 * Android TV's `localizedContentType` names it; the screen translates it.
 */
internal fun catalogTypeLabel(type: String): String? = when (val raw = type.trim().lowercase()) {
    "" -> null
    "movie" -> "Movie"
    "series" -> "Series"
    "tv" -> "TV"
    else -> raw.replaceFirstChar { it.uppercase() }
}

/** A group of synced settings on a Settings page ([FetchKit.syncedSettings]). */
class SyncedSettingSectionSummary(val title: String, val rows: List<SyncedSettingSummary>)

/**
 * One synced setting: a switch ([isToggle], [on]) or a choice ([value] among [options]), by
 * where it's stored ([feature], [key]). [title], [subtitle] and option labels are the Android
 * TV's English, to translate. Not [available] while the switch it depends on is off.
 */
class SyncedSettingSummary(
    val feature: String,
    val key: String,
    val title: String,
    val subtitle: String?,
    val isToggle: Boolean,
    val on: Boolean,
    val value: String,
    val options: List<SettingOptionSummary>,
    val available: Boolean,
    /** What the values are where an option has no label: "language", "seconds", "hours" or "percent". */
    val unit: String? = null
)

class SettingOptionSummary(val value: String, val label: String)

/** A group of the Best match rules ([RankingRuleSummary]). */
class RankingSectionSummary(val title: String, val rules: List<RankingRuleSummary>)

/**
 * One Best match rule as a row (shared [com.fetch.tv.core.streams.ranking.RankingRuleRows]):
 * [kind] is "toggle", "choice", "multi" (several, in order when [ordered]) or "text" (names).
 * [title], [subtitle] and labels are the Android TV's English, to translate.
 */
class RankingRuleSummary internal constructor(private val row: com.fetch.tv.core.streams.ranking.RankingRuleRows.Row) {
    val id: String get() = row.id
    val kind: String get() = row.kind.name.lowercase()
    val title: String get() = row.title
    val subtitle: String? get() = row.subtitle
    val on: Boolean get() = row.on
    val values: List<String> get() = row.values
    val ordered: Boolean get() = row.ordered
    val available: Boolean get() = row.available
    val options: List<RankingOptionSummary> = row.options.map { RankingOptionSummary(it.value, it.label, it.language) }
}

/** One of a rule's choices; [language] is the tag to name in the app's language, for a language. */
class RankingOptionSummary(val value: String, val label: String, val language: String?)
