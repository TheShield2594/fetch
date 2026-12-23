package com.fetch.tv.core.sync

import com.fetch.tv.domain.model.ContinueWatchingCardStyle
import com.fetch.tv.domain.model.ContinueWatchingSortMode
import com.fetch.tv.domain.model.DetailImdbRatingsVisibility
import com.fetch.tv.domain.model.EpisodeOptionsOverlayStyle
import com.fetch.tv.domain.model.HomeImdbRatingsVisibility
import com.fetch.tv.domain.model.THEME_CARD_CORNER_RADIUS
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The profile's Home, row and title-page settings as its synced settings carry them
 * (`layout_settings`, and `trakt_settings` for comments), read as the Android TV's
 * `LayoutPreferenceDataStore` and `TraktSettingsDataStore` read them: each key's
 * [TvSyncDefaults] value while nothing is stored, and an unknown enum name as its default.
 * For the clients that follow the Android TV's settings without editing them all (the Apple TV).
 */
data class SyncedLayoutSettings(
    /** `continue_watching_enabled`: Home shows Continue Watching. */
    val continueWatchingEnabled: Boolean = TvSyncDefaults.LayoutSettings.CONTINUE_WATCHING_ENABLED,
    /** `continue_watching_card_style`: landscape cards (CARD), a poster strip with details beside it (WIDE), or posters. */
    val continueWatchingCardStyle: ContinueWatchingCardStyle =
        ContinueWatchingCardStyle.valueOf(TvSyncDefaults.LayoutSettings.CONTINUE_WATCHING_CARD_STYLE),
    /** `continue_watching_sort_mode`: see [com.fetch.tv.data.history.WatchHistory.continueWatchingRows]. */
    val continueWatchingSortMode: ContinueWatchingSortMode =
        ContinueWatchingSortMode.valueOf(TvSyncDefaults.LayoutSettings.CONTINUE_WATCHING_SORT_MODE),
    /** `use_episode_thumbnails_in_cw`: an episode's still on its Continue Watching card, not the show's art. */
    val episodeThumbnailsInContinueWatching: Boolean = TvSyncDefaults.LayoutSettings.USE_EPISODE_THUMBNAILS_IN_CW,
    /** `blur_continue_watching_next_up`: a Next Up episode's still is blurred. */
    val blurContinueWatchingNextUp: Boolean = TvSyncDefaults.LayoutSettings.BLUR_CONTINUE_WATCHING_NEXT_UP,
    /** `blur_unwatched_episodes`: an unwatched episode's still, title and plot are hidden on the title page. */
    val blurUnwatchedEpisodes: Boolean = TvSyncDefaults.LayoutSettings.BLUR_UNWATCHED_EPISODES,
    /** `hide_unreleased_content`: titles not out yet leave catalog rows, search, Discover and More like this. */
    val hideUnreleasedContent: Boolean = TvSyncDefaults.LayoutSettings.HIDE_UNRELEASED_CONTENT,
    /** `show_full_release_date`: a movie shows its full release date, not only the year. */
    val showFullReleaseDate: Boolean = TvSyncDefaults.LayoutSettings.SHOW_FULL_RELEASE_DATE,
    /** `poster_labels_enabled`: the title and year under each poster. */
    val posterLabels: Boolean = TvSyncDefaults.LayoutSettings.POSTER_LABELS_ENABLED,
    /** `modern_landscape_posters_enabled`: Home's catalog rows use landscape cards. */
    val landscapePosters: Boolean = TvSyncDefaults.LayoutSettings.MODERN_LANDSCAPE_POSTERS_ENABLED,
    /** `always_show_landscape_clearlogo`: a landscape card is always the backdrop with the logo over it. */
    val alwaysShowLandscapeLogo: Boolean = TvSyncDefaults.LayoutSettings.ALWAYS_SHOW_LANDSCAPE_CLEARLOGO,
    /** `catalog_addon_name_enabled`: "from <addon>" under a catalog row's title. */
    val catalogAddonName: Boolean = TvSyncDefaults.LayoutSettings.CATALOG_ADDON_NAME_ENABLED,
    /** `catalog_type_suffix_enabled`: a catalog row's title ends with its type ("Popular - Movies"). */
    val catalogTypeSuffix: Boolean = TvSyncDefaults.LayoutSettings.CATALOG_TYPE_SUFFIX_ENABLED,
    /** `follow_addons_order`: Home's catalog rows keep the addons' order. */
    val followAddonsOrder: Boolean = TvSyncDefaults.LayoutSettings.FOLLOW_ADDONS_ORDER,
    /** `home_imdb_ratings_visibility`: IMDb ratings on Home and the title page's overall rating. */
    val homeRatings: HomeImdbRatingsVisibility =
        HomeImdbRatingsVisibility.valueOf(TvSyncDefaults.LayoutSettings.HOME_IMDB_RATINGS_VISIBILITY),
    /** `detail_imdb_ratings_visibility`: episodes' IMDb ratings; HIDE_ALL reads as HIDE_EPISODES, as on the Android TV. */
    val detailRatings: DetailImdbRatingsVisibility =
        DetailImdbRatingsVisibility.valueOf(TvSyncDefaults.LayoutSettings.DETAIL_IMDB_RATINGS_VISIBILITY),
    /** `custom_poster_url_pattern`, trimmed: a poster service's address with `{imdb_id}`-style placeholders; blank for none. */
    val customPosterUrlPattern: String = TvSyncDefaults.LayoutSettings.CUSTOM_POSTER_URL_PATTERN,
    /** `custom_poster_enabled_screens`: the screens custom posters show on ([CustomPosterScreens]). */
    val customPosterScreens: Set<String> = CustomPosterScreens.ALL,
    /** `episode_options_overlay_style`. */
    val episodeOptionsOverlay: EpisodeOptionsOverlayStyle =
        EpisodeOptionsOverlayStyle.valueOf(TvSyncDefaults.LayoutSettings.EPISODE_OPTIONS_OVERLAY_STYLE),
    /** `prefer_external_meta_addon_detail`: a title page asks every meta addon first, the catalog's own addon after. */
    val preferExternalMetaAddon: Boolean = TvSyncDefaults.LayoutSettings.PREFER_EXTERNAL_META_ADDON_DETAIL,
    /** `show_unaired_next_up` (in `layout_settings`, the copy the Android TV reads): Next Up lists episodes not aired yet. */
    val showUnairedNextUp: Boolean = TvSyncDefaults.LayoutSettings.SHOW_UNAIRED_NEXT_UP,
    /** `trakt_settings.show_meta_comments`: a title page shows Trakt's comments. */
    val showMetaComments: Boolean = TvSyncDefaults.TraktSettings.SHOW_META_COMMENTS,
    /** `poster_card_width_dp`: how wide a poster is, in the Android TV's dp. */
    val posterWidthDp: Int = DEFAULT_POSTER_WIDTH_DP,
    /** `poster_card_corner_radius_dp`; [THEME_CARD_CORNER_RADIUS] until one is picked. */
    val posterCornerRadiusDp: Int = THEME_CARD_CORNER_RADIUS,
    /** `sidebar_discover_shown`: Discover has its entry in the menu. */
    val discoverShown: Boolean = TvSyncDefaults.LayoutSettings.SIDEBAR_DISCOVER_SHOWN,
    /** `sidebar_library_shown`: so has the Library. */
    val libraryShown: Boolean = TvSyncDefaults.LayoutSettings.SIDEBAR_LIBRARY_SHOWN,
) {
    /** The pattern for posters on [screen] ([CustomPosterScreens]), or null when it gets none. */
    fun customPosterPatternFor(screen: String): String? =
        customPosterUrlPattern.takeIf { it.isNotBlank() && screen in customPosterScreens }

    companion object {
        const val LAYOUT = "layout_settings"
        const val TRAKT = "trakt_settings"

        /** The Android TV's `DEFAULT_POSTER_CARD_WIDTH_DP`. */
        const val DEFAULT_POSTER_WIDTH_DP = 126

        /** From a profile's synced settings (`{"features":{...}}`); the defaults for what isn't there. */
        fun of(settings: JsonObject): SyncedLayoutSettings {
            val features = settings["features"] as? JsonObject
            val layout = features?.get(LAYOUT) as? JsonObject
            val trakt = features?.get(TRAKT) as? JsonObject
            fun raw(feature: JsonObject?, key: String) = (feature?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive
            fun flag(key: String, default: Boolean) = raw(layout, key)?.booleanOrNull ?: default
            fun number(key: String): Int? = raw(layout, key)?.takeIf { !it.isString }?.longOrNull?.toInt()
            fun text(key: String): String? = raw(layout, key)?.takeIf { it.isString }?.contentOrNull
            val d = SyncedLayoutSettings()
            return SyncedLayoutSettings(
                continueWatchingEnabled = flag("continue_watching_enabled", d.continueWatchingEnabled),
                continueWatchingCardStyle = enumOr(text("continue_watching_card_style"), d.continueWatchingCardStyle),
                continueWatchingSortMode = enumOr(text("continue_watching_sort_mode"), d.continueWatchingSortMode),
                episodeThumbnailsInContinueWatching = flag("use_episode_thumbnails_in_cw", d.episodeThumbnailsInContinueWatching),
                blurContinueWatchingNextUp = flag("blur_continue_watching_next_up", d.blurContinueWatchingNextUp),
                blurUnwatchedEpisodes = flag("blur_unwatched_episodes", d.blurUnwatchedEpisodes),
                hideUnreleasedContent = flag("hide_unreleased_content", d.hideUnreleasedContent),
                showFullReleaseDate = flag("show_full_release_date", d.showFullReleaseDate),
                posterLabels = flag("poster_labels_enabled", d.posterLabels),
                landscapePosters = flag("modern_landscape_posters_enabled", d.landscapePosters),
                alwaysShowLandscapeLogo = flag("always_show_landscape_clearlogo", d.alwaysShowLandscapeLogo),
                catalogAddonName = flag("catalog_addon_name_enabled", d.catalogAddonName),
                catalogTypeSuffix = flag("catalog_type_suffix_enabled", d.catalogTypeSuffix),
                followAddonsOrder = flag("follow_addons_order", d.followAddonsOrder),
                homeRatings = enumOr(text("home_imdb_ratings_visibility"), d.homeRatings),
                detailRatings = enumOr(text("detail_imdb_ratings_visibility"), d.detailRatings).asEpisodeVisibility(),
                customPosterUrlPattern = text("custom_poster_url_pattern")?.trim() ?: d.customPosterUrlPattern,
                customPosterScreens = CustomPosterScreens.parse(text("custom_poster_enabled_screens")),
                episodeOptionsOverlay = enumOr(text("episode_options_overlay_style"), d.episodeOptionsOverlay),
                preferExternalMetaAddon = flag("prefer_external_meta_addon_detail", d.preferExternalMetaAddon),
                showUnairedNextUp = flag("show_unaired_next_up", d.showUnairedNextUp),
                showMetaComments = raw(trakt, "show_meta_comments")?.booleanOrNull ?: d.showMetaComments,
                posterWidthDp = number("poster_card_width_dp")?.takeIf { it > 0 } ?: d.posterWidthDp,
                posterCornerRadiusDp = number("poster_card_corner_radius_dp") ?: d.posterCornerRadiusDp,
                discoverShown = flag("sidebar_discover_shown", d.discoverShown),
                libraryShown = flag("sidebar_library_shown", d.libraryShown),
            )
        }

        private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
            name?.let { stored -> enumValues<E>().firstOrNull { it.name == stored } } ?: default
    }
}

/**
 * The screens `custom_poster_enabled_screens` names, by the Android TV's keys: stored as the keys
 * joined by commas, "none" (or blank) for none; nothing stored is every screen, as the Android
 * TV's `CustomPosterScreen.fromStorageValue` reads it.
 */
object CustomPosterScreens {
    const val HOME = "home"
    const val CONTINUE_WATCHING = "continue_watching"
    const val COLLECTIONS = "collections"
    const val LIBRARY = "library"
    const val SEARCH = "search"
    const val DETAILS = "details"
    const val TV_RECOMMENDATIONS = "tv_recommendations"

    val ALL: Set<String> = setOf(HOME, CONTINUE_WATCHING, COLLECTIONS, LIBRARY, SEARCH, DETAILS, TV_RECOMMENDATIONS)

    fun parse(raw: String?): Set<String> = when {
        raw == null -> ALL
        raw.isBlank() || raw == "none" -> emptySet()
        else -> raw.split(",").filter { it in ALL }.toSet()
    }
}
