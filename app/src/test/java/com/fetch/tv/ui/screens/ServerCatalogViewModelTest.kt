package com.fetch.tv.ui.screens

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import com.fetch.tv.R
import com.fetch.tv.data.mediaserver.ServerCatalog
import com.fetch.tv.data.mediaserver.ServerException
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.mergeCatalogPage
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ServerCatalogViewModelTest {

    private val firstPage = row(nextSkip = 0)
    private val secondPage = row(nextSkip = 100)

    private val serverCatalog = mockk<ServerCatalog>()
    private val context = mockk<Context> {
        every { getString(R.string.servers_failure_unreachable) } returns "Server unreachable"
        every { getString(R.string.servers_error_failed) } returns "Couldn't load"
    }
    private var nowMs = 10_000L

    @Before
    fun setUp() {
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } answers { nowMs }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(SystemClock::class)
    }

    private fun TestScope.viewModel(): ServerCatalogViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val handle = SavedStateHandle(mapOf("addonId" to "server.conn1", "catalogId" to "movies"))
        return ServerCatalogViewModel(handle, serverCatalog, context)
    }

    @Test
    fun `loads, then shows the first page`() = runTest {
        coEvery { serverCatalog.row("conn1", "movies") } returns firstPage
        val model = viewModel()
        assertEquals(ScreenState.Loading, model.state.value)

        runCurrent()

        assertEquals(ScreenState.Content(firstPage), model.state.value)
    }

    @Test
    fun `a failed first load says why, and reload tries again`() = runTest {
        coEvery { serverCatalog.row("conn1", "movies") } throws ServerException(ServerFailure.UNREACHABLE)
        val model = viewModel()
        runCurrent()
        assertEquals(ScreenState.Error("Server unreachable"), model.state.value)

        coEvery { serverCatalog.row("conn1", "movies") } returns firstPage
        model.reload()
        assertEquals(ScreenState.Loading, model.state.value)
        runCurrent()

        assertEquals(ScreenState.Content(firstPage), model.state.value)
    }

    @Test
    fun `an unclassified failure uses the general message`() = runTest {
        coEvery { serverCatalog.row("conn1", "movies") } throws IOException("boom")
        val model = viewModel()
        runCurrent()

        assertEquals(ScreenState.Error("Couldn't load"), model.state.value)
    }

    @Test
    fun `reloading keeps the catalog on screen until the new one arrives`() = runTest {
        coEvery { serverCatalog.row("conn1", "movies") } returns firstPage
        val model = viewModel()
        runCurrent()

        val reloaded = CompletableDeferred<CatalogRow>()
        coEvery { serverCatalog.row("conn1", "movies") } coAnswers { reloaded.await() }
        model.reload()
        runCurrent()
        assertEquals(ScreenState.Content(firstPage, refreshing = true), model.state.value)

        reloaded.complete(secondPage)
        runCurrent()
        assertEquals(ScreenState.Content(secondPage), model.state.value)
    }

    @Test
    fun `the next page merges into the row on screen`() = runTest {
        coEvery { serverCatalog.row("conn1", "movies") } returns firstPage
        coEvery { serverCatalog.page(firstPage, any()) } returns secondPage
        val model = viewModel()
        runCurrent()

        model.loadMore()
        assertTrue(model.state.value.contentOrNull!!.isLoading)
        runCurrent()

        assertEquals(
            ScreenState.Content(firstPage.mergeCatalogPage(secondPage).copy(isLoading = false)),
            model.state.value
        )
    }

    @Test
    fun `a failed page keeps the row and tries again only after a pause`() = runTest {
        coEvery { serverCatalog.row("conn1", "movies") } returns firstPage
        coEvery { serverCatalog.page(firstPage, any()) } throws IOException("timeout")
        val model = viewModel()
        runCurrent()

        model.loadMore()
        runCurrent()
        assertEquals(ScreenState.Content(firstPage), model.state.value)

        model.loadMore()
        runCurrent()
        coVerify(exactly = 1) { serverCatalog.page(any(), any()) }

        nowMs += 3_000L
        model.loadMore()
        runCurrent()
        coVerify(exactly = 2) { serverCatalog.page(any(), any()) }
    }

    private fun row(nextSkip: Int) = CatalogRow(
        addonId = "server.conn1",
        addonName = "Server",
        addonBaseUrl = "",
        catalogId = "movies",
        catalogName = "Movies",
        type = ContentType.MOVIE,
        items = emptyList(),
        nextSkip = nextSkip
    )
}
