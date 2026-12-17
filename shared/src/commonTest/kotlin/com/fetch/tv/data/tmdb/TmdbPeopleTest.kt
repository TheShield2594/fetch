package com.fetch.tv.data.tmdb

import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class TmdbPeopleTest {
    private val asked = mutableListOf<String>()

    private fun people(key: String? = "k3y", answers: Map<String, String>) = TmdbPeople(
        HttpTransport { request ->
            asked += request.url
            answers.entries.firstOrNull { request.url.contains(it.key) }?.let { HttpResponse(200, it.value) } ?: HttpResponse(404, "")
        },
        apiKey = { key }
    )

    @Test
    fun `a person's page has their acting credits once each - most popular first - without talk shows`() = runTest {
        val tmdb = people(answers = mapOf(
            "person/5/combined_credits" to """{"cast":[
                {"id":1,"media_type":"movie","title":"Small","popularity":1.0,"release_date":"1999-05-01","character":"Ann","poster_path":"/a.jpg"},
                {"id":2,"media_type":"tv","name":"Big","popularity":9.0,"first_air_date":"2010-01-01","character":"Bea"},
                {"id":2,"media_type":"tv","name":"Big","popularity":9.0,"character":"Bea again"},
                {"id":3,"media_type":"tv","name":"Late Night","popularity":50.0,"genre_ids":[10767]}],
                "crew":[{"id":4,"media_type":"movie","title":"Directed","popularity":99.0,"job":"Director"}]}""",
            "person/5" to """{"name":"Ann Actor","biography":" Born somewhere. ","profile_path":"/p.jpg","birthday":"1970-01-02","known_for_department":"Acting"}"""
        ))
        val person = tmdb.person(5, "fr")!!
        assertEquals("Ann Actor", person.name)
        assertEquals("Born somewhere.", person.biography)
        assertEquals("https://image.tmdb.org/t/p/h632/p.jpg", person.photo)
        assertEquals(listOf(2 to "series", 1 to "movie"), person.credits.map { it.id to it.type })
        assertEquals(listOf(2010, 1999), person.credits.map { it.year })
        assertEquals("https://image.tmdb.org/t/p/w342/a.jpg", person.credits[1].poster)
        assertEquals("Ann", person.credits[1].role)
        assertEquals(true, asked.all { "language=fr" in it })
    }

    @Test
    fun `a director's page has their crew work`() = runTest {
        val tmdb = people(answers = mapOf(
            "person/6/combined_credits" to """{"cast":[{"id":1,"media_type":"movie","title":"Cameo"}],"crew":[{"id":4,"media_type":"movie","title":"Directed","job":"Director"}]}""",
            "person/6" to """{"name":"Dee Rector","known_for_department":"Directing"}"""
        ))
        assertEquals(listOf("Directed"), tmdb.person(6)!!.credits.map { it.title })
    }

    @Test
    fun `movies and TV each fall back to crew work on their own`() = runTest {
        val tmdb = people(answers = mapOf(
            "person/7/combined_credits" to """{"cast":[{"id":1,"media_type":"movie","title":"Acted","popularity":2.0}],
                "crew":[{"id":5,"media_type":"tv","name":"Produced","popularity":1.0,"job":"Producer"},
                {"id":6,"media_type":"movie","title":"Wrote","popularity":3.0,"job":"Writer"}]}""",
            "person/7" to """{"name":"Ann Actor","known_for_department":"Acting"}"""
        ))
        assertEquals(listOf("Acted", "Produced"), tmdb.person(7)!!.credits.map { it.title })
    }

    @Test
    fun `a person is found by name - and a credit's IMDb id is looked up`() = runTest {
        val tmdb = people(answers = mapOf(
            "search/person" to """{"results":[{"id":42},{"id":7}]}""",
            "tv/9/external_ids" to """{"imdb_id":"tt0009"}""",
            "movie/8/external_ids" to """{"imdb_id":null}""",
            "find/tt0003" to """{"movie_results":[{"id":3}],"tv_results":[{"id":30}]}"""
        ))
        assertEquals(30, tmdb.tmdbId("tt0003", "series"))
        assertEquals(3, tmdb.tmdbId("tt0003", "movie"))
        asked.clear()
        assertEquals(42, tmdb.find("Ann Actor"))
        assertEquals("query=Ann%20Actor", asked.single().substringAfter('?').substringBefore('&'))
        assertEquals("tt0009", tmdb.imdbId(9, "series"))
        assertNull(tmdb.imdbId(8, "movie"))
        assertNull(tmdb.person(404))
    }

    @Test
    fun `without a key it says so`() = runTest {
        val tmdb = people(key = " ", answers = emptyMap())
        assertEquals(TmdbPeople.NO_KEY, assertFailsWith<TmdbException> { tmdb.person(1) }.message)
        assertEquals(emptyList<String>(), asked)
    }
}
