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

/** Shows hidden from Next Up: removed from Continue Watching, restored in Settings, or played again. */
class HiddenNextUpKitTest {
    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["meta"],"types":["series"],"idPrefixes":["tt"],"catalogs":[]}"""
    private val show = """{"meta":{"id":"tt9","type":"series","name":"The Show","videos":[
        {"id":"tt9:1:1","title":"Pilot","season":1,"episode":1},
        {"id":"tt9:1:2","title":"Two","season":1,"episode":2},
        {"id":"tt9:1:3","title":"Three","season":1,"episode":3}]}}"""

    private fun kit(scope: TestScope): FetchKit {
        val addons = AddonClient(AddonTransport { url -> AddonHttpResponse(200, if (url.endsWith("manifest.json")) manifest else show) })
        val kit = FetchKit(addons, scope, MemoryFiles(), MemorySecrets(), HttpTransport { error("offline") }, "Apple TV")
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        kit.meta("series", "tt9") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        kit.recordProgress("tt9", "tt9:1:1", 1_000, 1_000)
        return kit
    }

    @Test
    fun `a removed Next Up card is listed as hidden - and restoring brings the card back`() {
        val scope = TestScope()
        val kit = kit(scope)
        assertEquals("tt9:1:2", kit.continueWatching().single().videoId)
        assertTrue(kit.hiddenNextUp().isEmpty())

        kit.hideFromContinueWatching("tt9")
        scope.testScheduler.advanceUntilIdle()
        assertTrue(kit.continueWatching().isEmpty())
        assertEquals("The Show", kit.hiddenNextUp().single().title)

        kit.restoreNextUp("tt9")
        scope.testScheduler.advanceUntilIdle()
        assertTrue(kit.hiddenNextUp().isEmpty())
        assertEquals("tt9:1:2", kit.continueWatching().single().videoId)
    }

    @Test
    fun `playing the show again clears what hid it`() {
        val scope = TestScope()
        val kit = kit(scope)
        kit.hideFromContinueWatching("tt9")
        scope.testScheduler.advanceUntilIdle()
        kit.recordProgress("tt9", "tt9:1:2", 1_000, 1_000)
        scope.testScheduler.advanceUntilIdle()
        assertTrue(kit.hiddenNextUp().isEmpty())
        assertEquals("tt9:1:3", kit.continueWatching().single().videoId)
    }
}
