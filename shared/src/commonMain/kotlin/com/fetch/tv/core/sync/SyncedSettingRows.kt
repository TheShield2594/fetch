package com.fetch.tv.core.sync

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
        needs: String? = null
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
    private const val TMDB = SyncedTmdbSettings.FEATURE
    private val L = TvSyncDefaults.LayoutSettings
    private val T = TvSyncDefaults.TmdbSettings

    const val HOME = "home"
    const val DETAILS = "details"
    const val TMDB_PAGE = "tmdb"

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
            SyncedSettingRow.Toggle(LAYOUT, "show_unaired_next_up", "Show unaired Next Up episodes",
                "Include upcoming episodes in Continue Watching before they air.", L.SHOW_UNAIRED_NEXT_UP),
        )),
        SyncedSettingSection("Home", listOf(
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
        )),
    )

    private val details = listOf(
        SyncedSettingSection("Episodes", listOf(
            SyncedSettingRow.Toggle(LAYOUT, "blur_unwatched_episodes", "Blur unwatched episodes",
                "Blur thumbnails and hide titles and overviews of episodes until watched, to avoid spoilers.", L.BLUR_UNWATCHED_EPISODES),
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
        return stored?.trim()?.takeIf { it.isNotEmpty() } ?: row.default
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
        return with(settings, row.feature, row.key, entry)
    }

    /** [settings] with one key of one feature replaced; everything else stays as it was. */
    private fun with(settings: JsonObject, feature: String, key: String, entry: JsonObject): JsonObject {
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val current = features[feature] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(settings + ("features" to JsonObject(features + (feature to JsonObject(current + (key to entry))))))
    }

    /** Finds a row by where it's stored, on any page. */
    fun find(feature: String, key: String): SyncedSettingRow? =
        (home + details + tmdb).flatMap { it.rows }.firstOrNull { it.feature == feature && it.key == key }
}
