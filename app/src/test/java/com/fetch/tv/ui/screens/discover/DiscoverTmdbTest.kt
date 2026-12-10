package com.fetch.tv.ui.screens.discover

import com.fetch.tv.data.remote.api.TmdbDiscoverResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** How Discover's filters become a TMDB discover query, and TMDB results Discover cards. */
class DiscoverTmdbTest {

    private val today = LocalDate.of(2026, 6, 15)

    @Test
    fun `sorts map to TMDB's fields for each media type`() {
        assertEquals("popularity.desc", discoverTmdbSortBy(DiscoverSort.CATALOG, "movie"))
        assertEquals("vote_average.desc", discoverTmdbSortBy(DiscoverSort.RATING, "series"))
        assertEquals("primary_release_date.desc", discoverTmdbSortBy(DiscoverSort.NEWEST, "movie"))
        assertEquals("first_air_date.desc", discoverTmdbSortBy(DiscoverSort.NEWEST, "series"))
        assertEquals("title.asc", discoverTmdbSortBy(DiscoverSort.TITLE, "movie"))
        assertEquals("name.asc", discoverTmdbSortBy(DiscoverSort.TITLE, "series"))
    }

    @Test
    fun `popularity needs no vote floor, a rating sort needs the top-rated one`() {
        assertNull(discoverTmdbMinVotes(DiscoverFilters()))
        assertEquals(DISCOVER_TMDB_TOP_RATED_MIN_VOTES, discoverTmdbMinVotes(DiscoverFilters(sort = DiscoverSort.RATING)))
        assertEquals(DISCOVER_TMDB_MIN_VOTES, discoverTmdbMinVotes(DiscoverFilters(minRating = 7)))
        assertEquals(DISCOVER_TMDB_MIN_VOTES, discoverTmdbMinVotes(DiscoverFilters(sort = DiscoverSort.NEWEST)))
    }

    @Test
    fun `date bounds follow the year range, and Newest stops at today`() {
        assertEquals(null to null, discoverTmdbDateBounds(DiscoverFilters(), today))
        assertEquals(
            "1990-01-01" to "1999-12-31",
            discoverTmdbDateBounds(DiscoverFilters(yearRange = DiscoverYearRange(1990, 1999)), today)
        )
        assertEquals(null to "2026-06-15", discoverTmdbDateBounds(DiscoverFilters(sort = DiscoverSort.NEWEST), today))
        assertEquals(
            "2020-01-01" to "2026-06-15",
            discoverTmdbDateBounds(DiscoverFilters(yearRange = DiscoverYearRange(2020, 2030), sort = DiscoverSort.NEWEST), today)
        )
        assertEquals(
            "2020-01-01" to null,
            discoverTmdbDateBounds(DiscoverFilters(yearRange = DiscoverYearRange(2020, null)), today)
        )
    }

    @Test
    fun `a cursor's skip is a TMDB page counted from one`() {
        assertEquals(1, discoverTmdbPage(0))
        assertEquals(2, discoverTmdbPage(DISCOVER_TMDB_PAGE_SIZE))
        assertEquals(3, discoverTmdbPage(2 * DISCOVER_TMDB_PAGE_SIZE + 5))
    }

    @Test
    fun `a result goes by its IMDb id when it has one, and by its TMDB id otherwise`() {
        val result = TmdbDiscoverResult(
            id = 603,
            title = "The Matrix",
            posterPath = "/p.jpg",
            releaseDate = "1999-03-31",
            voteAverage = 8.2,
            voteCount = 25000,
            genreIds = listOf(28, 99)
        )
        val withImdb = result.toDiscoverPreview("movie", "tt0133093", mapOf(28 to "Action"))!!
        assertEquals("tt0133093", withImdb.id)
        assertEquals("1999", withImdb.releaseInfo)
        assertEquals(listOf("Action"), withImdb.genres)
        assertEquals(8.2f, withImdb.imdbRating!!, 0.001f)
        assertEquals("https://image.tmdb.org/t/p/w500/p.jpg", withImdb.poster)

        assertEquals("tmdb:603", result.toDiscoverPreview("movie", null, emptyMap())!!.id)
    }

    @Test
    fun `no votes is no rating, and no title is no card`() {
        assertNull(TmdbDiscoverResult(id = 1, name = "Show", voteAverage = 0.0, voteCount = 0).toDiscoverPreview("series", null, emptyMap())!!.imdbRating)
        assertNull(TmdbDiscoverResult(id = 2).toDiscoverPreview("movie", null, emptyMap()))
    }

    @Test
    fun `a lookup cancelled by another load falls back to the TMDB id`() = kotlinx.coroutines.runBlocking {
        val api = io.mockk.mockk<com.fetch.tv.data.remote.api.TmdbApi> {
            io.mockk.coEvery {
                discoverMovies(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns retrofit2.Response.success(
                com.fetch.tv.data.remote.api.TmdbDiscoverResponse(
                    page = 1,
                    results = listOf(TmdbDiscoverResult(id = 603, title = "The Matrix")),
                    totalPages = 1
                )
            )
        }
        val service = io.mockk.mockk<com.fetch.tv.core.tmdb.TmdbService> {
            // The shared lookup's owner was cancelled; this load is not.
            io.mockk.coEvery { tmdbToImdb(any(), any()) } throws kotlinx.coroutines.CancellationException("another load")
        }
        val source = DiscoverTmdbSource(api, service, io.mockk.mockk(relaxed = true), "key") { today }

        val row = source.page("movie", null, DiscoverFilters(), 0, DiscoverTmdbConfig("en-US", emptyMap()))

        assertEquals(listOf("tmdb:603"), row!!.items.map { it.id })
    }
}
