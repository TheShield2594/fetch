package com.fetch.desktop.checks

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fetch.tv.core.network.StreamThroughputMeter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** The link a player last opened, with the headers it was opened with. */
class PlayedStream(val url: String, val headers: Map<String, String> = emptyMap()) {
    val host: String? get() = runCatching { java.net.URI(url).host }.getOrNull()
}

sealed interface SpeedResult {
    data class Measured(val mbps: Double) : SpeedResult
    /** The server answered, but with too little to measure: a playlist of pieces, or a tiny file. */
    data object TooShort : SpeedResult
    data object Failed : SpeedResult
}

/**
 * Settings › Advanced's stream speed test, as the TV apps' baseline: the last played link read
 * over one connection and measured by the shared [StreamThroughputMeter]. The link is kept while
 * the app runs and never written down: a debrid link is as good as a password while it lasts.
 */
class StreamSpeedState(
    private val scope: CoroutineScope,
    http: OkHttpClient = OkHttpClient(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private val http = http.newBuilder()
        .cache(null)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        // However slow the server, the test ends.
        .callTimeout(StreamThroughputMeter.TEST_MAX_MS, TimeUnit.MILLISECONDS)
        .build()

    var last: PlayedStream? by mutableStateOf(null)
        private set
    var running by mutableStateOf(false)
        private set
    /** How the test of [last] went; null before one. */
    var result: SpeedResult? by mutableStateOf(null)
        private set
    private var size: Long by mutableStateOf(0L)
    private var durationMs: Long by mutableStateOf(0L)

    /** [last]'s average bitrate in bits a second, once a test read its size and playback its length. */
    val bitrate: Long? get() = StreamThroughputMeter.averageBitrate(size, durationMs)

    /** A player opens [url]. */
    fun played(url: String, headers: Map<String, String>) {
        if (last?.url == url) return
        last = PlayedStream(url, headers)
        result = null
        size = 0L
        durationMs = 0L
    }

    /** What plays now is [durationMs] long. */
    fun playedLength(durationMs: Long) {
        if (durationMs > 0) this.durationMs = durationMs
    }

    fun run() {
        val stream = last ?: return
        if (running) return
        running = true
        result = null
        scope.launch {
            try {
                val (measured, length) = measure(stream)
                // Another title may have started meanwhile: the answer isn't about that one.
                if (last === stream) {
                    result = measured
                    size = length
                }
            } finally {
                running = false
            }
        }
    }

    /** The speed over one connection to [stream], and its size in bytes (0 when the server doesn't say). */
    internal suspend fun measure(stream: PlayedStream): Pair<SpeedResult, Long> = withContext(Dispatchers.IO) {
        var meter: StreamThroughputMeter? = null
        var length = 0L
        try {
            val request = Request.Builder().url(stream.url).apply { stream.headers.forEach { (name, value) -> header(name, value) } }.build()
            http.newCall(request).execute().use { response ->
                val body = response.body
                if (!response.isSuccessful || body == null) return@withContext SpeedResult.Failed to 0L
                length = body.contentLength().coerceAtLeast(0L)
                // The warm-up starts once the server answers: connecting isn't measured.
                val reading = StreamThroughputMeter(clock()).also { meter = it }
                val input = body.byteStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    ensureActive()
                    val read = input.read(buffer)
                    if (read == -1 || reading.add(read.toLong(), clock())) break
                }
                reading.finish(clock())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The connection dropped or the time ran out: what was measured so far stands.
            val partial = meter ?: return@withContext SpeedResult.Failed to 0L
            partial.finish(clock())
            if (partial.mbps <= 0.0) return@withContext SpeedResult.Failed to length
        }
        val mbps = meter?.mbps ?: 0.0
        (if (mbps > 0.0) SpeedResult.Measured(mbps) else SpeedResult.TooShort) to length
    }
}
