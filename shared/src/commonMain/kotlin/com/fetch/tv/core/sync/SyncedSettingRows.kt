package com.fetch.tv.core.sync

import com.fetch.tv.domain.model.THEME_CARD_CORNER_RADIUS
import com.fetch.tv.core.player.PlayerDisplaySettings
import com.fetch.tv.core.player.SyncedSubtitleStyle
import com.fetch.tv.domain.model.MDBListSettings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * One of the profile's synced settings as a row a client without the Android TV's settings
 * screens can edit (the Apple TV): where it's stored ([feature], [key]), its [TvSyncDefaults]
 * value, and the Android TV's English [title], [subtitle] and option labels, which the client
 * translates. [needs] names a switch in the same feature that must be on for this row to matter
 * (`tmdb_enabled` for TMDB's parts).
 */
sealed class SyncedSettingRow(val feature: String, val key: String, val title: String, val subtitle: String?, val needs: String?) {
    class Toggle(
        feature: String,
        key: String,
        title: String,
        subtitle: String?,
        val default: Boolean,
        needs: String? = null,
        /** As [Choice.turnsOff]. */
        val turnsOff: String? = null
    ) :
        SyncedSettingRow(feature, key, title, subtitle, needs)

    /** A choice stored as a string ([Option.value]), or as an int when [numeric]. */
    class Choice(
        feature: String,
        key: String,
        title: String,
        subtitle: String?,
        val options: List<Option>,
        val default: String,
        val numeric: Boolean = false,
        needs: String? = null,
        /** A key in the same feature cleared with each choice (the Android TV's remembered tracking source). */
        val clears: String? = null,
        /** Stored values read as another option's (an older build's value the TV reads as a current one). */
        val aliases: Map<String, String> = emptyMap(),
        /** What the values are, for the client to word itself: those options have no [Option.label]. */
        val unit: Unit? = null,
        /** The label of a stored value that isn't one of [options] (a colour picked elsewhere). */
        val otherLabel: String? = null,
        /** A switch in the same feature each choice turns off (the system caption style, once the app's own is changed). */
        val turnsOff: String? = null,
        /** A second int key in the same feature written from each [numeric] choice (a card's height, from its width). */
        val linked: Linked? = null
    ) : SyncedSettingRow(feature, key, title, subtitle, needs)

    class Linked(val key: String, val from: (Int) -> Int)

    /** One choice; [value] "" is the setting not stored at all. */
    class Option(val value: String, val label: String = "")

    enum class Unit { LANGUAGE, SECONDS, HOURS, PERCENT }
}

/** A titled group of [SyncedSettingRow]s on a page. */
class SyncedSettingSection(val title: String, val rows: List<SyncedSettingRow>)

/**
 * The pages of synced settings the Apple TV edits, as the Android TV's Layout, Details, TMDB and
 * Playback screens group them, with reads and writes in the format the Android TV stores
 * (`{"features":{"<feature>":{"<key>":{"type":"boolean","value":true}}}}`).
 */
object SyncedSettingRows {
    private const val LAYOUT = "layout_settings"
    private const val TRAILER = "trailer_settings"
    private const val TRAKT = "trakt_settings"
    private const val MDBLIST = "mdblist_settings"
    private const val ANIME_SKIP = "animeskip_settings"
    private const val TMDB = SyncedTmdbSettings.FEATURE
    private const val PLAYER = "player_settings"
    private const val BADGES = "stream_badge_settings"
    private const val SYSTEM_CAPTIONS = "subtitle_use_system_caption_style"
    private val P = TvSyncDefaults.PlayerSettings
    private val L = TvSyncDefaults.LayoutSettings
    private val T = TvSyncDefaults.TmdbSettings

    const val HOME = "home"
    const val DETAILS = "details"
    const val TMDB_PAGE = "tmdb"
    const val MDBLIST_PAGE = "mdblist"
    const val TRACKING_PAGE = "tracking"
    const val ANIME_SKIP_PAGE = "animeskip"
    const val PLAYER_PAGE = "player"
    const val SUBTITLES_PAGE = "subtitles"
    const val STREAMS_PAGE = "streams"

    /** MDBList's rating providers, the `mdblist_show_<provider>` switches, as the Android TV names them. */
    val MDBLIST_PROVIDERS = listOf(
        "imdb" to "IMDb", "trakt" to "Trakt", "tmdb" to "TMDB", "tomatoes" to "Rotten Tomatoes", "audience" to "Audience score",
        "letterboxd" to "Letterboxd", "metacritic" to "Metacritic", "mal" to "MyAnimeList",
    )

    /** Where MDBList's rating order is kept: the providers, comma-separated, first shown first. */
    const val MDBLIST_RATING_ORDER_KEY = "mdblist_rating_order"

    /** TMDB's languages the Android TV offers first, by their own names. */
    private val LANGUAGES = listOf(
        "en" to "English", "es" to "Español", "es-MX" to "Español (México)", "fr" to "Français", "de" to "Deutsch",
        "it" to "Italiano", "pt" to "Português", "pt-BR" to "Português (Brasil)", "nl" to "Nederlands", "pl" to "Polski",
        "ru" to "Русский", "tr" to "Türkçe", "sv" to "Svenska", "da" to "Dansk", "no" to "Norsk", "fi" to "Suomi",
        "cs" to "Čeština", "hu" to "Magyar", "el" to "Ελληνικά", "ro" to "Română", "uk" to "Українська",
        "ar" to "العربية", "he" to "עברית", "hi" to "हिन्दी", "ja" to "日本語", "ko" to "한국어", "zh" to "中文", "zh-TW" to "中文 (台灣)",
    )

    /** The languages the Android TV offers for subtitles (its `AVAILABLE_SUBTITLE_LANGUAGES`), as it stores them. */
    private val SUBTITLE_LANGUAGES = listOf(
        "af", "sq", "am", "ar", "hy", "az", "eu", "be", "bn", "bs", "bg", "my", "ca", "zh", "zh-CN", "zh-TW",
        "hr", "cs", "da", "nl", "en", "et", "tl", "fi", "fr", "gl", "ka", "de", "el", "gu", "he", "hi", "hu",
        "is", "id", "ga", "it", "ja", "kn", "kk", "km", "ko", "lo", "lv", "lt", "mk", "ms", "ml", "mt", "mr",
        "mn", "ne", "no", "pa", "fa", "pl", "pt", "pt-br", "ro", "ru", "sr", "si", "sk", "sl", "es", "es-419",
        "sw", "sv", "ta", "te", "th", "tr", "uk", "ur", "uz", "vi", "cy", "zu"
    )

    fun page(id: String): List<SyncedSettingSection> = when (id) {
        HOME -> home
        DETAILS -> details
        TMDB_PAGE -> tmdb
        MDBLIST_PAGE -> mdbList
        TRACKING_PAGE -> tracking
        ANIME_SKIP_PAGE -> animeSkip
        PLAYER_PAGE -> player
        SUBTITLES_PAGE -> subtitles
        STREAMS_PAGE -> streams
        else -> emptyList()
    }

    /**
     * What Essential mode keeps of a page (docs/essential-mode.md, and the Android TV's Essential
     * pages): the basics by key, in the page's order; nothing for a page it hides.
     */
    fun essentialPage(id: String): List<SyncedSettingSection> {
        val keys = when (id) {
            HOME -> setOf("continue_watching_enabled", "continue_watching_sort_mode", "modern_landscape_posters_enabled",
                "hide_unreleased_content", "trailer_enabled")
            TMDB_PAGE -> setOf("tmdb_enabled")
            MDBLIST_PAGE -> setOf("mdblist_enabled")
            SUBTITLES_PAGE -> setOf("subtitle_mode", "subtitle_preferred_language", "subtitle_use_forced_subtitles")
            else -> return emptyList()
        }
        // The Android TV has the trailers' switch on Layout, which here is on Details.
        val sections = if (id == HOME) home + details else page(id)
        return sections.map { section -> SyncedSettingSection(section.title, section.rows.filter { it.key in keys }) }
            .filter { it.rows.isNotEmpty() }
    }

    private val home = listOf(
        SyncedSettingSection("Continue Watching", listOf(
            SyncedSettingRow.Toggle(LAYOUT, "continue_watching_enabled", "Show Continue Watching",
                "Show the Continue Watching row on the home screen.", L.CONTINUE_WATCHING_ENABLED),
            SyncedSettingRow.Choice(LAYOUT, "continue_watching_card_style", "Card style", null, listOf(
                SyncedSettingRow.Option("CARD", "Card"), SyncedSettingRow.Option("WIDE", "Wide"), SyncedSettingRow.Option("POSTER", "Poster")
            ), L.CONTINUE_WATCHING_CARD_STYLE),
            SyncedSettingRow.Choice(LAYOUT, "continue_watching_sort_mode", "Sort order", "How Continue Watching items are arranged", listOf(
                SyncedSettingRow.Option("DEFAULT", "Default"),
                SyncedSettingRow.Option("STREAMING_STYLE", "Streaming style"),
                SyncedSettingRow.Option("SPLIT_UPCOMING", "Separate upcoming row")
            ), L.CONTINUE_WATCHING_SORT_MODE),
            SyncedSettingRow.Toggle(LAYOUT, "use_episode_thumbnails_in_cw", "Use episode thumbnails in Continue Watching",
                "Use episode thumbnails as default image. When disabled, uses backdrop.", L.USE_EPISODE_THUMBNAILS_IN_CW),
            SyncedSettingRow.Toggle(LAYOUT, "blur_continue_watching_next_up", "Blur unwatched in Continue Watching",
                "Blur unwatched episode thumbnails in Continue Watching to avoid spoilers.", L.BLUR_CONTINUE_WATCHING_NEXT_UP),
            SyncedSettingRow.Toggle(LAYOUT, "next_up_from_furthest_episode", "Up Next from furthest episode",
                "Show next episode based on the furthest watched episode. Disable for rewatches to use the most recently watched episode instead.",
                L.NEXT_UP_FROM_FURTHEST_EPISODE),
            SyncedSettingRow.Toggle(LAYOUT, "show_unaired_next_up", "Show unaired Next Up episodes",
                "Include upcoming episodes in Continue Watching before they air.", L.SHOW_UNAIRED_NEXT_UP),
        )),
        SyncedSettingSection("Home", listOf(
            SyncedSettingRow.Toggle(LAYOUT, "hero_section_enabled", "Show hero",
                "Show the large featured title at the top of Home.", L.HERO_SECTION_ENABLED),
            SyncedSettingRow.Toggle(LAYOUT, "modern_hero_full_screen_backdrop", "Fullscreen hero backdrop",
                "Expand the hero backdrop to fill the entire screen.", L.MODERN_HERO_FULL_SCREEN_BACKDROP, needs = "hero_section_enabled"),
            SyncedSettingRow.Toggle(LAYOUT, "modern_landscape_posters_enabled", "Landscape poster mode",
                "Use landscape cards everywhere.", L.MODERN_LANDSCAPE_POSTERS_ENABLED),
            SyncedSettingRow.Toggle(LAYOUT, "always_show_landscape_clearlogo", "Always Backdrop with Logo for Landscape Posters",
                "Ignore landscape poster from addon and use backdrop with clearlogo overlay instead.", L.ALWAYS_SHOW_LANDSCAPE_CLEARLOGO),
            SyncedSettingRow.Toggle(LAYOUT, "poster_labels_enabled", "Show poster labels",
                "Show titles under posters in rows, grid, and see-all.", L.POSTER_LABELS_ENABLED),
            SyncedSettingRow.Toggle(LAYOUT, "catalog_addon_name_enabled", "Show addon name",
                "Show source name under catalog titles.", L.CATALOG_ADDON_NAME_ENABLED),
            SyncedSettingRow.Toggle(LAYOUT, "catalog_type_suffix_enabled", "Show catalog type",
                "Show type suffix next to catalog name (Movie/Series).", L.CATALOG_TYPE_SUFFIX_ENABLED),
            SyncedSettingRow.Toggle(LAYOUT, "follow_addons_order", "Follow addons order",
                "Catalogs follow addon manifest order. Folder rows can still be moved between addons.", L.FOLLOW_ADDONS_ORDER),
            SyncedSettingRow.Toggle(LAYOUT, "hide_unreleased_content", "Hide unreleased content",
                "Hide movies and shows that haven’t been released yet.", L.HIDE_UNRELEASED_CONTENT),
            SyncedSettingRow.Choice(LAYOUT, "home_imdb_ratings_visibility", "Overall ratings", null, listOf(
                SyncedSettingRow.Option("SHOW_ALL", "Show"), SyncedSettingRow.Option("HIDE_ALL", "Hide")
            ), L.HOME_IMDB_RATINGS_VISIBILITY),
            SyncedSettingRow.Toggle(LAYOUT, "focused_poster_backdrop_trailer_enabled", "Auto-play trailer",
                "Play trailer preview for focused content when available.", L.FOCUSED_POSTER_BACKDROP_TRAILER_ENABLED),
            SyncedSettingRow.Toggle(LAYOUT, "focused_poster_backdrop_trailer_muted", "Play trailer muted",
                "Mute trailer audio during the auto-play preview.", L.FOCUSED_POSTER_BACKDROP_TRAILER_MUTED,
                needs = "focused_poster_backdrop_trailer_enabled"),
            SyncedSettingRow.Choice(LAYOUT, "focused_poster_backdrop_trailer_playback_target", "Where the preview plays", null, listOf(
                SyncedSettingRow.Option("HERO_MEDIA", "In the hero"), SyncedSettingRow.Option("EXPANDED_CARD", "In the expanded card")
            ), L.FOCUSED_POSTER_BACKDROP_TRAILER_PLAYBACK_TARGET, needs = "focused_poster_backdrop_trailer_enabled"),
            SyncedSettingRow.Toggle(LAYOUT, "trailer_crop_to_fill", "Crop trailers to fill",
                "Zoom background trailers on Home and details pages so they fill the frame. Turn off to see the whole picture with black bars.",
                L.TRAILER_CROP_TO_FILL),
        )),
        SyncedSettingSection("Poster card", listOf(
            SyncedSettingRow.Choice(LAYOUT, "poster_card_width_dp", "Width", null, listOf(
                SyncedSettingRow.Option("104", "Compact"), SyncedSettingRow.Option("112", "Dense"),
                SyncedSettingRow.Option("120", "Standard"), SyncedSettingRow.Option("126", "Balanced"),
                SyncedSettingRow.Option("134", "Comfort"), SyncedSettingRow.Option("140", "Large")
            ), SyncedLayoutSettings.DEFAULT_POSTER_WIDTH_DP.toString(), numeric = true, otherLabel = "Custom",
                linked = SyncedSettingRow.Linked("poster_card_height_dp") { (it * 3 + 1) / 2 }),
            SyncedSettingRow.Choice(LAYOUT, "poster_card_corner_radius_dp", "Corner radius", null, listOf(
                SyncedSettingRow.Option(THEME_CARD_CORNER_RADIUS.toString(), "Theme"),
                SyncedSettingRow.Option("0", "Sharp"), SyncedSettingRow.Option("4", "Subtle"), SyncedSettingRow.Option("8", "Classic"),
                SyncedSettingRow.Option("12", "Rounded"), SyncedSettingRow.Option("16", "Pill")
            ), THEME_CARD_CORNER_RADIUS.toString(), numeric = true, otherLabel = "Custom"),
        )),
        // The Android TV's sidebar entries; the Apple TV's tabs.
        SyncedSettingSection("Tab bar", listOf(
            SyncedSettingRow.Toggle(LAYOUT, "sidebar_discover_shown", "Discover", "Show its tab at the top of the screen.", L.SIDEBAR_DISCOVER_SHOWN),
            SyncedSettingRow.Toggle(LAYOUT, "sidebar_library_shown", "Library", "Show its tab at the top of the screen.", L.SIDEBAR_LIBRARY_SHOWN),
        )),
    )

    private val details = listOf(
        SyncedSettingSection("Episodes", listOf(
            SyncedSettingRow.Toggle(LAYOUT, "random_episode_enabled", "Shuffle",
                "Shuffle episodes from any series. Turning this off pauses shuffle.", L.RANDOM_EPISODE_ENABLED),
            SyncedSettingRow.Toggle(LAYOUT, "blur_unwatched_episodes", "Blur unwatched episodes",
                "Blur thumbnails and hide titles and overviews of episodes until watched, to avoid spoilers.", L.BLUR_UNWATCHED_EPISODES),
            // HIDE_ALL, which older builds stored, reads as HIDE_EPISODES ("Hide"), as on the Android TV.
            SyncedSettingRow.Choice(LAYOUT, "detail_imdb_ratings_visibility", "Episode ratings", "Choose which episode ratings are visible.", listOf(
                SyncedSettingRow.Option("SHOW_ALL", "Show"),
                SyncedSettingRow.Option("HIDE_EPISODES", "Hide"),
                SyncedSettingRow.Option("HIDE_UNWATCHED_EPISODES", "Hide unwatched"),
            ), L.DETAIL_IMDB_RATINGS_VISIBILITY, aliases = mapOf("HIDE_ALL" to "HIDE_EPISODES")),
        )),
        SyncedSettingSection("Trailers", listOf(
            SyncedSettingRow.Toggle(TRAILER, "trailer_enabled", "Auto-play trailers",
                "Automatically play trailers on detail and post-play screens", TvSyncDefaults.TrailerSettings.TRAILER_ENABLED),
            SyncedSettingRow.Choice(TRAILER, "trailer_delay_seconds", "Trailer delay", null,
                listOf(3, 5, 7, 10, 15).map { SyncedSettingRow.Option(it.toString(), "$it s") },
                TvSyncDefaults.TrailerSettings.TRAILER_DELAY_SECONDS.toString(), numeric = true, needs = "trailer_enabled"),
            SyncedSettingRow.Toggle(TRAILER, "trailer_play_in_background", "Play in background",
                "Play the trailer in place of the backdrop while the page stays visible.", TvSyncDefaults.TrailerSettings.TRAILER_PLAY_IN_BACKGROUND,
                needs = "trailer_enabled"),
            SyncedSettingRow.Toggle(TRAILER, "trailer_pause_on_scroll", "Pause when scrolling",
                "Pause the trailer when you scroll down and resume it when you return to the top.", TvSyncDefaults.TrailerSettings.TRAILER_PAUSE_ON_SCROLL,
                needs = "trailer_enabled"),
            SyncedSettingRow.Toggle(LAYOUT, "detail_page_trailer_button_enabled", "Show trailer button",
                "Show trailer button on detail page (only when trailer is available).", L.DETAIL_PAGE_TRAILER_BUTTON_ENABLED),
        )),
        SyncedSettingSection("Metadata", listOf(
            SyncedSettingRow.Toggle(LAYOUT, "prefer_external_meta_addon_detail", "Prefer meta from external addon",
                "Use metadata from external addon instead of catalog addon.", L.PREFER_EXTERNAL_META_ADDON_DETAIL),
            SyncedSettingRow.Toggle(LAYOUT, "show_full_release_date", "Show full release date",
                "For movies, show full release date instead of year only.", L.SHOW_FULL_RELEASE_DATE),
            SyncedSettingRow.Toggle(TRAKT, "show_meta_comments", "Comments",
                "Show Trakt reviews on metadata pages", TvSyncDefaults.TraktSettings.SHOW_META_COMMENTS),
        )),
    )

    private val tmdb = listOf(
        SyncedSettingSection("TMDB enrichment", listOf(
            SyncedSettingRow.Toggle(TMDB, "tmdb_enabled", "Enable TMDB enrichment",
                "Use TMDB as a metadata source to enhance addon data", T.TMDB_ENABLED),
            SyncedSettingRow.Choice(TMDB, "tmdb_language", "Language", "TMDB metadata language for title, logo, and enabled fields",
                LANGUAGES.map { (code, name) -> SyncedSettingRow.Option(code, name) }, T.TMDB_LANGUAGE, needs = "tmdb_enabled"),
            SyncedSettingRow.Toggle(TMDB, "tmdb_modern_home_enabled", "Enable on modern Home",
                "Also apply TMDB enrichment to Modern Home hero and focused cards", T.TMDB_MODERN_HOME_ENABLED, needs = "tmdb_enabled"),
            SyncedSettingRow.Toggle(TMDB, "tmdb_enrich_continue_watching", "Enrich Continue Watching",
                "Apply TMDB enrichment to Continue Watching items", T.TMDB_ENRICH_CONTINUE_WATCHING, needs = "tmdb_enabled"),
        )),
        SyncedSettingSection("Choose which metadata fields should come from TMDB", listOf(
            tmdbPart("tmdb_use_artwork", "Artwork", "Logo and backdrop images from TMDB", T.TMDB_USE_ARTWORK),
            tmdbPart("tmdb_use_basic_info", "Basic info", "Description, genres, and rating from TMDB", T.TMDB_USE_BASIC_INFO),
            tmdbPart("tmdb_use_details", "Details", "Runtime, status, country, and language from TMDB", T.TMDB_USE_DETAILS),
            tmdbPart("tmdb_use_credits", "Credits", "Cast with photos, director, and writer from TMDB", T.TMDB_USE_CREDITS),
            tmdbPart("tmdb_use_productions", "Productions", "Production companies from TMDB", T.TMDB_USE_PRODUCTIONS),
            tmdbPart("tmdb_use_networks", "Networks", "Networks with logos from TMDB", T.TMDB_USE_NETWORKS),
            tmdbPart("tmdb_use_episodes", "Episodes", "Episode titles, overviews, thumbnails, and runtime from TMDB", T.TMDB_USE_EPISODES),
            // Trailers are looked up with TMDB metadata off too, so this doesn't need it (#1730).
            SyncedSettingRow.Toggle(TMDB, "tmdb_use_trailers", "Trailers",
                "Trailer candidates from TMDB videos for the detail trailer section", T.TMDB_USE_TRAILERS),
            tmdbPart("tmdb_use_more_like_this", "More Like This", "TMDB recommendations on Home, detail and post-play screens", T.TMDB_USE_MORE_LIKE_THIS),
            tmdbPart("tmdb_use_collections", "Collections", "TMDB movie collections in release order", T.TMDB_USE_COLLECTIONS),
        )),
    )

    private val M = TvSyncDefaults.MdblistSettings

    private val mdbList = listOf(
        SyncedSettingSection("MDBList ratings", listOf(
            SyncedSettingRow.Toggle(MDBLIST, "mdblist_enabled", "Enable MDBList ratings",
                "Fetch ratings from external providers in metadata detail screen", M.MDBLIST_ENABLED),
            SyncedSettingRow.Toggle(MDBLIST, "mdblist_show_on_hero", "Use ratings on hero",
                "Show MDBList ratings in the Home hero", M.MDBLIST_SHOW_ON_HERO, needs = "mdblist_enabled"),
        )),
        // In the default order; the kit lists them in the profile's (mdblist_rating_order).
        SyncedSettingSection("Ratings",
            MDBLIST_PROVIDERS.map { (provider, name) ->
                SyncedSettingRow.Toggle(MDBLIST, "mdblist_show_$provider", name, null, mdbListDefault(provider), needs = "mdblist_enabled")
            }),
    )

    private fun mdbListDefault(provider: String): Boolean = when (provider) {
        "trakt" -> M.MDBLIST_SHOW_TRAKT
        "imdb" -> M.MDBLIST_SHOW_IMDB
        "tmdb" -> M.MDBLIST_SHOW_TMDB
        "letterboxd" -> M.MDBLIST_SHOW_LETTERBOXD
        "tomatoes" -> M.MDBLIST_SHOW_TOMATOES
        "audience" -> M.MDBLIST_SHOW_AUDIENCE
        "metacritic" -> M.MDBLIST_SHOW_METACRITIC
        else -> M.MDBLIST_SHOW_MAL
    }

    /**
     * Settings › Tracking's choices, as the Android TV stores them in `trakt_settings`. Choosing a
     * watch progress or library source clears the source the Android TV remembered for a
     * disconnected service (its `TrackingSourceController.select…`), so it isn't put back later.
     */
    private val tracking = listOf(
        SyncedSettingSection("Sources", listOf(
            SyncedSettingRow.Choice(TRAKT, "watch_progress_source", "Watch progress",
                "Choose which progress source powers resume and continue watching", listOf(
                    SyncedSettingRow.Option("TRAKT", "Trakt"), SyncedSettingRow.Option("SIMKL", "Simkl"),
                    SyncedSettingRow.Option("MDBLIST", "MDBList"), SyncedSettingRow.Option("FETCH_WEBSITE", "Fetch website"),
                ), "TRAKT", clears = "remembered_watch_progress_source"),
            SyncedSettingRow.Choice(TRAKT, "library_source_mode", "Library source",
                "Choose which source Fetch reads for your Library", listOf(
                    SyncedSettingRow.Option("LOCAL", "Fetch Library"), SyncedSettingRow.Option("TRAKT", "Trakt"),
                    SyncedSettingRow.Option("SIMKL", "Simkl"), SyncedSettingRow.Option("MDBLIST", "MDBList"),
                    SyncedSettingRow.Option("FETCH_WEBSITE", "Fetch website"),
                ), "TRAKT", clears = "remembered_library_source_mode"),
            SyncedSettingRow.Choice(TRAKT, "more_like_this_source", "More Like This source",
                "Choose where recommendations come from on detail and post-play screens", listOf(
                    SyncedSettingRow.Option("TRAKT", "Trakt"), SyncedSettingRow.Option("TMDB", "TMDB"), SyncedSettingRow.Option("SIMKL", "Simkl"),
                ), "TRAKT"),
        )),
        SyncedSettingSection("Trakt features", listOf(
            SyncedSettingRow.Choice(TRAKT, "continue_watching_days_cap", "Continue Watching window",
                "How far back Trakt progress reaches in Continue Watching and the TV launcher row",
                listOf(14, 30, 60, 90, 180, 365).map { SyncedSettingRow.Option(it.toString(), "$it days") } +
                    SyncedSettingRow.Option("0", "All history"),
                TvSyncDefaults.TraktSettings.CONTINUE_WATCHING_DAYS_CAP.toString(), numeric = true),
        )),
        SyncedSettingSection("Simkl features", listOf(
            SyncedSettingRow.Choice(TRAKT, "simkl_anime_id_preference", "Anime ID preference",
                "Controls how anime series are identified. Choosing MAL or Kitsu gives each season its own entry instead of grouping under one IMDB ID.",
                listOf(
                    SyncedSettingRow.Option("IMDB", "Prefer IMDB"), SyncedSettingRow.Option("MAL", "Prefer MyAnimeList"),
                    SyncedSettingRow.Option("KITSU", "Prefer Kitsu"), SyncedSettingRow.Option("TVDB", "Prefer TVDB"),
                ), "IMDB"),
        )),
    )

    private val animeSkip = listOf(
        SyncedSettingSection("Anime Skip", listOf(
            SyncedSettingRow.Toggle(ANIME_SKIP, "animeskip_enabled", "Enable Anime Skip",
                "Fetch skip timestamps from anime-skip.com", TvSyncDefaults.AnimeskipSettings.ANIMESKIP_ENABLED),
        )),
    )

    private fun units(values: Iterable<Int>) = values.map { SyncedSettingRow.Option(it.toString()) }

    /** An ARGB colour as the Android TV stores it, a signed int. */
    private fun colour(argb: Long, label: String) = SyncedSettingRow.Option(argb.toInt().toString(), label)

    private val TEXT_COLOURS = listOf(
        colour(0xFFFFFFFF, "White"), colour(0xFFD9D9D9, "Light gray"), colour(0xFFFFFF00, "Yellow"), colour(0xFF00FFFF, "Cyan"),
        colour(0xFF00FF00, "Green"), colour(0xFFFF00FF, "Magenta"), colour(0xFFFF6B6B, "Red"), colour(0xFFFFA500, "Orange")
    )

    /** The Apple TV player's own yellow (its Subtitles panel). */
    private val YELLOWS = mapOf(0xFFFFE14D.toInt().toString() to 0xFFFFFF00.toInt().toString())

    /** What the player shows over the video, in the Android TV's order (Playback › Player interface and Video). */
    private val player = listOf(
        SyncedSettingSection("Player interface", listOf(
            SyncedSettingRow.Toggle(PLAYER, "loading_overlay_enabled", "Loading overlay",
                "Show loading screen until first video frame appears.", P.LOADING_OVERLAY_ENABLED),
            SyncedSettingRow.Toggle(PLAYER, "show_player_loading_status", "Show loading status",
                "Display step-by-step progress while the player is initializing.", P.SHOW_PLAYER_LOADING_STATUS, needs = "loading_overlay_enabled"),
            SyncedSettingRow.Toggle(PLAYER, "pause_overlay_enabled", "Pause overlay", null, P.PAUSE_OVERLAY_ENABLED),
            SyncedSettingRow.Choice(PLAYER, "pause_overlay_delay_seconds", "Show the pause screen after",
                "How long playback stays paused before the pause screen appears.",
                units(PlayerDisplaySettings.PAUSE_OVERLAY_DELAYS), PlayerDisplaySettings.DEFAULT_PAUSE_OVERLAY_DELAY_SECONDS.toString(),
                numeric = true, needs = "pause_overlay_enabled", unit = SyncedSettingRow.Unit.SECONDS),
            SyncedSettingRow.Toggle(PLAYER, "osd_clock_enabled", "OSD clock",
                "Show current time and end time while controls are visible.", P.OSD_CLOCK_ENABLED),
            SyncedSettingRow.Toggle(PLAYER, "show_time_remaining", "Show time remaining", null, P.SHOW_TIME_REMAINING),
            SyncedSettingRow.Toggle(PLAYER, "seek_thumbnails_enabled", "Seek thumbnails", null, P.SEEK_THUMBNAILS_ENABLED),
            SyncedSettingRow.Toggle(PLAYER, "parental_guide_enabled", "Content warnings",
                "Show content warnings when playback starts. Sends each title's IMDb ID to api.tiffara.com to look them up.",
                P.PARENTAL_GUIDE_ENABLED),
        )),
        SyncedSettingSection("Playback", listOf(
            SyncedSettingRow.Choice(PLAYER, "adaptive_video_max_height", "Streaming quality limit", null, listOf(
                SyncedSettingRow.Option("0", "No limit"), SyncedSettingRow.Option("2160", "2160p"), SyncedSettingRow.Option("1080", "1080p"),
                SyncedSettingRow.Option("720", "720p"), SyncedSettingRow.Option("480", "480p")
            ), P.ADAPTIVE_VIDEO_MAX_HEIGHT.toString(), numeric = true),
            SyncedSettingRow.Toggle(PLAYER, "skip_silence", "Skip silence",
                "Skip silent portions of audio during playback", P.SKIP_SILENCE),
        )),
    )

    /**
     * Subtitles, as the Android TV's page has them. The caption style of the system isn't read
     * here, so changing the app's own style stops the profile's Android TVs following theirs, as
     * the player's Subtitles panel does ([com.fetch.tv.core.player.SyncedPlayerDisplay.withSubtitleStyle]).
     */
    private val subtitles = listOf(
        SyncedSettingSection("Languages", listOf(
            SyncedSettingRow.Choice(PLAYER, "subtitle_mode", "Show subtitles", null, listOf(
                    SyncedSettingRow.Option("AUTO", "Auto"), SyncedSettingRow.Option("OFF", "Off"), SyncedSettingRow.Option("ON", "On")
                ), "AUTO"),
            SyncedSettingRow.Choice(PLAYER, "subtitle_preferred_language", "Preferred language", null,
                listOf(SyncedSettingRow.Option("device", "System default"), SyncedSettingRow.Option("none", "None")) +
                    SUBTITLE_LANGUAGES.map { SyncedSettingRow.Option(it) },
                "device", aliases = mapOf("forced" to "device"), unit = SyncedSettingRow.Unit.LANGUAGE),
            SyncedSettingRow.Choice(PLAYER, "subtitle_secondary_language", "Secondary preferred language", null,
                listOf(SyncedSettingRow.Option("", "Not set")) + SUBTITLE_LANGUAGES.map { SyncedSettingRow.Option(it) },
                "", aliases = mapOf("forced" to "", "none" to ""), unit = SyncedSettingRow.Unit.LANGUAGE),
            SyncedSettingRow.Toggle(PLAYER, "subtitle_use_forced_subtitles", "Use forced subtitles",
                "Prefer forced subtitles when audio matches subtitle language; if unavailable, select nothing", P.SUBTITLE_USE_FORCED_SUBTITLES),
            SyncedSettingRow.Toggle(PLAYER, "subtitle_show_only_preferred_languages", "Show only preferred languages",
                "Hide all other subtitles languages from selection list", P.SUBTITLE_SHOW_ONLY_PREFERRED_LANGUAGES),
            SyncedSettingRow.Toggle(PLAYER, "subtitle_strip_sdh", "Strip SDH subtitles",
                "Hide sound descriptions and speaker labels from text subtitles", P.SUBTITLE_STRIP_SDH),
        )),
        SyncedSettingSection("Style", listOf(
            SyncedSettingRow.Choice(PLAYER, "subtitle_size", "Size", null,
                units(SyncedSubtitleStyle.MIN_SIZE..SyncedSubtitleStyle.MAX_SIZE step 10), P.SUBTITLE_SIZE.toString(),
                numeric = true, unit = SyncedSettingRow.Unit.PERCENT, turnsOff = SYSTEM_CAPTIONS),
            SyncedSettingRow.Choice(PLAYER, "subtitle_vertical_offset", "Vertical offset", null,
                units(SyncedSubtitleStyle.MIN_VERTICAL_OFFSET..SyncedSubtitleStyle.MAX_VERTICAL_OFFSET step 5), P.SUBTITLE_VERTICAL_OFFSET.toString(),
                numeric = true, unit = SyncedSettingRow.Unit.PERCENT),
            SyncedSettingRow.Toggle(PLAYER, "subtitle_bold", "Bold", "Use bold font weight for subtitles", P.SUBTITLE_BOLD, turnsOff = SYSTEM_CAPTIONS),
            SyncedSettingRow.Choice(PLAYER, "subtitle_text_color", "Text color", null, TEXT_COLOURS, SyncedSubtitleStyle.WHITE.toString(),
                numeric = true, aliases = YELLOWS, otherLabel = "Custom", turnsOff = SYSTEM_CAPTIONS),
            SyncedSettingRow.Choice(PLAYER, "subtitle_background_color", "Background color", null, listOf(
                colour(0x00000000, "None"), colour(0xB3000000, "Dark box"), colour(0xFF000000, "Black")
            ), SyncedSubtitleStyle.TRANSPARENT.toString(), numeric = true, otherLabel = "Custom", turnsOff = SYSTEM_CAPTIONS),
            SyncedSettingRow.Toggle(PLAYER, "subtitle_outline_enabled", "Outline",
                "Add outline around subtitle text for better visibility", P.SUBTITLE_OUTLINE_ENABLED, turnsOff = SYSTEM_CAPTIONS),
            SyncedSettingRow.Choice(PLAYER, "subtitle_outline_color", "Outline color", null, listOf(
                colour(0xFF000000, "Black"), colour(0xFFFFFFFF, "White")
            ), SyncedSubtitleStyle.BLACK.toString(), numeric = true, needs = "subtitle_outline_enabled", otherLabel = "Custom", turnsOff = SYSTEM_CAPTIONS),
        )),
        SyncedSettingSection("HDR", listOf(
            SyncedSettingRow.Toggle(PLAYER, "subtitle_hdr_style_enabled", "Separate HDR / Dolby Vision style",
                "Use a different text color and a dimmer brightness for subtitles on HDR and Dolby Vision video", P.SUBTITLE_HDR_STYLE_ENABLED),
            SyncedSettingRow.Choice(PLAYER, "subtitle_hdr_text_color", "HDR text color", null, TEXT_COLOURS, SyncedSubtitleStyle.WHITE.toString(),
                numeric = true, needs = "subtitle_hdr_style_enabled", aliases = YELLOWS, otherLabel = "Custom"),
            SyncedSettingRow.Choice(PLAYER, "subtitle_hdr_brightness", "HDR subtitle brightness", null,
                units(0..100 step 5), P.SUBTITLE_HDR_BRIGHTNESS.toString(),
                numeric = true, needs = "subtitle_hdr_style_enabled", unit = SyncedSettingRow.Unit.PERCENT),
        )),
    )

    /** How streams are reused and followed, and how the source list shows them. */
    private val streams = listOf(
        SyncedSettingSection("Sources", listOf(
            SyncedSettingRow.Toggle(PLAYER, "stream_auto_play_next_source_on_failure", "Try the next stream when one fails",
                null, P.STREAM_AUTO_PLAY_NEXT_SOURCE_ON_FAILURE),
            SyncedSettingRow.Toggle(PLAYER, "stream_reuse_last_link_enabled", "Reuse last link",
                "Auto-play your last working stream for this same movie/episode when cache is still valid", P.STREAM_REUSE_LAST_LINK_ENABLED),
            SyncedSettingRow.Choice(PLAYER, "stream_reuse_last_link_cache_hours", "Last link cache duration", null,
                units(listOf(1, 2, 3, 6, 12, 24, 48, 72, 168)), P.STREAM_REUSE_LAST_LINK_CACHE_HOURS.toString(),
                numeric = true, needs = "stream_reuse_last_link_enabled", unit = SyncedSettingRow.Unit.HOURS),
        )),
        SyncedSettingSection("Up Next", listOf(
            SyncedSettingRow.Toggle(PLAYER, "preload_next_episode_sources", "Preload next episode sources",
                "Start searching for sources in the background before the next episode button appears.", P.PRELOAD_NEXT_EPISODE_SOURCES),
            SyncedSettingRow.Toggle(PLAYER, "stream_auto_play_prefer_bingegroup_next_episode", "Prefer binge group (next episode)",
                "Try the same source profile first (same addon/quality group) before normal auto-play rules.",
                P.STREAM_AUTO_PLAY_PREFER_BINGEGROUP_NEXT_EPISODE),
            SyncedSettingRow.Toggle(PLAYER, "stream_auto_play_next_episode_fallback_enabled", "Fallback when binge group fails",
                "Auto-select first available stream if binge group is not found. When off, shows the stream picker instead.",
                P.STREAM_AUTO_PLAY_NEXT_EPISODE_FALLBACK_ENABLED, needs = "stream_auto_play_prefer_bingegroup_next_episode"),
            SyncedSettingRow.Toggle(PLAYER, "stream_auto_play_reuse_binge_group", "Reuse binge group",
                "Remember and reuse the last binge group across sessions (Continue Watching, Details, etc.).", P.STREAM_AUTO_PLAY_REUSE_BINGE_GROUP),
        )),
        SyncedSettingSection("Stream badges", listOf(
            SyncedSettingRow.Toggle(BADGES, "show_file_size_badges", "Size badges",
                "Show file size badges in stream results and player source panels.", TvSyncDefaults.StreamBadgeSettings.SHOW_FILE_SIZE_BADGES),
            SyncedSettingRow.Toggle(BADGES, "show_addon_logo", "Addon logo",
                "Show addon logo and name next to stream sources.", TvSyncDefaults.StreamBadgeSettings.SHOW_ADDON_LOGO),
            SyncedSettingRow.Choice(BADGES, "stream_badge_placement", "Badge position",
                "Choose whether Fusion and size badges appear above or below stream cards.", listOf(
                    SyncedSettingRow.Option("TOP", "Top"), SyncedSettingRow.Option("BOTTOM", "Bottom")
                ), "BOTTOM"),
        )),
    )

    private fun tmdbPart(key: String, title: String, subtitle: String, default: Boolean) =
        SyncedSettingRow.Toggle(TMDB, key, title, subtitle, default, needs = "tmdb_enabled")

    // --- Reads and writes ---

    private fun raw(settings: JsonObject, feature: String, key: String): JsonPrimitive? =
        (((settings["features"] as? JsonObject)?.get(feature) as? JsonObject)?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive

    fun isOn(settings: JsonObject, row: SyncedSettingRow.Toggle): Boolean = raw(settings, row.feature, row.key)?.booleanOrNull ?: row.default

    /**
     * The stored choice, the default while nothing is stored. A value another app stored that
     * isn't among [SyncedSettingRow.Choice.options] (a language its longer list has) is kept:
     * [options] lists it too.
     */
    fun choice(settings: JsonObject, row: SyncedSettingRow.Choice): String {
        val stored = raw(settings, row.feature, row.key)?.let { if (row.numeric) it.longOrNull?.toInt()?.toString() else it.takeIf { p -> p.isString }?.contentOrNull }
        val value = stored?.trim()?.takeIf { it.isNotEmpty() } ?: row.default
        return row.aliases[value] ?: value
    }

    /** [row]'s options, with the stored choice added (by its own value) when it isn't one of them. */
    fun options(settings: JsonObject, row: SyncedSettingRow.Choice): List<SyncedSettingRow.Option> {
        val current = choice(settings, row)
        return if (row.options.any { it.value == current }) row.options else row.options + SyncedSettingRow.Option(current, if (row.unit != null) "" else row.otherLabel ?: current)
    }

    /** Whether the switch [row] needs is on (always, for a row that needs none). */
    fun available(settings: JsonObject, row: SyncedSettingRow, rows: List<SyncedSettingRow>): Boolean {
        val needed = row.needs ?: return true
        val toggle = rows.filterIsInstance<SyncedSettingRow.Toggle>().firstOrNull { it.feature == row.feature && it.key == needed } ?: return true
        return isOn(settings, toggle)
    }

    fun withToggle(settings: JsonObject, row: SyncedSettingRow.Toggle, on: Boolean): JsonObject =
        turnedOff(with(settings, row.feature, row.key, buildJsonObject { put("type", "boolean"); put("value", on) }), row.feature, row.turnsOff)

    private fun turnedOff(settings: JsonObject, feature: String, key: String?): JsonObject =
        if (key == null) settings else with(settings, feature, key, buildJsonObject { put("type", "boolean"); put("value", false) })

    fun withChoice(settings: JsonObject, row: SyncedSettingRow.Choice, value: String): JsonObject {
        if (value.isEmpty() && row.options.any { it.value.isEmpty() }) return without(settings, row.feature, row.key)
        if (value.isBlank() || (row.numeric && value.toIntOrNull() == null)) return settings
        val entry = if (row.numeric) buildJsonObject { put("type", "int"); put("value", value.toInt()) }
        else buildJsonObject { put("type", "string"); put("value", value) }
        val written = with(settings, row.feature, row.key, entry)
        val whole = row.linked?.let { linked ->
            with(written, row.feature, linked.key, buildJsonObject { put("type", "int"); put("value", linked.from(value.toInt())) })
        } ?: written
        val chosen = turnedOff(whole, row.feature, row.turnsOff)
        return row.clears?.let { without(chosen, row.feature, it) } ?: chosen
    }

    /** [settings] with one key of one feature removed. */
    private fun without(settings: JsonObject, feature: String, key: String): JsonObject {
        val features = settings["features"] as? JsonObject ?: return settings
        val current = features[feature] as? JsonObject ?: return settings
        if (key !in current) return settings
        return JsonObject(settings + ("features" to JsonObject(features + (feature to JsonObject(current - key)))))
    }

    /** The order MDBList's ratings show in: the stored one, then any provider it leaves out, as the Android TV reads it. */
    fun mdbListRatingOrder(settings: JsonObject): List<String> {
        val known = MDBListSettings.DEFAULT_RATING_ORDER
        val listed = raw(settings, MDBLIST, MDBLIST_RATING_ORDER_KEY)?.takeIf { it.isString }?.contentOrNull
            ?.split(",")?.map { it.trim() }?.filter { it in known }.orEmpty().distinct()
        return listed + known.filterNot { it in listed }
    }

    /** [settings] with [provider] moved [by] places (-1 up, +1 down) in MDBList's rating order; unchanged at either end. */
    fun withMdbListRatingMoved(settings: JsonObject, provider: String, by: Int): JsonObject {
        val order = mdbListRatingOrder(settings).toMutableList()
        val from = order.indexOf(provider)
        val to = from + by
        if (from < 0 || to !in order.indices) return settings
        order.add(to, order.removeAt(from))
        return with(settings, MDBLIST, MDBLIST_RATING_ORDER_KEY, buildJsonObject { put("type", "string"); put("value", order.joinToString(",")) })
    }

    /** [settings] with one key of one feature replaced; everything else stays as it was. */
    private fun with(settings: JsonObject, feature: String, key: String, entry: JsonObject): JsonObject {
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val current = features[feature] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(settings + ("features" to JsonObject(features + (feature to JsonObject(current + (key to entry))))))
    }

    /** Finds a row by where it's stored, on any page. */
    fun find(feature: String, key: String): SyncedSettingRow? =
        (home + details + tmdb + mdbList + tracking + animeSkip + player + subtitles + streams).flatMap { it.rows }.firstOrNull { it.feature == feature && it.key == key }
}
