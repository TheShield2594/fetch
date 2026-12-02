package com.fetch.tv.ui.screens.settings

import com.fetch.tv.domain.settings.SettingsSearchCandidate
import com.fetch.tv.domain.settings.SettingsSearchMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The TV's search goes through the shared matcher (tested in `:shared`) with the catalogue's rows;
 * this checks the TV's rows carry what the catalogue gives them.
 */
class SettingsSearchTest {

    /** Candidates as SettingsSearchContent builds them, with each row's key standing in for its title. */
    private fun candidates(index: Map<SettingsCategory, List<com.fetch.tv.domain.settings.SettingsCatalogRow>>) =
        index.flatMap { (category, rows) ->
            rows.map { row ->
                SettingsSearchCandidate(
                    value = category to row.key,
                    titles = listOf(row.key.replace('_', ' ')),
                    places = listOfNotNull(category.page?.englishName, row.section),
                    keywords = row.keywords
                )
            }
        }

    @Test
    fun `keywords find the same settings the desktop app finds`() {
        val results = SettingsSearchMatcher.search("dolby", candidates(settingsSearchRows))
        assertTrue(SettingsCategory.PLAYBACK_AUDIO to "audio_force_optical_passthrough" in results)
        assertTrue(SettingsCategory.PLAYBACK_VIDEO to "dv7_handling_title" in results)

        val binge = SettingsSearchMatcher.search("binge", candidates(settingsSearchRows))
        assertTrue(SettingsCategory.PLAYBACK_UP_NEXT to "autoplay_next_episode" in binge)
    }

    @Test
    fun `page names match, so a page's rows are found by it`() {
        val results = SettingsSearchMatcher.search("subtitles", candidates(settingsSearchRows))
        assertTrue(results.any { it.first == SettingsCategory.PLAYBACK_SUBTITLES && it.second == "sub_bold" })
    }

    @Test
    fun `essential search keeps to essential rows`() {
        val essential = candidates(essentialSettingsSearchRows)
        assertEquals(emptyList<Pair<SettingsCategory, String>>(), SettingsSearchMatcher.search("amoled", essential))
        assertTrue(SettingsSearchMatcher.search("contrast", essential).isNotEmpty())
    }
}
