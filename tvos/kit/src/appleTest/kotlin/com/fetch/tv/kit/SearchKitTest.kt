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

class SearchKitTest {

    private fun manifest(id: String, name: String) = """{"id":"$id","version":"1.0.0","name":"$name","resources":["catalog"],
        "types":["movie","series"],"catalogs":[{"type":"movie","id":"m","name":"Movies","extra":[{"name":"search","isRequired":true}]},
        {"type":"series","id":"s","name":"Shows","extra":[{"name":"search","isRequired":true}]}]}"""

    private fun kit(scope: TestScope) = FetchKit(
        AddonClient(AddonTransport { url ->
            val addon = if ("one.example" in url) "one" else "two"
            when {
                url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest("org.$addon", addon.replaceFirstChar { it.uppercase() }))
                "/catalog/movie/" in url && addon == "one" ->
                    AddonHttpResponse(200, """{"metas":[{"id":"tt2","type":"movie","name":"The Matrix Reloaded","releaseInfo":"2003"},{"id":"tt1","type":"movie","name":"The Matrix","releaseInfo":"1999"}]}""")
                "/catalog/movie/" in url ->
                    AddonHttpResponse(200, """{"metas":[{"id":"tmdb:603","imdb_id":"tt1","type":"movie","name":"The Matrix","releaseInfo":"1999"}]}""")
                "/catalog/series/" in url && addon == "one" ->
                    AddonHttpResponse(200, """{"metas":[{"id":"tt9","type":"series","name":"Matrix Show"}]}""")
                else -> AddonHttpResponse(200, """{"metas":[]}""")
            }
        }),
        scope, MemoryFiles(), MemorySecrets(), HttpTransport { error("offline") }, "Apple TV"
    )

    @Test
    fun `search merges the addons' answers into a top result and a row per type`() {
        val scope = TestScope()
        val kit = kit(scope)
        kit.install("https://one.example/manifest.json") { _, _ -> }
        kit.install("https://two.example/manifest.json") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        var results: SearchResultsSummary? = null
        kit.searchResults("matrix") { found, error -> assertNull(error); results = found }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(4, results!!.catalogsAsked)

        val all = kit.arrangeSearch(results!!, SearchFilters.ALL)
        assertEquals("tt1", all.topResult?.id)
        assertEquals(listOf("One", "Two"), all.topSources)
        assertEquals(listOf("Movies", "Series"), all.rows.map { it.title })
        assertEquals(listOf("tt1", "tt2"), all.rows.first().items.map { it.id })
        assertEquals(listOf(SearchFilters.ALL, SearchFilters.MOVIES, SearchFilters.SERIES), all.filters)

        val shows = kit.arrangeSearch(results!!, SearchFilters.SERIES)
        assertEquals("tt9", shows.topResult?.id)
        assertEquals(listOf("Series"), shows.rows.map { it.title })
    }

    @Test
    fun `suggestions come from the first addon - best match first`() {
        val scope = TestScope()
        val kit = kit(scope)
        kit.install("https://one.example/manifest.json") { _, _ -> }
        kit.install("https://two.example/manifest.json") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        var suggestions: List<String>? = null
        kit.searchSuggestions("the matrix") { found, _ -> suggestions = found }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("The Matrix", "The Matrix Reloaded"), suggestions)
    }

    @Test
    fun `recent searches are kept per profile - newest first - and can be removed or cleared`() {
        val kit = kit(TestScope())
        assertEquals(emptyList(), kit.recentSearches())
        kit.rememberSearch("fri")
        kit.rememberSearch("dune")
        assertEquals(listOf("frieren", "dune"), kit.rememberSearch("frieren"))
        assertEquals(listOf("frieren"), kit.forgetSearch("DUNE"))
        assertEquals(listOf("frieren"), kit.rememberSearch("x"))
        kit.clearRecentSearches()
        assertTrue(kit.recentSearches().isEmpty())
    }

    @Test
    fun `a cast card's caption is the year and the role`() {
        assertEquals("2010 · Director, Writer", personCreditCaption(2010, "Director, Writer"))
        assertEquals("2010", personCreditCaption(2010, " "))
        assertNull(personCreditCaption(null, null))
    }
}
