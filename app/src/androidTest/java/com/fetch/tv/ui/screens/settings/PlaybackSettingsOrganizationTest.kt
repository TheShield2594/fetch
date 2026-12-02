package com.fetch.tv.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fetch.tv.R
import com.fetch.tv.data.local.InternalPlayerEngine
import com.fetch.tv.data.local.PlayerPreference
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.ui.theme.FetchTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackSettingsOrganizationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun eachPageListsItsSectionsInOrder() {
        var page by mutableStateOf(PlaybackPage.entries.first())
        setSections(pageOf = { page })

        PlaybackPage.entries.forEach { shown ->
            page = shown
            composeRule.waitForIdle()
            val tops = shown.sections.map { section ->
                composeRule.onNodeWithTag(PlaybackSettingsTestTags.section(section))
                    .fetchSemanticsNode()
                    // Unclipped, so a section below the screen still reports where it starts.
                    .positionInRoot
                    .y
            }
            assertEquals(tops.sorted(), tops)
            // Sections of the other pages are not drawn on this one.
            (PlaybackSection.entries - shown.sections.toSet()).forEach { other ->
                composeRule.onAllNodes(hasTestTag(PlaybackSettingsTestTags.section(other)))
                    .assertCountEquals(0)
            }
        }
    }

    @Test
    fun everySectionIsOnExactlyOnePage() {
        assertEquals(
            PlaybackSection.entries.sorted(),
            PlaybackPage.entries.flatMap { it.sections }.sorted()
        )
    }

    @Test
    fun frameRateAndDolbyVisionLiveUnderVideo() {
        setSections()

        assertRowCount(R.string.playback_afr_mode, PlaybackSection.VIDEO, 1)
        assertRowCount(R.string.dv7_handling_title, PlaybackSection.VIDEO, 1)
        assertRowCount(R.string.playback_afr_mode, PlaybackSection.AUDIO, 0)
        assertRowCount(R.string.dv7_handling_title, PlaybackSection.AUDIO, 0)
        assertRowCount(R.string.audio_decoder_priority, PlaybackSection.AUDIO, 1)
    }

    @Test
    fun nextEpisodeRowsLiveUnderUpNextNotStreamSelection() {
        setSections(PlayerSettings(streamAutoPlayNextEpisodeEnabled = true))

        assertRowCount(R.string.autoplay_next_episode, PlaybackSection.UP_NEXT, 1)
        assertRowCount(R.string.still_watching_setting_title, PlaybackSection.UP_NEXT, 1)
        assertRowCount(R.string.autoplay_next_episode, PlaybackSection.STREAM_SELECTION, 0)
        assertRowCount(R.string.autoplay_stream_selection, PlaybackSection.STREAM_SELECTION, 1)
    }

    @Test
    fun externalPlayerOptionsOnlyAppearForExternalPlayers() {
        setSections(PlayerSettings(playerPreference = PlayerPreference.INTERNAL))
        assertRowCount(R.string.playback_external_forward_subtitles, PlaybackSection.PLAYER, 0)
    }

    @Test
    fun skipSegmentsGroupsAutomaticSkipping() {
        setSections()

        assertRowCount(R.string.playback_skip_intro, PlaybackSection.SKIP_SEGMENTS, 1)
        assertRowCount(R.string.auto_skip_recap, PlaybackSection.SKIP_SEGMENTS, 1)
        assertRowCount(R.string.auto_skip_movie_credits, PlaybackSection.SKIP_SEGMENTS, 1)
        assertRowCount(R.string.playback_skip_intro, PlaybackSection.PLAYER_INTERFACE, 0)
    }

    @Test
    fun playbackRowsShowNoIcons() {
        // Sections are headings now (#896), not rows, so no row in them carries an icon.
        val settings = PlayerSettings(
            playerPreference = PlayerPreference.ASK_EVERY_TIME,
            streamAutoPlayNextEpisodeEnabled = true
        )
        setSections(settings)

        visiblePlaybackSections(settings).forEach { section ->
            composeRule.onAllNodes(
                hasTestTag(SettingsTestTags.ROW_ICON) and
                    hasAnyAncestor(hasTestTag(PlaybackSettingsTestTags.section(section))),
                useUnmergedTree = true
            ).assertCountEquals(0)
        }
    }

    @Test
    fun bufferSectionIsHiddenForLibmpvOnly() {
        setSections(PlayerSettings(internalPlayerEngine = InternalPlayerEngine.MPV_PLAYER))

        composeRule.onAllNodes(hasTestTag(PlaybackSettingsTestTags.section(PlaybackSection.BUFFER_NETWORK)))
            .assertCountEquals(0)
        assertTrue(
            composeRule.onAllNodes(hasTestTag(PlaybackSettingsTestTags.section(PlaybackSection.VIDEO)))
                .fetchSemanticsNodes().size == 1
        )
    }

    /**
     * Draws the sections as the playback pages do: the sections of [pageOf]'s page, or, by default,
     * every page one after another, so each assertion below finds a section on whichever page holds it.
     */
    private fun setSections(
        settings: PlayerSettings = PlayerSettings(),
        pageOf: (() -> PlaybackPage)? = null
    ) {
        composeRule.setContent {
            FetchTheme {
                // Every section is open (#896), taller than any fixed box: scroll, so each one is
                // laid out at its full height.
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    val visible = visiblePlaybackSections(settings)
                    val pages = pageOf?.let { listOf(it()) } ?: PlaybackPage.entries
                    pages.forEach { page ->
                        PlaybackSettingsSections(
                            playerSettings = settings,
                            transparentLetterbox = false,
                            onUpdate = {},
                            onOpenDialog = {},
                            onMemorySettingChanged = {},
                            sections = page.sections.filter { it in visible }
                        )
                    }
                }
            }
        }
    }

    private fun assertRowCount(titleRes: Int, section: PlaybackSection, expected: Int) {
        composeRule.onAllNodes(
            hasText(context.getString(titleRes)) and
                hasAnyAncestor(hasTestTag(PlaybackSettingsTestTags.section(section)))
        ).assertCountEquals(expected)
    }
}
