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

/** Check everything, the theme and Settings search on the Apple TV (#1644). */
class DeviceSettingsKitTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog"],
        "types":["movie"],"catalogs":[{"type":"movie","id":"popular","name":"Popular"}]}"""

    private fun kit(scope: TestScope, answering: () -> Boolean = { true }) = FetchKit(
        AddonClient(AddonTransport { url ->
            if (url.endsWith("manifest.json") && answering()) AddonHttpResponse(200, manifest) else AddonHttpResponse(503, "{}")
        }),
        scope, MemoryFiles(), MemorySecrets(), HttpTransport { error("offline") }, "Apple TV"
    )

    @Test
    fun `sources that stop answering are named`() {
        val scope = TestScope()
        var up = true
        val kit = kit(scope) { up }
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        var result: SourcesCheckSummary? = null
        kit.checkSources { summary, _ -> result = summary }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(1, result?.count)
        assertEquals(emptyList(), result?.failing)
        up = false
        kit.checkSources { summary, _ -> result = summary }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("Example"), result?.failing)
    }

    @Test
    fun `a clock two minutes out is right - ten minutes fast says so`() {
        val kit = kit(TestScope())
        assertEquals(0L, kit.clockCheck(deviceNowMs = 120_000, serverDateMs = 0, roundTripMs = 0).skewMs)
        val fast = kit.clockCheck(deviceNowMs = 600_000, serverDateMs = 0, roundTripMs = 0)
        assertEquals(600_000L, fast.skewMs)
        assertEquals(10, fast.amount)
        assertEquals("minutes", fast.unit)
    }

    @Test
    fun `the theme is Fetch until picked - and Custom colours that would not read are refused`() {
        val kit = kit(TestScope())
        assertEquals("FETCH", kit.themeSettings().theme)
        assertEquals(listOf("CUSTOM", "FETCH", "WHITE", "OCEAN", "EMERALD", "AMBER"), kit.themeNames)
        assertNull(kit.saveTheme("OCEAN", emptyList()))
        assertEquals("OCEAN", kit.themeSettings().theme)
        assertEquals("#4CB5F5", kit.currentThemeLook().accent)
        assertEquals(CUSTOM_THEME_LOW_CONTRAST, kit.saveTheme("CUSTOM", listOf("#FFFFFF", "#1A2A8A", "#FFFFFF")))
        assertEquals("OCEAN", kit.themeSettings().theme)
        assertNull(kit.saveTheme("CUSTOM", listOf("#B75AFF", "#EC70A9", "#FFB37A")))
        assertEquals(listOf("#B75AFF", "#EC70A9", "#FFB37A"), kit.themeSettings().customColors)
        assertEquals(listOf("#B75AFF", "#EC70A9", "#FFB37A"), kit.currentThemeLook().gradient)
        // Picking a built-in theme keeps the Custom colours for next time.
        assertNull(kit.saveTheme("AMBER", emptyList()))
        assertEquals(listOf("#B75AFF", "#EC70A9", "#FFB37A"), kit.themeSettings().customColors)
    }

    @Test
    fun `settings search finds a row by its English name in any language`() {
        val kit = kit(TestScope())
        val entries = listOf(
            SettingsSearchEntry("ambient", "Mode Ambiance", "Ambient Mode", "Cet Apple TV"),
            SettingsSearchEntry("theme", "Thème", "Theme", "Cet Apple TV", keywords = listOf("couleur")),
        )
        assertEquals(listOf("ambient"), kit.searchSettings("ambient", entries).map { it.id })
        assertEquals(listOf("theme"), kit.searchSettings("theme", entries).map { it.id })
        assertEquals(listOf("theme"), kit.searchSettings("couleur", entries).map { it.id })
        assertTrue(kit.searchSettings("", entries).isEmpty())
        assertFalse(kit.helpAvailable)
    }
}
