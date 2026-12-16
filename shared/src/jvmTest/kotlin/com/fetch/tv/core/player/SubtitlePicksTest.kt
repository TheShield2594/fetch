package com.fetch.tv.core.player

import com.fetch.tv.data.remote.addon.SourcedSubtitle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitlePicksTest {

    private fun sub(language: String, url: String = "https://subs.example/$language.srt", addon: String = "OpenSubtitles") =
        SourcedSubtitle(language, url, addon)

    private fun settings(vararg values: Pair<String, String>): JsonObject {
        val player = values.joinToString(",") { (k, v) -> "\"$k\":{\"value\":$v}" }
        return Json.parseToJsonElement("""{"features":{"player_settings":{$player}}}""") as JsonObject
    }

    private val english = SubtitlePreferences(primary = "en")

    // --- Settings ---

    @Test
    fun `unset settings follow the device language in Auto with forced subtitles`() {
        val prefs = SubtitlePreferences.from(JsonObject(emptyMap()), deviceLanguage = "fr")
        assertEquals(SubtitlePreferences(primary = "fr"), prefs)
    }

    @Test
    fun `synced languages, mode and list filter are read`() {
        val prefs = SubtitlePreferences.from(
            settings(
                "subtitle_preferred_language" to "\"pt-BR\"",
                "subtitle_secondary_language" to "\"en\"",
                "subtitle_mode" to "\"ON\"",
                "subtitle_use_forced_subtitles" to "false",
                "subtitle_show_only_preferred_languages" to "true",
            ),
            deviceLanguage = "fr",
        )
        assertEquals(SubtitlePreferences("pt-BR", "en", SubtitleAutoMode.ON, useForced = false, showOnlyPreferred = true), prefs)
    }

    @Test
    fun `the old forced-only choice turns forced subtitles on and moves the second choice up`() {
        val prefs = SubtitlePreferences.from(
            settings("subtitle_preferred_language" to "\"forced\"", "subtitle_secondary_language" to "\"de\"", "subtitle_use_forced_subtitles" to "false"),
            deviceLanguage = "fr",
        )
        assertEquals("de", prefs.primary)
        assertNull(prefs.secondary)
        assertTrue(prefs.useForced)
    }

    @Test
    fun `none means no subtitle language`() {
        val prefs = SubtitlePreferences.from(settings("subtitle_preferred_language" to "\"none\"", "subtitle_secondary_language" to "\"en\""), "fr")
        assertNull(prefs.primary)
        assertTrue(prefs.targets.isEmpty())
    }

    // --- Languages ---

    @Test
    fun `three-letter codes and names match two-letter ones, a region doesn't match the plain language`() {
        assertTrue(SubtitleLanguages.matches("eng", "en"))
        assertTrue(SubtitleLanguages.matches("English", "en"))
        assertTrue(SubtitleLanguages.matches("ger", "de"))
        assertTrue(SubtitleLanguages.matches("pob", "pt-BR"))
        assertFalse(SubtitleLanguages.matches("pob", "pt"))
        assertFalse(SubtitleLanguages.matches(null, "en"))
    }

    // --- The list ---

    @Test
    fun `your languages come first in your order, then the rest by language code, one per link`() {
        val prefs = SubtitlePreferences(primary = "de", secondary = "en")
        val list = listOf(sub("spa"), sub("eng"), sub("fre"), sub("ger"), sub("eng", url = "https://subs.example/eng.srt"), sub("en", url = "https://b/en.srt"))
        assertEquals(
            listOf("ger", "eng", "en", "spa", "fre"),
            SubtitlePicks.order(list, prefs).map { it.language },
        )
    }

    @Test
    fun `list only these languages leaves the rest out`() {
        val prefs = english.copy(showOnlyPreferred = true)
        assertEquals(listOf("eng"), SubtitlePicks.order(listOf(sub("spa"), sub("eng")), prefs).map { it.language })
    }

    // --- The automatic pick ---

    @Test
    fun `the file's own track in your language wins over an addon's`() {
        val pick = SubtitlePicks.pick(english, listOf(FileSubtitle(3, "eng", forced = false)), "ja", listOf(sub("eng")), addonsLoaded = false)
        assertEquals(SubtitlePick.File(3), pick)
    }

    @Test
    fun `with no track in your language, an addon's is loaded`() {
        val addon = sub("eng")
        val pick = SubtitlePicks.pick(english, listOf(FileSubtitle(3, "spa", forced = false)), "ja", listOf(sub("spa"), addon), addonsLoaded = true)
        assertEquals(SubtitlePick.Addon(addon), pick)
    }

    @Test
    fun `it waits for the addons while nothing is in your first language`() {
        val prefs = SubtitlePreferences(primary = "en", secondary = "es")
        val file = listOf(FileSubtitle(2, "spa", forced = false))
        assertEquals(SubtitlePick.Wait, SubtitlePicks.pick(prefs, file, "ja", emptyList(), addonsLoaded = false))
        // Once they have all answered without English, the second choice in the file plays.
        assertEquals(SubtitlePick.File(2), SubtitlePicks.pick(prefs, file, "ja", emptyList(), addonsLoaded = true))
    }

    @Test
    fun `an addon in your first language beats the file's track in your second`() {
        val prefs = SubtitlePreferences(primary = "en", secondary = "es")
        val addon = sub("en")
        assertEquals(
            SubtitlePick.Addon(addon),
            SubtitlePicks.pick(prefs, listOf(FileSubtitle(2, "spa", forced = false)), "ja", listOf(addon), addonsLoaded = true),
        )
    }

    @Test
    fun `Auto with the audio in your language shows only forced subtitles`() {
        val file = listOf(FileSubtitle(1, "eng", forced = false), FileSubtitle(2, "eng", forced = true))
        assertEquals(SubtitlePick.File(2), SubtitlePicks.pick(english, file, "eng", listOf(sub("eng")), addonsLoaded = true))
        // No forced track: none at all, and no addon's.
        assertEquals(SubtitlePick.Off, SubtitlePicks.pick(english, file.take(1), "eng", listOf(sub("eng")), addonsLoaded = true))
    }

    @Test
    fun `Auto with forced subtitles off shows full ones even in your language`() {
        val prefs = english.copy(useForced = false)
        val addon = sub("eng")
        assertEquals(SubtitlePick.Addon(addon), SubtitlePicks.pick(prefs, emptyList(), "eng", listOf(addon), addonsLoaded = true))
    }

    @Test
    fun `On shows full subtitles even when the audio is in your language`() {
        val prefs = english.copy(mode = SubtitleAutoMode.ON)
        val file = listOf(FileSubtitle(1, "eng", forced = false), FileSubtitle(2, "eng", forced = true))
        assertEquals(SubtitlePick.File(1), SubtitlePicks.pick(prefs, file, "eng", emptyList(), addonsLoaded = true))
        val addon = sub("eng")
        assertEquals(SubtitlePick.Addon(addon), SubtitlePicks.pick(prefs, file.drop(1), "eng", listOf(addon), addonsLoaded = true))
    }

    @Test
    fun `Off never loads an addon's subtitle`() {
        val prefs = english.copy(mode = SubtitleAutoMode.OFF, useForced = false)
        assertEquals(SubtitlePick.Off, SubtitlePicks.pick(prefs, emptyList(), "ja", listOf(sub("eng")), addonsLoaded = true))
        // With forced ones on, Off shows the forced track for the audio's language.
        val forced = listOf(FileSubtitle(4, "jpn", forced = true))
        assertEquals(SubtitlePick.File(4), SubtitlePicks.pick(english.copy(mode = SubtitleAutoMode.OFF), forced, "ja", emptyList(), addonsLoaded = true))
    }

    @Test
    fun `On with no language of yours wants the audio's language`() {
        val prefs = SubtitlePreferences(primary = null, mode = SubtitleAutoMode.ON)
        val addon = sub("jpn")
        assertEquals(SubtitlePick.Addon(addon), SubtitlePicks.pick(prefs, emptyList(), "ja", listOf(addon), addonsLoaded = true))
    }

    @Test
    fun `nothing anywhere in your languages is off`() {
        assertEquals(SubtitlePick.Off, SubtitlePicks.pick(english, emptyList(), "ja", listOf(sub("spa")), addonsLoaded = true))
    }
}
