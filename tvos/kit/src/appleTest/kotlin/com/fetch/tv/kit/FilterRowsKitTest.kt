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
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FilterRowsKitTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog","meta","stream"],
        "types":["movie"],"idPrefixes":["tt"],"catalogs":[{"type":"movie","id":"top","name":"Popular"},
        {"type":"movie","id":"bygenre","name":"By genre","extra":[{"name":"genre","options":["Horror","Comedy"]}]}]}"""

    /** A Jellyfin server at http://den:8096 with one movie library. */
    private class Jellyfin : HttpTransport {
        val sent = mutableListOf<HttpRequest>()

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            val path = request.url.removePrefix("http://den:8096").substringBefore('?')
            return when (path) {
                "/System/Info/Public" -> HttpResponse(200, """{"ServerName":"Den","Version":"10.9.11","ProductName":"Jellyfin Server","Id":"srv-1"}""")
                "/Users/AuthenticateByName" -> HttpResponse(200, """{"User":{"Id":"u1","Name":"bob"},"AccessToken":"tok-1","ServerId":"srv-1"}""")
                "/UserViews" -> HttpResponse(200, """{"Items":[{"Id":"lib-m","Name":"Movies","CollectionType":"movies"}]}""")
                // Recently added, else the filter row's page.
                "/Items" -> if ("sortBy=DateCreated" in request.url) {
                    HttpResponse(200, """{"Items":[{"Id":"m9","Name":"Home Video","Type":"Movie","ProviderIds":{}}]}""")
                } else {
                    HttpResponse(200, """{"Items":[{"Id":"m1","Name":"The Matrix","Type":"Movie","ProviderIds":{"Imdb":"tt0133093"}}],"TotalRecordCount":1}""")
                }
                "/Genres" -> HttpResponse(200, """{"Items":[{"Id":"g1","Name":"Sci-Fi"},{"Id":"g2","Name":"Drama"}]}""")
                else -> HttpResponse(204, "")
            }
        }

        fun itemsWith(text: String) = sent.filter { it.url.substringBefore('?').endsWith("/Items") && text in it.url }
    }

    private val catalogUrls = mutableListOf<String>()

    private fun kit(scope: TestScope, server: Jellyfin) = FetchKit(
        AddonClient(AddonTransport { url ->
            catalogUrls += url
            when {
                url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                "genre=Horror" in url -> AddonHttpResponse(200, """{"metas":[{"id":"tt1","type":"movie","name":"Scream"}]}""")
                else -> AddonHttpResponse(200, """{"metas":[{"id":"tt2","type":"movie","name":"Popular one"}]}""")
            }
        }),
        scope, MemoryFiles(), MemorySecrets(), server, "Living room"
    )

    private fun ready(scope: TestScope, kit: FetchKit) {
        kit.install("https://addon.example/manifest.json") { _, error -> assertNull(error) }
        kit.signInToMediaServer("jellyfin", "den:8096", "bob", "pw") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
    }

    @Test
    fun `the sources are picked libraries and catalogs that take a genre`() {
        val scope = TestScope()
        val kit = kit(scope, Jellyfin())
        ready(scope, kit)
        val sources = kit.filterRowSources()
        assertEquals(listOf("Movies · Den", "Example · By genre (movie)"), sources.map { it.label })
        assertEquals(listOf(true, false), sources.map { it.isServer })
        assertEquals(listOf("Horror", "Comedy"), sources[1].genres)

        var genres: List<String>? = null
        kit.filterRowGenres(sources[0].key) { result, error -> assertNull(error); genres = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("Sci-Fi", "Drama"), genres)
    }

    @Test
    fun `an addon row follows its catalog on Home with the genre it picked`() {
        val scope = TestScope()
        val kit = kit(scope, Jellyfin())
        ready(scope, kit)
        val source = kit.filterRowSources().single { !it.isServer }
        // An addon row keeps only its genre; a blank name is its genre and source.
        assertTrue(kit.saveFilterRow("r1", " ", source.key, "Horror", 1990, 0, "Unwatched", 7.0, "Title", false))
        val saved = kit.filterRows().single()
        assertEquals("Horror · Example · By genre (movie)", saved.title)
        assertEquals(0, saved.yearFrom)
        assertEquals("Any", saved.watched)
        assertEquals("Date added", saved.sort)

        var rows: List<CatalogRow>? = null
        kit.home { result, error -> assertNull(error); rows = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("top", "bygenre", "r1"), rows!!.map { it.catalog.id })
        val filter = rows!!.last()
        assertEquals(FetchKit.FILTER_CATALOG, filter.catalog.addonId)
        assertEquals(listOf("Scream"), filter.items.map { it.name })

        var page: CatalogPage? = null
        kit.catalog(filter.catalog, 0, null) { result, error -> assertNull(error); page = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("Scream"), page!!.titles.map { it.name })
    }

    @Test
    fun `a library row follows Recently added and the server applies its filters`() {
        val scope = TestScope()
        val server = Jellyfin()
        val kit = kit(scope, server)
        ready(scope, kit)
        val source = kit.filterRowSources().single { it.isServer }
        assertTrue(kit.saveFilterRow("r2", "Old sci-fi", source.key, "Sci-Fi", 2010, 1990, "Unwatched", 7.5, "Title", false))
        val saved = kit.filterRows().single()
        // The years go the right way round.
        assertEquals(1990, saved.yearFrom)
        assertEquals(2010, saved.yearTo)
        assertEquals("Movies · Den", saved.sourceLabel)

        var rows: List<CatalogRow>? = null
        kit.mediaServerRows { result, error -> assertNull(error); rows = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("Recently added in Movies · Den", "Old sci-fi"), rows!!.map { it.title })
        val request = server.itemsWith("genres=Sci-Fi").single().url
        assertTrue("isPlayed=false" in request && "sortBy=SortName" in request && "sortOrder=Ascending" in request, request)
    }

    @Test
    fun `a row without a genre its catalog needs is refused and a deleted row is gone`() {
        val scope = TestScope()
        val kit = kit(scope, Jellyfin())
        ready(scope, kit)
        assertFalse(kit.saveFilterRow("r3", "Nowhere", "addon|gone|movie|x", null, 0, 0, "Any", 0.0, "Date added", true))
        val source = kit.filterRowSources().first()
        assertTrue(kit.saveFilterRow("r4", "Mine", source.key, null, 0, 0, "Any", 0.0, "Date added", true))
        assertTrue(kit.removeFilterRow("r4"))
        assertTrue(kit.filterRows().isEmpty())

        var error: String? = null
        kit.catalog(CatalogSummary(FetchKit.FILTER_CATALOG, "movie", "r4", "Mine"), 0, null) { _, e -> error = e }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(FetchKit.FILTER_ROW_GONE, error)
    }
}
