package com.fetch.tv.domain.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchMatcherTest {

    private fun c(title: String, vararg keywords: String, places: List<String> = emptyList()) =
        SettingsSearchCandidate(title, listOf(title), places, keywords.toList())

    private val candidates = listOf(
        c("Preferred audio language", "dub", places = listOf("Audio")),
        c("Subtitle size", "captions", places = listOf("Subtitles", "Style")),
        c("Language", places = listOf("TMDB", "Enrichment")),
        c("Thème de couleur", places = listOf("Apparence")),
        c("Audio passthrough", "receiver", "dolby", "spdif", places = listOf("Audio")),
        c("Language")
    )

    private fun search(query: String) = SettingsSearchMatcher.search(query, candidates)

    @Test
    fun `titles that start with the query lead, then titles holding it`() {
        assertEquals(listOf("Language", "Preferred audio language"), search("lang"))
    }

    @Test
    fun `every word must match, in any order, ignoring case and accents`() {
        assertEquals(listOf("Preferred audio language"), search("LANGUAGE audio"))
        assertEquals(listOf("Thème de couleur"), search("theme"))
        assertEquals(listOf("Thème de couleur"), search("THÈME"))
    }

    @Test
    fun `keywords, pages and sections match too, after titles`() {
        assertEquals(listOf("Audio passthrough"), search("receiver dolby"))
        assertEquals(listOf("Subtitle size"), search("captions"))
        // "audio" starts one title and is in another: the start comes first.
        assertEquals(listOf("Audio passthrough", "Preferred audio language"), search("audio"))
        assertEquals(listOf("Language"), search("enrichment"))
        assertEquals(listOf("Subtitle size"), search("style size"))
    }

    @Test
    fun `a title match outranks a keyword match`() {
        val list = listOf(c("Size badges", "subtitle"), c("Subtitle size"))
        assertEquals(listOf("Subtitle size", "Size badges"), SettingsSearchMatcher.search("subtitle", list))
    }

    @Test
    fun `a blank query or one that matches nothing lists nothing`() {
        assertTrue(search("  ").isEmpty())
        assertTrue(search("bitrate").isEmpty())
    }

    @Test
    fun `results are capped`() {
        val many = (1..100).map { c("Row $it") }
        assertEquals(SettingsSearchMatcher.MAX_RESULTS, SettingsSearchMatcher.search("row", many).size)
    }

    @Test
    fun `changed only lists every changed row for a blank query, in page order`() {
        val changed = setOf("Language", "Preferred audio language")
        assertEquals(
            listOf("Preferred audio language", "Language"),
            SettingsSearchMatcher.results("", candidates, changedOnly = true, isChanged = { it in changed })
        )
        assertEquals(
            emptyList<String>(),
            SettingsSearchMatcher.results("", candidates, changedOnly = false, isChanged = { it in changed })
        )
    }

    @Test
    fun `changed only narrows a query to the changed rows`() {
        val changed = setOf("Preferred audio language")
        assertEquals(
            listOf("Preferred audio language"),
            SettingsSearchMatcher.results("lang", candidates, changedOnly = true, isChanged = { it in changed })
        )
        assertEquals(search("lang"), SettingsSearchMatcher.results("lang", candidates, changedOnly = false, isChanged = { it in changed }))
    }

    @Test
    fun `folding drops accents and punctuation`() {
        assertEquals("ecran d accueil", SettingsSearchMatcher.fold("Écran d’accueil"))
        assertEquals("ass ssa", SettingsSearchMatcher.fold("(ASS/SSA)"))
    }
}
