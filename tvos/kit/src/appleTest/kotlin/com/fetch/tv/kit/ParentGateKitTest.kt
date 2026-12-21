package com.fetch.tv.kit

import com.fetch.tv.core.parental.ParentPinGate
import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The parent-PIN gate in front of a restricted profile's settings, addons and profile switch. */
class ParentGateKitTest {
    private var clock = 1_000L

    private fun kit(scope: TestScope, mainHasPin: Boolean = true): FetchKit {
        val secrets = MemorySecrets()
        secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val website = HttpTransport { request ->
            when (request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(
                    200,
                    """{"profiles":[{"slot":1,"id":"p1","name":"Sam","hasPin":$mainHasPin},
                        {"slot":2,"id":"p2","name":"Kid","parental":{"isKidsProfile":true}},
                        {"slot":3,"id":"p3","name":"Alex"}]}"""
                )
                "/profiles/p1/verify" ->
                    if (request.body!!.contains("\"1234\"")) HttpResponse(200, """{"profileToken":"pt"}""") else HttpResponse(401, """{"error":"Wrong PIN"}""")
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, "{}")
            }
        }
        val kit = FetchKit(AddonClient(AddonTransport { AddonHttpResponse(404, "") }), scope, MemoryFiles(), secrets, website, "Apple TV", { clock })
        kit.sync("1.0") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        return kit
    }

    private fun unlock(scope: TestScope, kit: FetchKit, pin: String): UnlockResultSummary {
        var result: UnlockResultSummary? = null
        kit.unlockParentGate(pin) { r, _ -> result = r }
        scope.testScheduler.advanceUntilIdle()
        return result!!
    }

    @Test
    fun `a kids profile needs the main profile's PIN which opens the gate for a while`() {
        val scope = TestScope()
        val kit = kit(scope)
        assertTrue(kit.openProfile(2))
        assertTrue(kit.parentGateApplies())
        assertTrue(kit.parentGateNeeded())
        assertEquals("Sam", kit.parentGateProfile()?.name)

        assertTrue(unlock(scope, kit, "0000").wrongPin)
        assertTrue(kit.parentGateNeeded())
        assertTrue(unlock(scope, kit, "1234").opened)
        assertFalse(kit.parentGateNeeded())
        // The PIN was for the gate only: the main profile still asks for its own on the picker.
        assertFalse(kit.canOpenProfile(1))

        clock += ParentPinGate.UNLOCK_WINDOW_MS
        assertTrue(kit.parentGateNeeded())
    }

    @Test
    fun `a guarded screen holds the gate open and another profile opening locks it`() {
        val scope = TestScope()
        val kit = kit(scope)
        assertTrue(kit.openProfile(2))
        assertTrue(unlock(scope, kit, "1234").opened)
        kit.openGuardedScreen("settings")
        clock += 60 * 60_000L
        assertFalse(kit.parentGateNeeded())
        kit.closeGuardedScreen("settings")
        assertTrue(kit.parentGateNeeded())

        assertTrue(unlock(scope, kit, "1234").opened)
        assertTrue(kit.openProfile(3))
        assertTrue(kit.openProfile(2))
        assertTrue(kit.parentGateNeeded())
    }

    @Test
    fun `nothing is gated on an unrestricted profile or when the main profile has no PIN`() {
        val scope = TestScope()
        val kit = kit(scope)
        assertTrue(kit.openProfile(3))
        assertFalse(kit.parentGateApplies())

        val open = kit(TestScope(), mainHasPin = false)
        assertTrue(open.openProfile(2))
        assertFalse(open.parentGateApplies())
        assertFalse(open.parentGateNeeded())
    }
}
