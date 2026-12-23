package com.fetch.tv.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncedSettingRowsTest {

    private fun settings(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun toggle(feature: String, key: String) = SyncedSettingRows.find(feature, key) as SyncedSettingRow.Toggle
    private fun choice(feature: String, key: String) = SyncedSettingRows.find(feature, key) as SyncedSettingRow.Choice

    @Test
    fun `rows read the stored value else the Android TV's default`() {
        val stored = settings("""{"features":{"layout_settings":{"poster_labels_enabled":{"type":"boolean","value":false}},
            "tmdb_settings":{"tmdb_language":{"type":"string","value":"en-GB"}}}}""")
        assertFalse(SyncedSettingRows.isOn(stored, toggle("layout_settings", "poster_labels_enabled")))
        assertTrue(SyncedSettingRows.isOn(stored, toggle("layout_settings", "continue_watching_enabled")))
        assertEquals("CARD", SyncedSettingRows.choice(stored, choice("layout_settings", "continue_watching_card_style")))
        assertEquals("7", SyncedSettingRows.choice(stored, choice("trailer_settings", "trailer_delay_seconds")))
        // A language from the Android TV's longer list is kept and offered.
        val language = choice("tmdb_settings", "tmdb_language")
        assertEquals("en-GB", SyncedSettingRows.choice(stored, language))
        assertEquals("en-GB", SyncedSettingRows.options(stored, language).last().value)
    }

    @Test
    fun `writes keep the Android TV's format and every other setting`() {
        val stored = settings("""{"features":{"layout_settings":{"other":{"type":"boolean","value":true}}},"top":1}""")
        val on = SyncedSettingRows.withToggle(stored, toggle("layout_settings", "hide_unreleased_content"), true)
        val style = SyncedSettingRows.withChoice(on, choice("layout_settings", "continue_watching_card_style"), "POSTER")
        val delay = SyncedSettingRows.withChoice(style, choice("trailer_settings", "trailer_delay_seconds"), "10")
        assertEquals(
            settings("""{"features":{"layout_settings":{"other":{"type":"boolean","value":true},
                "hide_unreleased_content":{"type":"boolean","value":true},
                "continue_watching_card_style":{"type":"string","value":"POSTER"}},
                "trailer_settings":{"trailer_delay_seconds":{"type":"int","value":10}}},"top":1}"""),
            delay
        )
        // What the readers make of it.
        assertTrue(SyncedLayoutSettings.of(delay).hideUnreleasedContent)
        assertEquals(10, com.fetch.tv.data.youtube.SyncedTrailerAutoplay.of(delay).delaySeconds)
        assertEquals(delay, SyncedSettingRows.withChoice(delay, choice("trailer_settings", "trailer_delay_seconds"), "soon"))
    }

    @Test
    fun `TMDB's parts and the trailer's options need their switch on`() {
        val page = SyncedSettingRows.page(SyncedSettingRows.TMDB_PAGE).flatMap { it.rows }
        val artwork = page.first { it.key == "tmdb_use_artwork" }
        assertFalse(SyncedSettingRows.available(settings("{}"), artwork, page))
        // Trailers are looked up with TMDB metadata off too, so their switch works then (#1730).
        assertTrue(SyncedSettingRows.available(settings("{}"), page.first { it.key == "tmdb_use_trailers" }, page))
        val on = SyncedSettingRows.withToggle(settings("{}"), page.first { it.key == "tmdb_enabled" } as SyncedSettingRow.Toggle, true)
        assertTrue(SyncedSettingRows.available(on, artwork, page))
        assertTrue(SyncedTmdbSettings.of(on).enabled)
    }

    @Test
    fun `the Layout and Details rows the Apple TV once only followed are editable and read as the apps read them`() {
        var stored = settings("{}")
        stored = SyncedSettingRows.withToggle(stored, toggle("layout_settings", "hero_section_enabled"), false)
        stored = SyncedSettingRows.withToggle(stored, toggle("layout_settings", "modern_hero_full_screen_backdrop"), false)
        stored = SyncedSettingRows.withToggle(stored, toggle("layout_settings", "random_episode_enabled"), true)
        stored = SyncedSettingRows.withToggle(stored, toggle("layout_settings", "next_up_from_furthest_episode"), false)
        stored = SyncedSettingRows.withToggle(stored, toggle("layout_settings", "detail_page_trailer_button_enabled"), false)
        stored = SyncedSettingRows.withToggle(stored, toggle("layout_settings", "trailer_crop_to_fill"), false)
        stored = SyncedSettingRows.withChoice(stored, choice("layout_settings", "detail_imdb_ratings_visibility"), "HIDE_UNWATCHED_EPISODES")
        assertFalse(com.fetch.tv.core.home.SpotlightRules.heroEnabled(stored))
        assertFalse(com.fetch.tv.core.home.SpotlightRules.fullScreenBackdrop(stored))
        assertFalse(com.fetch.tv.data.tracking.SyncedTrackingOptions.from(stored).nextUpFromFurthest)
        assertFalse(com.fetch.tv.data.youtube.SyncedTrailerButton.enabled(stored))
        assertEquals(
            com.fetch.tv.domain.model.DetailImdbRatingsVisibility.HIDE_UNWATCHED_EPISODES,
            SyncedLayoutSettings.of(stored).detailRatings
        )
        // The full-screen backdrop is the hero's.
        val home = SyncedSettingRows.page(SyncedSettingRows.HOME).flatMap { it.rows }
        assertFalse(SyncedSettingRows.available(stored, home.first { it.key == "modern_hero_full_screen_backdrop" }, home))
        // An older build's HIDE_ALL reads as Hide.
        val old = settings("""{"features":{"layout_settings":{"detail_imdb_ratings_visibility":{"type":"string","value":"HIDE_ALL"}}}}""")
        val ratings = choice("layout_settings", "detail_imdb_ratings_visibility")
        assertEquals("HIDE_EPISODES", SyncedSettingRows.choice(old, ratings))
        assertEquals(3, SyncedSettingRows.options(old, ratings).size)
    }

    @Test
    fun `choosing a tracking source clears the one the Android TV remembered`() {
        val stored = settings("""{"features":{"trakt_settings":{"watch_progress_source":{"type":"string","value":"FETCH_SYNC"},
            "remembered_watch_progress_source":{"type":"string","value":"TRAKT"},"continue_watching_days_cap":{"type":"int","value":60}}}}""")
        val chosen = SyncedSettingRows.withChoice(stored, choice("trakt_settings", "watch_progress_source"), "SIMKL")
        assertEquals(
            settings("""{"features":{"trakt_settings":{"watch_progress_source":{"type":"string","value":"SIMKL"},
                "continue_watching_days_cap":{"type":"int","value":60}}}}"""),
            chosen
        )
        assertEquals(
            com.fetch.tv.data.tracking.WatchProgressSourceOption.SIMKL,
            com.fetch.tv.data.tracking.SyncedTrackingOptions.from(chosen).watchProgressSource
        )
        val all = SyncedSettingRows.withChoice(chosen, choice("trakt_settings", "continue_watching_days_cap"), "0")
        assertEquals(0, com.fetch.tv.data.tracking.SyncedTrackingOptions.from(all).continueWatchingDays)
    }

    @Test
    fun `MDBList's switches and rating order are kept as the apps read them`() {
        var stored = settings("{}")
        stored = SyncedSettingRows.withToggle(stored, toggle("mdblist_settings", "mdblist_enabled"), true)
        stored = SyncedSettingRows.withToggle(stored, toggle("mdblist_settings", "mdblist_show_imdb"), false)
        stored = SyncedSettingRows.withMdbListRatingMoved(stored, "tmdb", -1)
        // Already first: nothing moves.
        assertEquals(stored, SyncedSettingRows.withMdbListRatingMoved(stored, "imdb", -1))
        val read = com.fetch.tv.data.mdblist.mdbListSettingsFromSynced(stored, "key")
        assertTrue(read.enabled)
        assertFalse(read.showImdb)
        assertEquals(listOf("imdb", "tmdb", "trakt"), SyncedSettingRows.mdbListRatingOrder(stored).take(3))
        assertEquals(SyncedSettingRows.mdbListRatingOrder(stored), read.ratingOrder)
        val anime = SyncedSettingRows.withToggle(settings("{}"), toggle("animeskip_settings", "animeskip_enabled"), true)
        assertTrue(com.fetch.tv.core.player.SyncedPlayerExtras.from(anime).animeSkipEnabled)
    }

    @Test
    fun `the player's and subtitles' rows are read as the players read them`() {
        val player = "player_settings"
        var stored = settings("""{"features":{"player_settings":{"subtitle_use_system_caption_style":{"type":"boolean","value":true}}}}""")
        stored = SyncedSettingRows.withToggle(stored, toggle(player, "osd_clock_enabled"), false)
        stored = SyncedSettingRows.withChoice(stored, choice(player, "pause_overlay_delay_seconds"), "15")
        stored = SyncedSettingRows.withChoice(stored, choice(player, "adaptive_video_max_height"), "1080")
        stored = SyncedSettingRows.withChoice(stored, choice(player, "subtitle_vertical_offset"), "-20")
        assertTrue(SyncedSettingRows.isOn(stored, SyncedSettingRow.Toggle(player, "subtitle_use_system_caption_style", "", null, false)))
        stored = SyncedSettingRows.withChoice(stored, choice(player, "subtitle_text_color"), 0xFFFF6B6B.toInt().toString())
        // The app's own style, once changed, is used instead of the system's.
        assertFalse(SyncedSettingRows.isOn(stored, SyncedSettingRow.Toggle(player, "subtitle_use_system_caption_style", "", null, true)))
        val display = com.fetch.tv.core.player.SyncedPlayerDisplay.from(stored)
        assertFalse(display.clock)
        assertEquals(15, display.pauseOverlayDelaySeconds)
        assertEquals(1080, display.maxVideoHeight)
        assertEquals(-20, display.subtitles.verticalOffset)
        assertEquals(0xFFFF6B6B.toInt(), display.subtitles.textColor)

        stored = SyncedSettingRows.withToggle(stored, toggle(player, "stream_reuse_last_link_enabled"), true)
        stored = SyncedSettingRows.withChoice(stored, choice(player, "stream_reuse_last_link_cache_hours"), "72")
        val extras = com.fetch.tv.core.player.SyncedPlayerExtras.from(stored)
        assertTrue(extras.reuseLastLink)
        assertEquals(72, extras.reuseLastLinkCacheHours)
        stored = SyncedSettingRows.withChoice(stored, choice("stream_badge_settings", "stream_badge_placement"), "TOP")
        assertEquals(com.fetch.tv.core.streams.StreamBadgePlacement.TOP, com.fetch.tv.core.streams.SyncedStreamBadges.from(stored).badgePlacement)
    }

    @Test
    fun `a subtitle language that isn't set isn't stored`() {
        val secondary = choice("player_settings", "subtitle_secondary_language")
        val set = SyncedSettingRows.withChoice(settings("{}"), secondary, "pt-br")
        assertEquals("pt-br", com.fetch.tv.core.player.SubtitlePreferences.from(set, "en").secondary)
        val unset = SyncedSettingRows.withChoice(set, secondary, "")
        assertEquals(settings("""{"features":{"player_settings":{}}}"""), unset)
        assertEquals("", SyncedSettingRows.choice(unset, secondary))
    }

    @Test
    fun `colours are read signed or unsigned and one of the Android TV's own is Custom`() {
        val text = choice("player_settings", "subtitle_text_color")
        fun stored(value: Long) = settings("""{"features":{"player_settings":{"subtitle_text_color":{"type":"int","value":$value}}}}""")
        assertEquals("-1", SyncedSettingRows.choice(stored(4294967295), text))
        assertEquals("Custom", SyncedSettingRows.options(stored(0xFF90EE90), text).last().label)
        assertEquals(0xFFFFFF00.toInt().toString(), SyncedSettingRows.choice(stored(0xFFFFE14D.toInt().toLong()), text))
    }

    @Test
    fun `every playback row's default is one of its choices`() {
        val rows = listOf("player", "subtitles", "streams").flatMap { SyncedSettingRows.page(it) }.flatMap { it.rows }
        assertEquals(rows.size, rows.map { it.feature to it.key }.toSet().size)
        for (row in rows.filterIsInstance<SyncedSettingRow.Choice>()) {
            assertTrue(row.options.any { it.value == row.default }, row.key)
            // Wording is left to the client only for values with a unit.
            assertTrue(row.unit != null || row.options.all { it.label.isNotEmpty() }, row.key)
        }
    }

    @Test
    fun `a card width saves its height too and the tabs follow the sidebar's switches`() {
        val width = choice("layout_settings", "poster_card_width_dp")
        assertEquals("126", SyncedSettingRows.choice(settings("{}"), width))
        val saved = SyncedSettingRows.withChoice(settings("{}"), width, "140")
        assertEquals(
            settings("""{"features":{"layout_settings":{"poster_card_width_dp":{"type":"int","value":140},
                "poster_card_height_dp":{"type":"int","value":210}}}}"""),
            saved
        )
        val hidden = SyncedSettingRows.withToggle(saved, toggle("layout_settings", "sidebar_discover_shown"), false)
        val round = SyncedSettingRows.withChoice(hidden, choice("layout_settings", "poster_card_corner_radius_dp"), "16")
        val read = SyncedLayoutSettings.of(round)
        assertEquals(140, read.posterWidthDp)
        assertEquals(16, read.posterCornerRadiusDp)
        assertFalse(read.discoverShown)
        assertTrue(read.libraryShown)
    }

    @Test
    fun `Essential shows the basics of a page and none of the pages for tuning`() {
        fun keys(page: String) = SyncedSettingRows.essentialPage(page).flatMap { it.rows }.map { it.key }
        assertEquals(
            listOf("continue_watching_enabled", "continue_watching_sort_mode", "modern_landscape_posters_enabled", "hide_unreleased_content", "trailer_enabled"),
            keys(SyncedSettingRows.HOME)
        )
        assertEquals(listOf("tmdb_enabled"), keys(SyncedSettingRows.TMDB_PAGE))
        assertEquals(listOf("mdblist_enabled"), keys(SyncedSettingRows.MDBLIST_PAGE))
        assertEquals(listOf("subtitle_mode", "subtitle_preferred_language", "subtitle_use_forced_subtitles"), keys(SyncedSettingRows.SUBTITLES_PAGE))
        listOf("details", "animeskip", "tracking", "player", "streams").forEach { assertEquals(emptyList(), keys(it), it) }
    }

    @Test
    fun `Experience mode is Essential only when the profile says so and switching changes nothing else`() {
        val stored = settings("""{"features":{"experience_settings":{"addon_setup_skipped":{"type":"boolean","value":true}},
            "layout_settings":{"poster_labels_enabled":{"type":"boolean","value":false}}}}""")
        assertFalse(SyncedExperience.isEssential(null))
        assertFalse(SyncedExperience.isEssential(stored))
        assertFalse(SyncedExperience.isEssential(settings("""{"features":{"experience_settings":{"mode":{"type":"string","value":"SOMETHING"}}}}""")))
        val essential = SyncedExperience.withMode(stored, com.fetch.tv.domain.model.ExperienceMode.ESSENTIAL)
        assertTrue(SyncedExperience.isEssential(essential))
        assertEquals(
            settings("""{"features":{"experience_settings":{"addon_setup_skipped":{"type":"boolean","value":true},
                "mode":{"type":"string","value":"ESSENTIAL"}},"layout_settings":{"poster_labels_enabled":{"type":"boolean","value":false}}}}"""),
            essential
        )
    }

    @Test
    fun `copied settings replace the target's but leave what it hid and pinned`() {
        val source = settings("""{"features":{
            "layout_settings":{"poster_labels_enabled":{"type":"boolean","value":false},"pinned_home_catalog_keys":{"type":"string","value":"theirs"}},
            "hidden_titles":{"hidden":{"type":"string","value":"theirs"}},
            "trakt_settings":{"dismissed_next_up_keys":{"type":"string_set","value":["theirs"]}}}}""")
        val target = settings("""{"features":{
            "layout_settings":{"hide_unreleased_content":{"type":"boolean","value":true},"pinned_home_catalog_keys":{"type":"string","value":"own"}},
            "tmdb_settings":{"tmdb_enabled":{"type":"boolean","value":true}},
            "hidden_titles":{"hidden":{"type":"string","value":"own"}}},"top":1}""")
        assertEquals(
            settings("""{"features":{
                "layout_settings":{"poster_labels_enabled":{"type":"boolean","value":false},"pinned_home_catalog_keys":{"type":"string","value":"own"}},
                "hidden_titles":{"hidden":{"type":"string","value":"own"}}},"top":1}"""),
            SyncedSettingsCopy.copied(source, target)
        )
        assertEquals(mapOf("b" to "2"), SyncedSettingsCopy.missingKeys(mapOf("a" to "1", "b" to "2", "c" to " "), mapOf("a" to "own", "b" to "")))
    }
}
