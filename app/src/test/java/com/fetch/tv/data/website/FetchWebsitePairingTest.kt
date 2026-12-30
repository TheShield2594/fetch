package com.fetch.tv.data.website

import com.fetch.tv.core.sync.PendingPushTracker
import com.fetch.tv.core.sync.backend.SyncBackends
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A code from the pairing hub: the TV's own part of it, and the address accepted before anything is sent there. */
class FetchWebsitePairingTest {
    private val store = mockk<FetchWebsiteStore>(relaxed = true) { every { lastServerUrl } returns null }
    private val client = mockk<FetchWebsiteClient> {
        coEvery { startHubPairing(any(), any()) } returns
            HubPairingStart(code = "ABCD-EFGH", pollSecret = "hub-secret", expiresAt = "2999-01-01T00:00:00Z", intervalSec = 1)
        coEvery { pollHubPairing("hub-secret") } returns HubPairingPoll.Linked(API, null)
        coEvery { pollPairing(any(), any(), any()) } returns WebsitePairingPoll.Approved("token", "Den")
    }
    private val pairing = FetchWebsitePairing(
        store,
        client,
        mockk<FetchWebsiteSyncService>(relaxed = true),
        mockk<SyncBackends>(relaxed = true),
        mockk<PendingPushTracker>(relaxed = true)
    )

    private inline fun <reified T : WebsitePairingState> awaitState(): T =
        runBlocking { withTimeout(10_000) { pairing.state.first { it is T } as T } }

    @Test
    fun `the address is shown and accepted before the sign-in is collected from it`() {
        pairing.startHub()
        val shown = awaitState<WebsitePairingState.ShowingCode>()
        assertTrue(shown.code, Regex("ABCD-EFGH-[A-Z2-9]{4}").matches(shown.code))
        val check = shown.code.substringAfterLast('-')
        assertFalse(shown.confirmUrl.orEmpty().contains(check))

        assertEquals(API, awaitState<WebsitePairingState.ConfirmAddress>().serverUrl)
        // Another address than the one shown isn't an answer.
        pairing.accept("https://other.example/api")
        assertEquals(WebsitePairingState.ConfirmAddress(API), pairing.state.value)
        coVerify(exactly = 0) { client.pollPairing(any(), any(), any()) }

        pairing.accept(API)
        assertEquals("Den", awaitState<WebsitePairingState.Paired>().deviceName)
        coVerify(exactly = 1) { client.pollPairing(API, any(), check) }
        verify { store.save(match { it.serverUrl == API && it.deviceToken == "token" }) }
    }

    @Test
    fun `an address turned down is sent nothing`() {
        pairing.startHub()
        awaitState<WebsitePairingState.ConfirmAddress>()

        pairing.reset()
        pairing.accept(API)

        assertEquals(WebsitePairingState.EnterAddress, pairing.state.value)
        Thread.sleep(200)
        coVerify(exactly = 0) { client.pollPairing(any(), any(), any()) }
        verify(exactly = 0) { store.save(any()) }
    }

    private companion object {
        const val API = "https://fetch.example/api"
    }
}
