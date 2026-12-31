package com.fetch.tv.data.remote.http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HttpRedirectsTest {
    private val secret = mapOf("x-pairing-secret" to "s3cret")

    private fun moved(code: Int, location: String) = HttpResponse(code, "", mapOf("Location" to location))

    @Test
    fun aRedirectWithinTheOriginIsFollowedWithItsHeaders() {
        val next = HttpRedirects.next(HttpRequest.get("https://fetch.example.com/api/devices", secret), moved(307, "/api/v2/devices"))!!
        assertEquals("https://fetch.example.com/api/v2/devices", next.url)
        assertEquals("GET", next.method)
        assertEquals(secret, next.headers)
    }

    @Test
    fun aRedirectToAnotherOriginIsNotFollowed() {
        val request = HttpRequest.get("https://fetch.example.com/api/profiles", secret)
        assertNull(HttpRedirects.next(request, moved(302, "https://elsewhere.example.net/api/profiles")))
        assertNull(HttpRedirects.next(request, moved(302, "//elsewhere.example.net/api/profiles")))
        assertNull(HttpRedirects.next(request, moved(302, "https://fetch.example.com:8443/api/profiles")))
        assertNull(HttpRedirects.next(request, moved(302, "http://fetch.example.com/api/profiles")))
    }

    @Test
    fun anUpgradeToHttpsOnTheSameHostIsFollowed() {
        val next = HttpRedirects.next(HttpRequest.get("http://fetch.example.com/api/health"), moved(301, "https://fetch.example.com/api/health"))
        assertEquals("https://fetch.example.com/api/health", next?.url)
    }

    @Test
    fun theDefaultPortIsTheSameOrigin() {
        val next = HttpRedirects.next(HttpRequest.get("https://fetch.example.com/a"), moved(308, "https://FETCH.example.com:443/b"))
        assertEquals("https://FETCH.example.com:443/b", next?.url)
    }

    @Test
    fun aRelativeLocationResolvesAgainstTheRequestsFolder() {
        val next = HttpRedirects.next(HttpRequest.get("http://192.168.1.25:7000/api/x?y=1"), moved(302, "z"))
        assertEquals("http://192.168.1.25:7000/api/z", next?.url)
    }

    @Test
    fun aSeeOtherOrAMovedPostBecomesABodilessGet() {
        val post = HttpRequest("POST", "https://fetch.example.com/api/a", secret, "{}")
        val seeOther = HttpRedirects.next(post, moved(303, "/api/b"))!!
        assertEquals("GET", seeOther.method)
        assertNull(seeOther.body)
        val kept = HttpRedirects.next(post, moved(307, "/api/b"))!!
        assertEquals("POST", kept.method)
        assertEquals("{}", kept.body)
    }

    @Test
    fun aFileIsFollowedToAnotherHostButNeverDownToHttp() {
        val url = "https://gist.example.com/raw/badges.json"
        assertEquals("https://files.example.net/badges.json", HttpRedirects.nextFile(url, 302, "https://files.example.net/badges.json"))
        assertEquals("https://gist.example.com/v2/badges.json", HttpRedirects.nextFile(url, 301, "/v2/badges.json"))
        assertEquals("http://b.example/x", HttpRedirects.nextFile("http://a.example/x", 307, "http://b.example/x"))
        assertNull(HttpRedirects.nextFile(url, 302, "http://gist.example.com/raw/badges.json"))
        assertNull(HttpRedirects.nextFile(url, 302, "file:///etc/hosts"))
        assertNull(HttpRedirects.nextFile(url, 302, null))
        assertNull(HttpRedirects.nextFile(url, 200, "https://files.example.net/badges.json"))
    }

    @Test
    fun anAnswerThatIsntARedirectIsTheAnswer() {
        assertNull(HttpRedirects.next(HttpRequest.get("https://fetch.example.com/a"), HttpResponse(200, "", mapOf("Location" to "/b"))))
        assertNull(HttpRedirects.next(HttpRequest.get("https://fetch.example.com/a"), HttpResponse(302, "")))
    }
}
