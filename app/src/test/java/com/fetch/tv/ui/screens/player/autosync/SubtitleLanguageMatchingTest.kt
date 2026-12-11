package com.fetch.tv.ui.screens.player.autosync

import com.fetch.tv.ui.screens.player.PlayerSubtitleUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleLanguageMatchingTest {
    @Test
    fun castellanoIsCastilianNotLatinAmerican() {
        // "castellano" contains "la"; only a whole-word "la" means Latin American (#721).
        assertEquals("es", SubtitleLanguageMatching.normalizeLanguageCode("Spanish (Castellano)"))
        assertEquals("es", SubtitleLanguageMatching.normalizeLanguageCode("castellano"))
        assertFalse(SubtitleLanguageMatching.matchesLanguageCode("Spanish (Castellano)", "es-419"))
    }

    @Test
    fun wholeWordLaStillMeansLatinAmerican() {
        assertEquals("es-419", SubtitleLanguageMatching.normalizeLanguageCode("Spanish (LA)"))
        assertEquals("es-419", SubtitleLanguageMatching.normalizeLanguageCode("Spanish Latino"))
    }

    @Test
    fun agreesWithThePlayerNormalizer() {
        listOf(
            "Spanish (Castellano)", "Spanish (LA)", "es_419", "Portuguese (Brazil)",
            "pt-PT", "Bahasa Indonesia", "eng", "en", "",
        ).forEach { lang ->
            assertEquals(lang, PlayerSubtitleUtils.normalizeLanguageCode(lang), SubtitleLanguageMatching.normalizeLanguageCode(lang))
        }
    }

    @Test
    fun castellanoTrackMatchesSpanish() {
        assertTrue(SubtitleLanguageMatching.matchesLanguageCode("Spanish (Castellano)", "es"))
    }
}
