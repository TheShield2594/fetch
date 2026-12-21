package com.fetch.tv.domain.checks

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceChecksTest {
    @Test
    fun aClockWithinTwoMinutesCountsAsRight() {
        assertEquals(0, DeviceChecks.clockSkewMs(deviceNowMs = 1_000_000, serverDateMs = 1_000_000 - 90_000, roundTripMs = 0))
        // Half the round trip is taken off: the answer left the server that long ago.
        assertEquals(0, DeviceChecks.clockSkewMs(deviceNowMs = 1_000_000 + 130_000, serverDateMs = 1_000_000, roundTripMs = 20_000))
    }

    @Test
    fun aClockFastOrSlowSaysByHowMuch() {
        val fast = DeviceChecks.clockSkewMs(deviceNowMs = 10 * 60_000, serverDateMs = 0, roundTripMs = 0)
        assertEquals(10 * 60_000L, fast)
        assertEquals(SkewAmount(10, SkewUnit.MINUTES), DeviceChecks.skewAmount(fast))
        assertEquals(SkewAmount(3, SkewUnit.HOURS), DeviceChecks.skewAmount(-3L * 3_600_000 - 5_000))
        assertEquals(SkewAmount(47, SkewUnit.HOURS), DeviceChecks.skewAmount(47L * 3_600_000))
        assertEquals(SkewAmount(2, SkewUnit.DAYS), DeviceChecks.skewAmount(48L * 3_600_000))
        assertEquals(SkewAmount(1, SkewUnit.MINUTES), DeviceChecks.skewAmount(20_000))
    }

    @Test
    fun storageUnder500MegabytesIsLow() {
        assertTrue(DeviceChecks.isStorageLow(499L * 1024 * 1024))
        assertFalse(DeviceChecks.isStorageLow(500L * 1024 * 1024))
    }
}
