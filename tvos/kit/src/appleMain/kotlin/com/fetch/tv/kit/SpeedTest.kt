package com.fetch.tv.kit

import com.fetch.tv.core.network.StreamThroughputMeter

/**
 * One run of Settings › Advanced's stream speed test, as the Android TV's: the app reads the last
 * played link over one connection and feeds each read here (shared [StreamThroughputMeter]).
 */
class SpeedMeter internal constructor(startedAtMs: Long) {
    private val meter = StreamThroughputMeter(startedAtMs)

    val isDone: Boolean get() = meter.isDone
    val mbps: Double get() = meter.mbps

    /** Counts [bytes] read at [nowMs]; true once the measurement is complete. */
    fun add(bytes: Long, nowMs: Long): Boolean = meter.add(bytes, nowMs)

    /** Ends the measurement at [nowMs] (the file ended, or the time ran out). */
    fun finish(nowMs: Long) = meter.finish(nowMs)
}

object SpeedTests {
    fun meter(startedAtMs: Long): SpeedMeter = SpeedMeter(startedAtMs)

    /** The file's average bitrate in bits a second from its size and length; null when either is unknown. */
    fun averageBitrate(contentLength: Long, durationMs: Long): Long? = StreamThroughputMeter.averageBitrate(contentLength, durationMs)

    /** The longest one test may take, connecting included. */
    val testMaxMs: Long get() = StreamThroughputMeter.TEST_MAX_MS
}
