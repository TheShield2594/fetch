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

/** Addons › Addon health: every request is noted, kept across restarts, and a failing addon can be disabled. */
class AddonHealthKitTest {

    private fun manifest(id: String, name: String) = """{"id":"$id","version":"1.0.0","name":"$name","resources":["catalog"],
        "types":["movie"],"catalogs":[{"type":"movie","id":"popular","name":"Popular"}]}"""

    private var clock = 1_000_000L

    private fun kit(scope: TestScope, files: MemoryFiles) = FetchKit(
        AddonClient(AddonTransport { asked ->
            val url = asked.replace("BAD", "bad")
            when {
                url == "https://good.example/manifest.json" -> AddonHttpResponse(200, manifest("good", "Good"))
                url == "https://bad.example/manifest.json" -> AddonHttpResponse(200, manifest("bad", "Bad"))
                url.startsWith("https://good.example/") -> AddonHttpResponse(200, """{"metas":[]}""")
                else -> AddonHttpResponse(500, "")
            }
        }),
        scope, files, MemorySecrets(), HttpTransport { error("offline") }, "Apple TV", now = { clock }
    )

    @Test
    fun `a failing addon leads the list and can be disabled`() {
        val scope = TestScope()
        val files = MemoryFiles()
        val kit = kit(scope, files)
        val loaded = mutableListOf<AddonSummary>()
        listOf("good", "bad").forEach { host ->
            kit.install("https://$host.example/manifest.json") { addon, _ -> loaded += addon!! }
            scope.testScheduler.advanceUntilIdle()
        }
        assertEquals(listOf(0, 0), kit.addonHealth("NAME").map { it.requests })

        repeat(5) {
            clock += 60_000
            loaded.forEach { addon -> kit.catalog(addon.catalogs.single(), 0, null) { _, _ -> } }
            scope.testScheduler.advanceUntilIdle()
        }
        val rows = kit.addonHealth("FAILURE_RATE")
        assertEquals(listOf("Bad", "Good"), rows.map { it.name })
        assertEquals(listOf(100, 0), rows.map { it.failurePercent })
        assertTrue(rows[0].suggestDisabling)
        assertEquals(0L, rows[0].lastSuccessAtMs)
        assertFalse(rows[1].suggestDisabling)
        assertNull(rows[1].lastError)

        // Kept across restarts, for an addon that hasn't loaded too.
        assertEquals(5, kit(TestScope(), files).addonHealth("FAILURE_RATE").first().requests)

        kit.disableAddonAt(rows[0].manifestUrl)
        assertEquals(listOf("Bad"), kit.disabledAddons().map { it.name })
        assertFalse(kit.addonHealth("FAILURE_RATE").first { it.name == "Bad" }.suggestDisabling)

        kit.clearAddonHealth()
        assertTrue(kit.addonHealth("NAME").all { it.requests == 0 })
        assertNull(files.read(AddonHealthLog.FILE))
    }

    @Test
    fun `an addon listed without a name keeps its health when it is down or switched off`() {
        val scope = TestScope()
        val files = MemoryFiles()
        val kit = kit(scope, files)
        assertFalse(kit.hasAddonHealth)
        kit.adoptAddonLinks(listOf("https://BAD.example/manifest.json"))
        val loaded = mutableListOf<AddonSummary>()
        kit.loadAddons { addons, _ -> loaded += addons.orEmpty() }
        scope.testScheduler.advanceUntilIdle()
        kit.catalog(loaded.single().catalogs.single(), 0, null) { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(kit.hasAddonHealth)

        // Still on after a restart, with its manifest not loaded.
        val restarted = kit(TestScope(), files).addonHealth("NAME").single()
        assertEquals("Bad", restarted.name)
        assertEquals(1, restarted.requests)
        assertFalse(files.read(AddonNames.FILE)!!.contains("example"))

        // Asked for in another spelling of its address, it is still the loaded addon.
        assertEquals(loaded.single().id, kit.disableAddonAt("https://bad.example/manifest.json"))
        assertEquals(listOf("Bad"), kit.disabledAddons().map { it.name })
        assertEquals(1, kit.addonHealth("NAME").single().requests)
        assertEquals(1, kit(TestScope(), files).addonHealth("NAME").single().requests)
    }
}
