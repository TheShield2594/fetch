package com.fetch.desktop.player

/**
 * What went wrong with playback, in the viewer's terms, as on the TV's error screen (#764). The
 * [headline] and [advice] are the desktop's English (the TV's wording where it fits, so they pick
 * up its translations through `tr`); the technical cause goes in [PlaybackFailure.detail].
 */
enum class PlaybackErrorKind(val headline: String, val advice: String) {
    LINK_EXPIRED("This link has expired.", ADVICE_OTHER_SOURCE),
    LINK_REMOVED("This file is no longer on the server.", ADVICE_OTHER_SOURCE),
    RATE_LIMITED("This source is busy right now.", ADVICE_WAIT),
    SERVER_UNAVAILABLE("The server for this source isn't responding.", ADVICE_OTHER_SOURCE),
    ACCESS_BLOCKED("This source won't let Fetch play the file.", ADVICE_OTHER_SOURCE),
    NOT_A_VIDEO("This link didn't lead to a video.", ADVICE_OTHER_SOURCE),
    DAMAGED_FILE("This file is damaged or incomplete.", ADVICE_OTHER_SOURCE),
    UNSUPPORTED_FORMAT("This file can't be played on this computer.", ADVICE_OTHER_SOURCE),
    DECODER_FAILED("This computer couldn't decode this file.", ADVICE_OTHER_SOURCE),
    AUDIO_FAILED("This file's sound couldn't be played on this computer.", "Choose another source, or check this computer's sound output."),
    NETWORK("Fetch couldn't reach the source.", "Check this computer's internet connection, then try again."),
    TIMEOUT("The source took too long to respond.", ADVICE_WAIT),
    /** Before the first frame: the file never got going (the first-frame watchdog). */
    NEVER_STARTED("The stream didn't start.", ADVICE_RETRY_OR_NEXT),
    /** Mid-file: the cache sat empty with nothing arriving (the stall watchdog). */
    STALLED("The stream stopped loading.", ADVICE_RETRY_OR_NEXT),
    /** Mid-file: the file "ended" well short of its length, so the connection dropped. */
    CONNECTION_DROPPED("The connection to the source dropped.", ADVICE_RETRY_OR_NEXT),
    GENERIC("This stream couldn't be played.", ADVICE_OTHER_SOURCE),
}

private const val ADVICE_OTHER_SOURCE = "Choose another source."
private const val ADVICE_WAIT = "Wait a moment, then try again or choose another source."
private const val ADVICE_RETRY_OR_NEXT = "Retry from where it stopped, or try the next source."

/**
 * The error the player shows: a [headline], what to do about it ([advice]) and, small underneath,
 * the technical [detail] (mpv's error, the HTTP status) for reports. [kind] is null for a message
 * that is already plain words (yt-dlp missing, the renderer stopping).
 */
data class PlaybackFailure(
    val headline: String,
    val advice: String?,
    val detail: String?,
    val kind: PlaybackErrorKind?
) {
    companion object {
        fun of(kind: PlaybackErrorKind, detail: String? = null) = PlaybackFailure(kind.headline, kind.advice, detail, kind)
        fun plain(headline: String, detail: String? = null) = PlaybackFailure(headline, null, detail, null)
    }
}

/**
 * What mpv's log said about the file being opened (#764): the HTTP status a server answered with,
 * or that the connection failed or timed out. mpv's END_FILE only says "loading failed"; the log
 * says why. Merged over a load, the latest status winning.
 */
data class MpvLogHints(val httpStatus: Int? = null, val network: Boolean = false, val timeout: Boolean = false) {
    fun merge(other: MpvLogHints): MpvLogHints = MpvLogHints(
        httpStatus = other.httpStatus ?: httpStatus,
        network = network || other.network,
        timeout = timeout || other.timeout
    )

    val isEmpty: Boolean get() = httpStatus == null && !network && !timeout

    companion object {
        private val HTTP_STATUS = listOf(
            Regex("""HTTP error (\d{3})"""),
            Regex("""Server returned (\d{3})"""),
            Regex("""\bHTTP/\d(?:\.\d)? (\d{3})""")
        )
        // ffmpeg's names for the 4xx statuses it reports without the number.
        private val NAMED_STATUS = mapOf(
            "400 Bad Request" to 400,
            "401 Unauthorized" to 401,
            "403 Forbidden" to 403,
            "404 Not Found" to 404,
            "Server returned 4XX Client Error" to 400,
            "Server returned 5XX Server Error" to 500
        )
        private val NETWORK = listOf(
            "Connection refused", "Failed to resolve hostname", "Network is unreachable", "No route to host",
            "Connection reset by peer", "Name or service not known", "Temporary failure in name resolution"
        )
        private val TIMEOUT = listOf("Connection timed out", "timed out", "Operation timed out")

        /** The hints in one log line; empty when it says nothing about the connection. */
        fun parse(line: String): MpvLogHints {
            val status = HTTP_STATUS.firstNotNullOfOrNull { it.find(line)?.groupValues?.get(1)?.toIntOrNull() }
                ?.takeIf { it in 400..599 }
                ?: NAMED_STATUS.entries.firstOrNull { line.contains(it.key) }?.value
            return MpvLogHints(
                httpStatus = status,
                network = NETWORK.any { line.contains(it, ignoreCase = true) },
                timeout = TIMEOUT.any { line.contains(it, ignoreCase = true) }
            )
        }
    }
}

/** Turns mpv's errors into a [PlaybackFailure] the viewer can act on (#764). Pure, for tests. */
object PlaybackErrors {
    // mpv_error (client.h).
    const val MPV_ERROR_LOADING_FAILED = -13
    const val MPV_ERROR_AO_INIT_FAILED = -14
    const val MPV_ERROR_VO_INIT_FAILED = -15
    const val MPV_ERROR_NOTHING_TO_PLAY = -16
    const val MPV_ERROR_UNKNOWN_FORMAT = -17
    const val MPV_ERROR_UNSUPPORTED = -18

    /** As on TV: 401 and 410 are an expired link, 404 a removed one, 429 busy, 5xx down, other 4xx blocked. */
    fun kindForHttpStatus(code: Int): PlaybackErrorKind? = when (code) {
        401, 410 -> PlaybackErrorKind.LINK_EXPIRED
        404 -> PlaybackErrorKind.LINK_REMOVED
        429 -> PlaybackErrorKind.RATE_LIMITED
        in 500..599 -> PlaybackErrorKind.SERVER_UNAVAILABLE
        in 400..499 -> PlaybackErrorKind.ACCESS_BLOCKED
        else -> null
    }

    /** What an mpv END_FILE error ([mpvError], an mpv_error code) means, with what the log said. */
    fun kindFor(mpvError: Int, hints: MpvLogHints = MpvLogHints()): PlaybackErrorKind {
        hints.httpStatus?.let { status -> kindForHttpStatus(status)?.let { return it } }
        return when (mpvError) {
            MPV_ERROR_LOADING_FAILED -> when {
                hints.timeout -> PlaybackErrorKind.TIMEOUT
                hints.network -> PlaybackErrorKind.NETWORK
                else -> PlaybackErrorKind.SERVER_UNAVAILABLE
            }
            MPV_ERROR_UNKNOWN_FORMAT -> PlaybackErrorKind.NOT_A_VIDEO
            MPV_ERROR_NOTHING_TO_PLAY, MPV_ERROR_UNSUPPORTED -> PlaybackErrorKind.UNSUPPORTED_FORMAT
            MPV_ERROR_AO_INIT_FAILED -> PlaybackErrorKind.AUDIO_FAILED
            MPV_ERROR_VO_INIT_FAILED -> PlaybackErrorKind.DECODER_FAILED
            else -> when {
                hints.timeout -> PlaybackErrorKind.TIMEOUT
                hints.network -> PlaybackErrorKind.NETWORK
                else -> PlaybackErrorKind.GENERIC
            }
        }
    }

    /**
     * The failure for an END_FILE error: yt-dlp missing for a YouTube link first (what to
     * install), else the [kindFor] headline with mpv's own words and the HTTP status as detail.
     */
    fun forEndFile(
        url: String?,
        mpvError: Int,
        mpvMessage: String,
        hints: MpvLogHints = MpvLogHints(),
        ytDlpInstalled: () -> Boolean = YtDlp::installed
    ): PlaybackFailure {
        YtDlp.missingFor(url, ytDlpInstalled)?.let { return PlaybackFailure.plain(it) }
        val detail = listOfNotNull(mpvMessage.takeIf { it.isNotBlank() }, hints.httpStatus?.let { "HTTP $it" }).joinToString(" · ")
        return PlaybackFailure.of(kindFor(mpvError, hints), detail.ifEmpty { null })
    }

    /** Below this fraction of the length, an end of file is the connection dropping, not the end (as on TV). */
    const val EARLY_EOF_MAX_FRACTION = 0.8

    /**
     * Whether mpv reaching the end of a file at [positionSec] of [durationSec] is really a dropped
     * connection: well short of the end, of a file that had started playing. A live stream (no
     * length) never counts.
     */
    fun isEarlyEof(positionSec: Double, durationSec: Double, started: Boolean): Boolean =
        started && durationSec > 0 && positionSec >= 0 && positionSec < durationSec * EARLY_EOF_MAX_FRACTION
}

/**
 * The built-in player's watchdogs (#764), as the TV's mpv ones: a file that never shows its first
 * frame, and one that stops mid-file with mpv waiting on its cache (`paused-for-cache`) while
 * nothing arrives. Fed a [Sample] every poll; says when to give up so the error screen can offer
 * Retry and the next source. Growth of the demuxer cache ([Sample.cacheSec]) counts as progress,
 * so a slow link that still delivers is never cut off. Pure, with the time passed in.
 */
class PlaybackWatchdog(
    /** Mid-file: how long `paused-for-cache` may last with no cache growth. */
    val stallTimeoutMs: Long = STALL_TIMEOUT_MS,
    /** Before the first frame, once the file is open: how long with no cache growth. */
    val firstFrameStallMs: Long = STALL_TIMEOUT_MS,
    /** Before the first frame, once the file is open: past this, recent growth is needed to keep waiting. */
    val firstFrameAbsoluteMs: Long = FIRST_FRAME_ABSOLUTE_MS,
    /** How recent that growth must be. */
    val recentGrowthMs: Long = RECENT_GROWTH_MS,
    /** Before the file opens (no cache to watch yet): the slow first byte's allowance. */
    val openTimeoutMs: Long = OPEN_TIMEOUT_MS
) {
    data class Sample(
        val nowMs: Long,
        /** The first frame (or, for sound alone, playback) started. */
        val started: Boolean,
        /** mpv is waiting on its cache (`paused-for-cache`). */
        val pausedForCache: Boolean,
        /** The viewer paused: not a stall. */
        val userPaused: Boolean,
        /** Seconds of demuxer cache (`demuxer-cache-time`), or null before the file opens. */
        val cacheSec: Double?,
        /** An error is already up, or the file is gone: nothing to watch. */
        val failed: Boolean = false
    )

    enum class Verdict { OK, NEVER_STARTED, STALLED }

    private var loadAtMs = 0L
    private var openedAtMs: Long? = null
    private var lastGrowthAtMs: Long? = null
    private var cacheBaselineSec: Double? = null
    private var stallSinceMs: Long? = null
    private var fired = false

    /** A new file: every clock starts again. */
    fun reset(nowMs: Long) {
        loadAtMs = nowMs
        openedAtMs = null
        lastGrowthAtMs = null
        cacheBaselineSec = null
        stallSinceMs = null
        fired = false
    }

    fun step(sample: Sample): Verdict {
        if (fired || sample.failed) return Verdict.OK
        val now = sample.nowMs
        val grew = trackCache(sample.cacheSec, now)
        val verdict = if (!sample.started) firstFrame(sample, now) else midFile(sample, now, grew)
        if (verdict != Verdict.OK) fired = true
        return verdict
    }

    private fun trackCache(cacheSec: Double?, now: Long): Boolean {
        if (cacheSec == null) return false
        if (openedAtMs == null) openedAtMs = now
        val baseline = cacheBaselineSec
        return when {
            baseline == null -> {
                cacheBaselineSec = cacheSec
                false
            }
            // A seek empties the cache: measure from there.
            cacheSec < baseline -> {
                cacheBaselineSec = cacheSec
                false
            }
            // Slow growth adds up over polls, as the baseline only moves once it counts.
            cacheSec > baseline + MIN_CACHE_GROWTH_SEC -> {
                cacheBaselineSec = cacheSec
                lastGrowthAtMs = now
                true
            }
            else -> false
        }
    }

    private fun firstFrame(sample: Sample, now: Long): Verdict {
        val opened = openedAtMs ?: return if (now - loadAtMs >= openTimeoutMs) Verdict.NEVER_STARTED else Verdict.OK
        val sinceProgress = now - (lastGrowthAtMs ?: opened)
        if (sinceProgress >= firstFrameStallMs) return Verdict.NEVER_STARTED
        if (now - opened >= firstFrameAbsoluteMs && sinceProgress >= recentGrowthMs) return Verdict.NEVER_STARTED
        return Verdict.OK
    }

    private fun midFile(sample: Sample, now: Long, grew: Boolean): Verdict {
        if (!sample.pausedForCache || sample.userPaused) {
            stallSinceMs = null
            return Verdict.OK
        }
        // Still arriving: the wait starts again.
        if (grew || stallSinceMs == null) stallSinceMs = now
        return if (now - stallSinceMs!! >= stallTimeoutMs) Verdict.STALLED else Verdict.OK
    }

    companion object {
        const val POLL_INTERVAL_MS = 500L
        const val STALL_TIMEOUT_MS = 20_000L
        const val FIRST_FRAME_ABSOLUTE_MS = 30_000L
        const val RECENT_GROWTH_MS = 5_000L
        const val OPEN_TIMEOUT_MS = 60_000L
        const val MIN_CACHE_GROWTH_SEC = 0.25
    }
}
