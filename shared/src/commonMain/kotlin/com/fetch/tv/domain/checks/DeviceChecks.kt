package com.fetch.tv.domain.checks

import kotlin.math.abs

/**
 * The parts of Check everything that don't need the device: when the clock counts as wrong, by
 * how much, and when storage counts as low. The Android TV keeps its own copy
 * (ui/screens/settings/CheckEverything.kt); these are the same rules for the Apple TV.
 */
object DeviceChecks {
    /** Two minutes: well past network delay, and enough to break sign-ins and some sources. */
    const val CLOCK_TOLERANCE_MS = 2L * 60 * 1000

    /** Below this, caches can't grow and saving progress can fail on a TV. */
    const val LOW_STORAGE_BYTES = 500L * 1024 * 1024

    /**
     * How far the device's clock is ahead (positive) or behind (negative) a server's Date header,
     * read at [deviceNowMs] after a request that took [roundTripMs]; 0 when it is within
     * [CLOCK_TOLERANCE_MS]. The header has one-second resolution and the answer is half a round
     * trip old, so only a gap past the tolerance counts.
     */
    fun clockSkewMs(deviceNowMs: Long, serverDateMs: Long, roundTripMs: Long): Long {
        val skew = deviceNowMs - (serverDateMs + roundTripMs / 2)
        return if (abs(skew) <= CLOCK_TOLERANCE_MS) 0 else skew
    }

    /** How far out a clock is, in the largest whole unit that fits: minutes, then hours, then days. */
    fun skewAmount(skewMs: Long): SkewAmount {
        val minutes = abs(skewMs) / 60_000
        return when {
            minutes < 60 -> SkewAmount(minutes.toInt().coerceAtLeast(1), SkewUnit.MINUTES)
            minutes < 48 * 60 -> SkewAmount((minutes / 60).toInt(), SkewUnit.HOURS)
            else -> SkewAmount((minutes / (24 * 60)).toInt(), SkewUnit.DAYS)
        }
    }

    fun isStorageLow(freeBytes: Long): Boolean = freeBytes < LOW_STORAGE_BYTES
}

enum class SkewUnit { MINUTES, HOURS, DAYS }

data class SkewAmount(val value: Int, val unit: SkewUnit)
