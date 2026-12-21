package com.fetch.tv.data.youtube

import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SponsorBlockApiTest {

    @Test
    fun theRequestNamesTheHashPrefixNotTheVideo() {
        assertEquals("5f6b", SponsorBlockApi.hashPrefixOf("dQw4w9WgXcQ"))
        val url = SponsorBlockApi.url("dQw4w9WgXcQ", listOf("sponsor", "selfpromo"))
        assertTrue(url.startsWith("${SponsorBlockApi.API_URL}/5f6b?categories="))
        assertTrue("dQw4w9WgXcQ" !in url)
    }

    @Test
    fun segmentsAreReadForTheVideoAskedAboutAndNothingOnAFailure() = runTest {
        val body = """[{"videoID":"other","segments":[{"segment":[1,2],"category":"sponsor"}]},
            {"videoID":"vid","segments":[{"segment":[30.5,40],"category":"selfpromo","actionType":"skip"},{"segment":[5,9],"category":"sponsor"}]}]"""
        val segments = SponsorBlockApi.segments(HttpTransport { HttpResponse(200, body) }, "vid")
        assertEquals(listOf(5_000L to 9_000L, 30_500L to 40_000L), segments.map { it.startMs to it.endMs })
        assertTrue(SponsorBlockApi.segments(HttpTransport { HttpResponse(404, "") }, "vid").isEmpty())
        assertTrue(SponsorBlockApi.segments(HttpTransport { error("offline") }, "vid").isEmpty())
    }
}
