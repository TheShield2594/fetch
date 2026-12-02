package com.fetch.tv.ui.screens.settings

import com.fetch.tv.core.build.AppFeaturePolicy
import com.fetch.tv.data.local.InternalPlayerEngine
import com.fetch.tv.data.local.PlayerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsStructureTest {

    @Test
    fun `playback sections follow the documented order`() {
        assertEquals(
            listOf(
                PlaybackSection.PLAYER,
                PlaybackSection.STREAM_SELECTION,
                PlaybackSection.UP_NEXT,
                PlaybackSection.SKIP_SEGMENTS,
                PlaybackSection.PLAYER_INTERFACE,
                PlaybackSection.AUDIO,
                PlaybackSection.SUBTITLES,
                PlaybackSection.VIDEO,
                PlaybackSection.BUFFER_NETWORK
            ),
            visiblePlaybackSections(PlayerSettings(internalPlayerEngine = InternalPlayerEngine.EXOPLAYER))
        )
    }

    @Test
    fun `buffer and network is only shown for exoplayer based engines`() {
        assertTrue(PlaybackSection.BUFFER_NETWORK in visiblePlaybackSections(PlayerSettings(internalPlayerEngine = InternalPlayerEngine.EXOPLAYER)))
        assertTrue(PlaybackSection.BUFFER_NETWORK in visiblePlaybackSections(PlayerSettings(internalPlayerEngine = InternalPlayerEngine.AUTO)))
        assertFalse(PlaybackSection.BUFFER_NETWORK in visiblePlaybackSections(PlayerSettings(internalPlayerEngine = InternalPlayerEngine.MVP_PLAYER)))
    }

    @Test
    fun `audio and video are separate sections`() {
        val sections = visiblePlaybackSections(PlayerSettings())
        assertTrue(PlaybackSection.AUDIO in sections)
        assertTrue(PlaybackSection.VIDEO in sections)
    }

    @Test
    fun `layout sections follow the documented order`() {
        assertEquals(
            listOf(
                LayoutSection.HOME_LAYOUT,
                LayoutSection.HOME_CONTENT,
                LayoutSection.SIDEBAR,
                LayoutSection.CONTINUE_WATCHING,
                LayoutSection.FOCUSED_POSTER,
                LayoutSection.POSTER_CARD,
                LayoutSection.CUSTOM_POSTERS,
                LayoutSection.DETAIL_PAGE,
                LayoutSection.STREAMS
            ),
            visibleLayoutSections(essentialMode = false, focusedPosterHasOptions = true)
        )
    }

    @Test
    fun `essential layout has no sections, only its flat list`() {
        assertEquals(
            emptyList<LayoutSection>(),
            visibleLayoutSections(essentialMode = true, focusedPosterHasOptions = true)
        )
    }

    @Test
    fun `focused poster section is hidden when it has nothing to show`() {
        assertFalse(
            LayoutSection.FOCUSED_POSTER in visibleLayoutSections(essentialMode = false, focusedPosterHasOptions = false)
        )
    }

    @Test
    fun `focused poster has options exactly when the build plays trailers in the app`() {
        // Expand-on-focus is no longer offered, so only the trailer rows are left in the section.
        listOf(true, false).forEach { landscape ->
            assertEquals(
                AppFeaturePolicy.inAppTrailerPlaybackEnabled,
                LayoutSettingsUiState(modernLandscapePostersEnabled = landscape).focusedPosterHasOptions()
            )
        }
    }

    // ── The drill-in tree (#896) ──

    @Test
    fun `each hub page and child page is one drill-in level below its rail entry`() {
        val advanced = visibleSettingsCategories(true, isEssentialMode = false, isDebugBuild = true, isYouTubeAvailable = true)

        assertEquals(listOf(SettingsCategory.TMDB), advanced.drillInPathTo(SettingsCategory.TMDB))
        assertEquals(listOf(SettingsCategory.MDBLIST), advanced.drillInPathTo(SettingsCategory.MDBLIST))
        assertEquals(listOf(SettingsCategory.ANIME_SKIP), advanced.drillInPathTo(SettingsCategory.ANIME_SKIP))
        assertEquals(listOf(SettingsCategory.DEBUG), advanced.drillInPathTo(SettingsCategory.DEBUG))
        // Pages the rail opens straight away have no levels above them.
        assertEquals(emptyList<SettingsCategory>(), advanced.drillInPathTo(SettingsCategory.APPEARANCE))
        assertEquals(emptyList<SettingsCategory>(), advanced.drillInPathTo(SettingsCategory.PLAYBACK_PLAYER))
        assertEquals(emptyList<SettingsCategory>(), advanced.drillInPathTo(SettingsCategory.TRACKING))
        assertEquals(emptyList<SettingsCategory>(), advanced.drillInPathTo(SettingsCategory.LAYOUT))
    }

    @Test
    fun `every visible page is reached from its rail entry through its drill-in path`() {
        listOf(true, false).forEach { primary ->
            listOf(true, false).forEach { essential ->
                val pages = visibleSettingsCategories(primary, essential, isDebugBuild = true, isYouTubeAvailable = true)
                val rail = pages.settingsRailEntries()
                pages.forEach { page ->
                    val entry = pages.railEntryFor(page)
                    val path = pages.drillInPathTo(page)
                    assertTrue("$page", entry in rail)
                    // The path ends on the page, or is empty for the entry's own page.
                    assertEquals("$page", if (path.isEmpty()) entry else path.last(), page)
                    // Its first level is something the entry's page lists: a hub page or a child page.
                    path.firstOrNull()?.let { first ->
                        assertTrue(
                            "$page",
                            first in pages.hubPagesOf(entry) || first in pages.childPagesOf(entry)
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `opening a level and going back returns to the row that opened it`() {
        val state = SettingsDrillInState()
        assertEquals(null, state.current)

        state.open("POSTER_CARD")
        assertEquals("POSTER_CARD", state.current)
        assertEquals(1, state.depth)
        // Opening what is already showing is not another level.
        state.open("POSTER_CARD")
        assertEquals(1, state.depth)

        state.open("hidden_next_up")
        assertEquals(listOf("POSTER_CARD", "hidden_next_up"), state.path)

        assertTrue(state.back())
        assertEquals("POSTER_CARD", state.current)
        assertEquals("hidden_next_up", state.returningFrom)
        // The opener taking focus ends the return.
        state.returned("hidden_next_up")
        assertEquals(null, state.returningFrom)

        assertTrue(state.back())
        assertEquals(null, state.current)
        assertEquals("POSTER_CARD", state.returningFrom)
        // Nothing left to leave: Back carries on to the rail.
        assertFalse(state.back())
    }

    @Test
    fun `a search result or link shows its path without a return target`() {
        val state = SettingsDrillInState()
        state.open("servers")
        state.back()
        state.showOnly(listOf("servers", "c123"))
        assertEquals("c123", state.current)
        assertEquals(null, state.returningFrom)
    }

    @Test
    fun `drill-in state survives being saved`() {
        val state = SettingsDrillInState(listOf("servers", "c1"))
        val restored = SettingsDrillInState(ArrayList(state.path))
        assertEquals(state.path, restored.path)
    }

    // ── Layout's sections as drill-in rows (#896) ──

    @Test
    fun `every layout search title belongs to one section or is a section or page title`() {
        val sectionTitles = layoutSectionSearchTitles.values.flatten()
        assertEquals("a title is in two sections", sectionTitles.size, sectionTitles.toSet().size)
        assertEquals(LayoutSection.entries.toSet(), layoutSectionSearchTitles.keys)
        val headings = LayoutSection.entries.map { it.title }.toSet() + com.fetch.tv.R.string.layout_title
        val indexed = settingsSearchIndex.getValue(SettingsCategory.LAYOUT).toSet()
        assertEquals(indexed, sectionTitles.toSet() + headings)
    }

    @Test
    fun `layout section rows summarise what is set instead of open or closed`() {
        val state = LayoutSettingsUiState(posterCardWidthDp = 140, posterCardCornerRadiusDp = 12, heroSectionEnabled = false)
        val badges = StreamBadgeSettingsUiState()
        assertEquals(
            LayoutSectionSummary.CardSize(140, 12),
            layoutSectionSummary(LayoutSection.POSTER_CARD, state, badges)
        )
        assertEquals(LayoutSectionSummary.OnOff(false), layoutSectionSummary(LayoutSection.HOME_LAYOUT, state, badges))
        assertEquals(LayoutSectionSummary.Screens(0), layoutSectionSummary(LayoutSection.CUSTOM_POSTERS, state, badges))
        val sidebar = layoutSectionSummary(
            LayoutSection.SIDEBAR,
            state.copy(sidebarCollapsedByDefault = true, liveTvEnabled = false),
            badges
        )
        assertEquals(LayoutSectionSummary.Switches(on = 1, total = 2), sidebar)
    }
}
