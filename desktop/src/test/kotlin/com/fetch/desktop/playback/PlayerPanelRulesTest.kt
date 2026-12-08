package com.fetch.desktop.playback

import com.fetch.desktop.player.AudioExtras
import com.fetch.tv.core.player.MpvAudioDynamicsFilter
import com.fetch.tv.core.streams.ranking.ExclusionReason
import com.fetch.tv.domain.model.Video
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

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
        // The boost rides inside the shared dynamics filter, as on TV (#633); the desktop's cap is louder.
        assertNull(MpvAudioDynamicsFilter.graph(0, nightMode = false, maxDb = AudioExtras.BOOST_MAX_DB))
        assertEquals(
            "alimiter=level_in=1.9953:limit=0.9441:attack=5:release=80:level=0:latency=1",
            MpvAudioDynamicsFilter.graph(6, nightMode = false, maxDb = AudioExtras.BOOST_MAX_DB)
        )
        assertEquals(
            MpvAudioDynamicsFilter.graph(20, nightMode = false, maxDb = AudioExtras.BOOST_MAX_DB),
            MpvAudioDynamicsFilter.graph(40, nightMode = false, maxDb = AudioExtras.BOOST_MAX_DB)
        )
        assertEquals(3, AudioExtras.nextBoost(0, up = true))
        assertEquals(12, AudioExtras.nextBoost(12, up = true))
        assertEquals(6, AudioExtras.nextBoost(9, up = false))
        assertEquals(0, AudioExtras.nextBoost(0, up = false))
        assertEquals(6, AudioExtras.nextBoost(7, up = false))
    }

    @Test
    fun theBoostsLabelledEntryCannotCollideWithTheSilenceFilters() {
        // Both live in the one af chain, and the boost is swapped in place (af remove, then af
        // add): only distinct labels keep that swap from touching the silence filter, whatever
        // order the effects apply them in (#967).
        assertNotEquals(AudioExtras.SILENCE_FILTER_LABEL, MpvAudioDynamicsFilter.LABEL)
        // A boost set before a file loads ends up in the chain beside the silence filter, not in
        // place of it, because the entry is labelled and applied after the load, never as --af.
        assertTrue(
            MpvAudioDynamicsFilter.commands(6, nightMode = false, maxDb = AudioExtras.BOOST_MAX_DB).any { cmd ->
                cmd.size == 3 && cmd[0] == "af" && cmd[1] == "remove" && cmd[2] == "@${MpvAudioDynamicsFilter.LABEL}"
            }
        )
    }
}
