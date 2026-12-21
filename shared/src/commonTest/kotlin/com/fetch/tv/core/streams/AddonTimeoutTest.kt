package com.fetch.tv.core.streams

import kotlin.test.Test
import kotlin.test.assertEquals

class AddonTimeoutTest {
    @Test
    fun theTimeoutIsOneOfTheOffersAndSkippingSlowAddonsOverridesIt() {
        assertEquals(25_000L, AddonTimeout().effectiveTimeoutMs)
        assertEquals(40_000L, AddonTimeout().withTimeoutSeconds(40).effectiveTimeoutMs)
        // A value the Android TV doesn't offer reads as the default.
        assertEquals(25, AddonTimeout().withTimeoutSeconds(33).timeoutSeconds)
        assertEquals(25_000L, AddonTimeout(timeoutSeconds = 7).effectiveTimeoutMs)
        assertEquals(8_000L, AddonTimeout(timeoutSeconds = 60, skipSlowAddons = true).effectiveTimeoutMs)
    }
}
