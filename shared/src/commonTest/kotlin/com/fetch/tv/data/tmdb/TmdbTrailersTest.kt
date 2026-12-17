package com.fetch.tv.data.tmdb

import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TMDB's trailers as the Android TV's `TrailerService` picks them (its ranking test's cases). */
class TmdbTrailersTest {
    private val asked = mutableListOf<String>()

    private fun trailers(key: String? = "k3y", answers: Map<String, String>) = TmdbTrailers(
        HttpTransport { request ->
            asked += request.url
            answers.entries.firstOrNull { request.url.contains(it.key) }?.let { HttpResponse(200, it.value) } ?: HttpResponse(404, "")
        },
        apiKey = { key }
    )

    private fun video(key: String, type: String = "Trailer", language: String = "en", size: Int = 1080, official: Boolean = true, site: String = "YouTube") =
        TmdbVideo(language = language, key = key, site = site, size = size, type = type, official = official)

    @Test
    fun `trailers come before teasers whatever their size`() {
        val ranked = TmdbTrailers.rank(listOf(video("teaser", type = "Teaser", size = 2160), video("trailer", size = 480)))
        assertEquals(listOf("trailer", "teaser"), ranked.map { it.key })
    }

    @Test
    fun `the language asked for comes first - then English - then the rest`() {
        val videos = listOf(video("de", language = "de", size = 2160), video("en", size = 1080), video("fr", language = "fr", size = 720))
        assertEquals(listOf("fr", "en", "de"), TmdbTrailers.rank(videos, "fr-FR").map { it.key })
        assertEquals(listOf("en", "de", "fr"), TmdbTrailers.rank(videos).map { it.key })
    }

    @Test
    fun `official - larger and newer uploads win among equals - other sites and kinds are left out`() {
        val videos = listOf(
            video("fan", official = false, size = 2160),
            video("small", size = 720),
            video("old", size = 1080).copy(publishedAt = "2020-01-01T00:00:00.000Z"),
            video("new", size = 1080).copy(publishedAt = "2023-01-01T00:00:00.000Z"),
            video("new", size = 1080),
            video("vimeo", site = "Vimeo"),
            video("clip", type = "Clip"),
            video("", size = 4000)
        )
        assertEquals(listOf("new", "old", "small", "fan"), TmdbTrailers.rank(videos).map { it.key })
    }

    @Test
    fun `languages are put as TMDB takes them`() {
        assertEquals("en-US", TmdbTrailers.normalizeLanguage(null))
        assertEquals("en-US", TmdbTrailers.normalizeLanguage(" EN "))
        assertEquals("pt-BR", TmdbTrailers.normalizeLanguage("pt_br"))
        assertEquals("es-MX", TmdbTrailers.normalizeLanguage("es-419"))
        assertEquals("fr", TmdbTrailers.normalizeLanguage("FR"))
    }

    @Test
    fun `a title's trailers are asked for in the profile's language - and in US English when it has none`() = runTest {
        val tmdb = trailers(answers = mapOf(
            "movie/5/videos?language=de-DE" to """{"results":[]}""",
            "movie/5/videos?language=en-US" to """{"results":[
                {"iso_639_1":"en","key":"a","site":"YouTube","type":"Trailer","official":true,"size":1080},
                {"iso_639_1":"en","key":"b","site":"YouTube","type":"Teaser","official":true,"size":1080},
                {"iso_639_1":"en","key":"c","site":"YouTube","type":"Trailer","official":false,"size":1080},
                {"iso_639_1":"en","key":"d","site":"YouTube","type":"Trailer","official":false,"size":480}]}"""
        ))
        assertEquals(listOf("a", "c", "d"), tmdb.youTubeIds(5, "movie", "de-DE"))
        assertEquals(2, asked.size)

        asked.clear()
        val show = trailers(answers = mapOf("tv/9/videos" to """{"results":[{"iso_639_1":"en","key":"s","site":"YouTube","type":"Trailer"}]}"""))
        assertEquals(listOf("s"), show.youTubeIds(9, "series", "en"))
        assertEquals(1, asked.size)
        assertTrue("tv/9/videos?language=en-US" in asked.single())
    }

    @Test
    fun `nothing is asked without a key`() = runTest {
        assertEquals(emptyList(), trailers(key = " ", answers = emptyMap()).youTubeIds(5, "movie", "en"))
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `the profile's synced TMDB settings say whether - and in which language`() {
        fun settings(json: String) = Json.parseToJsonElement(json).jsonObject
        assertEquals(SyncedTmdbTrailers(true, "en"), SyncedTmdbTrailers.of(settings("{}")))
        assertEquals(
            SyncedTmdbTrailers(false, "fr-FR"),
            SyncedTmdbTrailers.of(settings("""{"features":{"tmdb_settings":{"tmdb_use_trailers":{"value":false},"tmdb_language":{"value":"fr-FR"}}}}"""))
        )
    }
}
