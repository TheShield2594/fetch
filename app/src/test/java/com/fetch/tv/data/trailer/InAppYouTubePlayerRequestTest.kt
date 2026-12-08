package com.fetch.tv.data.trailer

import com.fetch.tv.core.network.SharedHttpClient
import com.google.gson.Gson
import okhttp3.CookieJar
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** TheShield2594/fetch#953: player requests ask in the device locale, and always signed out. */
class InAppYouTubePlayerRequestTest {

    private fun extractor(locale: Locale) =
        InAppYouTubeExtractor(locale = { locale }, canDecodeVideo = { _, _, _, _ -> true })

    private fun request(locale: Locale, clientKey: String = "android"): Request =
        extractor(locale).playerRequest(
            apiKey = "test-key",
            videoId = "dQw4w9WgXcQ",
            clientKey = clientKey,
            visitorData = "visitor"
        )

    private fun clientContext(request: Request): Map<*, *> {
        val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        val payload = Gson().fromJson(body, Map::class.java)
        return (payload["context"] as Map<*, *>)["client"] as Map<*, *>
    }

    @Test
    fun `every client asks in the device language and country`() {
        for (key in extractor(Locale.GERMANY).clientKeys()) {
            val request = request(Locale.GERMANY, key)
            val context = clientContext(request)

            assertEquals(key, "de", context["hl"])
            assertEquals(key, "DE", context["gl"])
            assertEquals(key, "de-DE,de;q=0.9", request.header("accept-language"))
        }
    }

    @Test
    fun `a missing country falls back to US and a missing language to English`() {
        val noCountry = clientContext(request(Locale.Builder().setLanguage("de").build()))
        assertEquals("de", noCountry["hl"])
        assertEquals("US", noCountry["gl"])

        val noLanguage = clientContext(request(Locale.Builder().setRegion("DE").build()))
        assertEquals("en", noLanguage["hl"])
        assertEquals("DE", noLanguage["gl"])

        val root = request(Locale.ROOT)
        assertEquals("en", clientContext(root)["hl"])
        assertEquals("US", clientContext(root)["gl"])
        assertEquals("en", root.header("accept-language"))
    }

    @Test
    fun `an English US device keeps the old request`() {
        val request = request(Locale.US)

        assertEquals("en", clientContext(request)["hl"])
        assertEquals("US", clientContext(request)["gl"])
        assertEquals("en-US,en;q=0.9", request.header("accept-language"))
    }

    @Test
    fun `the locale is read per request`() {
        var current = Locale.US
        val extractor = InAppYouTubeExtractor(locale = { current }, canDecodeVideo = { _, _, _, _ -> true })

        current = Locale.JAPAN
        val context = clientContext(extractor.playerRequest("test-key", "dQw4w9WgXcQ", "ios", null))

        assertEquals("ja", context["hl"])
        assertEquals("JP", context["gl"])
    }

    @Test
    fun `player requests carry no account credentials`() {
        for (key in extractor(Locale.US).clientKeys()) {
            val request = request(Locale.US, key)

            assertNull(key, request.header("Authorization"))
            assertNull(key, request.header("Cookie"))
            assertTrue(key, request.url.toString().startsWith("https://www.youtube.com/youtubei/v1/player?key=test-key"))
        }
        // The client the requests go through stores no cookies to send back.
        assertSame(CookieJar.NO_COOKIES, SharedHttpClient.root.cookieJar)
    }
}
