package com.fetch.tv.ui.screens.home

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.fetch.tv.data.remote.api.AddonApi
import com.fetch.tv.data.remote.dto.MetaDto
import com.fetch.tv.data.remote.dto.MetaResponseDto
import com.fetch.tv.data.repository.MetaRepositoryImpl
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.AddonResource
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.TmdbSettings
import com.fetch.tv.domain.repository.AddonRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The retry depends on a contract between two classes: MetaRepositoryImpl reports a transport
 * failure as a codeless NetworkResult.Error, and the focus pipeline treats exactly that as
 * retryable. The other tests mock one side or the other, so this one runs the real repository
 * against a mocked AddonApi to keep the two from drifting apart.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HomeEnrichmentRepositoryBoundaryTest {

    private val itemId = "tt0944947"
    private val otherId = "tt0903747"
    private val catalogSourceUrl = "https://catalog.example"

    private val created = mutableListOf<HomeViewModel>()

    @Before
    fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun tearDown() {
        created.forEach { it.viewModelScope.cancel() }
        created.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `a real repository transport failure is retried and then resolves`() = runBlocking {
        val metaCalls = AtomicInteger()
        val reachable = AtomicBoolean(false)
        val api = mockk<AddonApi>()
        coEvery { api.getMeta(any()) } coAnswers {
            metaCalls.incrementAndGet()
            if (!reachable.get()) throw IOException("offline")
            Response.success(
                MetaResponseDto(meta = MetaDto(id = itemId, type = "series", name = "Test Meta"))
            )
        }
        val viewModel = newViewModel(realRepository(api))
        viewModel.seedCatalog(item(itemId))

        focusAndSettle(viewModel, item(itemId))
        awaitAtLeast(metaCalls, 1)

        reachable.set(true)

        // The failed lookup came back as a codeless Error, so the item was never marked prefetched
        // and the focus gate lets it through again. One refocus is not always enough (#867): the
        // failed lookup can still be in flight, in the repository's dedupe or the view model's
        // in-flight set, and that focus then finishes without fetching. So refocus until the item
        // is cached, waiting out anything in flight, and assert on that rather than a call count.
        val resolved = runCatching {
            withTimeout(RESOLVE_TIMEOUT_MS) {
                while (itemId !in viewModel.prefetchedExternalMetaIds) {
                    while (itemId in viewModel.externalMetaPrefetchInFlightIds) delay(25)
                    focusAndSettle(viewModel, item(otherId))
                    focusAndSettle(viewModel, item(itemId))
                }
            }
        }.isSuccess

        assertEquals("the resolved item should now be cached", true, resolved)
        assertEquals("the lookup should have been made again", true, metaCalls.get() >= 2)
    }

    /**
     * Focuses [item] and waits for that focus's enrichment job to finish: the debounce, both
     * fetches and the cache writes. Waiting on the job rather than a fixed sleep keeps a slow
     * machine from asserting before the pipeline is done.
     */
    private suspend fun focusAndSettle(viewModel: HomeViewModel, item: MetaPreview) {
        viewModel.onItemFocusPipeline(item)
        val settled = runCatching {
            withTimeout(STEP_TIMEOUT_MS) { viewModel.tmdbEnrichFocusJob?.join() }
        }.isSuccess
        assertEquals("the focus on ${item.id} should finish", true, settled)
    }

    private suspend fun awaitAtLeast(counter: AtomicInteger, expected: Int) {
        val reached = runCatching {
            withTimeout(STEP_TIMEOUT_MS) { while (counter.get() < expected) delay(25) }
        }.isSuccess
        assertEquals("expected at least $expected meta requests", true, reached)
    }

    private fun realRepository(api: AddonApi): MetaRepositoryImpl {
        val context = mockk<Context>(relaxed = true) {
            every { getString(any()) } returns "Episode"
            every { getString(any(), *anyVararg()) } returns "No supported addon"
        }
        val addonRepository = mockk<AddonRepository>(relaxed = true) {
            every { getInstalledAddons() } returns flowOf(listOf(metaAddon()))
        }
        return MetaRepositoryImpl(context = context, api = api, addonRepository = addonRepository, serverCatalog = mockk(relaxed = true))
    }

    /** Deliberately not the catalog source, or the lookup short-circuits as source-sufficient. */
    private fun metaAddon() = Addon(
        id = "meta.addon",
        name = "Meta Addon",
        version = "1.0.0",
        description = null,
        logo = null,
        baseUrl = "https://meta.example",
        catalogs = emptyList(),
        types = listOf(ContentType.MOVIE, ContentType.SERIES),
        rawTypes = listOf("movie", "series"),
        resources = listOf(
            AddonResource(name = "meta", types = listOf("movie", "series"), idPrefixes = null)
        ),
        idPrefixes = listOf("tt")
    )

    private fun HomeViewModel.seedCatalog(item: MetaPreview) {
        synchronized(catalogStateLock) {
            val rowKey = "seeded-row"
            catalogsMap[rowKey] = com.fetch.tv.domain.model.CatalogRow(
                addonId = "catalog.addon",
                addonName = "Catalog Addon",
                addonBaseUrl = catalogSourceUrl,
                catalogId = "test.catalog",
                catalogName = "Test Catalog",
                type = ContentType.SERIES,
                items = listOf(item)
            )
            catalogItemKeyIndex.getOrPut(item.id) { mutableSetOf() }.add(rowKey)
        }
    }

    private fun item(id: String) = MetaPreview(
        id = id,
        type = ContentType.SERIES,
        name = "Test Item",
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList(),
        sourceAddonBaseUrl = catalogSourceUrl
    )

    private fun newViewModel(metaRepository: MetaRepositoryImpl): HomeViewModel {
        val profileManager = mockk<com.fetch.tv.core.profile.ProfileManager>(relaxed = true) {
            every { activeProfileReady } returns MutableStateFlow(false)
            every { activeProfileId } returns MutableStateFlow(1)
        }
        val cwEnrichmentCache =
            mockk<com.fetch.tv.data.local.ContinueWatchingEnrichmentCache>(relaxed = true) {
                every { cacheCleared } returns MutableStateFlow(0)
            }
        val watchProgressRepository =
            mockk<com.fetch.tv.domain.repository.WatchProgressRepository>(relaxed = true) {
                every { getAllEpisodeProgress(any()) } returns flowOf(emptyMap())
            }
        val viewModel = HomeViewModel(
            episodeShuffleStore = mockk(relaxed = true),
            episodeShuffle = com.fetch.tv.domain.model.EpisodeShuffle(),
            appContext = mockk(relaxed = true),
            addonRepository = mockk(relaxed = true),
            addonRefreshService = mockk(relaxed = true),
            catalogRepository = mockk(relaxed = true),
            watchProgressRepository = watchProgressRepository,
            libraryRepository = mockk(relaxed = true),
            metaRepository = metaRepository,
            collectionsDataStore = mockk(relaxed = true),
            layoutPreferenceDataStore = mockk(relaxed = true),
            playerSettingsDataStore = mockk(relaxed = true),
            tmdbSettingsDataStore = mockk(relaxed = true),
            mdbListSettingsDataStore = mockk(relaxed = true),
            traktSettingsDataStore = mockk(relaxed = true),
            authSessionNoticeDataStore = mockk(relaxed = true),
            tmdbService = mockk(relaxed = true),
            tmdbMetadataService = mockk(relaxed = true),
            mdbListRepository = mockk(relaxed = true),
            imdbEpisodeRatingsRepository = mockk(relaxed = true),
            trailerService = mockk(relaxed = true),
            watchedSeriesStateHolder = mockk(relaxed = true),
            cwEnrichmentCache = cwEnrichmentCache,
            profileManager = profileManager,
            tvRecommendationManager = mockk(relaxed = true),
            serverCatalog = mockk(relaxed = true),
            parentalControls = com.fetch.tv.unrestrictedParentalControls(),
            titleVisibility = com.fetch.tv.unfilteredTitleVisibility(),
            bestMatchCacheDataStore = mockk(relaxed = true),
            episodeQueueStore = mockk(relaxed = true),
            becauseYouWatchedService = mockk(relaxed = true),
            readyChecker = mockk(relaxed = true),
            youTubeRow = mockk(relaxed = true) {
                io.mockk.every { videos } returns kotlinx.coroutines.flow.flowOf(emptyList())
            },
            liveNowRow = mockk(relaxed = true) {
                io.mockk.every { games } returns kotlinx.coroutines.flow.flowOf(LiveNowGames())
            },
            connectivityMonitor = mockk(relaxed = true) {
                io.mockk.every { reach } returns kotlinx.coroutines.flow.flowOf(
                    com.fetch.tv.core.network.NetworkReach.ONLINE
                )
            }
        )
        viewModel.startupGracePeriodActive = false
        viewModel.externalMetaPrefetchEnabled = true
        viewModel.currentTmdbSettings = TmdbSettings(enabled = false)
        created += viewModel
        return viewModel
    }

    private companion object {
        // Wall-clock bounds on a pipeline that runs on Dispatchers.IO with a real debounce. A
        // passing run takes well under a second; these only decide how long a broken one takes to
        // fail, so they are generous enough for a loaded CI runner (one failed at 5s/15s).
        const val STEP_TIMEOUT_MS = 30_000L
        const val RESOLVE_TIMEOUT_MS = 60_000L
    }
}
