package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TMDB's details on the Apple TV's title pages and Home, as the profile's synced
 * `tmdb_settings` switch each part on (#1643).
 */
class TmdbEnrichmentKitTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["meta"],"types":["movie"],"idPrefixes":["tt"],"catalogs":[]}"""
    private val meta = """{"meta":{"id":"tt1","type":"movie","name":"Addon Name","description":"Addon plot","background":"https://addon/bg.jpg"}}"""

    private class Network(var settings: String) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            val url = request.url
            if (url.startsWith("https://api.themoviedb.org/")) {
                return when {
                    "find/tt1" in url -> HttpResponse(200, """{"movie_results":[{"id":11}],"tv_results":[]}""")
                    "movie/11?" in url -> HttpResponse(200, """{"id":11,"title":"Le Titre","overview":"Le plot","runtime":101,"vote_average":7.84,
                        "backdrop_path":"/bg.jpg","belongs_to_collection":{"id":5,"name":"Saga"},
                        "production_companies":[{"id":1,"name":"Studio Un"}],
                        "credits":{"cast":[{"id":9,"name":"Bea","character":"Herself","order":0}],"crew":[]}}""")
                    "collection/5" in url -> HttpResponse(200, """{"name":"La Saga","parts":[
                        {"id":12,"title":"Deux","release_date":"2002-01-01"},{"id":11,"title":"Un","release_date":"2001-01-01"}]}""")
                    else -> HttpResponse(404, "")
                }
            }
            return when (val path = url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"}]}""")
                "/profiles/p1/addons" -> HttpResponse(200, """{"addons":[{"manifestUrl":"https://addon.example/manifest.json"}],"updatedAt":"x","version":2}""")
                "/profiles/p1/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/profiles/p1/settings/tv" -> HttpResponse(200, settings)
                "/profiles/p1/provider-keys" -> HttpResponse(200, """{"keys":{"tmdb_api_key":"tmdb-key"},"readable":true,"version":1}""")
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, """{"error":"$path"}""")
            }
        }

        fun tmdb() = sent.filter { it.url.startsWith("https://api.themoviedb.org/") }
    }

    private fun kit(scope: TestScope, network: Network): FetchKit {
        val secrets = MemorySecrets()
        secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val kit = FetchKit(
            AddonClient(AddonTransport { url -> AddonHttpResponse(200, if (url.endsWith("manifest.json")) manifest else meta) }),
            scope, MemoryFiles(), secrets, network, "Apple TV", appVersion = "test"
        )
        kit.sync("test") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        kit.loadAddons { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        return kit
    }

    private fun settings(vararg flags: Pair<String, Boolean>, version: Int = 1) =
        """{"settings":{"features":{"tmdb_settings":{"tmdb_language":{"value":"fr"},""" +
            flags.joinToString(",") { (key, value) -> """"$key":{"value":$value}""" } + "}}},\"version\":$version}"

    private fun detail(scope: TestScope, kit: FetchKit, home: Boolean = false): MetaDetail {
        var found: MetaDetail? = null
        val done: (MetaDetail?, String?) -> Unit = { result, error -> assertNull(error); found = result }
        if (home) kit.homeMeta("movie", "tt1", done) else kit.meta("movie", "tt1", done)
        scope.testScheduler.advanceUntilIdle()
        return found!!
    }

    @Test
    fun `a title page takes TMDB's details as the profile's switches allow`() {
        val scope = TestScope()
        val kit = kit(scope, Network(settings("tmdb_enabled" to true, "tmdb_use_basic_info" to false)))
        val page = detail(scope, kit)
        // Basic info is off: the addon's title and plot stay.
        assertEquals("Addon Name", page.name)
        assertEquals("Addon plot", page.overview)
        assertEquals("https://image.tmdb.org/t/p/w1280/bg.jpg", page.background)
        assertEquals("101 min", page.runtime)
        assertEquals(listOf("Studio Un"), page.studios)
        assertEquals(listOf("Bea"), page.cast.map { it.name })

        var collection: TitleCollectionSummary? = null
        kit.titleCollection("tt1") { result, error -> assertNull(error); collection = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("La Saga", collection!!.name)
        assertEquals(listOf("Un", "Deux"), collection!!.titles.map { it.name })
        assertEquals(0, collection!!.current)
    }

    @Test
    fun `TMDB off keeps the addon's details and asks TMDB nothing`() {
        val scope = TestScope()
        val network = Network(settings("tmdb_enabled" to false))
        val kit = kit(scope, network)
        assertEquals("Addon Name", detail(scope, kit).name)
        assertFalse(detail(scope, kit, home = true).fromTmdb)
        assertTrue(network.tmdb().isEmpty())
    }

    @Test
    fun `Home's hero takes TMDB's details only with TMDB on Home`() {
        val scope = TestScope()
        val off = kit(scope, Network(settings("tmdb_enabled" to true)))
        assertFalse(detail(scope, off, home = true).fromTmdb)

        val on = kit(scope, Network(settings("tmdb_enabled" to true, "tmdb_modern_home_enabled" to true)))
        val hero = detail(scope, on, home = true)
        assertTrue(hero.fromTmdb)
        assertEquals("Le Titre", hero.name)
        assertNotNull(hero.background)
    }

    @Test
    fun `a title opened with TMDB shows no TMDB rating once TMDB is switched off`() {
        val scope = TestScope()
        val network = Network(settings("tmdb_enabled" to true, "tmdb_use_basic_info" to true))
        val kit = kit(scope, network)
        assertEquals("7.8", detail(scope, kit).tmdbRating)

        network.settings = settings("tmdb_enabled" to false, version = 2)
        kit.sync("test") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        assertNull(detail(scope, kit).tmdbRating)
    }
}
