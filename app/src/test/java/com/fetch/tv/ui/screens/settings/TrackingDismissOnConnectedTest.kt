package com.fetch.tv.ui.screens.settings

import com.fetch.tv.core.tracking.TrackingProviderId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackingDismissOnConnectedTest {
    private val accountProviders = listOf(
        TrackingProviderId.TRAKT,
        TrackingProviderId.SIMKL,
        TrackingProviderId.MDBLIST
    )

    @Test
    fun `a connected provider keeps its account dialog open`() {
        // The same rule in Essential and Advanced mode: a connected Simkl account used to close
        // its dialog as it opened in Essential mode (#881).
        accountProviders.forEach { provider ->
            assertNull(provider.name, trackingDismissOnConnected(provider, connected = true))
        }
    }

    @Test
    fun `a disconnected provider closes its dialog once it connects`() {
        accountProviders.forEach { provider ->
            assertEquals(provider, trackingDismissOnConnected(provider, connected = false))
        }
    }
}
