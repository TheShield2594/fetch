package com.fetch.tv.data.youtube

import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** DeArrow and Return YouTube Dislike as the Apple TV asks them, over the shared transport. */
class YouTubeCommunityApiTest {

    private val asked = mutableListOf<String>()

    private fun http(code: Int, body: String) = HttpTransport { request ->
        asked += request.url
        HttpResponse(code, body)
    }

    @Test
    fun `DeArrow is asked by the start of the id's hash and never the id`() = runTest {
        val body = """{"dQw4w9WgXcQ":{"titles":[{"title":">A song","original":false,"votes":1}],"thumbnails":[{"timestamp":12.5,"original":false,"votes":0}]}}"""
        val branding = DeArrowApi.branding(http(200, body), "dQw4w9WgXcQ")
        assertEquals(YouTubeBranding("A song", "https://dearrow-thumb.ajay.app/api/v1/getThumbnail?videoID=dQw4w9WgXcQ&time=12.5"), branding)
        assertEquals(listOf("https://sponsor.ajay.app/api/branding/5f6b"), asked)
    }

    @Test
    fun `no branding is an answer and a failure is not`() = runTest {
        assertNull(DeArrowApi.branding(http(404, ""), "v"))
        assertFailsWith<IllegalStateException> { DeArrowApi.branding(http(500, ""), "v") }
    }

    @Test
    fun `vote counts are read and a failure gives none`() = runTest {
        assertEquals(YouTubeVoteCounts(5, 2), ReturnYouTubeDislikeApi.votes(http(200, """{"likes":5,"dislikes":2}"""), "v"))
        assertEquals("https://returnyoutubedislikeapi.com/votes?videoId=v", asked.single())
        assertNull(ReturnYouTubeDislikeApi.votes(http(500, ""), "v"))
        assertNull(ReturnYouTubeDislikeApi.votes(http(200, "not json"), "v"))
    }
}
