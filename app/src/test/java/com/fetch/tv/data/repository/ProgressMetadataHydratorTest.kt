package com.fetch.tv.data.repository

import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.tmdb.TmdbImages
import com.fetch.tv.core.tmdb.TmdbService
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.repository.MetaRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProgressMetadataHydratorTest {

    private val metaRepository = mockk<MetaRepository>()
    private val tmdbService = mockk<TmdbService>()
    private val hydrator = ProgressMetadataHydrator(metaRepository, tmdbService)

    @Test
    fun `primary addon answers first and the other addons are not asked`() = runBlocking {
        primaryReturns(meta(poster = PRIMARY_POSTER))

        val metadata = hydrator.metadataFor(IMDB_ID, "series", PROFILE)

        assertEquals(PRIMARY_POSTER, metadata?.poster)
        verify(exactly = 0) { metaRepository.getMetaFromAllAddons(any(), any(), any()) }
    }

    @Test
    fun `other addons are asked when the primary addon has nothing`() = runBlocking {
        primaryReturns(null)
        allAddonsReturns(meta(poster = OTHER_POSTER))

        val metadata = hydrator.metadataFor(IMDB_ID, "series", PROFILE)

        assertEquals(OTHER_POSTER, metadata?.poster)
    }

    @Test
    fun `TMDB fills artwork when no addon knows the title`() = runBlocking {
        primaryReturns(null)
        allAddonsReturns(null)
        coEvery { tmdbService.fetchImdbImages(IMDB_ID, "movie") } returns
            TmdbImages(backdropUrl = TMDB_BACKDROP, posterUrl = TMDB_POSTER, runtimeMinutes = 90)

        val metadata = hydrator.metadataFor(IMDB_ID, "movie", PROFILE)

        assertEquals(TMDB_POSTER, metadata?.poster)
        assertEquals(TMDB_BACKDROP, metadata?.backdrop)
        assertEquals(90L * 60_000L, metadata?.runtimeMs)
    }

    @Test
    fun `nothing is returned when neither addons nor TMDB know the title`() = runBlocking {
        primaryReturns(null)
        allAddonsReturns(null)
        coEvery { tmdbService.fetchImdbImages(any(), any()) } returns null

        assertNull(hydrator.metadataFor(IMDB_ID, "series", PROFILE))
    }

    @Test
    fun `a Trakt row and a local row for the same title get the same artwork from one lookup`() = runBlocking {
        primaryReturns(null)
        allAddonsReturns(meta(poster = OTHER_POSTER))

        // TraktProgressService and WatchProgressRepositoryImpl both ask the hydrator.
        val fromTrakt = hydrator.metadataFor(IMDB_ID, "series", PROFILE)
        val fromLocal = hydrator.metadataFor(IMDB_ID, "series", PROFILE)

        assertEquals(fromTrakt, fromLocal)
        assertEquals(OTHER_POSTER, fromLocal?.poster)
        verify(exactly = 1) { metaRepository.getMetaFromAllAddons(any(), any(), any()) }
        coVerify(exactly = 0) { tmdbService.fetchImdbImages(any(), any()) }
    }

    @Test
    fun `each profile looks titles up with its own addons`() = runBlocking {
        primaryReturns(meta(poster = PRIMARY_POSTER))

        hydrator.metadataFor(IMDB_ID, "series", PROFILE)
        hydrator.metadataFor(IMDB_ID, "series", PROFILE + 1)

        verify(exactly = 2) { metaRepository.getMetaFromPrimaryAddon(any(), any()) }
    }

    private fun primaryReturns(meta: Meta?) {
        every { metaRepository.getMetaFromPrimaryAddon(any(), any()) } answers {
            flowOf(NetworkResult.Loading, meta.toResult())
        }
    }

    private fun allAddonsReturns(meta: Meta?) {
        every { metaRepository.getMetaFromAllAddons(any(), any(), any()) } answers {
            flowOf(NetworkResult.Loading, meta.toResult())
        }
    }

    private fun Meta?.toResult(): NetworkResult<Meta> =
        if (this == null) NetworkResult.Error("not found") else NetworkResult.Success(this)

    private fun meta(poster: String): Meta = mockk(relaxed = true) {
        every { name } returns "Show"
        every { this@mockk.poster } returns poster
        every { backdropUrl } returns "$poster-backdrop"
        every { logo } returns null
        every { runtime } returns "45"
        every { videos } returns emptyList()
    }

    private companion object {
        const val IMDB_ID = "tt1234567"
        const val PROFILE = 1
        const val PRIMARY_POSTER = "https://img/primary.jpg"
        const val OTHER_POSTER = "https://img/other.jpg"
        const val TMDB_POSTER = "https://img/tmdb-poster.jpg"
        const val TMDB_BACKDROP = "https://img/tmdb-backdrop.jpg"
    }
}
