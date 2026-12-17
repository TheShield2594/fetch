package com.fetch.tv.data.tmdb

import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Because you watched" as the Android TV's `BecauseYouWatchedRepository` builds it. */
class TmdbBecauseYouWatchedTest {
    private val asked = mutableListOf<String>()

    /** Answers by path (what comes before the query), so `movie/10` never answers `movie/10/credits`. */
    private fun service(answers: Map<String, String>, key: String? = "k3y") = TmdbBecauseYouWatched(
        HttpTransport { request ->
            val path = request.url.removePrefix(TmdbCertifications.DEFAULT_BASE_URL + "/").substringBefore('?')
            asked += path
            answers[path]?.let { HttpResponse(200, it) } ?: HttpResponse(404, "")
        },
        apiKey = { key }
    )

    private fun person(id: Int, name: String) = SuggestionPerson(id, name)

    private fun credits(cast: String = "[]", crew: String = "[]") = """{"cast":$cast,"crew":$crew}"""

    private fun movie(id: Int, title: String, date: String = "2020-01-01") =
        """{"id":$id,"title":"$title","media_type":"movie","poster_path":"/p$id.jpg","release_date":"$date"}"""

    @Test
    fun `a shared director wins over a shared writer and lead`() {
        val seed = SuggestionCredits(listOf(person(1, "Nolan")), listOf(person(2, "Jonah")), listOf(person(3, "Bale")))
        val candidate = SuggestionCredits(listOf(person(1, "Nolan")), listOf(person(2, "Jonah")), listOf(person(3, "Bale")))
        assertEquals(SuggestionReason.SameDirector("Nolan"), TmdbBecauseYouWatched.reason(seed, candidate, isSeries = false))
        assertEquals(SuggestionReason.SameCreator("Nolan"), TmdbBecauseYouWatched.reason(seed, candidate, isSeries = true))
    }

    @Test
    fun `a writer counts next - then a lead billed high on both`() {
        val seed = SuggestionCredits(emptyList(), listOf(person(2, "Jonah")), listOf(person(3, "Bale")))
        assertEquals(
            SuggestionReason.SameWriter("Jonah"),
            TmdbBecauseYouWatched.reason(seed, SuggestionCredits(emptyList(), listOf(person(2, "Jonah")), emptyList()), false)
        )
        assertEquals(
            SuggestionReason.SameLeadCast("Bale"),
            TmdbBecauseYouWatched.reason(seed, SuggestionCredits(emptyList(), emptyList(), listOf(person(3, "Bale"))), false)
        )
    }

    @Test
    fun `an actor low on either billing is no reason - nor is sharing nothing`() {
        val extras = (10..13).map { person(it, "Extra $it") }
        val seedFourth = SuggestionCredits(emptyList(), emptyList(), extras.take(3) + person(3, "Bale"))
        val candidateFirst = SuggestionCredits(emptyList(), emptyList(), listOf(person(3, "Bale")))
        assertNull(TmdbBecauseYouWatched.reason(seedFourth, candidateFirst, false))

        val seedFirst = SuggestionCredits(emptyList(), emptyList(), listOf(person(3, "Bale")))
        val candidateSixth = SuggestionCredits(emptyList(), emptyList(), (20..24).map { person(it, "Other $it") } + person(3, "Bale"))
        assertNull(TmdbBecauseYouWatched.reason(seedFirst, candidateSixth, false))

        assertNull(TmdbBecauseYouWatched.reason(seedFirst, SuggestionCredits(emptyList(), emptyList(), emptyList()), false))
    }

    @Test
    fun `released collection titles come first - then recommendations TMDB's credits back`() = runTest {
        val nolan = """[{"id":1,"name":"Nolan","job":"Director"}]"""
        val answers = mapOf(
            "movie/10" to """{"belongs_to_collection":{"id":500}}""",
            "movie/10/credits" to credits(crew = nolan),
            "collection/500" to """{"name":"The Dark Knight Collection","parts":[
                ${movie(10, "The Dark Knight", "2008-07-18")},
                ${movie(12, "The Dark Knight Rises", "2012-07-20")},
                ${movie(11, "Batman Begins", "2005-06-15")},
                ${movie(13, "Not Out Yet", "2099-01-01")}]}""",
            "movie/10/recommendations" to """{"results":[
                ${movie(12, "The Dark Knight Rises")},
                ${movie(20, "Inception")},
                ${movie(21, "Unrelated")},
                {"id":22,"name":"A Show","media_type":"tv"},
                ${movie(23, "Credits Missing")}]}""",
            "movie/20/credits" to credits(crew = nolan),
            "movie/21/credits" to credits()
        )
        val result = service(answers).suggestions(10, "movie", "en-US", today = "2026-12-17")!!
        assertEquals(listOf(11, 12, 20), result.items.map { it.id })
        assertEquals(SuggestionReason.SameCollection("The Dark Knight Collection"), result.items[0].reason)
        assertEquals(SuggestionReason.SameDirector("Nolan"), result.items[2].reason)
        assertEquals(TmdbPeople.IMAGE_BASE + "w500/p11.jpg", result.items[0].poster)
        assertEquals(2005, result.items[0].year)
        assertFalse(result.complete, "a candidate's credits didn't answer, so the row is not kept")
        assertTrue("tv/22/credits" !in asked && "movie/22/credits" !in asked, "a show is no candidate for a film")
    }

    @Test
    fun `a show's creators come from its details and fewer than three titles is no row`() = runTest {
        val answers = mapOf(
            "tv/7" to """{"created_by":[{"id":5,"name":"Gilligan"}]}""",
            "tv/7/credits" to credits(),
            "tv/7/recommendations" to """{"results":[{"id":8,"name":"Better Call Saul","media_type":"tv","first_air_date":"2015-02-08"}]}""",
            "tv/8" to """{"created_by":[{"id":5,"name":"Gilligan"}]}""",
            "tv/8/credits" to credits()
        )
        val result = service(answers).suggestions(7, "series", "en-US", today = "2026-12-17")!!
        assertTrue(result.items.isEmpty())
        assertTrue(result.complete)
    }

    @Test
    fun `the card after a title keeps a single suggestion that Home's row would drop`() = runTest {
        val answers = mapOf(
            "tv/7" to """{"created_by":[{"id":5,"name":"Gilligan"}]}""",
            "tv/7/credits" to credits(),
            "tv/7/recommendations" to """{"results":[{"id":8,"name":"Better Call Saul","media_type":"tv","first_air_date":"2015-02-08"}]}""",
            "tv/8" to """{"created_by":[{"id":5,"name":"Gilligan"}]}""",
            "tv/8/credits" to credits()
        )
        val result = service(answers).suggestions(7, "series", "en-US", today = "2026-12-17", minItems = 1)!!
        assertEquals(listOf(8), result.items.map { it.id })
        assertTrue(result.complete)
    }

    @Test
    fun `no key - no lookups - and the website's settings gate it`() = runTest {
        assertNull(service(emptyMap(), key = " ").suggestions(10, "movie", "en-US", "2026-12-17"))
        assertTrue(asked.isEmpty())

        fun setting(value: Boolean) = JsonObject(mapOf("type" to JsonPrimitive("boolean"), "value" to JsonPrimitive(value)))
        fun settings(vararg pairs: Pair<String, JsonObject>) =
            JsonObject(mapOf("features" to JsonObject(mapOf(SyncedTmdbTrailers.FEATURE to JsonObject(mapOf(*pairs))))))
        assertFalse(SyncedTmdbSuggestions.of(settings()).enabled)
        assertTrue(SyncedTmdbSuggestions.of(settings("tmdb_enabled" to setting(true))).enabled)
        assertFalse(SyncedTmdbSuggestions.of(settings("tmdb_enabled" to setting(true), "tmdb_use_more_like_this" to setting(false))).enabled)
        assertIs<SyncedTmdbSuggestions>(SyncedTmdbSuggestions.of(JsonObject(emptyMap())))
    }
}
