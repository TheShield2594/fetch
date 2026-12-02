package com.fetch.tv.core.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the phone hub's "send a title" accepts (#654): ids, and links from the sites people copy from. */
class PhoneTitleLinksTest {
    private fun id(id: String, type: String?) = PhoneTitleRef.Id(id, type)

    @Test
    fun `imdb and cinemeta ids`() {
        assertEquals(id("tt0133093", null), PhoneTitleLinks.parse("tt0133093"))
        assertEquals(id("tt0133093", null), PhoneTitleLinks.parse("  TT0133093 "))
        assertEquals(id("tt0133093", "movie"), PhoneTitleLinks.parse("imdb:tt0133093", "movie"))
        assertEquals(id("tt0903747", "series"), PhoneTitleLinks.parse("tt0903747", "show"))
    }

    @Test
    fun `tmdb ids keep the type they came with`() {
        assertEquals(id("tmdb:603", "movie"), PhoneTitleLinks.parse("tmdb:603", "movie"))
        assertEquals(id("tmdb:1396", null), PhoneTitleLinks.parse("TMDB:1396"))
        // A bare number is read as a TMDB id.
        assertEquals(id("tmdb:603", "movie"), PhoneTitleLinks.parse("603", "film"))
    }

    @Test
    fun `imdb pages`() {
        assertEquals(id("tt0133093", null), PhoneTitleLinks.parse("https://www.imdb.com/title/tt0133093/"))
        assertEquals(id("tt0133093", null), PhoneTitleLinks.parse("https://m.imdb.com/title/tt0133093/?ref_=nv_sr_srsg_0"))
        assertEquals(id("tt0133093", null), PhoneTitleLinks.parse("https://www.imdb.com/de/title/tt0133093/reviews"))
        assertEquals(id("tt0133093", null), PhoneTitleLinks.parse("imdb.com/title/tt0133093"))
        assertNull(PhoneTitleLinks.parse("https://www.imdb.com/name/nm0000206/"))
    }

    @Test
    fun `trakt pages are slugs to look up`() {
        assertEquals(PhoneTitleRef.TraktSlug("the-matrix-1999", "movie"), PhoneTitleLinks.parse("https://trakt.tv/movies/the-matrix-1999"))
        assertEquals(
            PhoneTitleRef.TraktSlug("breaking-bad", "series"),
            PhoneTitleLinks.parse("https://trakt.tv/shows/breaking-bad/seasons/1/episodes/1")
        )
        assertNull(PhoneTitleLinks.parse("https://trakt.tv/users/someone/lists/favourites"))
    }

    @Test
    fun `tmdb pages`() {
        assertEquals(id("tmdb:603", "movie"), PhoneTitleLinks.parse("https://www.themoviedb.org/movie/603-the-matrix"))
        assertEquals(id("tmdb:1396", "series"), PhoneTitleLinks.parse("https://www.themoviedb.org/tv/1396-breaking-bad/season/1?language=en"))
        assertEquals(id("tmdb:603", "movie"), PhoneTitleLinks.parse("https://themoviedb.org/movie/603"))
        assertNull(PhoneTitleLinks.parse("https://www.themoviedb.org/person/6384-keanu-reeves"))
    }

    @Test
    fun `stremio links`() {
        assertEquals(id("tt0133093", "movie"), PhoneTitleLinks.parse("https://web.stremio.com/#/detail/movie/tt0133093"))
        assertEquals(id("tt0903747", "series"), PhoneTitleLinks.parse("stremio:///detail/series/tt0903747/tt0903747%3A1%3A1"))
        assertEquals(id("kitsu:1", "series"), PhoneTitleLinks.parse("stremio:///detail/series/kitsu%3A1"))
    }

    @Test
    fun `an addon id needs the type of the result it came from`() {
        assertEquals(id("kitsu:5114", "series"), PhoneTitleLinks.parse("kitsu:5114", "series"))
        assertNull(PhoneTitleLinks.parse("kitsu:5114"))
    }

    @Test
    fun `anything else is not a title`() {
        assertNull(PhoneTitleLinks.parse(""))
        assertNull(PhoneTitleLinks.parse("the matrix"))
        assertNull(PhoneTitleLinks.parse("https://example.com/title/tt0133093"))
        assertNull(PhoneTitleLinks.parse("javascript:alert(1)"))
        assertNull(PhoneTitleLinks.parse("ftp://imdb.com/title/tt0133093"))
        assertNull(PhoneTitleLinks.parse("tt" + "1".repeat(3000)))
        assertNull(PhoneTitleLinks.parse("<script>", "movie"))
    }

    @Test
    fun `type words`() {
        assertEquals("movie", PhoneTitleLinks.normalizeType("Movies"))
        assertEquals("series", PhoneTitleLinks.normalizeType("tv"))
        assertNull(PhoneTitleLinks.normalizeType("channel"))
        assertNull(PhoneTitleLinks.normalizeType(null))
    }
}
