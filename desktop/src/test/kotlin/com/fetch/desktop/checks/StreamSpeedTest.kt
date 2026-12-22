package com.fetch.desktop.checks

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** The stream speed test in Settings › Advanced (#1708). */
class StreamSpeedTest {
    /** Milliseconds, moved on by what the server sends: 1 MB takes 10 ms, so 800 Mbps. */
    private val clock = AtomicLong(1_000)
    private val requests = mutableListOf<Request>()

    /** A server that sends [size] bytes, breaking off after [breakAt]. */
    private fun server(size: Long, code: Int = 200, breakAt: Long = Long.MAX_VALUE) = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        requests += chain.request()
        val body = object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength() = size
            private val source = object : Source {
                var sent = 0L
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (sent >= breakAt) throw IOException("connection reset")
                    val count = minOf(byteCount, size - sent)
                    if (count <= 0L) return -1L
                    sink.write(ByteArray(count.toInt()))
                    val before = sent / 100_000
                    sent += count
                    clock.addAndGet(sent / 100_000 - before)
                    return count
                }
                override fun timeout() = Timeout.NONE
                override fun close() = Unit
            }.buffer()
            override fun source(): BufferedSource = source
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("").body(body).build()
    }).build()

    private fun run(http: OkHttpClient, before: StreamSpeedState.() -> Unit): StreamSpeedState = runBlocking(Dispatchers.Default) {
        StreamSpeedState(this, http, clock::get).apply {
            before()
            run()
            coroutineContext.job.children.toList().forEach { it.join() }
        }
    }

    private val url = "https://cdn.example/file.mkv?token=secret"

    @Test
    fun `the last link is read with its headers and its speed and bitrate shown`() {
        val state = run(server(200_000_000)) {
            played(url, mapOf("Referer" to "https://site"), "tt1")
            playedLength("tt1", 100_000)
            // Another player still open says how long its own title is.
            playedLength("tt2", 50_000)
        }
        val mbps = (state.result as SpeedResult.Measured).mbps
        assertEquals(800.0, mbps, 20.0)
        assertEquals(16_000_000L, state.bitrate)
        assertEquals("cdn.example", state.last?.host)
        assertEquals("https://site", requests.single().header("Referer"))
        assertFalse(state.running)
    }

    @Test
    fun `a link that is refused fails and a tiny file can't be measured`() {
        assertEquals(SpeedResult.Failed, run(server(200_000_000, code = 403)) { played(url, emptyMap(), "tt1") }.result)
        assertEquals(SpeedResult.TooShort, run(server(2_000)) { played(url, emptyMap(), "tt1") }.result)
        assertEquals(SpeedResult.Failed, run(server(200_000_000, breakAt = 0)) { played(url, emptyMap(), "tt1") }.result)
    }

    @Test
    fun `a connection that drops part way keeps what was measured`() {
        val state = run(server(200_000_000, breakAt = 30_000_000)) { played(url, emptyMap(), "tt1") }
        assertEquals(800.0, (state.result as SpeedResult.Measured).mbps, 40.0)
    }

    @Test
    fun `another link forgets the last answer and the same one keeps it`() {
        val state = run(server(200_000_000)) { played(url, emptyMap(), "tt1") }
        state.played(url, emptyMap(), "tt1")
        assertTrue(state.result is SpeedResult.Measured)
        state.played("https://other.example/b.mkv", emptyMap(), "tt2")
        assertNull(state.result)
        assertNull(state.bitrate)
    }

    @Test
    fun `with nothing played there is nothing to test`() {
        val state = run(server(1)) {}
        assertNull(state.result)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `the same link with new headers is tested with those`() {
        val state = run(server(200_000_000)) { played(url, mapOf("Cookie" to "old"), "tt1") }
        state.played(url, mapOf("Cookie" to "new"), "tt1")
        assertNull(state.result)
        assertEquals("new", state.last?.headers?.get("Cookie"))
    }

    @Test
    fun `a playlist's own size isn't the video's`() {
        val state = run(server(2_000)) {
            played("https://srv.example/video/start.m3u8?session=1", emptyMap(), "tt1")
            playedLength("tt1", 100_000)
        }
        assertEquals(SpeedResult.TooShort, state.result)
        assertNull(state.bitrate)
    }
}
