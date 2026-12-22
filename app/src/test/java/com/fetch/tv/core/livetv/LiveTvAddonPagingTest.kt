package com.fetch.tv.core.livetv

import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.poster.CustomPosterScreen
import com.fetch.tv.data.mediaserver.ServerRepository
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.CatalogExtra
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.repository.AddonRepository
import com.fetch.tv.domain.repository.CatalogRepository
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An addon channel catalog is paged until it runs out, without duplicate channels (#749). */
class LiveTvAddonPagingTest {
    /** Serves [pages] by `skip`, the way an addon with `skip` paging does. */
    private class PagedCatalog(private val pages: Map<Int, List<String>>, private val failAt: Int? = null) : CatalogRepository {
        val skips = mutableListOf<Int>()

        override fun getCatalog(
            addonBaseUrl: String,
            addonId: String,
            addonName: String,
            catalogId: String,
            catalogName: String,
            type: String,
            skip: Int,
            skipStep: Int,
            extraArgs: Map<String, String>,
            supportsSkip: Boolean,
            posterScreen: CustomPosterScreen,
            cachedFirst: Boolean
        ): Flow<NetworkResult<CatalogRow>> {
            skips += skip
            if (skip == failAt) return flowOf(NetworkResult.Loading, NetworkResult.Error("down"))
            val ids = pages[skip].orEmpty()
            val row = CatalogRow(
                addonId = addonId,
                addonName = addonName,
                addonBaseUrl = addonBaseUrl,
                catalogId = catalogId,
                catalogName = catalogName,
                type = ContentType.fromString(type),
                rawType = type,
                items = ids.map { id ->
                    MetaPreview(
                        id = id, type = ContentType.fromString(type), rawType = type, name = id, poster = null,
                        posterShape = PosterShape.SQUARE, background = null, logo = null, description = null,
                        releaseInfo = null, imdbRating = null, genres = emptyList()
                    )
                },
                hasMore = supportsSkip && ids.isNotEmpty(),
                supportsSkip = supportsSkip,
                skipStep = skipStep,
                nextSkip = if (supportsSkip && ids.isNotEmpty()) skip + ids.size else skip
            )
            return flowOf(NetworkResult.Loading, NetworkResult.Success(row))
        }
    }

    private fun source(vararg extra: CatalogExtra): LiveTvSource.AddonCatalog {
        val catalog = CatalogDescriptor(
            type = ContentType.fromString("tv"),
            rawType = "tv",
            id = "channels",
            name = "Channels",
            extra = extra.toList()
        )
        val addon = Addon(
            id = "iptv",
            name = "IPTV",
            version = "1.0.0",
            description = null,
            logo = null,
            baseUrl = "https://iptv.example",
            catalogs = listOf(catalog),
            types = emptyList(),
            resources = emptyList()
        )
        return LiveTvSource.AddonCatalog(addon, catalog)
    }

    private fun repository(catalog: CatalogRepository) = LiveTvRepository(
        addonRepository = mockk<AddonRepository>(relaxed = true),
        catalogRepository = catalog,
        serverRepository = mockk<ServerRepository>(relaxed = true),
        addonGuide = mockk(relaxed = true)
    )

    @Test
    fun `every page of a skip catalog is loaded and repeated ids are dropped`() = runTest {
        val catalog = PagedCatalog(
            mapOf(
                0 to listOf("a", "b", "c"),
                3 to listOf("c", "d", "e"),
                6 to listOf("f")
            )
        )
        val channels = repository(catalog).channels(source(CatalogExtra("skip")))
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), channels.map { it.videoId })
        assertEquals(channels.size, channels.map { it.key }.toSet().size)
        assertEquals(listOf(0, 3, 6, 7), catalog.skips)
    }

    @Test
    fun `a catalog without skip is asked once`() = runTest {
        val catalog = PagedCatalog(mapOf(0 to listOf("a", "a", "b")))
        val channels = repository(catalog).channels(source())
        assertEquals(listOf("a", "b"), channels.map { it.videoId })
        assertEquals(listOf(0), catalog.skips)
    }

    @Test
    fun `a page that repeats the last one stops paging`() = runTest {
        val catalog = object : CatalogRepository by PagedCatalog(emptyMap()) {
            var calls = 0
            override fun getCatalog(
                addonBaseUrl: String, addonId: String, addonName: String, catalogId: String, catalogName: String,
                type: String, skip: Int, skipStep: Int, extraArgs: Map<String, String>, supportsSkip: Boolean,
                posterScreen: CustomPosterScreen, cachedFirst: Boolean
            ): Flow<NetworkResult<CatalogRow>> {
                calls++
                return PagedCatalog(mapOf(skip to listOf("a", "b"))).getCatalog(
                    addonBaseUrl, addonId, addonName, catalogId, catalogName, type, skip, skipStep, extraArgs,
                    supportsSkip, posterScreen, cachedFirst
                )
            }
        }
        val channels = repository(catalog).channels(source(CatalogExtra("skip")))
        assertEquals(listOf("a", "b"), channels.map { it.videoId })
        assertEquals(2, catalog.calls)
    }

    @Test
    fun `a failed later page keeps the channels already loaded`() = runTest {
        val catalog = PagedCatalog(mapOf(0 to listOf("a", "b")), failAt = 2)
        val listing = repository(catalog).channelListing(source(CatalogExtra("skip")))
        assertEquals(listOf("a", "b"), listing.channels.map { it.videoId })
        assertEquals(false, listing.complete)
    }

    @Test
    fun `paging stops at the channel cap`() = runTest {
        val page = LiveTvRepository.MAX_ADDON_CHANNELS / 2 + 1
        val pages = (0 until 4).associate { n -> n * page to (0 until page).map { "ch${n * page + it}" } }
        val catalog = PagedCatalog(pages)
        val channels = repository(catalog).channels(source(CatalogExtra("skip")))
        assertEquals(LiveTvRepository.MAX_ADDON_CHANNELS, channels.size)
        assertTrue(catalog.skips.size <= 2)
    }
}
