package com.fetch.tv.data.tmdb

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TmdbCertificationsTest {
    private val asked = mutableListOf<HttpRequest>()

    private fun client(key: String? = "k3y", answers: Map<String, HttpResponse>) = TmdbCertifications(
        HttpTransport { request ->
            asked += request
            answers.entries.firstOrNull { request.url.contains(it.key) }?.value ?: HttpResponse(404, "")
        },
        apiKey = { key }
    )

    @Test
    fun `a movie takes the preferred country's strictest rating`() = runTest {
        val tmdb = client(answers = mapOf(
            "find/tt1" to HttpResponse(200, """{"movie_results":[{"id":7}],"tv_results":[]}"""),
            "movie/7/release_dates" to HttpResponse(200, """{"results":[
                {"iso_3166_1":"FR","release_dates":[{"certification":"U"}]},
                {"iso_3166_1":"US","release_dates":[{"certification":""},{"certification":"PG"},{"certification":"PG-13"}]}]}""")
        ))
        assertEquals(Certification("PG-13", "US"), tmdb.certification("tt1", "movie"))
        assertTrue(asked.first().url.contains("external_source=imdb_id"))
        assertTrue(asked.first().url.contains("api_key=k3y"))
    }

    @Test
    fun `a show reads its content ratings by its show id`() = runTest {
        val tmdb = client(answers = mapOf(
            "find/tt2" to HttpResponse(200, """{"movie_results":[],"tv_results":[{"id":9}]}"""),
            "tv/9/content_ratings" to HttpResponse(200, """{"results":[{"iso_3166_1":"US","rating":"TV-Y"}]}""")
        ))
        assertEquals(Certification("TV-Y", "US"), tmdb.certification("tt2:1:3", "series"))
    }

    @Test
    fun `unknown titles and missing keys are null but failures throw`() = runTest {
        assertNull(client(answers = emptyMap()).certification("tt3", "movie"))
        assertNull(client(key = null, answers = emptyMap()).certification("tt3", "movie"))
        assertNull(client(answers = emptyMap()).certification("kitsu:4", "series"))
        assertEquals(0, asked.count { "kitsu" in it.url })
        assertFailsWith<TmdbException> {
            client(answers = mapOf("find/tt3" to HttpResponse(429, ""))).certification("tt3", "movie")
        }
    }

    @Test
    fun `a read access token goes in the header`() = runTest {
        val token = "eyJhbGciOi.eyJzdWIi.c2ln"
        client(key = token, answers = emptyMap()).certification("tt4", "movie")
        assertEquals("Bearer $token", asked.last().headers["Authorization"])
        assertTrue("api_key" !in asked.last().url)
    }
}
