package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Favourites in a source with many genres, and a guide that fails to load again. */
class LiveTvFavouritesTest {

    private val genres = (1..40).map { "G$it" }

    private val manifest = """{"id":"org.example.world","version":"1.0.0","name":"World","resources":["catalog","meta","stream"],"types":["tv"],
        "catalogs":[{"type":"tv","id":"world","name":"World","extra":[{"name":"genre","isRequired":true,"options":[${genres.joinToString(",") { "\"$it\"" }}]}]}]}"""

    private var nowMs = 1_700_000_000_000L // 2023-11-14T22:13:20Z
    private var metaFails = false

    private fun install(scope: TestScope, asked: MutableList<String>): FetchKit {
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                asked += url
                when {
                    url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                    url.endsWith("/catalog/tv/world/genre=G40.json") -> AddonHttpResponse(200, """{"metas":[{"id":"far","type":"tv","name":"Far Away"}]}""")
                    url.contains("/catalog/tv/world/genre=") -> AddonHttpResponse(200, """{"metas":[{"id":"near","type":"tv","name":"Near"}]}""")
                    url.contains("/meta/tv/far.json") -> if (metaFails) {
                        AddonHttpResponse(503, "")
                    } else {
                        AddonHttpResponse(200, """{"meta":{"id":"far","type":"tv","name":"Far Away","videos":[
                          {"id":"p1","title":"Evening news","released":"2023-11-14T22:00:00Z","runtime":"60 min"}]}}""")
                    }
                    else -> AddonHttpResponse(200, """{"metas":[]}""")
                }
            }),
            scope, MemoryFiles(), MemorySecrets(), HttpTransport { error("offline") }, "Apple TV",
            now = { nowMs }
        )
        kit.install("https://world.example/manifest.json") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        return kit
    }

    private fun channels(scope: TestScope, kit: FetchKit, key: String, genre: String?): LiveChannelList {
        var list: LiveChannelList? = null
        kit.liveTvChannels(key, genre) { result, error -> assertNull(error); list = result }
        scope.testScheduler.advanceUntilIdle()
        return list!!
    }

    @Test
    fun `a favourite from a genre past the first thirty is found by the genre it was made in`() {
        val scope = TestScope()
        val asked = mutableListOf<String>()
        val kit = install(scope, asked)
        val source = kit.liveTvSources().single()
        assertEquals(40, source.genres.size)
        val far = channels(scope, kit, source.key, "G40").channels.single()
        assertTrue(kit.toggleLiveTvFavourite(far.key))
        asked.clear()

        var list: LiveChannelList? = null
        kit.liveTvFavouriteChannels(source.key) { result, error -> assertNull(error); list = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("far"), list!!.channels.map { it.videoId })
        // Only the genre it was made in is read.
        assertEquals(listOf("genre=G40"), asked.filter { "/catalog/" in it }.map { it.substringAfterLast('/').removeSuffix(".json") })

        // Taken out, it is forgotten with its genre.
        assertTrue(kit.toggleLiveTvFavourite(far.key))
        assertTrue(kit.liveTvFavourites().isEmpty())
    }

    @Test
    fun `a guide read that fails keeps the guide read before`() {
        val scope = TestScope()
        val kit = install(scope, mutableListOf())
        val source = kit.liveTvSources().single()
        val far = channels(scope, kit, source.key, "G40").channels.single()

        fun guide(): List<String> {
            var titles: List<String>? = null
            kit.liveTvProgrammes(far.key) { result, error -> assertNull(error); titles = result?.map { it.title } }
            scope.testScheduler.advanceUntilIdle()
            return titles!!
        }
        assertEquals(listOf("Evening news"), guide())
        // Past the half hour it is kept for, the addon fails: now and next stay.
        nowMs += 31 * 60 * 1000L
        metaFails = true
        assertEquals(listOf("Evening news"), guide())
    }
}
