package com.fetch.tv.ui.screens.livetv

import androidx.lifecycle.ViewModelStore
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvProgram
import com.fetch.tv.core.livetv.LiveTvRepository
import com.fetch.tv.core.livetv.LiveTvSource
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The guide moves on with the clock and offers Retry when it fails (#748). */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvViewModelTest {
    private val source = LiveTvSource.MediaServer("jf", "Jellyfin")
    private val channel = LiveTvChannel(source.key, "jf:1", "tv", "One")

    private fun settings() = mockk<com.fetch.tv.core.livetv.LiveTvSettingsDataStore>(relaxed = true) {
        every { favourites } returns kotlinx.coroutines.flow.flowOf(emptySet())
        every { reminders } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { genre(any()) } returns null
    }

    private fun TestScope.withViewModel(
        repository: LiveTvRepository,
        settings: com.fetch.tv.core.livetv.LiveTvSettingsDataStore = settings(),
        block: (LiveTvViewModel) -> Unit
    ) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        try {
            val viewModel = LiveTvViewModel(repository, settings)
            store.put("live", viewModel)
            runCurrent()
            block(viewModel)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    private fun repository(): LiveTvRepository = mockk(relaxed = true) {
        every { serverSources } returns MutableStateFlow(emptySet())
        coEvery { sources() } returns listOf(source)
        coEvery { channels(source) } returns listOf(channel)
        coEvery { recordings() } returns emptyList()
    }

    @Test
    fun `a failed guide says so and Retry loads it`() = runTest {
        val repository = repository()
        coEvery { repository.programs(source, any(), any(), any()) } throws IllegalStateException("timeout")
        withViewModel(repository) { viewModel ->
            assertTrue(viewModel.state.value.guideFailed)
            assertEquals(listOf(channel), viewModel.state.value.channels)

            val start = viewModel.state.value.windowStartMs
            coEvery { repository.programs(source, any(), any(), any()) } returns
                listOf(LiveTvProgram(channel.key, "News", start, start + LiveTvGuideWindow.SLOT_MS))
            viewModel.retryGuide()
            runCurrent()
            assertFalse(viewModel.state.value.guideFailed)
            assertEquals(listOf("News"), viewModel.state.value.programs[channel.key]?.map { it.title })
        }
    }

    @Test
    fun `the guide reloads once its half hour has passed, not before`() = runTest {
        val repository = repository()
        coEvery { repository.programs(source, any(), any(), any()) } returns emptyList()
        withViewModel(repository) { viewModel ->
            val start = viewModel.state.value.windowStartMs
            viewModel.refreshGuideIfStale(start + LiveTvGuideWindow.SLOT_MS - 1)
            runCurrent()
            coVerify(exactly = 1) { repository.programs(source, any(), any(), any()) }

            val next = start + 7 * LiveTvGuideWindow.SLOT_MS + 5_000L
            viewModel.refreshGuideIfStale(next)
            runCurrent()
            val nextStart = LiveTvGuideWindow.startFor(next)
            assertEquals(nextStart, viewModel.state.value.windowStartMs)
            coVerify { repository.programs(source, any(), nextStart, nextStart + LiveTvGuideWindow.WIDTH_MS) }
            // The server's channels (their now-playing line) are asked for again too.
            coVerify(exactly = 2) { repository.channels(source) }
            assertFalse(viewModel.state.value.loadingChannels)
        }
    }

    @Test
    fun `a genre that comes back empty shows every channel without changing the pick`() = runTest {
        val addon = com.fetch.tv.domain.model.Addon(
            id = "iptv", name = "IPTV", version = "1", description = null, logo = null,
            baseUrl = "https://iptv.example",
            catalogs = listOf(
                com.fetch.tv.domain.model.CatalogDescriptor(
                    type = com.fetch.tv.domain.model.ContentType.fromString("tv"), rawType = "tv", id = "live", name = "Live",
                    extra = listOf(com.fetch.tv.domain.model.CatalogExtra("genre", options = listOf("News", "Sports")))
                )
            ),
            types = emptyList(), resources = emptyList()
        )
        val addonSource = LiveTvSource.AddonCatalog(addon, addon.catalogs.first())
        val addonChannel = LiveTvChannel(addonSource.key, "iptv:1", "tv", "One")
        val repository = mockk<LiveTvRepository>(relaxed = true) {
            every { serverSources } returns MutableStateFlow(emptySet())
            coEvery { sources() } returns listOf(addonSource)
            coEvery { channels(addonSource, null) } returns listOf(addonChannel)
            coEvery { channels(addonSource, "Sports") } returns emptyList()
            coEvery { recordings() } returns emptyList()
        }
        withViewModel(repository) { viewModel ->
            assertEquals(listOf("News", "Sports"), viewModel.state.value.genres)
            assertEquals(null, viewModel.state.value.selectedGenre)
            viewModel.selectGenre("Sports")
            runCurrent()
            assertEquals("Sports", viewModel.state.value.selectedGenre)
            assertTrue(viewModel.state.value.genreWidened)
            assertEquals(listOf(addonChannel), viewModel.state.value.channels)
        }
    }

    @Test
    fun `Remind me saves the programme with its channel`() = runTest {
        val settings = settings()
        withViewModel(repository(), settings) { viewModel ->
            val start = viewModel.state.value.windowStartMs + LiveTvGuideWindow.WIDTH_MS
            val program = LiveTvProgram(channel.key, "Final", start, start + LiveTvGuideWindow.SLOT_MS)
            viewModel.toggleReminder(channel, program)
            runCurrent()
            coVerify { settings.toggleReminder(com.fetch.tv.core.livetv.LiveTvReminder.of(channel, program), any()) }
        }
    }
}
