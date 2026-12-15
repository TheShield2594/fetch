package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FetchKitTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog"],"types":["movie"],
        "catalogs":[{"type":"movie","id":"top","name":"Popular"}]}"""

    private fun kit(scope: TestScope, answer: (String) -> AddonHttpResponse) =
        FetchKit(AddonClient(AddonTransport { url -> answer(url) }), scope)

    @Test
    fun `an installed addon lists its catalogs and loads a page`() {
        val scope = TestScope()
        val kit = kit(scope) { url ->
            if (url.endsWith("manifest.json")) AddonHttpResponse(200, manifest)
            else AddonHttpResponse(200, """{"metas":[{"id":"tt1","type":"movie","name":"One","poster":"https://img.example/1.jpg","releaseInfo":"2024"}]}""")
        }
        var addon: AddonSummary? = null
        kit.install("stremio://addon.example/manifest.json") { result, error -> assertNull(error); addon = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("https://addon.example/manifest.json", addon!!.manifestUrl)
        assertEquals(listOf("Popular"), addon!!.catalogs.map { it.name })

        var titles: List<MetaSummary>? = null
        kit.catalog(addon!!.catalogs.single(), skip = 0) { result, error -> assertNull(error); titles = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("One"), titles!!.map { it.name })
        assertEquals("2024", titles!!.single().releaseInfo)
    }

    @Test
    fun `a failure completes with its message - a cancelled call not at all`() {
        val scope = TestScope()
        val kit = kit(scope) { AddonHttpResponse(404, "") }
        var message: String? = null
        kit.install("https://addon.example/manifest.json") { result, error -> assertNull(result); message = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("HTTP 404", message)

        var completed = false
        kit.install("https://addon.example/manifest.json") { _, _ -> completed = true }.cancel()
        scope.testScheduler.advanceUntilIdle()
        assertEquals(false, completed)

        var missing: String? = null
        kit.catalog(CatalogSummary("gone", "movie", "top", "Popular"), 0) { _, error -> missing = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("That addon isn't installed", missing)
    }
}
