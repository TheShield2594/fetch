package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Switching an addon off keeps it in the profile's list, unloaded, as the Android TV's addon switch. */
class DisabledAddonsKitTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog"],
        "types":["movie"],"catalogs":[{"type":"movie","id":"popular","name":"Popular"}]}"""

    @Test
    fun `an addon switched off stays listed but isn't loaded - and switched on loads again`() {
        val scope = TestScope()
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                if (url.endsWith("manifest.json")) AddonHttpResponse(200, manifest) else AddonHttpResponse(404, "{}")
            }),
            scope, MemoryFiles(), MemorySecrets(), HttpTransport { error("offline") }, "Apple TV"
        )
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(kit.disabledAddons().isEmpty())

        kit.disableAddon("org.example")
        assertEquals(listOf("https://addon.example/manifest.json"), kit.disabledAddons().map { it.manifestUrl })
        var loaded: List<AddonSummary>? = null
        kit.loadAddons { list, _ -> loaded = list }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(loaded!!.none { it.id == "org.example" })

        kit.enableAddon("https://addon.example/manifest.json")
        assertTrue(kit.disabledAddons().isEmpty())
        kit.loadAddons { list, _ -> loaded = list }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(loaded!!.any { it.id == "org.example" })
    }
}
