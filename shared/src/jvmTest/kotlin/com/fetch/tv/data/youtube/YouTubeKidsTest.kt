package com.fetch.tv.data.youtube

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.boolean
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Locale

/** The YouTube Kids home: its parser, against the saved responses and hand-made ones, and its request. */
class YouTubeKidsTest {

    private fun fixture(name: String): String =
        javaClass.getResourceAsStream("/youtube/$name.json")!!.bufferedReader().use { it.readText() }

    private fun parse(text: String) = YouTubeResponseParser.parseKidsHome(Json.parseToJsonElement(text))

    // --- Parser ---

    @Test
    fun `saved home lists its tabs and the videos of the one it opens on`() {
        val home = parse(fixture("kids_home"))!!
        assertEquals(listOf("Shows", "Music", "Learning", "Explore"), home.tabs.map { it.title })
        assertEquals("kgQCCAI%3D", home.tabs[0].params)
        assertEquals(0, home.selectedTab)
        assertEquals(listOf("8PGFpFo2fDI", "VaNIS4752Zk", "z12vsGF2sqA"), home.videos.map { it.videoId })
    }

    @Test
    fun `saved home keeps videos only and nothing that leads away from them`() {
        val home = parse(fixture("kids_home"))!!
        // The feed mixes in playlists; none of them, nor their first videos, become tiles.
        assertTrue(home.videos.none { it.videoId == "fZXbQZykIY4" })
        home.videos.forEach { video ->
            assertNull(video.channelId)
            assertTrue(video.channels.isEmpty())
            assertNull(video.playlistId)
            assertNull(video.notInterestedToken)
            assertNull(video.removeFromHistoryToken)
            assertTrue(video.title.isNotBlank())
            assertTrue(video.thumbnailUrl.startsWith("https://"))
        }
        // The byline still names who made it.
        assertTrue(home.videos.all { !it.channelName.isNullOrBlank() })
    }

    @Test
    fun `saved tab has its own videos`() {
        val tab = parse(fixture("kids_home_tab"))!!
        assertEquals(listOf("Music"), tab.tabs.map { it.title })
        assertEquals(0, tab.selectedTab)
        assertEquals(6, tab.videos.size)
        assertTrue(tab.videos.none { video -> parse(fixture("kids_home"))!!.videos.any { it.videoId == video.videoId } })
    }

    @Test
    fun `a response that isn't a kids home reads as null`() {
        assertNull(parse(fixture("search")))
        assertNull(parse("""{"contents":{}}"""))
    }

    @Test
    fun `a tab without a title or kids params isn't offered`() {
        val home = parse(
            """{"contents":{"kidsHomeScreenRenderer":{"anchors":[
              {"anchoredSectionRenderer":{"title":"Shows","navigationEndpoint":{"browseEndpoint":{"browseId":"FEkids_home","params":"a"}}}},
              {"anchoredSectionRenderer":{"navigationEndpoint":{"browseEndpoint":{"browseId":"FEkids_home","params":"b"}}}},
              {"anchoredSectionRenderer":{"title":"Elsewhere","navigationEndpoint":{"browseEndpoint":{"browseId":"UCx","params":"c"}}}},
              {"anchoredSectionRenderer":{"title":"Music","navigationEndpoint":{"browseEndpoint":{"browseId":"FEkids_home","params":"d"}},
                "content":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[
                  {"compactVideoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Song"}}}
                ]}}]}}}}
            ]}}}"""
        )!!
        assertEquals(listOf(YouTubeKidsTab("Shows", "a"), YouTubeKidsTab("Music", "d")), home.tabs)
        assertEquals(1, home.selectedTab)
        assertEquals(listOf("abcdefghijk"), home.videos.map { it.videoId })
    }

    // --- Request ---

    /** Answers every InnerTube call with [answer] and records what was sent; everything else fails. */
    private class Recorder(private val answer: String) : Interceptor {
        val requests = mutableListOf<Pair<Request, JsonObject>>()
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            if (!request.url.encodedPath.startsWith("/youtubei/")) {
                return response.code(404).message("Not found").body("".toResponseBody()).build()
            }
            val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            requests += request to Json.parseToJsonElement(body).jsonObject
            return response.code(200).message("OK").body(answer.toResponseBody("application/json".toMediaType())).build()
        }
    }

    /** A stored sign-in with a brand channel: none of it may reach the kids feed. */
    private val signedIn = object : YouTubeAuthStorage {
        override suspend fun read() = YouTubeStoredAuth(
            location = 1, accessToken = "parent-token", refreshToken = "refresh",
            accessTokenExpiresAt = Long.MAX_VALUE, clientId = null, clientSecret = null, pageId = "brand-page"
        )
        override suspend fun saveRefreshedToken(from: YouTubeStoredAuth, token: YouTubeToken, nowMs: Long) = Unit
        override suspend fun expireAccessToken(from: YouTubeStoredAuth) = Unit
        override suspend fun clearRevokedSignIn(from: YouTubeStoredAuth) = Unit
    }

    private fun client(recorder: Recorder) =
        YouTubeApiClient(com.fetch.tv.data.remote.http.OkHttpTransport(OkHttpClient.Builder().addInterceptor(recorder).build()), signedIn, locale = { Locale.GERMANY.toYouTubeLocale() })

    private val JsonElement.context get() = jsonObject["context"]!!.jsonObject

    @Test
    fun `the kids home is asked signed out, as the kids client, with restricted mode on`() = runBlocking {
        val recorder = Recorder(fixture("kids_home"))
        val home = client(recorder).loadKidsHome()
        assertEquals(3, home.videos.size)

        val (request, body) = recorder.requests.single()
        assertEquals("/youtubei/v1/browse", request.url.encodedPath)
        assertNull(request.header("Authorization"))
        assertNull(request.header("X-Goog-Pageid"))
        assertNull(request.header("X-YouTube-Client-Name"))
        assertEquals("https://www.youtube.com/tv/kids", request.header("Referer"))
        val clientContext = body.context["client"]!!.jsonObject
        assertEquals("TVHTML5_KIDS", clientContext["clientName"]!!.jsonPrimitive.content)
        assertEquals("3.20231113.03.00", clientContext["clientVersion"]!!.jsonPrimitive.content)
        // The device's language and country, like the rest of YouTube.
        assertEquals("de", clientContext["hl"]!!.jsonPrimitive.content)
        assertEquals("DE", clientContext["gl"]!!.jsonPrimitive.content)
        assertTrue(body.context["user"]!!.jsonObject["enableSafetyMode"]!!.jsonPrimitive.boolean)
        assertEquals("FEkids_home", body["browseId"]!!.jsonPrimitive.content)
        assertFalse("params" in body)
    }

    @Test
    fun `a kids tab is asked with its params, also signed out`() = runBlocking {
        val recorder = Recorder(fixture("kids_home_tab"))
        val videos = client(recorder).loadKidsTab("kgQCCAM%3D")
        assertEquals(6, videos.size)
        val (request, body) = recorder.requests.single()
        assertNull(request.header("Authorization"))
        assertEquals("FEkids_home", body["browseId"]!!.jsonPrimitive.content)
        assertEquals("kgQCCAM%3D", body["params"]!!.jsonPrimitive.content)
    }

    @Test
    fun `the regular TV feeds still go out signed in as the TV client`() = runBlocking {
        val recorder = Recorder(fixture("channel"))
        client(recorder).loadBrowse(YouTubeBrowseTarget("UCLA_DiR1FfKNvjuUpBHmylQ"))
        val (request, body) = recorder.requests.single()
        assertEquals("Bearer parent-token", request.header("Authorization"))
        assertEquals("https://www.youtube.com/tv", request.header("Referer"))
        assertEquals("TVHTML5", body.context["client"]!!.jsonObject["clientName"]!!.jsonPrimitive.content)
        assertFalse(body.context["user"]!!.jsonObject["enableSafetyMode"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `an unreadable or empty kids feed is unavailable, never another feed`() = runBlocking {
        for (answer in listOf(fixture("search"), """{"contents":{"kidsHomeScreenRenderer":{"anchors":[]}}}""")) {
            try {
                client(Recorder(answer)).loadKidsHome()
                fail("Expected unavailable for $answer")
            } catch (expected: YouTubeKidsUnavailableException) {
            }
            try {
                client(Recorder(answer)).loadKidsTab("x")
                fail("Expected unavailable for $answer")
            } catch (expected: YouTubeKidsUnavailableException) {
            }
        }
    }
}
