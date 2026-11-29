package com.fetch.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #721: language matching must not pick tracks by substring. */
class TrackLanguageMatchingTest {
    private fun matches(name: String, language: String?, target: String) =
        trackMatchesLanguage(name = name, language = language, trackId = null, target = target)

    @Test
    fun `a tagged track is not matched by a code inside its title`() {
        assertFalse(matches("English (HI)", "en", "hi"))
        assertFalse(matches("English DTS-ES 6.1", "en", "es"))
        assertFalse(matches("HE-AAC", "en", "he"))
        assertFalse(matches("No commentary", "en", "no"))
        assertTrue(matches("English (HI)", "en", "en"))
    }

    @Test
    fun `an untagged track is matched by whole language names only`() {
        assertTrue(matches("Spanish", null, "es"))
        assertTrue(matches("ENG", "und", "en"))
        assertTrue(matches("English (HI)", null, "en"))
        assertFalse(matches("English (HI)", null, "hi"))
        assertFalse(matches("English DTS-ES 6.1", "und", "es"))
        assertFalse(matches("HE-AAC", null, "he"))
        assertFalse(matches("No commentary", null, "no"))
    }

    @Test
    fun `untagged audio titled DTS-ES reads as English`() {
        assertEquals("en", selectedAudioLanguageTarget(TrackInfo(index = 0, name = "English DTS-ES 6.1", language = null)))
    }

    @Test
    fun `castellano is Castilian Spanish, not Latin American`() {
        assertEquals("es", PlayerSubtitleUtils.normalizeLanguageCode("Español Castellano"))
        assertEquals("es-419", PlayerSubtitleUtils.normalizeLanguageCode("Español (LA)"))
        assertEquals("es-419", PlayerSubtitleUtils.normalizeLanguageCode("Spanish Latino"))
    }

    @Test
    fun `chinese script variants match simplified and traditional targets`() {
        assertTrue(PlayerSubtitleUtils.matchesLanguageCode("zh-Hans", "zh-CN"))
        assertTrue(PlayerSubtitleUtils.matchesLanguageCode("zh-Hant", "zh-TW"))
        assertTrue(PlayerSubtitleUtils.matchesLanguageCode("chs", "zh-CN"))
        assertTrue(matches("CHS", "chi", "zh-CN"))
        assertTrue(matches("繁體中文", "chi", "zh-TW"))
        assertFalse(matches("繁體中文", "chi", "zh-CN"))
        assertTrue(matches("Chinese", "chi", "zh"))
    }

    @Test
    fun `norwegian bokmal and nynorsk tags match norwegian`() {
        for (tag in listOf("nb", "nob", "nn", "nno")) {
            assertTrue(tag, PlayerSubtitleUtils.matchesLanguageCode(tag, "no"))
        }
    }
}
