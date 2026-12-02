package com.fetch.tv.data.simkl

import com.fetch.tv.core.tracking.TrackingExternalIds
import com.fetch.tv.core.tracking.TrackingMediaKind
import com.fetch.tv.core.tracking.TrackingMediaReference
import com.fetch.tv.core.tracking.TrackingRatingWriteOutcome
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimklRatingWriterTest {
    private val movie = TrackingMediaReference(
        kind = TrackingMediaKind.MOVIE,
        title = "The Matrix",
        year = 1999,
        ids = TrackingExternalIds(imdb = "tt0133093", tmdb = 603, simkl = 53536)
    )
    private val anime = TrackingMediaReference(
        kind = TrackingMediaKind.ANIME,
        title = "Cowboy Bebop",
        ids = TrackingExternalIds(mal = 1)
    )

    @Test
    fun `a rating body puts the title under movies with its score and time`() {
        val body = Json.parseToJsonElement(buildSimklRatingBody(movie, 8, 1_700_000_000_000L)).jsonObject

        assertNull(body["shows"])
        val item = body.getValue("movies").jsonArray.single().jsonObject
        assertEquals("8", item.getValue("rating").jsonPrimitive.content)
        assertEquals("2023-11-14T22:13:20Z", item.getValue("rated_at").jsonPrimitive.content)
        assertEquals("tt0133093", item.getValue("ids").jsonObject.getValue("imdb").jsonPrimitive.content)
        assertEquals("53536", item.getValue("ids").jsonObject.getValue("simkl").jsonPrimitive.content)
    }

    @Test
    fun `anime is rated under shows and a removal carries ids alone`() {
        val body = Json.parseToJsonElement(buildSimklRatingRemovalBody(anime)).jsonObject
        val item = body.getValue("shows").jsonArray.single().jsonObject

        assertNull(body["movies"])
        assertNull(item["rating"])
        assertNull(item["rated_at"])
        assertEquals("1", item.getValue("ids").jsonObject.getValue("mal").jsonPrimitive.content)
    }

    @Test
    fun `offline, rate limits and server errors are retried and other refusals are final`() {
        assertEquals(TrackingRatingWriteOutcome.RETRY_LATER, simklRatingFailureOutcome(null))
        assertEquals(TrackingRatingWriteOutcome.RETRY_LATER, simklRatingFailureOutcome(429))
        assertEquals(TrackingRatingWriteOutcome.RETRY_LATER, simklRatingFailureOutcome(502))
        assertEquals(TrackingRatingWriteOutcome.REJECTED, simklRatingFailureOutcome(400))
        assertEquals(TrackingRatingWriteOutcome.REJECTED, simklRatingFailureOutcome(404))
    }

    @Test
    fun `posts to sync ratings and its remove endpoint, and the written rating wins over the library`() = runTest {
        val engine = RecordingEngine()
        var activeProfile = 2
        val writer = SimklRatingWriter(
            client = SimklApiClient(
                engine = engine,
                configuration = SimklApiConfiguration("client-id", "fetch", "1.0"),
                authorization = { testSimklAuthorization() },
                onUnauthorized = {},
                sleep = {},
                retryJitterMs = { 0L }
            ),
            activeProfileId = { activeProfile },
            libraryRating = { 6 },
            clock = { 1_700_000_000_000L }
        )

        assertEquals(6, writer.currentRating(2, movie))
        assertEquals(TrackingRatingWriteOutcome.SAVED, writer.setRating(2, movie, 9))
        assertEquals(9, writer.currentRating(2, movie))
        assertEquals(TrackingRatingWriteOutcome.SAVED, writer.setRating(2, movie, null))
        assertNull(writer.currentRating(2, movie))

        assertEquals(listOf("/sync/ratings", "/sync/ratings/remove"), engine.paths)
        val rated = Json.parseToJsonElement(engine.bodies.first()).jsonObject
        assertEquals("9", rated.getValue("movies").jsonArray.single().jsonObject.getValue("rating").jsonPrimitive.content)

        // Another profile's rating waits: Simkl requests go out with the active account.
        activeProfile = 3
        assertEquals(TrackingRatingWriteOutcome.RETRY_LATER, writer.setRating(2, movie, 7))
        assertEquals(2, engine.paths.size)
        assertTrue(engine.bodies.all { (Json.parseToJsonElement(it) as JsonObject).isNotEmpty() })
    }

    private class RecordingEngine : SimklHttpEngine {
        val paths = mutableListOf<String>()
        val bodies = mutableListOf<String>()

        override suspend fun execute(
            method: String,
            url: String,
            headers: Map<String, String>,
            body: String
        ): SimklRawHttpResponse {
            paths += java.net.URI(url).path
            bodies += body
            return SimklRawHttpResponse(201, """{"added":{"movies":1}}""")
        }
    }
}
