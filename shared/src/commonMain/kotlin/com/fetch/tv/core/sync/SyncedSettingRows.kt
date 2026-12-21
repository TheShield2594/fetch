package com.fetch.tv.core.sync

import com.fetch.tv.domain.model.MDBListSettings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * One of the profile's synced settings as a row a client without the Android TV's settings
 * screens can edit (the Apple TV): where it's stored ([feature], [key]), its [TvSyncDefaults]
 * value, and the Android TV's English [title], [subtitle] and option labels, which the client
 * translates. [needs] names a switch in the same feature that must be on for this row to matter
 * (`tmdb_enabled` for TMDB's parts).
 */
sealed class SyncedSettingRow(val feature: String, val key: String, val title: String, val subtitle: String?, val needs: String?) {
    class Toggle(feature: String, key: String, title: String, subtitle: String?, val default: Boolean, needs: String? = null) :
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
        val aliases: Map<String, String> = emptyMap()
    ) : SyncedSettingRow(feature, key, title, subtitle, needs)

    class Option(val value: String, val label: String)
}

/** A titled group of [SyncedSettingRow]s on a page. */
class SyncedSettingSection(val title: String, val rows: List<SyncedSettingRow>)

/**
 * The pages of synced settings the Apple TV edits, as the Android TV's Layout, Details and TMDB
 * screens group them, with reads and writes in the format the Android TV stores
 * (`{"features":{"<feature>":{"<key>":{"type":"boolean","value":true}}}}`).
 */
object SyncedSettingRows {
    private const val LAYOUT = "layout_settings"
    private const val TRAILER = "trailer_settings"
    private const val TRAKT = "trakt_settings"
    private const val MDBLIST = "mdblist_settings"
    private const val ANIME_SKIP = "animeskip_settings"
    private const val TMDB = SyncedTmdbSettings.FEATURE
    private val L = TvSyncDefaults.LayoutSettings
    private val T = TvSyncDefaults.TmdbSettings

    const val HOME = "home"
    const val DETAILS = "details"
    const val TMDB_PAGE = "tmdb"
    const val MDBLIST_PAGE = "mdblist"
    const val TRACKING_PAGE = "tracking"
    const val ANIME_SKIP_PAGE = "animeskip"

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

    fun page(id: String): List<SyncedSettingSection> = when (id) {
        HOME -> home
        DETAILS -> details
        TMDB_PAGE -> tmdb
        MDBLIST_PAGE -> mdbList
        TRACKING_PAGE -> tracking
        ANIME_SKIP_PAGE -> animeSkip
        else -> emptyList()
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
            tmdbPart("tmdb_use_trailers", "Trailers", "Trailer candidates from TMDB videos for the detail trailer section", T.TMDB_USE_TRAILERS),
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
        val stored = raw(settings, row.feature, row.key)?.let { if (row.numeric) it.intOrNull?.toString() else it.takeIf { p -> p.isString }?.contentOrNull }
        val value = stored?.trim()?.takeIf { it.isNotEmpty() } ?: row.default
        return row.aliases[value] ?: value
    }

    /** [row]'s options, with the stored choice added (by its own value) when it isn't one of them. */
    fun options(settings: JsonObject, row: SyncedSettingRow.Choice): List<SyncedSettingRow.Option> {
        val current = choice(settings, row)
        return if (row.options.any { it.value == current }) row.options else row.options + SyncedSettingRow.Option(current, current)
    }

    /** Whether the switch [row] needs is on (always, for a row that needs none). */
    fun available(settings: JsonObject, row: SyncedSettingRow, rows: List<SyncedSettingRow>): Boolean {
        val needed = row.needs ?: return true
        val toggle = rows.filterIsInstance<SyncedSettingRow.Toggle>().firstOrNull { it.feature == row.feature && it.key == needed } ?: return true
        return isOn(settings, toggle)
    }

    fun withToggle(settings: JsonObject, row: SyncedSettingRow.Toggle, on: Boolean): JsonObject =
        with(settings, row.feature, row.key, buildJsonObject { put("type", "boolean"); put("value", on) })

    fun withChoice(settings: JsonObject, row: SyncedSettingRow.Choice, value: String): JsonObject {
        if (value.isBlank() || (row.numeric && value.toIntOrNull() == null)) return settings
        val entry = if (row.numeric) buildJsonObject { put("type", "int"); put("value", value.toInt()) }
        else buildJsonObject { put("type", "string"); put("value", value) }
        val chosen = with(settings, row.feature, row.key, entry)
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
        (home + details + tmdb + mdbList + tracking + animeSkip).flatMap { it.rows }.firstOrNull { it.feature == feature && it.key == key }
}
