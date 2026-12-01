package com.fetch.desktop.playback

import com.fetch.desktop.player.AudioExtras
import com.fetch.tv.core.streams.ranking.ExclusionReason
import com.fetch.tv.domain.model.Video
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class PlayerPanelRulesTest {
    private fun ep(season: Int?, episode: Int?) = Video(id = "tt1:$season:$episode", title = "E$episode", released = null, thumbnail = null, season = season, episode = episode, overview = null)

    @Test
    fun seasonsAreInOrderWithSpecialsLast() {
        val episodes = listOf(ep(2, 1), ep(0, 1), ep(1, 2), ep(1, 1), ep(null, null))
        assertEquals(listOf(1, 2, 0), PlayerPanelRules.seasons(episodes))
    }

    @Test
    fun thePanelOpensOnThePlayingEpisodesSeason() {
        val episodes = listOf(ep(1, 1), ep(2, 1), ep(2, 2))
        assertEquals(2, PlayerPanelRules.startSeason(episodes, ep(2, 2)))
        assertEquals(1, PlayerPanelRules.startSeason(episodes, null))
        assertEquals(1, PlayerPanelRules.startSeason(episodes, ep(7, 1)))
        assertNull(PlayerPanelRules.startSeason(emptyList(), null))
    }

    @Test
    fun aSeasonListsItsEpisodesInOrder() {
        val episodes = listOf(ep(1, 3), ep(2, 1), ep(1, 1), ep(1, 2))
        assertEquals(listOf(1, 2, 3), PlayerPanelRules.episodesIn(episodes, 1).map { it.episode })
        assertEquals(emptyList<Video>(), PlayerPanelRules.episodesIn(episodes, null))
    }

    @Test
    fun progressIsDrawnOnlyForARealPosition() {
        assertEquals(0.5f, PlayerPanelRules.progressFraction(30_000, 60_000))
        assertNull(PlayerPanelRules.progressFraction(0, 60_000))
        assertNull(PlayerPanelRules.progressFraction(30_000, 0))
        assertNull(PlayerPanelRules.progressFraction(100, 3_600_000))
        assertEquals(1f, PlayerPanelRules.progressFraction(90_000, 60_000))
    }

    @Test
    fun minutesLeftRoundUpToAtLeastOne() {
        assertEquals(30, PlayerPanelRules.minutesLeft(30 * 60_000L, 60 * 60_000L))
        assertEquals(1, PlayerPanelRules.minutesLeft(59 * 60_000L + 50_000L, 60 * 60_000L))
        assertEquals(1, PlayerPanelRules.minutesLeft(70_000L, 60_000L))
    }

    @Test
    fun noReasonNoLabel() {
        assertNull(PlayerPanelRules.exclusionLabel(null, com.fetch.tv.core.streams.ranking.StreamDescriptor()))
        assertEquals(
            "cam or telesync copy",
            PlayerPanelRules.exclusionLabel(ExclusionReason.CAM_OR_TELESYNC, com.fetch.tv.core.streams.ranking.StreamDescriptor())
        )
    }

    @Test
    fun volumeBoostIsALabelledFilterWithinItsSteps() {
        assertNull(AudioExtras.boostFilter(0))
        assertEquals("@fetch-boost:lavfi=[volume=6dB]", AudioExtras.boostFilter(6))
        assertEquals("@fetch-boost:lavfi=[volume=20dB]", AudioExtras.boostFilter(40))
        assertEquals(3, AudioExtras.nextBoost(0, up = true))
        assertEquals(12, AudioExtras.nextBoost(12, up = true))
        assertEquals(6, AudioExtras.nextBoost(9, up = false))
        assertEquals(0, AudioExtras.nextBoost(0, up = false))
        assertEquals(6, AudioExtras.nextBoost(7, up = false))
    }
}
