package com.fetch.tv.core.server

import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.parental.CertificationQuery
import com.fetch.tv.core.parental.ParentalControls
import com.fetch.tv.core.remote.RemoteCommand
import com.fetch.tv.core.remote.RemoteCommandBus
import com.fetch.tv.core.tmdb.TmdbService
import com.fetch.tv.data.remote.api.TraktApi
import com.fetch.tv.data.remote.dto.trakt.TraktIdsDto
import com.fetch.tv.data.remote.dto.trakt.TraktMovieDto
import com.fetch.tv.domain.model.LibraryEntryInput
import com.fetch.tv.domain.repository.LibraryRepository
import com.fetch.tv.domain.repository.MetaRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * Sending a title from the phone (#654): what it resolves to, and that a profile's parental
 * limits are checked before the TV opens it or the watchlist gets it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PhoneTitleServiceTest {
    private val bus = mockk<RemoteCommandBus> { every { send(any()) } returns true }
    private val parental = mockk<ParentalControls> {
        every { filtersContent() } returns false
        coEvery { isAllowedResolved(any()) } returns true
    }
    private val meta = mockk<MetaRepository> {
        every { getMetaFromAllAddons(any(), any(), any()) } returns flowOf(NetworkResult.Error("none"))
    }
    private val library = mockk<LibraryRepository>(relaxed = true) {
        every { isInLibrary(any(), any()) } returns flowOf(false)
    }
    private val tmdb = mockk<TmdbService> {
        coEvery { imdbContentType("tt0133093") } returns "movie"
        coEvery { imdbContentType("tt9999999") } returns null
        coEvery { tmdbToImdb(603, "movie") } returns "tt0133093"
    }
    private val trakt = mockk<TraktApi> {
        coEvery { getMovieSummary("the-matrix-1999") } returns
            Response.success(TraktMovieDto(title = "The Matrix", ids = TraktIdsDto(trakt = 481, imdb = "tt0133093", tmdb = 603)))
        coEvery { getMovieSummary("trakt-only") } returns
            Response.success(TraktMovieDto(title = "Odd", ids = TraktIdsDto(trakt = 7)))
    }

    private val service = PhoneTitleService(
        context = RuntimeEnvironment.getApplication(),
        remoteCommandBus = bus,
        parentalControls = parental,
        addonRepository = mockk(relaxed = true),
        catalogRepository = mockk(relaxed = true),
        metaRepository = meta,
        libraryRepository = library,
        tmdbService = tmdb,
        traktApi = trakt
    )

    private fun kidsProfileHides(id: String) {
        every { parental.filtersContent() } returns true
        coEvery { parental.isAllowedResolved(any()) } answers { firstArg<CertificationQuery>().contentId != id }
    }

    @Test
    fun `an id with its type opens as it is`() = runTest {
        assertEquals(PhoneTitleResolution.Found("kitsu:1", "series"), service.resolve("kitsu:1", "series"))
    }

    @Test
    fun `an imdb id or link without a type asks TMDB which kind it is`() = runTest {
        assertEquals(PhoneTitleResolution.Found("tt0133093", "movie"), service.resolve("https://www.imdb.com/title/tt0133093/", null))
        assertTrue(service.resolve("tt9999999", null) is PhoneTitleResolution.Failed)
    }

    @Test
    fun `a bare tmdb id needs its type`() = runTest {
        assertTrue(service.resolve("603", null) is PhoneTitleResolution.Failed)
        assertEquals(PhoneTitleResolution.Found("tmdb:603", "movie"), service.resolve("603", "movie"))
    }

    @Test
    fun `a trakt page resolves to the ids addons know`() = runTest {
        assertEquals(
            PhoneTitleResolution.Found("tt0133093", "movie"),
            service.resolve("https://trakt.tv/movies/the-matrix-1999", null)
        )
        assertTrue(service.resolve("https://trakt.tv/movies/trakt-only", null) is PhoneTitleResolution.Failed)
    }

    @Test
    fun `open sends the title to the TV through the deep link path`() = runTest {
        val result = service.open("https://www.themoviedb.org/movie/603-the-matrix", null)
        assertTrue(result.ok)
        verify { bus.send(RemoteCommand.OpenTitle("movie", "tmdb:603")) }
    }

    @Test
    fun `a kids profile is not sent to a title its limits hide`() = runTest {
        kidsProfileHides("tt0133093")
        val result = service.open("tt0133093", "movie")
        assertFalse(result.ok)
        assertTrue(result.blocked)
        verify(exactly = 0) { bus.send(any()) }

        // Others still open.
        assertTrue(service.open("tt0903747", "series").ok)
        verify { bus.send(RemoteCommand.OpenTitle("series", "tt0903747")) }
    }

    @Test
    fun `something that is not a title is not sent`() = runTest {
        val result = service.open("hello there", null)
        assertFalse(result.ok)
        assertFalse(result.blocked)
        verify(exactly = 0) { bus.send(any()) }
    }

    @Test
    fun `add keys the title by imdb id and uses what the phone showed when no addon has it`() = runTest {
        val entry = slot<LibraryEntryInput>()
        coEvery { library.toggleDefault(capture(entry), any()) } returns mockk(relaxed = true)

        val result = service.addToLibrary("tmdb:603", "movie", "The Matrix", "https://img/matrix.jpg")

        assertTrue(result.ok)
        assertEquals("tt0133093", entry.captured.itemId)
        assertEquals("movie", entry.captured.itemType)
        assertEquals("The Matrix", entry.captured.title)
        assertEquals("https://img/matrix.jpg", entry.captured.poster)
    }

    @Test
    fun `adding a title already in the watchlist leaves it there`() = runTest {
        every { library.isInLibrary("tt0133093", "movie") } returns flowOf(true)
        val result = service.addToLibrary("tt0133093", "movie", "The Matrix", null)
        assertTrue(result.ok)
        coVerify(exactly = 0) { library.toggleDefault(any(), any()) }
    }

    @Test
    fun `a kids profile can't add a title its limits hide`() = runTest {
        kidsProfileHides("tt0133093")
        val result = service.addToLibrary("tt0133093", "movie", "The Matrix", null)
        assertTrue(result.blocked)
        coVerify(exactly = 0) { library.toggleDefault(any(), any()) }
    }

    @Test
    fun `a title nobody describes and the phone didn't name is not added`() = runTest {
        val result = service.addToLibrary("tt0133093", "movie", null, null)
        assertFalse(result.ok)
        coVerify(exactly = 0) { library.toggleDefault(any(), any()) }
    }

    @Test
    fun `helpers`() {
        assertEquals("1999", PhoneTitleService.yearOf("1999–2003"))
        assertEquals(listOf(1, 4, 2, 5, 3), PhoneTitleService.interleave(listOf(listOf(1, 2, 3), listOf(4, 5))))
    }
}
