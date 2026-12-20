package com.fetch.tv.data.tmdb

import com.fetch.tv.core.sync.SyncedTmdbSettings
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.TmdbSettings
import com.fetch.tv.domain.model.Video
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class TmdbMetadataTest {
    private val asked = mutableListOf<String>()

    private fun tmdb(answers: Map<String, String>) = TmdbMetadata(
        HttpTransport { request ->
            asked += request.url
            answers.entries.firstOrNull { request.url.contains(it.key) }?.let { HttpResponse(200, it.value) } ?: HttpResponse(404, "")
        },
        apiKey = { "k3y" }
    )

    @Test
    fun `a show's details come with its creators cast networks and the logo in its language`() = runTest {
        val client = tmdb(mapOf(
            "find/tt1" to """{"tv_results":[{"id":42}]}""",
            "tv/42?" to """{"id":42,"name":"Le Show","overview":"Plot","genres":[{"name":"Drama"}],"first_air_date":"2019-03-01",
                "last_air_date":"2021-05-01","status":"Ended","episode_run_time":[0,48],"vote_average":7.84,"origin_country":["FR"],"original_language":"fr",
                "networks":[{"id":7,"name":"Canal+","logo_path":"/n.png"}],"created_by":[{"id":3,"name":"Cree Ator"}],
                "aggregate_credits":{"cast":[{"id":9,"name":"Bea","order":1,"roles":[{"character":"Herself"}]},{"id":8,"name":"Al","order":0,"roles":[]}],
                "crew":[{"id":5,"name":"Dee","jobs":[{"job":"Director"}]},{"id":6,"name":"Pro","jobs":[{"job":"Producer"},{"job":"Director"}]}]},
                "images":{"logos":[{"file_path":"/en.png","iso_639_1":"en"},{"file_path":"/fr.png","iso_639_1":"fr"}],"backdrops":[{"file_path":"/text.jpg","iso_639_1":"fr"},{"file_path":"/clean.jpg"}]},
                "external_ids":{"imdb_id":"tt1"}}"""
        ))
        val id = client.tmdbId("tt1:1:2", isSeries = true)!!
        val title = client.title(id, isSeries = true, language = "fr-fr")!!
        assertEquals("Le Show", title.title)
        assertEquals("2019–2021", title.releaseInfo)
        assertEquals(48, title.runtimeMinutes)
        assertEquals(7.84, title.rating)
        assertEquals("https://image.tmdb.org/t/p/w500/fr.png", title.logo)
        assertEquals("https://image.tmdb.org/t/p/w1280/clean.jpg", title.backdrop)
        assertEquals(listOf("Al", "Bea"), title.cast.map { it.name })
        assertEquals(listOf("Cree Ator" to "Writer"), title.writers.map { it.name to it.character })
        // Directing as a second job still counts.
        assertEquals(listOf("Dee", "Pro"), title.directors.map { it.name })
        assertEquals(listOf("Canal+"), title.networks.map { it.name })
        assertEquals("tt1", title.imdbId)
        assertEquals(true, asked.any { "language=fr-FR" in it })
        // Kept for the session.
        client.title(id, isSeries = true, language = "fr-FR")
        assertEquals(2, asked.size)
    }

    @Test
    fun `an IMDb id TMDB knows only as the other kind of title has no TMDB id`() = runTest {
        val client = tmdb(mapOf("find/tt2" to """{"movie_results":[{"id":42}],"tv_results":[]}"""))
        assertEquals(null, client.tmdbId("tt2", isSeries = true))
        assertEquals(42, client.tmdbId("tt2", isSeries = false))
    }

    @Test
    fun `a collection lists its films in release order unreleased ones last`() = runTest {
        val client = tmdb(mapOf(
            "collection/10" to """{"name":"Saga","parts":[{"id":3,"title":"Three"},{"id":2,"title":"Two","release_date":"2002-01-01"},
                {"id":1,"title":"One","release_date":"2001-01-01","poster_path":"/1.jpg"}]}"""
        ))
        val collection = client.collection(10, "en")!!
        assertEquals("Saga", collection.name)
        assertEquals(listOf("One", "Two", "Three"), collection.parts.map { it.title })
        assertEquals("https://image.tmdb.org/t/p/w342/1.jpg", collection.parts[0].poster)
        assertNull(client.collection(11, "en"))
    }

    private val meta = Meta(
        id = "tt1", type = ContentType.SERIES, name = "Addon Name", poster = "addon-poster", posterShape = PosterShape.POSTER,
        background = "addon-bg", logo = null, description = "Addon plot", releaseInfo = "2019", imdbRating = null,
        genres = listOf("Addon genre"), runtime = null, director = emptyList(), cast = listOf("Addon Actor"),
        videos = listOf(
            Video("tt1:1:1", "Episode 1", "2019-03-01", "addon-still", season = 1, episode = 1, overview = null),
            Video("tt1:1:2", "Episode 2", null, null, season = 1, episode = 2, overview = "Addon ep plot")
        ),
        country = null, awards = null, language = null, links = emptyList()
    )

    private val title = TmdbTitle(
        tmdbId = 42, isSeries = true, title = "TMDB Name", overview = "TMDB plot", genres = listOf("Drama"), poster = "tmdb-poster",
        backdrop = "tmdb-bg", logo = "tmdb-logo", releaseInfo = "2019–", releaseDate = "2019-03-01", status = "Returning Series",
        runtimeMinutes = 48, countries = listOf("FR"), language = "fr",
        cast = listOf(com.fetch.tv.domain.model.MetaCastMember("Bea", "Herself", null, 9)),
        directors = emptyList(), writers = emptyList(),
        companies = emptyList(), networks = listOf(com.fetch.tv.domain.model.MetaCompany("Canal+")),
        collectionId = null, imdbId = "tt1"
    )

    private val episodes = mapOf((1 to 1) to TmdbEpisode(1, 1, "Pilot", "It begins", "tmdb-still", "2019-02-28", 50))

    @Test
    fun `each switch adds its own part of TMDB's details to a title page`() {
        val all = TmdbEnrichment.detail(meta, title, episodes, TmdbSettings(enabled = true))
        assertEquals("TMDB Name", all.name)
        assertEquals("tmdb-bg", all.background)
        assertEquals("tmdb-logo", all.logo)
        assertEquals("48 min", all.runtime)
        assertEquals(listOf("Bea"), all.cast)
        assertEquals(listOf("Canal+"), all.networks.map { it.name })
        assertEquals("Pilot", all.videos[0].title)
        assertEquals("tmdb-still", all.videos[0].thumbnail)
        // The addon's release date decides what has aired.
        assertEquals("2019-03-01", all.videos[0].released)
        assertEquals("Episode 2", all.videos[1].title)

        val none = TmdbSettings(
            enabled = true, useArtwork = false, useBasicInfo = false, useDetails = false, useCredits = false,
            useProductions = false, useNetworks = false, useEpisodes = false
        )
        // Only the IMDb id TMDB knows is filled in.
        assertEquals(meta.copy(imdbId = "tt1"), TmdbEnrichment.detail(meta, title, episodes, none))
        val artOnly = TmdbEnrichment.detail(meta, title, episodes, none.copy(useArtwork = true))
        assertEquals("Addon Name", artOnly.name)
        assertEquals("tmdb-bg", artOnly.background)
        assertSame(meta, TmdbEnrichment.detail(meta, title, episodes, TmdbSettings(enabled = false)))
    }

    @Test
    fun `Home and Continue Watching take TMDB's details only with their own switch`() {
        val on = TmdbSettings(enabled = true, modernHomeEnabled = true)
        assertEquals("TMDB Name", TmdbEnrichment.home(meta, title, on).name)
        assertSame(meta, TmdbEnrichment.home(meta, title, on.copy(modernHomeEnabled = false)))

        val art = TmdbEnrichment.continueWatching(title, episodes[1 to 1], on)!!
        assertEquals("tmdb-poster", art.poster)
        assertEquals("Pilot", art.episodeTitle)
        assertNull(TmdbEnrichment.continueWatching(title, null, on.copy(enrichContinueWatching = false)))
        assertNull(TmdbEnrichment.continueWatching(title, episodes[1 to 1], on.copy(useEpisodes = false))!!.thumbnail)
    }

    @Test
    fun `the synced TMDB settings read as the Android TV stores them`() {
        val settings = Json.parseToJsonElement(
            """{"features":{"tmdb_settings":{"tmdb_enabled":{"type":"boolean","value":true},
                "tmdb_use_credits":{"type":"boolean","value":false},"tmdb_language":{"type":"string","value":"pt-BR"}}}}"""
        ) as JsonObject
        val read = SyncedTmdbSettings.of(settings)
        assertEquals(true, read.enabled)
        assertEquals(false, read.useCredits)
        assertEquals(true, read.useArtwork)
        assertEquals(false, read.modernHomeEnabled)
        assertEquals("pt-BR", read.language)
        assertEquals(false, SyncedTmdbSettings.of(JsonObject(emptyMap())).enabled)
    }
}
