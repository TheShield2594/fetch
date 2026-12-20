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
    fun `rows read the stored value, else the Android TV's default`() {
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
        val on = SyncedSettingRows.withToggle(settings("{}"), page.first { it.key == "tmdb_enabled" } as SyncedSettingRow.Toggle, true)
        assertTrue(SyncedSettingRows.available(on, artwork, page))
        assertTrue(SyncedTmdbSettings.of(on).enabled)
    }
}
