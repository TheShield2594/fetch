package com.fetch.tv.data.trailer

import com.fetch.tv.data.youtube.YouTubeVisitorId
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** A bot check is about the visitor id: a new one is tried before YouTube is paused. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InAppYouTubeBotCheckTest {

    private val bot = """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you’re not a bot"}}"""
    private val signIn = """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Bitte melde dich an"}}"""
    private val plays = """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[
        {"itag":137,"url":"https://cdn.example/v","mimeType":"video/mp4; codecs=\"avc1.640028\"","width":1920,"height":1080},
        {"itag":140,"url":"https://cdn.example/a","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":128000}]}}"""

    /** Issues ids "id1", "id2"... (or answers [idStatus]; fails after [idsUntilOffline]) and answers the player from [player]. */
    private class FakeYouTube(
        val idStatus: Int = 200,
        val idsUntilOffline: Int = Int.MAX_VALUE,
        val player: (visitorId: String?, client: String?) -> String
    ) : Interceptor {
        var idsIssued = 0
        val playerIds = mutableListOf<String?>()

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            if (request.url.toString() == YouTubeVisitorId.URL) {
                if (idsIssued == idsUntilOffline) throw IOException("offline")
                idsIssued++
                return answer(request, idStatus, """{"responseContext":{"visitorData":"id$idsIssued"}}""")
            }
            val id = request.header("x-goog-visitor-id")
            playerIds += id
            return answer(request, 200, player(id, request.header("x-youtube-client-name")))
        }

        private fun answer(request: Request, code: Int, body: String) = Response.Builder()
            .request(request).protocol(Protocol.HTTP_1_1).code(code).message("")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }

    private var clock = 1_000_000L

    private fun extractor(youTube: FakeYouTube) = InAppYouTubeExtractor(
        rateLimitGate = YouTubeRateLimitGate { clock },
        testHttpClient = OkHttpClient.Builder().addInterceptor(youTube).build(),
        canDecodeVideo = { _, _, _, _ -> true }
    )

    private fun InAppYouTubeExtractor.play() =
        runBlocking { extractPlaybackSourceResult("https://www.youtube.com/watch?v=dQw4w9WgXcQ") }

    private val rateLimited = YouTubeExtractionResult.Failure(YouTubeExtractionFailure.RATE_LIMITED)

    @Test
    fun `a refused id is replaced, and the new one kept`() {
        val youTube = FakeYouTube { id, _ -> if (id == "id1") bot else plays }
        val extractor = extractor(youTube)

        assertTrue(extractor.play() is YouTubeExtractionResult.Success)
        assertTrue(extractor.play() is YouTubeExtractionResult.Success)

        assertEquals(listOf<String?>("id1", "id2", "id2"), youTube.playerIds)
        assertFalse(extractor.isRateLimited())
    }

    @Test
    fun `a second new id is tried when the first is refused too`() {
        val youTube = FakeYouTube { id, _ -> if (id == "id3") plays else bot }

        assertTrue(extractor(youTube).play() is YouTubeExtractionResult.Success)
        assertEquals(listOf<String?>("id1", "id2", "id3"), youTube.playerIds)
    }

    @Test
    fun `only once every new id is refused does it pause`() {
        val youTube = FakeYouTube { _, _ -> bot }
        val extractor = extractor(youTube)

        assertEquals(rateLimited, extractor.play())
        assertTrue(extractor.isRateLimited())
        // The last id is asked with by every client.
        assertEquals(listOf<String?>("id1", "id2", "id3", "id3", "id3"), youTube.playerIds)

        assertEquals(rateLimited, extractor.play())
        assertEquals(5, youTube.playerIds.size)
    }

    @Test
    fun `no visitor id to be had still asks the player`() {
        val youTube = FakeYouTube(idStatus = 429) { _, _ -> plays }

        assertTrue(extractor(youTube).play() is YouTubeExtractionResult.Success)
        assertEquals(listOf<String?>(null), youTube.playerIds)
    }

    @Test
    fun `a sign-in refusal gets one new id and doesn't pause`() {
        val youTube = FakeYouTube { _, _ -> signIn }
        val extractor = extractor(youTube)

        assertEquals(YouTubeExtractionResult.Failure(YouTubeExtractionFailure.SIGN_IN_REQUIRED), extractor.play())
        assertEquals(2, youTube.idsIssued)
        assertFalse(extractor.isRateLimited())
    }

    @Test
    fun `a failed request for a new id leaves the other clients to try`() {
        val youTube = FakeYouTube(idsUntilOffline = 1) { _, client -> if (client == "3") plays else bot }

        assertTrue(extractor(youTube).play() is YouTubeExtractionResult.Success)
        assertEquals(listOf<String?>("id1", "id1", "id1"), youTube.playerIds)
    }

    @Test
    fun `a failed request for a new id still pauses when every client refuses`() {
        val extractor = extractor(FakeYouTube(idsUntilOffline = 1) { _, _ -> bot })

        assertEquals(rateLimited, extractor.play())
        assertTrue(extractor.isRateLimited())
    }

    @Test
    fun `after a pause the refused id isn't used, even when no new one can be had`() {
        val youTube = FakeYouTube(idsUntilOffline = 3) { id, _ -> if (id == null) plays else bot }
        val extractor = extractor(youTube)
        assertEquals(rateLimited, extractor.play())

        clock += YouTubeRateLimitGate.BASE_COOLDOWN_MS
        assertTrue(extractor.play() is YouTubeExtractionResult.Success)
        assertEquals(listOf<String?>("id1", "id2", "id3", "id3", "id3", null), youTube.playerIds)
    }

    @Test
    fun `a link without a video id asks YouTube nothing`() {
        val youTube = FakeYouTube { _, _ -> plays }

        val result = runBlocking { extractor(youTube).extractPlaybackSourceResult("not an id") }

        assertTrue(result is YouTubeExtractionResult.Failure)
        assertEquals(0, youTube.idsIssued)
    }
}
