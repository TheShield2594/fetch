package com.fetch.tv.domain.livetv

import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.CatalogExtra
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.Video
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveTvTest {
    private fun catalog(type: String = "tv", vararg extra: CatalogExtra, required: List<String> = emptyList()) =
        CatalogDescriptor(ContentType.fromString(type), rawType = type, id = "channels", name = "Channels", extra = extra.toList(), extraRequired = required)

    private fun video(title: String, released: String?, runtime: Int? = null) =
        Video(id = title, title = title, released = released, thumbnail = null, season = null, episode = null, overview = null, runtime = runtime)

    private fun preview(id: String, name: String = id) = MetaPreview(
        id = id, type = ContentType.TV, rawType = "tv", name = name, poster = "p.png", posterShape = PosterShape.SQUARE,
        background = null, logo = null, description = null, releaseInfo = null, imdbRating = null, genres = emptyList()
    )

    @Test
    fun `tv catalogs are live unless they need what the guide can't pick`() {
        assertTrue(LiveTvAddons.isLiveCatalog(catalog()))
        assertFalse(LiveTvAddons.isLiveCatalog(catalog("movie")))
        assertFalse(LiveTvAddons.isLiveCatalog(catalog(extra = arrayOf(CatalogExtra("search", isRequired = true)))))
        // A required genre is fine with options to pick from, and the guide then has no All.
        val genre = catalog(extra = arrayOf(CatalogExtra("genre", isRequired = true, options = listOf("News", " "))))
        assertTrue(LiveTvAddons.isLiveCatalog(genre))
        assertTrue(LiveTvAddons.genreRequired(genre))
        assertEquals(listOf("News"), LiveTvAddons.genres(genre))
        assertFalse(LiveTvAddons.isLiveCatalog(catalog(extra = arrayOf(CatalogExtra("genre", isRequired = true)))))
        assertFalse(LiveTvAddons.isLiveCatalog(catalog(required = listOf("country"))))
    }

    @Test
    fun `a channel takes the logo or poster and its tvg-id from its id`() {
        val channel = LiveTvAddons.channelOf("src", "tv", preview("iptv:bbc1.uk", "BBC One"))
        assertEquals("p.png", channel.logo)
        assertEquals("bbc1.uk", channel.tvgId)
        assertEquals("src|iptv:bbc1.uk", channel.key)
        assertNull(LiveTvAddons.channelOf("src", "tv", preview("plain")).tvgId)
    }

    @Test
    fun `paging keeps the first of each channel`() {
        val first = listOf(LiveChannel("s", "a", "tv", "A"), LiveChannel("s", "b", "tv", "B"))
        val page = listOf(LiveChannel("s", "b", "tv", "B again"), LiveChannel("s", "", "tv", "Blank"), LiveChannel("s", "c", "tv", "C"))
        assertEquals(listOf("A", "B", "C"), LiveTvAddons.added(first, page).map { it.name })
    }

    @Test
    fun `a programme's thumbnail is its picture when it is an address`() {
        val pictures = LiveTvAddons.programmesFromVideos(
            "k",
            listOf(
                video("News", "2026-12-18T20:00:00Z").copy(thumbnail = " https://img/news.jpg "),
                video("Film", "2026-12-18T20:30:00Z").copy(thumbnail = "film.jpg")
            )
        ).map { it.image }
        assertEquals(listOf<String?>("https://img/news.jpg", null), pictures)
    }

    @Test
    fun `programmes run for their runtime or until the next one starts`() {
        val programmes = LiveTvAddons.programmesFromVideos(
            "k",
            listOf(
                video("Late", "2026-12-18T22:00:00Z"),
                video("News", "2026-12-18T20:00:00Z", runtime = 30),
                video("Film", "2026-12-18T20:30:00Z"),
                video("Archive", null),
                video(" ", "2026-12-18T23:00:00Z")
            )
        )
        assertEquals(listOf("News", "Film", "Late"), programmes.map { it.title })
        val news = programmes[0]
        assertEquals(30 * 60_000L, news.endMs - news.startMs)
        assertEquals(programmes[2].startMs, programmes[1].endMs)
        assertEquals(LiveTvAddons.LAST_PROGRAMME_FALLBACK_MS, programmes[2].endMs - programmes[2].startMs)
    }

    @Test
    fun `now and next come from the programmes around now`() {
        val a = LiveProgramme("k", "A", 0, 100)
        val b = LiveProgramme("k", "B", 100, 200)
        assertEquals(a to b, LiveTvAddons.nowAndNext(listOf(b, a), 50))
        assertEquals(null to a, LiveTvAddons.nowAndNext(listOf(a, b), -10))
        assertEquals(null to null, LiveTvAddons.nowAndNext(listOf(a, b), 250))
    }

    @Test
    fun `the guide window starts on a half hour and stays within a day`() {
        val now = 10 * LiveGuideWindow.SLOT_MS + 1234
        assertEquals(10 * LiveGuideWindow.SLOT_MS, LiveGuideWindow.startFor(now))
        assertEquals(LiveGuideWindow.startFor(now), LiveGuideWindow.shift(LiveGuideWindow.startFor(now), -1, now))
        assertEquals(LiveGuideWindow.startFor(now) + LiveGuideWindow.SLOT_MS, LiveGuideWindow.shift(LiveGuideWindow.startFor(now), 1, now))
        assertEquals(LiveGuideWindow.latestStart(now), LiveGuideWindow.shift(LiveGuideWindow.startFor(now), 1_000, now))
    }
}
