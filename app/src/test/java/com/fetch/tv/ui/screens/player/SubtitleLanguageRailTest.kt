package com.fetch.tv.ui.screens.player

import com.fetch.tv.domain.model.Subtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleLanguageRailTest {
    private val tracks = listOf(
        TrackInfo(index = 0, name = "French", language = "fr"),
        TrackInfo(index = 1, name = "Spanish", language = "es"),
    )

    private fun build(internal: List<TrackInfo>, addons: List<Subtitle> = emptyList(), onlyPreferred: Boolean = true) =
        buildSubtitleLanguageRailItems(
            internalTracks = internal,
            addonSubtitles = addons,
            preferredLanguage = "en",
            secondaryPreferredLanguage = null,
            showOnlyPreferredLanguages = onlyPreferred,
            currentLanguageKey = "__off__",
            noneLabel = "Off",
            unknownLabel = "Unknown",
        )

    @Test
    fun `preferred-only filter with no preferred language present shows every language`() {
        val labels = build(tracks).map { it.label }
        assertEquals(3, labels.size)
        assertEquals("Off", labels.first())
        assertFalse(labels.any { it.startsWith("All languages") })
    }

    @Test
    fun `preferred-only filter that hides languages adds an all-languages row`() {
        val items = build(tracks + TrackInfo(index = 2, name = "English", language = "en"))
        assertEquals(listOf("Off", "English", "All languages (3)"), items.map { it.label })
    }

    @Test
    fun `no all-languages row when nothing is hidden`() {
        val items = build(tracks, onlyPreferred = false)
        assertTrue(items.none { it.label.startsWith("All languages") })
    }
}
