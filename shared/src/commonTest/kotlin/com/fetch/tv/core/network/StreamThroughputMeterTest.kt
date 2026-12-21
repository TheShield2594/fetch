package com.fetch.tv.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamThroughputMeterTest {
    private val mb = 1024L * 1024

    @Test
    fun theWarmUpIsLeftOutAndTheRestMeasured() {
        val meter = StreamThroughputMeter(startedAtMs = 0)
        // 8 MB of warm-up, then 10 MB a second.
        assertFalse(meter.add(8 * mb, nowMs = 100))
        var now = 100L
        while (!meter.add(10 * mb / 10, nowMs = now + 100)) now += 100
        // 64 MB at 10 MB/s is 6.4 s; 10 MiB/s is about 83.9 Mb/s.
        assertEquals(83.9, meter.mbps, 0.5)
        assertTrue(meter.isDone)
    }

    @Test
    fun aSlowConnectionStopsAfterEightSeconds() {
        val meter = StreamThroughputMeter(startedAtMs = 0)
        assertFalse(meter.add(1 * mb, nowMs = 750))
        var now = 750L
        var done = false
        while (!done) {
            now += 1_000
            done = meter.add(mb, now)
        }
        assertEquals(8_750L, now)
        // 8 MiB over 8 s.
        assertEquals(8.39, meter.mbps, 0.05)
    }

    @Test
    fun aStreamThatEndsEarlyKeepsWhatWasMeasured() {
        val meter = StreamThroughputMeter(startedAtMs = 0)
        meter.add(8 * mb, 200)
        meter.add(4 * mb, 1_200)
        meter.finish(1_200)
        assertEquals(4.0 * mb * 8 / 1_000_000, meter.mbps, 0.01)
    }

    @Test
    fun nothingMeasuredReadsAsZero() {
        val meter = StreamThroughputMeter(startedAtMs = 0)
        meter.add(1_000, 10)
        meter.finish(20)
        assertEquals(0.0, meter.mbps)
    }

    @Test
    fun theAverageBitrateNeedsBothSizeAndLength() {
        assertEquals(8_000_000L, StreamThroughputMeter.averageBitrate(1_000_000_000L, 1_000_000L))
        assertNull(StreamThroughputMeter.averageBitrate(0L, 1_000L))
        assertNull(StreamThroughputMeter.averageBitrate(1_000L, 0L))
    }
}
