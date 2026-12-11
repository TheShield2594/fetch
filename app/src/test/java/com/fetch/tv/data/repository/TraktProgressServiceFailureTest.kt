package com.fetch.tv.data.repository

import android.content.Context
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.tmdb.TmdbService
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.data.local.TraktSettingsDataStore
import com.fetch.tv.data.local.WatchedSeriesStateHolder
import com.fetch.tv.data.remote.api.TraktApi
import com.fetch.tv.data.remote.dto.trakt.TraktHiddenItemDto
import com.fetch.tv.data.remote.dto.trakt.TraktIdsDto
import com.fetch.tv.data.remote.dto.trakt.TraktLastActivitiesMediaDto
import com.fetch.tv.data.remote.dto.trakt.TraktLastActivitiesResponseDto
import com.fetch.tv.data.remote.dto.trakt.TraktMovieDto
import com.fetch.tv.data.remote.dto.trakt.TraktPlaybackItemDto
import com.fetch.tv.data.remote.dto.trakt.TraktShowDto
import com.fetch.tv.domain.repository.MetaRepository
import java.io.IOException
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import com.fetch.tv.core.lifecycle.AppForeground
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import retrofit2.Response

class TraktProgressServiceFailureTest {

    // These tests model the app on screen: the refresh loop does nothing in the background.
    @Before
    fun onScreen() = AppForeground.set(true)

    @After
    fun offScreen() = AppForeground.set(false)
    private val traktApi = mockk<TraktApi>()

    // Each failure is switched on with a flag rather than by stubbing the mock again: the service's
    // own refreshes call the mock from other threads, and MockK does not guarantee that a stub
    // replaced while another thread is calling the mock takes effect.
    @Volatile
    private var playbackFails = false

    @Volatile
    private var hiddenFails = false

    private val playbackFailed = CompletableDeferred<Unit>()
    private val hiddenFailed = CompletableDeferred<Unit>()

    @Test
    fun `failed playback fetch keeps the previous continue watching snapshot`() = runBlocking {
        val service = createService()
        withTimeout(HANG_TIMEOUT_MS) {
            service.observeAllProgress().first { items -> items.any { it.contentId == MOVIE_ID } }
        }

        playbackFails = true
        forceFailingRefresh(service)
        withTimeout(HANG_TIMEOUT_MS) { playbackFailed.await() }
        delay(SETTLE_MS)

        val current = service.observeAllProgress().first()
        assertTrue(current.any { it.contentId == MOVIE_ID })
    }

    @Test
    fun `failed dropped-shows fetch keeps shows hidden from progress`() = runBlocking {
        // Waits on the fetch itself rather than on a clock: the service's first refresh runs on its
        // own dispatcher, and on a loaded CI runner it has taken longer than a fixed budget.
        val firstFetch = CompletableDeferred<Unit>()
        val service = createService(onHiddenFetched = { firstFetch.complete(Unit) })
        withTimeout(HANG_TIMEOUT_MS) {
            firstFetch.await()
            while (!service.isShowHiddenFromProgress(DROPPED_SHOW_ID)) delay(20)
        }

        hiddenFails = true
        forceFailingRefresh(service)
        withTimeout(HANG_TIMEOUT_MS) { hiddenFailed.await() }
        delay(SETTLE_MS)

        assertTrue(service.isShowHiddenFromProgress(DROPPED_SHOW_ID))
    }

    /**
     * Opens the force window with [TraktProgressService.refreshNow], then also runs the refresh
     * directly. The signal alone is not enough: the refresh loop subscribes to it from a coroutine of
     * its own, and a signal sent before that subscription exists is dropped. Whichever refresh runs
     * first is forced, so it makes the failing request; the failure is all the tests wait for.
     */
    private suspend fun forceFailingRefresh(service: TraktProgressService) {
        service.refreshNow()
        try {
            service.refreshRemoteSnapshot()
        } catch (_: IOException) {
            // The playback failure surfaces here as "Progress snapshot fetch failed".
        }
    }

    private fun createService(onHiddenFetched: () -> Unit = {}): TraktProgressService {
        coEvery { traktApi.getLastActivities(any()) } returns Response.success(
            TraktLastActivitiesResponseDto(
                movies = TraktLastActivitiesMediaDto(watchedAt = "2026-01-01T00:00:00.000Z"),
                episodes = TraktLastActivitiesMediaDto(watchedAt = "2026-01-01T00:00:00.000Z")
            )
        )
        coEvery { traktApi.getPlayback(any(), "movies", any(), any()) } answers {
            if (playbackFails) {
                playbackFailed.complete(Unit)
                return@answers Response.error(503, "".toResponseBody())
            }
            Response.success(listOf(
                TraktPlaybackItemDto(
                    id = 1L,
                    type = "movie",
                    progress = 40f,
                    pausedAt = "2026-01-01T00:00:00.000Z",
                    movie = TraktMovieDto(title = "Movie", ids = TraktIdsDto(trakt = 1, imdb = MOVIE_ID))
                )
            ))
        }
        coEvery { traktApi.getPlayback(any(), "episodes", any(), any()) } returns Response.success(emptyList())
        coEvery { traktApi.getEpisodeHistory(any(), any(), any(), any(), any()) } returns Response.success(emptyList())
        coEvery { traktApi.getHiddenItems(any(), any(), any(), any(), any()) } answers {
            if (hiddenFails) {
                hiddenFailed.complete(Unit)
                return@answers Response.error(503, "".toResponseBody())
            }
            onHiddenFetched()
            Response.success(
                listOf(TraktHiddenItemDto(show = TraktShowDto(ids = TraktIdsDto(trakt = 2, imdb = DROPPED_SHOW_ID))))
            )
        }
        coEvery { traktApi.getWatched(any(), any(), any(), any(), any()) } returns Response.success(emptyList())
        coEvery { traktApi.getWatchedShows(any(), any(), any(), any()) } returns Response.success(emptyList())

        val authService = mockk<TraktAuthService>()
        every { authService.isCircuitClosed() } returns true
        coEvery { authService.executeAuthorizedRequest<Any?>(any()) } coAnswers {
            firstArg<suspend (String) -> Response<Any?>>().invoke("Bearer test")
        }

        val metaRepository = mockk<MetaRepository>()
        every { metaRepository.getMetaFromPrimaryAddon(any(), any()) } returns emptyFlow()
        val tmdbService = mockk<TmdbService>(relaxed = true)
        every { metaRepository.getMetaFromAllAddons(any(), any(), any()) } returns emptyFlow()
        val settings = mockk<TraktSettingsDataStore>()
        every { settings.continueWatchingDaysCap } returns
            flowOf(TraktSettingsDataStore.DEFAULT_CONTINUE_WATCHING_DAYS_CAP)
        val layout = mockk<LayoutPreferenceDataStore>()
        every { layout.nextUpFromFurthestEpisode } returns MutableStateFlow(false)
        val profileManager = mockk<ProfileManager>()
        every { profileManager.activeProfileId } returns MutableStateFlow(1)
        val watchedSeries = mockk<WatchedSeriesStateHolder>()
        every { watchedSeries.fullyWatchedSeriesIds } returns MutableStateFlow(emptySet())

        return TraktProgressService(
            appContext = mockk<Context>(relaxed = true),
            traktApi = traktApi,
            traktAuthService = authService,
            tmdbService = tmdbService,
            metadataHydrator = ProgressMetadataHydrator(metaRepository, tmdbService),
            traktSettingsDataStore = settings,
            layoutPreferenceDataStore = layout,
            traktEpisodeMappingService = mockk(relaxed = true),
            profileManager = profileManager,
            watchedSeriesStateHolder = watchedSeries
        )
    }

    private companion object {
        const val MOVIE_ID = "tt0000001"
        const val DROPPED_SHOW_ID = "tt0000002"
        // Only a backstop for a refresh that never comes: every wait above ends on a signal, so a
        // passing run takes as long as the refresh does, however slow the runner.
        const val HANG_TIMEOUT_MS = 60_000L
        const val SETTLE_MS = 500L
    }
}
