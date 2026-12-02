package com.fetch.tv.ui.screens.player

import com.fetch.tv.data.mediaserver.ServerSeekThumbnails
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A BIF index that answered 503 is asked again once its cooldown is over, not before (#659). */
class ServerThumbnailRetryTest {
    private val server = MockWebServer().apply { start() }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `a 503 is retried after the cooldown, and nothing is requested during it`() {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(503))
        var now = 0L
        val index = ServerSeekThumbnailIndex.create(
            ServerSeekThumbnails.Bif(server.url("/index.bif").toString(), emptyMap()),
            OkHttpClient(),
            retries = { DownloadRetryGate(nowMs = { now }, maxFailures = 3, retryAfterMs = 15_000L) }
        )

        assertNull(index.frameAt(10_000L))
        assertEquals(1, server.requestCount)

        // Seeks during the cooldown don't reach the server.
        now = 5_000L
        assertNull(index.frameAt(20_000L))
        assertNull(index.frameAt(30_000L))
        assertEquals(1, server.requestCount)

        // After it, the index asks again.
        now = 15_000L
        assertNull(index.frameAt(40_000L))
        assertEquals(2, server.requestCount)
    }
}
