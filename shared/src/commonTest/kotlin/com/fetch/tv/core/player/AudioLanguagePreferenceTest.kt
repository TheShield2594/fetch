package com.fetch.tv.core.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AudioLanguagePreferenceTest {
    private val device = listOf("en", "fr")

    @Test
    fun `a chosen language comes first, then the secondary one`() {
        assertEquals(listOf("ja", "en"), AudioLanguagePreference.resolve("ja", "en", device))
        assertEquals(listOf("ja"), AudioLanguagePreference.resolve("JA", "ja", device))
    }

    @Test
    fun `device follows the device's languages, then the secondary one`() {
        assertEquals(listOf("en", "fr", "de"), AudioLanguagePreference.resolve("device", "de", device))
    }

    @Test
    fun `default keeps the file's default track unless a secondary is set`() {
        assertEquals(emptyList(), AudioLanguagePreference.resolve("default", null, device))
        assertEquals(listOf("de"), AudioLanguagePreference.resolve("default", "de", device))
    }

    @Test
    fun `original uses the title's language, else falls back to the device's`() {
        assertEquals(listOf("ko", "en"), AudioLanguagePreference.resolve("original", "en", device, originalLanguage = "KO"))
        assertEquals(listOf("en", "fr", "es"), AudioLanguagePreference.resolve("original", "es", device, originalLanguage = null))
    }

    @Test
    fun `words that name no language are dropped`() {
        assertEquals(listOf("en", "fr"), AudioLanguagePreference.resolve("device", "forced", device + "device"))
        assertNull(AudioLanguagePreference.normalizeSecondary("device"))
        assertNull(AudioLanguagePreference.normalizeSecondary(" "))
        assertEquals("pt-br", AudioLanguagePreference.normalizeSecondary("pt_BR"))
        assertEquals("he", AudioLanguagePreference.normalizeStored("iw"))
    }

    @Test
    fun pickTrackTakesTheFirstLanguageAnyTrackHas() {
        val tracks = listOf(1 to "jpn", 2 to "eng", 3 to null)
        assertEquals(2, AudioLanguagePreference.pickTrack(listOf("fr", "en"), tracks))
        assertEquals(1, AudioLanguagePreference.pickTrack(listOf("ja", "en"), tracks))
        assertEquals(null, AudioLanguagePreference.pickTrack(listOf("de"), tracks))
        assertEquals(null, AudioLanguagePreference.pickTrack(emptyList(), tracks))
    }

    @Test
    fun pickTrackFallsBackFromARegionToThePlainLanguage() {
        assertEquals(4, AudioLanguagePreference.pickTrack(listOf("pt-br"), listOf(3 to "spa", 4 to "por")))
        assertEquals(5, AudioLanguagePreference.pickTrack(listOf("pt-br"), listOf(4 to "por", 5 to "pt-BR")))
    }
}
