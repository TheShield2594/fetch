package com.fetch.tv.kit

import com.fetch.tv.core.network.StreamThroughputMeter

/**
 * Settings › Advanced's stream speed test, as the Android TV's: the app reads the last played
 * link over one connection and feeds each read to [meter] (shared [StreamThroughputMeter]).
 */
object SpeedTests {
    fun meter(startedAtMs: Long): StreamThroughputMeter = StreamThroughputMeter(startedAtMs)

    /** The file's average bitrate in bits a second from its size and length; null when either is unknown. */
    fun averageBitrate(contentLength: Long, durationMs: Long): Long? = StreamThroughputMeter.averageBitrate(contentLength, durationMs)

    /** The longest one test may take, connecting included. */
    val testMaxMs: Long get() = StreamThroughputMeter.TEST_MAX_MS
}
