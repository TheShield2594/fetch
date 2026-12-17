package com.fetch.tv.data.tmdb

import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Discover's rules and TMDB source, as the Android TV's `DiscoverBrowse` and `DiscoverTmdb` tests have them. */
class TmdbDiscoverTest {
    private val asked = mutableListOf<String>()

    private fun discover(answers: Map<String, String>, key: String? = "k3y") = TmdbDiscover(
        HttpTransport { request ->
            asked += request.url
            val path = request.url.removePrefix(TmdbCertifications.DEFAULT_BASE_URL + "/").substringBefore('?')
            answers[path]?.let { HttpResponse(200, it) } ?: HttpResponse(404, "")
        },
        apiKey = { key }
    )

    @Test
    fun `the Year filter offers this year - five decades - then everything before`() {
        val ranges = DiscoverRules.yearRanges(2026)
        assertEquals(DiscoverYearRange(2026, 2026), ranges.first())
        assertEquals(DiscoverYearRange(2020, 2029), ranges[1])
        assertEquals(DiscoverYearRange(1980, 1989), ranges[5])
        assertEquals(DiscoverYearRange(null, 1979), ranges.last())
        assertEquals(7, ranges.size)
        assertTrue(1979 in ranges.last() && 1980 !in ranges.last())
    }

    @Test
    fun `sorts map to TMDB's fields for films and shows`() {
        assertEquals("popularity.desc", DiscoverRules.sortBy(DiscoverSort.CATALOG, "movie"))
        assertEquals("vote_average.desc", DiscoverRules.sortBy(DiscoverSort.RATING, "series"))
        assertEquals("primary_release_date.desc", DiscoverRules.sortBy(DiscoverSort.NEWEST, "movie"))
        assertEquals("first_air_date.desc", DiscoverRules.sortBy(DiscoverSort.NEWEST, "series"))
        assertEquals("title.asc", DiscoverRules.sortBy(DiscoverSort.TITLE, "movie"))
        assertEquals("name.asc", DiscoverRules.sortBy(DiscoverSort.TITLE, "series"))
    }

    @Test
    fun `a vote floor keeps one-vote titles out of ratings and sorts`() {
        assertNull(DiscoverRules.minVotes(DiscoverFilters()))
        assertEquals(200, DiscoverRules.minVotes(DiscoverFilters(sort = DiscoverSort.RATING)))
        assertEquals(20, DiscoverRules.minVotes(DiscoverFilters(minRating = 7)))
        assertEquals(20, DiscoverRules.minVotes(DiscoverFilters(sort = DiscoverSort.TITLE)))
    }

    @Test
    fun `Newest stops at today - inside the Year filter's range too`() {
        assertEquals(null to null, DiscoverRules.dateBounds(DiscoverFilters(), "2026-12-17"))
        assertEquals(null to "2026-12-17", DiscoverRules.dateBounds(DiscoverFilters(sort = DiscoverSort.NEWEST), "2026-12-17"))
        val decade = DiscoverFilters(yearRange = DiscoverYearRange(2020, 2029), sort = DiscoverSort.NEWEST)
        assertEquals("2020-01-01" to "2026-12-17", DiscoverRules.dateBounds(decade, "2026-12-17"))
        val old = DiscoverFilters(yearRange = DiscoverYearRange(1990, 1999), sort = DiscoverSort.NEWEST)
        assertEquals("1990-01-01" to "1999-12-31", DiscoverRules.dateBounds(old, "2026-12-17"))
    }

    @Test
    fun `pages count from one and merges take a title from each in turn`() {
        assertEquals(1, DiscoverRules.tmdbPage(0))
        assertEquals(2, DiscoverRules.tmdbPage(20))
        assertEquals(listOf("a1", "b1", "c1", "a2", "c2", "a3"), DiscoverRules.interleave(listOf(listOf("a1", "a2", "a3"), listOf("b1"), listOf("c1", "c2"))))
    }

    @Test
    fun `popular and trending catalogs make the shelf - top and hot only as words`() {
        assertTrue(DiscoverRules.isTrending("top", "Popular"))
        assertTrue(DiscoverRules.isTrending("tmdb.trending", "Trending"))
        assertTrue(DiscoverRules.isTrending("x", "Hot right now"))
        assertFalse(DiscoverRules.isTrending("stopmotion", "Laptop picks"))
        assertFalse(DiscoverRules.isTrending("year", "By year"))
    }

    @Test
    fun `a page sends genre - year - rating and sort - and reads titles`() = runTest {
        val answers = mapOf(
            "discover/movie" to """{"total_pages":3,"results":[
                {"id":1,"title":"Heat","poster_path":"/h.jpg","release_date":"1995-12-15"},
                {"id":1,"title":"Heat again"},
                {"id":2,"original_title":"Untitled original","backdrop_path":"/b.jpg"},
                {"id":3}]}"""
        )
        val filters = DiscoverFilters(DiscoverYearRange(1990, 1999), minRating = 7, sort = DiscoverSort.RATING)
        val page = discover(answers).page("movie", 80, filters, page = 1, language = "en-US", today = "2026-12-17")!!
        val url = asked.single()
        listOf(
            "language=en-US", "page=1", "sort_by=vote_average.desc", "primary_release_date.gte=1990-01-01",
            "primary_release_date.lte=1999-12-31", "vote_count.gte=200", "vote_average.gte=7", "with_genres=80"
        ).forEach { assertTrue(it in url, "$it in $url") }
        assertEquals(listOf(1, 2), page.titles.map { it.id })
        assertEquals(TmdbPeople.IMAGE_BASE + "w500/h.jpg", page.titles[0].poster)
        assertEquals(1995, page.titles[0].year)
        assertEquals(TmdbPeople.IMAGE_BASE + "w780/b.jpg", page.titles[1].poster)
        assertTrue(page.hasMore)
    }

    @Test
    fun `shows use first air dates - the last page has no more - no key asks nothing`() = runTest {
        val answers = mapOf("discover/tv" to """{"total_pages":2,"results":[{"id":9,"name":"Show","first_air_date":"2019-04-01"}]}""")
        val page = discover(answers).page("series", null, DiscoverFilters(sort = DiscoverSort.NEWEST), 2, "en-US", "2026-12-17")!!
        assertTrue("first_air_date.lte=2026-12-17" in asked.single())
        assertEquals("series", page.titles.single().type)
        assertFalse(page.hasMore)
        assertNull(discover(answers, key = "").page("series", null, DiscoverFilters(), 1, "en-US", "2026-12-17"))
        assertEquals(1, asked.size)
    }

    @Test
    fun `genres are read once - blank and repeated names left out`() = runTest {
        val service = discover(mapOf("genre/movie/list" to """{"genres":[{"id":28,"name":"Action"},{"id":1,"name":" "},{"id":2,"name":"action"},{"id":35,"name":"Comedy"}]}"""))
        assertEquals(listOf("Action" to 28, "Comedy" to 35), service.genres("movie", "en-US"))
        service.genres("movie", "en-US")
        assertEquals(1, asked.size)
        assertNull(service.genres("series", "en-US"))
    }

    @Test
    fun `Discover follows the website's TMDB switch and language`() {
        fun setting(value: Any) = JsonObject(mapOf("type" to JsonPrimitive("x"), "value" to if (value is Boolean) JsonPrimitive(value) else JsonPrimitive(value.toString())))
        fun settings(vararg pairs: Pair<String, JsonObject>) =
            JsonObject(mapOf("features" to JsonObject(mapOf(SyncedTmdbTrailers.FEATURE to JsonObject(mapOf(*pairs))))))
        assertFalse(SyncedTmdbDiscover.of(settings()).enabled)
        assertEquals(SyncedTmdbDiscover(true, "de"), SyncedTmdbDiscover.of(settings("tmdb_enabled" to setting(true), "tmdb_language" to setting("de"))))
        assertEquals("en", SyncedTmdbDiscover.of(JsonObject(emptyMap())).language)
    }
}
