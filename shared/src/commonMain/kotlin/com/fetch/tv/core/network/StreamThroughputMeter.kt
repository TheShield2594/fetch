package com.fetch.tv.core.network

/**
 * The Android TV's stream speed test baseline (`StreamSpeedTester.runBaselineTest`), as rules
 * the Apple TV feeds with what one connection to the last played link has read: it reads a
 * warm-up first (up to [WARMUP_BYTES] or [WARMUP_MAX_MS], so the connection's opening doesn't
 * count), then measures up to [MEASURE_BYTES] or [MEASURE_MAX_MS], in megabits a second.
 *
 * Feed each read to [add] with the clock's time; it answers true once the measurement is over.
 * When the stream ends first, call [finish]. [mbps] is 0 when nothing was measured (the warm-up
 * never finished: the server is unreachable or the file is tiny).
 */
class StreamThroughputMeter(private val startedAtMs: Long) {
    private var warmed = 0L
    private var measureStartMs = -1L
    private var measured = 0L
    private var endedAtMs = -1L

    val isDone: Boolean get() = endedAtMs >= 0

    /** Megabits a second over the measured part; 0 when it never began. */
    val mbps: Double
        get() {
            if (measureStartMs < 0) return 0.0
            val end = if (endedAtMs >= 0) endedAtMs else measureStartMs
            val elapsed = (end - measureStartMs).coerceAtLeast(1L)
            return measured * 8.0 / (elapsed * 1000.0)
        }

    /** Takes [bytes] read by [nowMs]; true once the measurement is over. */
    fun add(bytes: Long, nowMs: Long): Boolean {
        if (isDone) return true
        if (measureStartMs < 0) {
            // The Android TV checks the warm-up's limits before each read, so a read that
            // crosses them still belongs to the warm-up.
            warmed += bytes
            if (warmed >= WARMUP_BYTES || nowMs - startedAtMs >= WARMUP_MAX_MS) measureStartMs = nowMs
            return false
        }
        measured += bytes
        if (measured >= MEASURE_BYTES || nowMs - measureStartMs >= MEASURE_MAX_MS) endedAtMs = nowMs
        return isDone
    }

    /** The stream ended (or failed) at [nowMs]: what was measured so far stands. */
    fun finish(nowMs: Long) {
        if (!isDone) endedAtMs = nowMs
    }

    companion object {
        const val WARMUP_BYTES = 8L * 1024 * 1024
        const val WARMUP_MAX_MS = 750L
        const val MEASURE_BYTES = 64L * 1024 * 1024
        const val MEASURE_MAX_MS = 8_000L

        /** The longest a whole test can take, for a caller's own time-out: warm-up, measurement and a margin to connect. */
        const val TEST_MAX_MS = WARMUP_MAX_MS + MEASURE_MAX_MS + 15_000L

        /**
         * A file's average bitrate in bits a second from its size and length, as the Android TV
         * estimates it when the player doesn't say; null when either is unknown.
         */
        fun averageBitrate(contentLength: Long, durationMs: Long): Long? {
            if (contentLength <= 0L || durationMs <= 0L) return null
            return (contentLength * 8.0 / (durationMs / 1000.0)).toLong()
        }
    }
}
