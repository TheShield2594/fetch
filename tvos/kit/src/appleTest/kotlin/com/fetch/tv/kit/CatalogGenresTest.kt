package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** View all's Genre menu, as the Android TV's See all: the catalog's declared genres, loaded as its `genre` extra. */
class CatalogGenresTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog"],"types":["movie"],
        "catalogs":[
          {"type":"movie","id":"top","name":"Popular","extra":[{"name":"genre","options":["Action","Drama","drama","None",""]},{"name":"skip"}]},
          {"type":"movie","id":"bygenre","name":"By genre","extra":[{"name":"genre","isRequired":true,"options":["Comedy","Horror"]}]},
          {"type":"movie","id":"plain","name":"Plain"}
        ]}"""

    private fun install(scope: TestScope, asked: MutableList<String>): Pair<FetchKit, AddonSummary> {
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                asked += url
                if (url.endsWith("manifest.json")) AddonHttpResponse(200, manifest)
                else AddonHttpResponse(200, """{"metas":[{"id":"tt1","type":"movie","name":"One"}]}""")
            }),
            scope, MemoryFiles(), MemorySecrets(), HttpTransport { error("offline") }, "Apple TV"
        )
        var addon: AddonSummary? = null
        kit.install("https://addon.example/manifest.json") { result, error -> assertNull(error); addon = result }
        scope.testScheduler.advanceUntilIdle()
        return kit to addon!!
    }

    private fun page(scope: TestScope, kit: FetchKit, catalog: CatalogSummary, skip: Int, genre: String?): CatalogPage {
        var page: CatalogPage? = null
        kit.catalog(catalog, skip, genre) { result, error -> assertNull(error); page = result }
        scope.testScheduler.advanceUntilIdle()
        return page!!
    }

    @Test
    fun `a catalog offers its declared genres - without blanks - None or repeats`() {
        val scope = TestScope()
        val (kit, addon) = install(scope, mutableListOf())
        val top = kit.catalogGenres(addon.catalogs.first { it.id == "top" })
        assertEquals(listOf("Action", "Drama"), top.options)
        assertFalse(top.required)
        assertNull(top.homeGenre)

        val required = kit.catalogGenres(addon.catalogs.first { it.id == "bygenre" })
        assertEquals(listOf("Comedy", "Horror"), required.options)
        assertTrue(required.required)
        assertEquals("Comedy", required.homeGenre)

        assertTrue(kit.catalogGenres(addon.catalogs.first { it.id == "plain" }).options.isEmpty())
        assertTrue(kit.catalogGenres(CatalogSummary("gone", "movie", "top", "Popular")).options.isEmpty())
    }

    @Test
    fun `a genre is loaded as the catalog's genre extra - and pages on`() {
        val scope = TestScope()
        val asked = mutableListOf<String>()
        val (kit, addon) = install(scope, asked)
        val top = addon.catalogs.first { it.id == "top" }

        page(scope, kit, top, 0, null)
        assertEquals("https://addon.example/catalog/movie/top.json", asked.last())
        assertEquals(1, page(scope, kit, top, 0, "Drama").titles.size)
        assertEquals("https://addon.example/catalog/movie/top/genre=Drama.json", asked.last())
        page(scope, kit, top, 100, "Drama")
        assertEquals("https://addon.example/catalog/movie/top/genre=Drama&skip=100.json", asked.last())

        // A required genre: Home's default is replaced, not sent twice.
        val byGenre = addon.catalogs.first { it.id == "bygenre" }
        page(scope, kit, byGenre, 0, null)
        assertEquals("https://addon.example/catalog/movie/bygenre/genre=Comedy.json", asked.last())
        page(scope, kit, byGenre, 0, "Horror")
        assertEquals("https://addon.example/catalog/movie/bygenre/genre=Horror.json", asked.last())
    }
}
