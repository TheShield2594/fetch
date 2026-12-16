package com.fetch.tv.data.mediaserver.client

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The URL building and redirect rules the media-server clients use, on every platform (they were OkHttp's). */
class ServerHttpTest {

    @Test
    fun `query values are encoded as OkHttp's addQueryParameter encodes them`() {
        assertEquals(
            "http://den:8096/jf/Items?searchTerm=Sci-Fi%20%26%20Fantasy&year%3E%3E=1998&k=a%2Bb%2Fc%3F%25&u=%C3%A9",
            buildUrl("http://den:8096/jf/", "/Items", mapOf("searchTerm" to "Sci-Fi & Fantasy", "year>>" to "1998", "skip" to null, "k" to "a+b/c?%", "u" to "é"))
        )
        assertEquals("https://plex/library", buildUrl("https://plex?x=1#f", "/library"))
    }

    @Test
    fun `a path segment keeps its slashes and percent signs escaped`() {
        assertEquals("a%2Fb%20c%25d%3F", pathSegment("a/b c%d?"))
        assertEquals("abc-123_~.", pathSegment("abc-123_~."))
    }

    @Test
    fun `the anonymous probe follows a redirect to another address and says where it landed`() = runTest {
        val sent = mutableListOf<String>()
        val http = HttpTransport { request: HttpRequest ->
            sent += request.url
            if (request.url.startsWith("http://den")) HttpResponse(301, "", mapOf("Location" to "https://media.example.com/System/Info/Public"))
            else HttpResponse(200, "{}")
        }
        val answer = http.probe("Jellyfin", "http://den:8096/System/Info/Public", emptyMap())
        assertEquals("https://media.example.com/System/Info/Public", answer.url)
        assertEquals(2, sent.size)
    }

    @Test
    fun `a redirect is read against the address that answered - an upgrade to https stays`() = runTest {
        val sent = mutableListOf<String>()
        val http = HttpTransport { request: HttpRequest ->
            sent += request.url
            // The transport already followed http://den to https://den, which then sends us on.
            if (request.url.startsWith("http://den")) {
                HttpResponse(301, "", mapOf("Location" to "//other/System/Info/Public"), url = "https://den/System/Info/Public")
            } else {
                HttpResponse(200, "{}")
            }
        }
        val answer = http.probe("Jellyfin", "http://den/System/Info/Public", emptyMap())
        assertEquals(listOf("http://den/System/Info/Public", "https://other/System/Info/Public"), sent)
        assertEquals("https://other/System/Info/Public", answer.url)
    }

    @Test
    fun `a request with a token stops at a redirect`() = runTest {
        val http = HttpTransport { HttpResponse(302, "", mapOf("Location" to "https://elsewhere/")) }
        val failure = assertFailsWith<ServerException> { http.send("Plex", "GET", "http://den/library", mapOf("X-Plex-Token" to "t")) }
        assertEquals(302, failure.status)
    }
}
