package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeFilterTest {

    private fun meta(id: String, type: String) = MetaSummary(id, type, id, null, null)

    private fun row(type: String, vararg items: MetaSummary) =
        CatalogRow(CatalogSummary("addon", type, "top-$type", "Top"), "Top", items.toList())

    @Test
    fun `a movie or show catalog stays or goes whole`() {
        val movies = row("movie", meta("m1", "movie"))
        val anime = row("anime", meta("a1", "series"))
        assertEquals(movies, HomeFilter.row(HomeFilter.MOVIES, movies))
        assertNull(HomeFilter.row(HomeFilter.SHOWS, movies))
        // An anime catalog's titles are series, but it is Anime's, not Shows'.
        assertNull(HomeFilter.row(HomeFilter.SHOWS, anime))
        assertEquals(anime, HomeFilter.row(HomeFilter.ANIME, anime))
        assertEquals(movies, HomeFilter.row(HomeFilter.ALL, movies))
    }

    @Test
    fun `a mixed list keeps the titles of the filter's type`() {
        val list = row("trakt", meta("m1", "movie"), meta("s1", "series"), meta("m2", "movie"))
        assertEquals(listOf("m1", "m2"), HomeFilter.row(HomeFilter.MOVIES, list)?.items?.map { it.id })
        assertEquals(listOf("s1"), HomeFilter.row(HomeFilter.SHOWS, list)?.items?.map { it.id })
        assertNull(HomeFilter.row(HomeFilter.ANIME, list))
    }

    @Test
    fun `filters are offered only with more than one kind of title`() {
        assertEquals(emptyList<String>(), HomeFilter.available(listOf("movie", "movie")))
        assertEquals(listOf(HomeFilter.ALL, HomeFilter.MOVIES, HomeFilter.SHOWS), HomeFilter.available(listOf("movie", "series", "tv")))
        assertEquals(
            listOf(HomeFilter.ALL, HomeFilter.MOVIES, HomeFilter.SHOWS, HomeFilter.ANIME),
            HomeFilter.available(HomeFilter.rowTypes(listOf(row("anime", meta("a", "series")), row("mixed", meta("m", "movie"), meta("s", "Series")))))
        )
    }

    @Test
    fun `the Android TV's stored name is read and written with All as none`() {
        val settings = Json.parseToJsonElement(
            """{"features":{"layout_settings":{"home_content_filter":{"type":"string","value":"SHOWS"},"other":{"type":"boolean","value":true}}}}"""
        ).jsonObject
        assertEquals(HomeFilter.SHOWS, HomeFilter.from(settings))
        assertEquals(HomeFilter.ALL, HomeFilter.from(JsonObject(emptyMap())))
        assertEquals(HomeFilter.ALL, HomeFilter.fromStored("SOMETHING_NEW"))

        val movies = HomeFilter.with(settings, HomeFilter.MOVIES)
        assertEquals(HomeFilter.MOVIES, HomeFilter.from(movies))
        val all = HomeFilter.with(movies, HomeFilter.ALL)
        val layout = (all["features"] as JsonObject)["layout_settings"] as JsonObject
        assertEquals(setOf("other"), layout.keys)
    }

    @Test
    fun `unpaired the choice is kept on this device`() {
        val scope = TestScope()
        val files = MemoryFiles()
        fun kit() = FetchKit(
            AddonClient(AddonTransport { AddonHttpResponse(404, "") }),
            scope, files, MemorySecrets(), HttpTransport { error("offline") }, "Apple TV"
        )
        val first = kit()
        assertEquals(HomeFilter.ALL, first.homeFilter())
        var saved: Boolean? = null
        first.setHomeFilter(HomeFilter.SHOWS) { done, _ -> saved = done }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(true, saved)
        assertEquals(HomeFilter.SHOWS, first.homeFilter())
        // A fresh start reads it back.
        assertEquals(HomeFilter.SHOWS, kit().homeFilter())

        first.setHomeFilter(HomeFilter.ALL) { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(files.values.keys.none { it.endsWith("home-filter.txt") })
    }
}
