package com.fetch.tv.ui.screens.livetv

import androidx.lifecycle.ViewModelStore
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvProgram
import com.fetch.tv.core.livetv.LiveTvRepository
import com.fetch.tv.core.livetv.LiveTvSource
import com.fetch.tv.data.mediaserver.ServerException
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.client.ServerLiveSchedule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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

    @Test
    fun `search reads a whole guide a day ahead and moves to the first match`() = runTest {
        val repository = repository()
        coEvery { repository.guideKind(source) } returns LiveTvRepository.GuideKind.WHOLE
        coEvery { repository.programs(source, any(), any(), any()) } returns emptyList()
        withViewModel(repository) { viewModel ->
            val start = viewModel.state.value.windowStartMs
            val game = LiveTvProgram(channel.key, "Bears at Packers", start + 8 * LiveTvGuideWindow.SLOT_MS, start + 12 * LiveTvGuideWindow.SLOT_MS)
            coEvery { repository.programs(source, any(), start, start + LiveTvGuideWindow.MAX_AHEAD_MS, false) } returns listOf(game)
            viewModel.search(" packers ")
            runCurrent()
            assertEquals("packers", viewModel.state.value.query)
            assertEquals(listOf(channel), viewModel.state.value.shownChannels)
            assertEquals(game.startMs, viewModel.state.value.windowStartMs)

            viewModel.search("nothing")
            runCurrent()
            assertEquals(emptyList<LiveTvChannel>(), viewModel.state.value.shownChannels)

            viewModel.search("")
            viewModel.onGuideNow()
            runCurrent()
            assertEquals(listOf(channel), viewModel.state.value.shownChannels)
            assertEquals(LiveTvGuideWindow.startFor(System.currentTimeMillis()), viewModel.state.value.windowStartMs)
        }
    }

    @Test
    fun `Fast-forward moves three hours and loads them`() = runTest {
        val repository = repository()
        coEvery { repository.programs(source, any(), any(), any()) } returns emptyList()
        withViewModel(repository) { viewModel ->
            val start = viewModel.state.value.windowStartMs
            assertFalse(viewModel.onGuidePage(back = true, nowMs = start))
            assertTrue(viewModel.onGuidePage(back = false, nowMs = start))
            runCurrent()
            val next = start + LiveTvGuideWindow.WIDTH_MS
            assertEquals(next, viewModel.state.value.windowStartMs)
            coVerify { repository.programs(source, any(), next, next + LiveTvGuideWindow.WIDTH_MS) }
        }
    }

    @Test
    fun `the guide opens on the source last picked, and a pick is remembered`() = runTest {
        val plex = LiveTvSource.MediaServer("plex", "Plex")
        val repository = repository()
        coEvery { repository.sources() } returns listOf(source, plex)
        val settings = settings()
        coEvery { settings.lastSource() } returns plex.key
        withViewModel(repository, settings) { viewModel ->
            assertEquals(plex.key, viewModel.state.value.selectedKey)
            coVerify(exactly = 0) { settings.setLastSource(any()) }
            viewModel.pickSource(source.key)
            runCurrent()
            assertEquals(source.key, viewModel.state.value.selectedKey)
            coVerify(exactly = 1) { settings.setLastSource(source.key) }
        }
    }

    @Test
    fun `the last channel is started on only when set, and while its source is there`() = runTest {
        val repository = repository()
        val settings = settings()
        val on = MutableStateFlow(false)
        every { settings.startOnLastChannel } returns on
        every { settings.lastChannel } returns MutableStateFlow(channel)
        coEvery { repository.source(source.key) } returns source
        withViewModel(repository, settings) { viewModel ->
            fun start(): LiveTvChannel? {
                var started: LiveTvChannel? = null
                backgroundScope.launch { started = viewModel.channelToStartOn() }
                runCurrent()
                return started
            }
            assertEquals(null, start())
            on.value = true
            assertEquals(channel, start())
            assertEquals(channel, com.fetch.tv.core.livetv.LiveTvZapSession.lineupFor(channel.videoId)?.current)
            coEvery { repository.source(source.key) } returns null
            assertEquals(null, start())
            com.fetch.tv.core.livetv.LiveTvZapSession.clearForTest()
        }
    }

    @Test
    fun `recording a programme reads the server's answer back, and a refusal says why`() = runTest {
        val repository = repository()
        val program = LiveTvProgram(channel.key, "News", 0L, 1L, recordId = "p1", inSeries = true)
        val none = ServerLiveSchedule()
        val set = ServerLiveSchedule(recordingId = "t1", seriesId = "s1")
        coEvery { repository.schedule(channel, program) } returns none
        withViewModel(repository) { viewModel ->
            viewModel.onProgramOpened(channel, program)
            assertEquals(null, viewModel.state.value.record?.schedule)
            runCurrent()
            assertEquals(none, viewModel.state.value.record?.schedule)

            coEvery { repository.schedule(channel, program) } returns set
            viewModel.toggleRecording(series = true)
            // A second press while the first is on its way does nothing.
            viewModel.toggleRecording(series = true)
            runCurrent()
            coVerify(exactly = 1) { repository.toggleRecording(channel, program, none, true) }
            assertEquals(set, viewModel.state.value.record?.schedule)

            coEvery { repository.toggleRecording(channel, program, set, false) } throws ServerException(ServerFailure.FORBIDDEN)
            viewModel.toggleRecording(series = false)
            runCurrent()
            assertEquals(com.fetch.tv.R.string.live_tv_record_forbidden, viewModel.state.value.record?.error)

            // One the server can't record offers nothing.
            viewModel.onProgramOpened(channel, program.copy(recordId = null))
            assertEquals(null, viewModel.state.value.record)
        }
    }

    @Test
    fun `the recordings stand in for the guide, and the same source brings it back as it was`() = runTest {
        val repository = repository()
        coEvery { repository.recordings() } returns
            listOf(com.fetch.tv.core.livetv.LiveTvRecording("jf:r1", "Film", null, null, "Jellyfin"))
        withViewModel(repository) { viewModel ->
            viewModel.showRecordings()
            runCurrent()
            assertTrue(viewModel.state.value.showRecordings)
            viewModel.pickSource(source.key)
            runCurrent()
            assertFalse(viewModel.state.value.showRecordings)
            coVerify(exactly = 1) { repository.channels(source) }
        }
    }
}
