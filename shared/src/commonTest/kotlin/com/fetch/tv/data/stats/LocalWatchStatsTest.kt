package com.fetch.tv.data.stats

import com.fetch.tv.data.history.CaughtUpShow
import com.fetch.tv.data.history.FinishedTitle
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.remote.dto.trakt.TraktIdsDto
import com.fetch.tv.data.remote.dto.trakt.TraktMovieDto
import com.fetch.tv.data.remote.dto.trakt.TraktShowDto
import com.fetch.tv.data.remote.dto.trakt.TraktWatchedMovieItemDto
import com.fetch.tv.data.remote.dto.trakt.TraktWatchedShowEpisodeDto
import com.fetch.tv.data.remote.dto.trakt.TraktWatchedShowItemDto
import com.fetch.tv.data.remote.dto.trakt.TraktWatchedShowSeasonDto
import com.fetch.tv.data.tracking.RemoteWatched
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** The Android TV's `LocalWatchStatsTest`, for the shared copy the Apple TV uses, and the Apple TV's history sources. */
class LocalWatchStatsTest {
    private val zone = TimeZone.UTC
    private val today = LocalDate(2026, 11, 4)

    private fun at(date: String): Long = LocalDate.parse(date).toEpochDays() * 86_400_000L + 20 * 3_600_000L

    private fun movie(id: String, date: String) = LocalWatch(id, WatchKind.MOVIE, at(date))
    private fun episode(id: String, date: String) = LocalWatch(id, WatchKind.EPISODE, at(date))

    @Test
    fun streaksCountConsecutiveDaysAndTheCurrentOneOnlyWhenItReachesToday() {
        val days = listOf("2026-10-01", "2026-10-02", "2026-10-03", "2026-11-03", "2026-11-04").map(LocalDate::parse)

        assertEquals(3 to 2, LocalWatchStats.streaks(days, today))
        assertEquals(3 to 0, LocalWatchStats.streaks(days.dropLast(1), today))
        assertEquals(0 to 0, LocalWatchStats.streaks(emptyList(), today))
    }

    @Test
    fun totalsCountEachMovieAndEpisodeOnce() {
        val history = LocalWatchHistory(
            watches = listOf(movie("tt1", "2026-11-01"), episode("tt2", "2026-11-02"), episode("tt2", "2026-01-01")),
            titles = emptyMap()
        )

        val totals = LocalWatchStats.totals(history, at("2026-11-04"))

        assertEquals(1, totals.totalMovies)
        assertEquals(2, totals.totalEpisodes)
        assertEquals(2, totals.playsThisWeek)
    }

    @Test
    fun twelveMonthsEndWithThisOneGenresCountTitlesTopRatedIsByCommunityScore() {
        val history = LocalWatchHistory(
            watches = listOf(
                movie("tt1", "2026-11-01"),
                episode("tt2", "2026-11-02"),
                episode("tt2", "2026-10-02"),
                movie("tt3", "2025-01-01")
            ),
            titles = mapOf(
                "tt1" to LocalTitle("tt1", "movie", "One", genres = listOf("Drama", "Crime"), rating = 7.0),
                "tt2" to LocalTitle("tt2", "series", "Two", genres = listOf("drama"), rating = 8.5),
                "tt3" to LocalTitle("tt3", "movie", "Three", genres = listOf("Comedy"))
            )
        )

        val detailed = LocalWatchStats.detailed(history, today, zone)

        assertEquals(12, detailed.monthly.size)
        assertEquals("2025-12", detailed.monthly.first().month)
        assertEquals("2026-11", detailed.monthly.last().month)
        assertEquals(1, detailed.monthly.last().movies)
        assertEquals(1, detailed.monthly.last().episodes)
        assertEquals(1, detailed.monthly[10].episodes)
        assertEquals("Drama", detailed.genreDistribution.first().genre)
        assertEquals(2, detailed.genreDistribution.first().count)
        assertEquals(listOf("tt2", "tt1"), detailed.topRated.map { it.imdbId })
    }

    @Test
    fun undatedWatchesCountInTheTotalsButNotByDay() {
        val history = LocalWatchHistory(listOf(movie("tt1", "2026-11-04"), LocalWatch("tt2", WatchKind.EPISODE, 0L)), emptyMap())

        assertTrue(history.datesPartial)
        assertEquals(1, LocalWatchStats.totals(history, at("2026-11-04")).totalEpisodes)
        val detailed = LocalWatchStats.detailed(history, today, zone)
        assertEquals(0, detailed.monthly.sumOf { it.episodes })
        assertEquals(1, detailed.currentStreak)
        assertEquals(0, LocalWatchStats.yearInReview(history, 1970, zone).totalEpisodes)
    }

    @Test
    fun aYearInReviewCountsThatYearsWatchesRuntimeGenresAndBusiestMonth() {
        val history = LocalWatchHistory(
            watches = listOf(episode("tt2", "2026-03-01"), episode("tt2", "2026-03-08"), movie("tt1", "2026-05-01"), movie("tt1", "2025-05-01")),
            titles = mapOf(
                "tt1" to LocalTitle("tt1", "movie", "One", genres = listOf("Drama"), runtimeMinutes = 120),
                "tt2" to LocalTitle("tt2", "series", "Two", genres = listOf("Comedy"), runtimeMinutes = 30)
            )
        )

        val review = LocalWatchStats.yearInReview(history, 2026, zone)

        assertEquals(1, review.totalMovies)
        assertEquals(2, review.totalEpisodes)
        assertEquals(180, review.totalRuntimeMinutes)
        assertEquals(2, review.busiestMonth)
        assertEquals("Comedy", review.topGenres.first().genre)
        assertTrue(review.topRated.isEmpty())
    }

    @Test
    fun anEmptyYearHasNoBusiestMonth() {
        assertNull(LocalWatchStats.yearInReview(LocalWatchHistory(emptyList(), emptyMap()), 2020, zone).busiestMonth)
    }

    @Test
    fun traktsWatchedMoviesAndShowsBecomeOneHistoryWithTheirDetails() {
        val history = LocalWatchHistories.fromTrakt(
            movies = listOf(
                TraktWatchedMovieItemDto(
                    plays = 2,
                    lastWatchedAt = "2026-11-01T20:00:00.000Z",
                    movie = TraktMovieDto(title = "One", ids = TraktIdsDto(imdb = "tt1"), runtime = 110, rating = 7.9, genres = listOf("drama"))
                )
            ),
            shows = listOf(
                TraktWatchedShowItemDto(
                    show = TraktShowDto(title = "Two", ids = TraktIdsDto(tmdb = 42), runtime = 45, genres = listOf("comedy")),
                    seasons = listOf(
                        TraktWatchedShowSeasonDto(
                            number = 1,
                            episodes = listOf(
                                TraktWatchedShowEpisodeDto(number = 1, plays = 1, lastWatchedAt = "2026-10-01T20:00:00.000Z"),
                                TraktWatchedShowEpisodeDto(number = 2, plays = 1, lastWatchedAt = null)
                            )
                        )
                    )
                )
            ),
            poster = { it?.firstOrNull() },
            parseMs = { if (it == null) null else 5L }
        )

        assertEquals(1, history.watches.count { it.kind == WatchKind.MOVIE })
        assertEquals(2, history.watches.count { it.kind == WatchKind.EPISODE && it.titleId == "tmdb:42" })
        assertEquals(2, history.watches.single { it.kind == WatchKind.MOVIE }.plays)
        assertEquals(110, history.titles.getValue("tt1").runtimeMinutes)
        assertEquals(listOf("comedy"), history.titles.getValue("tmdb:42").genres)
        assertTrue(history.datesPartial)
    }

    @Test
    fun aServicesWatchedListIsDatedWhereItSays() {
        val history = LocalWatchHistories.fromRemote(
            RemoteWatched(
                movies = setOf("tt1"),
                episodes = mapOf("tt2" to setOf(1 to 1, 1 to 2), "tt3" to emptySet()),
                watchedAt = mapOf("tt1" to 10L, "tt2:1:2" to 20L),
                showTitles = mapOf("tt2" to "Two")
            )
        )

        assertEquals(setOf("tt1", "tt2"), history.titles.keys)
        assertEquals("Two", history.titles.getValue("tt2").name)
        assertEquals(10L, history.watches.single { it.kind == WatchKind.MOVIE }.watchedAtMs)
        assertEquals(listOf(0L, 20L), history.watches.filter { it.kind == WatchKind.EPISODE }.map { it.watchedAtMs }.sorted())
    }

    @Test
    fun theDevicesOwnHistoryCountsEveryWatchedVideoAndDatesWhatItCan() {
        val file = ProgressFile(
            entries = listOf(
                ProgressEntry("tt2", "series", "Two", poster = "p2", videoId = "tt2:1:3", positionMs = 0, durationMs = 0, lastWatched = 300, upNext = true),
                ProgressEntry("tt4", "series", "Four", videoId = "tt4:2:1", positionMs = 900, durationMs = 1000, lastWatched = 400)
            ),
            watched = listOf("tt1", "tt2:1:1", "tt2:1:2", "tt4:2:1", "tt5", "kitsu:7:3"),
            finished = listOf(FinishedTitle("tt1", "movie", "One", at = 100), FinishedTitle("tt5", "series", "Five", at = 50)),
            caughtUp = listOf(CaughtUpShow("tt2", "series", "Two", lastVideoId = "tt2:1:2", at = 200))
        )

        val history = LocalWatchHistories.fromProgress(file)

        // tt5 is a series marked watched with no episode in it: nothing to count.
        assertEquals(setOf("tt1", "tt2", "tt4", "kitsu:7"), history.titles.keys)
        assertEquals(1, history.watches.count { it.kind == WatchKind.MOVIE })
        assertEquals(4, history.watches.count { it.kind == WatchKind.EPISODE })
        assertEquals(100L, history.watches.single { it.titleId == "tt1" }.watchedAtMs)
        assertEquals(listOf(0L, 200L), history.watches.filter { it.titleId == "tt2" }.map { it.watchedAtMs }.sorted())
        assertEquals(400L, history.watches.single { it.titleId == "tt4" }.watchedAtMs)
        assertEquals("Two", history.titles.getValue("tt2").name)
        assertEquals("p2", history.titles.getValue("tt2").poster)
        assertEquals("series", history.titles.getValue("kitsu:7").type)
    }

    @Test
    fun detailsAreLookedUpForTheMostRecentTitlesWithoutGenres() {
        val watches = (1..LocalWatchStats.MAX_DETAIL_LOOKUPS + 2).map { LocalWatch("tt$it", WatchKind.MOVIE, it.toLong()) }
        val titles = watches.associate { it.titleId to LocalTitle(it.titleId, "movie", it.titleId) } +
            ("tt1" to LocalTitle("tt1", "movie", "One", genres = listOf("Drama")))
        val history = LocalWatchHistory(watches, titles)

        val wanted = LocalWatchStats.titlesToLookUp(history)
        assertEquals(LocalWatchStats.MAX_DETAIL_LOOKUPS, wanted.size)
        assertEquals("tt${LocalWatchStats.MAX_DETAIL_LOOKUPS + 2}", wanted.first().id)
        assertFalse(wanted.any { it.id == "tt1" })

        val detailed = LocalWatchStats.withDetails(history, listOf(LocalTitle("tt2", "movie", "Two", poster = "p", genres = listOf("Comedy"), rating = 6.0)))
        assertTrue(detailed.detailsPartial)
        assertEquals("Two", detailed.titles.getValue("tt2").name)
        assertEquals(listOf("Comedy"), detailed.titles.getValue("tt2").genres)
        assertEquals("One", detailed.titles.getValue("tt1").name)
    }

    @Test
    fun episodeAndPrefixedIdsReduceToTheirTitle() {
        assertEquals("tt1", titleIdOf("tt1:2:3"))
        assertEquals("tmdb:42", titleIdOf("tmdb:42:1:1"))
    }
}
