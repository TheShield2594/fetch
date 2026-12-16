package com.fetch.tv.data.repository

import com.fetch.tv.core.tracking.TrackingEpisode
import com.fetch.tv.core.tracking.TrackingExternalIds
import com.fetch.tv.core.tracking.TrackingMediaKind
import com.fetch.tv.core.tracking.TrackingMediaReference
import com.fetch.tv.core.tracking.TrackingRatingWriteOutcome
import com.fetch.tv.data.remote.api.TraktApi
import com.fetch.tv.data.remote.dto.trakt.TraktIdsDto
import com.fetch.tv.data.remote.dto.trakt.TraktListItemsMutationResponseDto
import com.fetch.tv.data.remote.dto.trakt.TraktListMutationCountDto
import com.fetch.tv.data.remote.dto.trakt.TraktListMutationNotFoundDto
import com.fetch.tv.data.remote.dto.trakt.TraktMovieDto
import com.fetch.tv.data.remote.dto.trakt.TraktRatedItemDto
import com.fetch.tv.data.remote.dto.trakt.TraktRatingsRequestDto
import com.fetch.tv.data.remote.dto.trakt.traktJson
import com.fetch.tv.data.remote.dto.trakt.TraktShowDto
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import retrofit2.Response

class TraktRatingWriterTest {
    private val movie = TrackingMediaReference(
        kind = TrackingMediaKind.MOVIE,
        title = "The Matrix",
        year = 1999,
        ids = TrackingExternalIds(imdb = "tt0133093", tmdb = 603, trakt = 481)
    )
    private val show = TrackingMediaReference(
        kind = TrackingMediaKind.SHOW,
        title = "Breaking Bad",
        year = 2008,
        ids = TrackingExternalIds(imdb = "tt0903747", tmdb = 1396, tvdb = "81189"),
        episode = TrackingEpisode(season = 1, number = 1)
    )

    @Test
    fun `a movie rating goes under movies with its ids, score and time`() {
        val body = buildTraktRatingsBody(movie, rating = 9, ratedAt = "2026-12-02T10:00:00Z")!!

        assertNull(body.shows)
        val item = body.movies!!.single()
        assertEquals(9, item.rating)
        assertEquals("2026-12-02T10:00:00Z", item.ratedAt)
        assertEquals(TraktIdsDto(trakt = 481, imdb = "tt0133093", tmdb = 603), item.ids)
        assertEquals("The Matrix", item.title)
        assertEquals(1999, item.year)
    }

    @Test
    fun `a show rating goes under shows and the JSON is what Trakt documents`() {
        val body = buildTraktRatingsBody(show, rating = 10, ratedAt = "2026-12-02T10:00:00Z")!!
        // As Retrofit writes it (traktConverterFactory).
        val json = traktJson.encodeToString(TraktRatingsRequestDto.serializer(), body)

        assertEquals(
            """{"shows":[{"title":"Breaking Bad","year":2008,"ids":{"imdb":"tt0903747","tmdb":1396,"tvdb":81189},""" +
                """"rating":10,"rated_at":"2026-12-02T10:00:00Z"}]}""",
            json
        )
    }

    @Test
    fun `a removal carries the ids and no rating or time`() {
        val item = buildTraktRatingsBody(movie, rating = null, ratedAt = "2026-12-02T10:00:00Z")!!.movies!!.single()
        assertNull(item.rating)
        assertNull(item.ratedAt)
        assertEquals("tt0133093", item.ids.imdb)
    }

    @Test
    fun `a title with no id Trakt knows has no body`() {
        assertNull(buildTraktRatingsBody(movie.copy(ids = TrackingExternalIds(mal = 1)), 7, null))
    }

    @Test
    fun `outcomes follow what Trakt answered`() {
        assertEquals(TrackingRatingWriteOutcome.RETRY_LATER, traktRatingOutcome(null, removing = false))
        assertEquals(TrackingRatingWriteOutcome.RETRY_LATER, traktRatingOutcome(error(503), removing = false))
        assertEquals(TrackingRatingWriteOutcome.RETRY_LATER, traktRatingOutcome(error(429), removing = false))
        assertEquals(TrackingRatingWriteOutcome.REJECTED, traktRatingOutcome(error(422), removing = false))
        assertEquals(
            TrackingRatingWriteOutcome.SAVED,
            traktRatingOutcome(Response.success(TraktListItemsMutationResponseDto(added = TraktListMutationCountDto(movies = 1))), removing = false)
        )
        assertEquals(
            TrackingRatingWriteOutcome.REJECTED,
            traktRatingOutcome(
                Response.success(
                    TraktListItemsMutationResponseDto(
                        added = TraktListMutationCountDto(movies = 0),
                        notFound = TraktListMutationNotFoundDto(movies = listOf(TraktMovieDto(title = "?")))
                    )
                ),
                removing = false
            )
        )
        assertEquals(
            TrackingRatingWriteOutcome.SAVED,
            traktRatingOutcome(Response.success(TraktListItemsMutationResponseDto(deleted = TraktListMutationCountDto(shows = 1))), removing = true)
        )
    }

    @Test
    fun `rates with the profile's token, removes through sync ratings remove, and reads the current rating`() = runTest {
        val api = mockk<TraktApi>()
        val sent = slot<TraktRatingsRequestDto>()
        coEvery { api.addRatings(any(), capture(sent)) } returns
            Response.success(TraktListItemsMutationResponseDto(added = TraktListMutationCountDto(shows = 1)))
        coEvery { api.removeRatings(any(), any()) } returns
            Response.success(TraktListItemsMutationResponseDto(deleted = TraktListMutationCountDto(shows = 1)))
        coEvery { api.getRatings(any(), "shows") } returns Response.success(
            listOf(
                TraktRatedItemDto(rating = 8, show = TraktShowDto(ids = TraktIdsDto(tvdb = 81189))),
                TraktRatedItemDto(rating = 3, show = TraktShowDto(ids = TraktIdsDto(imdb = "tt0000001")))
            )
        )
        val profiles = mutableListOf<Int>()
        val writer = TraktRatingWriter(
            api,
            object : TraktAuthorizedCaller {
                override suspend fun <T> call(profileId: Int, block: suspend (String) -> Response<T>): Response<T>? {
                    profiles += profileId
                    return block("Bearer token-$profileId")
                }
            },
            clock = { 1_764_669_600_000L }
        )

        assertEquals(8, writer.currentRating(2, show))
        assertEquals(TrackingRatingWriteOutcome.SAVED, writer.setRating(2, show, 10))
        // An episode reference rates its show.
        assertEquals(81189, sent.captured.shows!!.single().ids.tvdb)
        assertEquals(10, writer.currentRating(2, show))
        assertEquals(TrackingRatingWriteOutcome.SAVED, writer.setRating(2, show, null))
        assertNull(writer.currentRating(2, show))

        coVerify(exactly = 1) { api.getRatings("Bearer token-2", "shows") }
        coVerify(exactly = 1) { api.removeRatings("Bearer token-2", any()) }
        assertEquals(setOf(2), profiles.toSet())
    }

    private fun error(code: Int): Response<TraktListItemsMutationResponseDto> =
        Response.error(code, "{}".toResponseBody(null))
}
