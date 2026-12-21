package com.fetch.tv.data.repository

import com.fetch.tv.domain.model.Video
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TraktEpisodeMappingTest {
    @Test
    fun anEpisodeKeepsItsSeasonWhenBothSidesNumberTheSameSeasons() {
        // NuvioTV#3439: the addon has 5 more episodes in early seasons than Trakt, and the
        // titles are only "Episode N", so the old whole-show count put S28E1 on S28E6.
        val trakt = show(seasons = 28, episodesPerSeason = { 10 })
        val addon = show(seasons = 28, episodesPerSeason = { season -> if (season <= 5) 9 else 10 })

        val mapped = reverseRemapEpisodeByTitleOrIndex(
            requestedSeason = 28,
            requestedEpisode = 1,
            addonEpisodes = addon,
            traktEpisodes = trakt
        )

        assertEquals(EpisodeMappingEntry(28, 1, "Episode 1"), mapped)
    }

    @Test
    fun splitSeasonsStillMapByPositionAcrossTheShow() {
        // Trakt keeps one 24-episode season; the addon splits it into two of 12.
        val trakt = show(seasons = 1, episodesPerSeason = { 24 })
        val addon = show(seasons = 2, episodesPerSeason = { 12 })

        val mapped = reverseRemapEpisodeByTitleOrIndex(
            requestedSeason = 1,
            requestedEpisode = 13,
            addonEpisodes = addon,
            traktEpisodes = trakt
        )

        assertEquals(EpisodeMappingEntry(2, 1, "Episode 1"), mapped)
    }

    @Test
    fun aUniqueTitleMatchStillWins() {
        val trakt = listOf(EpisodeMappingEntry(1, 1, "Pilot"), EpisodeMappingEntry(1, 2, "The Heist"))
        val addon = listOf(
            EpisodeMappingEntry(1, 1, "Pilot"),
            EpisodeMappingEntry(1, 2, "Recap"),
            EpisodeMappingEntry(1, 3, "The Heist")
        )

        val mapped = reverseRemapEpisodeByTitleOrIndex(
            requestedSeason = 1,
            requestedEpisode = 2,
            addonEpisodes = addon,
            traktEpisodes = trakt
        )

        assertEquals(EpisodeMappingEntry(1, 3, "The Heist"), mapped)
    }

    @Test
    fun theSameNumberingNeedsNoMapping() {
        val both = show(seasons = 2, episodesPerSeason = { 10 })
        assertNull(traktEpisodeFor(2, 3, null, null, both, both))
        assertNull(addonEpisodeFor(2, 3, null, both, both))
    }

    @Test
    fun anAnimeAddonEpisodeScrobblesAsTraktsNumbering() {
        // The addon splits Trakt's one 24-episode season into two of 12: its S2E1 is Trakt's S1E13.
        val trakt = show(seasons = 1, episodesPerSeason = { 24 })
        val addon = show(seasons = 2, episodesPerSeason = { 12 })
        assertEquals(EpisodeMappingEntry(1, 13, "Episode 13"), traktEpisodeFor(2, 1, null, null, addon, trakt))
        // And back, for a resume point or a watched mark read from Trakt.
        assertEquals(EpisodeMappingEntry(2, 1, "Episode 1"), addonEpisodeFor(1, 13, null, addon, trakt))
    }

    @Test
    fun anAddonsVideoIdPicksItsEpisode() {
        val trakt = show(seasons = 1, episodesPerSeason = { 4 })
        val videos = (1..2).flatMap { season ->
            (1..2).map { episode -> Video("kitsu:1:$season:$episode", "Episode $episode", null, null, season = season, episode = episode, overview = null) }
        } + Video("kitsu:1:0:1", "Special", null, null, season = 0, episode = 1, overview = null)
        val addon = videos.toEpisodeMappingEntries()
        // Specials don't count.
        assertEquals(4, addon.size)
        assertEquals(EpisodeMappingEntry(1, 4, "Episode 4"), traktEpisodeFor(9, 9, "kitsu:1:2:2", null, addon, trakt))
    }

    @Test
    fun withoutEitherListThereIsNoMapping() {
        assertNull(traktEpisodeFor(1, 1, null, null, emptyList(), show(1) { 3 }))
        assertNull(addonEpisodeFor(1, 1, null, show(1) { 3 }, emptyList()))
    }

    private fun show(seasons: Int, episodesPerSeason: (Int) -> Int): List<EpisodeMappingEntry> =
        (1..seasons).flatMap { season ->
            (1..episodesPerSeason(season)).map { episode ->
                EpisodeMappingEntry(season, episode, "Episode $episode")
            }
        }
}

class TraktReadRemapTest {
    private fun numbered(seasons: Int, per: Int) = (1..seasons).flatMap { s -> (1..per).map { e -> EpisodeMappingEntry(s, e, "Episode $e") } }

    @Test
    fun traktsResumePointsAndHistoryNameTheAddonsEpisodes() {
        val numberings = mapOf("tt9" to ShowNumberings(addon = numbered(2, 12), trakt = numbered(1, 24)))
        val point = com.fetch.tv.data.tracking.RemotePlayback(
            com.fetch.tv.data.tracking.TrackedItem("tt9", com.fetch.tv.data.tracking.TrackedItem.TYPE_SERIES, 1, 14), 40f, 5L, "Show", null
        )
        val other = point.copy(item = point.item.copy(imdbId = "tt1"))
        val watched = com.fetch.tv.data.tracking.RemoteWatched(
            movies = setOf("tt5"),
            episodes = mapOf("tt9" to setOf(1 to 13), "tt1" to setOf(1 to 13)),
            watchedAt = mapOf("tt9:1:13" to 7L, "tt1:1:13" to 8L)
        )
        val (points, history) = remapTraktReads(listOf(point, other), watched, numberings)
        assertEquals(2 to 2, points[0].item.season to points[0].item.episode)
        // A show without numberings stays as Trakt has it.
        assertEquals(1 to 14, points[1].item.season to points[1].item.episode)
        assertEquals(setOf(2 to 1), history.episodes["tt9"])
        assertEquals(setOf(1 to 13), history.episodes["tt1"])
        assertEquals(mapOf("tt9:2:1" to 7L, "tt1:1:13" to 8L), history.watchedAt)
        assertEquals(setOf("tt5"), history.movies)
    }
}
