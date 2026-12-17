package com.fetch.tv.kit

import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.MetaCastMember
import com.fetch.tv.domain.model.PosterShape
import kotlin.test.Test
import kotlin.test.assertEquals

class CastTest {

    private fun meta(director: List<String>, cast: List<String>, members: List<MetaCastMember>) = Meta(
        id = "tt1",
        type = ContentType.MOVIE,
        name = "One",
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList(),
        runtime = null,
        director = director,
        cast = cast,
        castMembers = members,
        videos = emptyList(),
        country = null,
        awards = null,
        language = null,
        links = emptyList()
    )

    @Test
    fun `a detailed director is listed once as crew - with the cast names the details lack`() {
        val summaries = meta(
            director = listOf("Dee Rector"),
            cast = listOf("Actor A"),
            members = listOf(MetaCastMember("Dee Rector", character = "Director", photo = "https://img/d.jpg", tmdbId = 9))
        ).castSummaries()
        assertEquals(listOf("Dee Rector" to "Director", "Actor A" to null), summaries.map { it.name to it.job })
        assertEquals(9, summaries.first().tmdbId)
        assertEquals("https://img/d.jpg", summaries.first().photo)
    }

    @Test
    fun `detailed actors keep their characters and photos - names already there aren't repeated`() {
        val summaries = meta(
            director = emptyList(),
            cast = listOf("Actor A", "Actor B"),
            members = listOf(MetaCastMember("Actor A", character = "Ann", photo = "https://img/a.jpg", tmdbId = 3))
        ).castSummaries()
        assertEquals(listOf("Actor A", "Actor B"), summaries.map { it.name })
        assertEquals("Ann", summaries.first().character)
        assertEquals(3, summaries.first().tmdbId)
    }
}
