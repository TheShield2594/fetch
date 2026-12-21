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

/** Ambient Mode on the Apple TV: kept on the device per profile, its slides from the chosen catalogs. */
class AmbientKitTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog","meta"],
        "types":["movie","series"],"idPrefixes":["tt"],"catalogs":[
        {"type":"movie","id":"popular","name":"Popular"},
        {"type":"series","id":"top","name":"Top"},
        {"type":"movie","id":"genre","name":"By genre","extra":[{"name":"genre","isRequired":true}]}]}"""

    private fun page(prefix: String, count: Int, backdrop: Boolean = true) = (1..count).joinToString(",", """{"metas":[""", "]}") {
        val bg = if (backdrop) ""","background":"https://img.example/$prefix$it.jpg"""" else ""
        """{"id":"tt$prefix$it","type":"movie","name":"$prefix $it","poster":"https://img.example/p.jpg"$bg}"""
    }

    private fun opened(scope: TestScope): FetchKit {
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                when {
                    url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                    "/catalog/movie/popular" in url -> AddonHttpResponse(200, page("m", 40))
                    "/catalog/series/top" in url -> AddonHttpResponse(200, page("s", 5, backdrop = false))
                    else -> AddonHttpResponse(404, "{}")
                }
            }),
            scope, MemoryFiles(), MemorySecrets(), HttpTransport { error("offline") }, "Apple TV"
        )
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        return kit
    }

    @Test
    fun `on after five minutes with the artwork until changed - and kept as changed`() {
        val kit = opened(TestScope())
        val first = kit.ambientSettings()
        assertTrue(first.enabled)
        assertEquals(5, first.timeoutMinutes)
        assertFalse(first.clock)
        kit.saveAmbientSettings(enabled = false, timeoutMinutes = 15, catalogKeys = listOf("a", "b", "c", "d"), clock = true)
        val saved = kit.ambientSettings()
        assertFalse(saved.enabled)
        assertEquals(15, saved.timeoutMinutes)
        assertEquals(listOf("a", "b", "c"), saved.catalogKeys)
        assertTrue(saved.clock)
    }

    @Test
    fun `catalogs that need a choice to browse are not offered`() {
        val kit = opened(TestScope())
        assertEquals(listOf("Popular", "Top"), kit.ambientCatalogs().map { it.title })
        assertTrue(kit.ambientCatalogs().all { it.source == "Example" })
    }

    @Test
    fun `slides come from Home's first catalog until others are chosen - only titles with a backdrop`() {
        val scope = TestScope()
        val kit = opened(scope)
        var slides: List<MetaSummary>? = null
        kit.ambientSlides { result, error -> assertNull(error); slides = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(30, slides!!.size)
        assertTrue(slides!!.all { it.id.startsWith("ttm") })

        val top = kit.ambientCatalogs().first { it.title == "Top" }.key
        kit.saveAmbientSettings(enabled = true, timeoutMinutes = 5, catalogKeys = listOf(top), clock = false)
        kit.ambientSlides { result, _ -> slides = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(emptyList(), slides)
    }
}
