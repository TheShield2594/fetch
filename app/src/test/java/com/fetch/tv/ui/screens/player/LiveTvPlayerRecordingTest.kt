package com.fetch.tv.ui.screens.player

import androidx.lifecycle.ViewModelStore
import com.fetch.tv.R
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvPlayerGuide
import com.fetch.tv.core.livetv.LiveTvProgram
import com.fetch.tv.core.livetv.LiveTvRepository
import com.fetch.tv.core.livetv.LiveTvSettingsDataStore
import com.fetch.tv.core.livetv.LiveTvSource
import com.fetch.tv.core.livetv.LiveTvZapSession
import com.fetch.tv.data.mediaserver.ServerException
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.client.ServerLiveSchedule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Recording what is on from the player's Channels panel (#1695). */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvPlayerRecordingTest {
    private val source = LiveTvSource.MediaServer("jf", "Jellyfin")
    private val channel = LiveTvChannel(source.key, "jf:1", "tv", "One")
    private val start = System.currentTimeMillis() - 60_000L
    private val program = LiveTvProgram(channel.key, "News", start, start + 3_600_000L, recordId = "p1")
    private val none = ServerLiveSchedule()
    private val set = ServerLiveSchedule(recordingId = "t1")

    private val repository = mockk<LiveTvRepository>(relaxed = true) {
        coEvery { source(source.key) } returns source
        coEvery { channels(source, any()) } returns listOf(channel)
        coEvery { schedule(channel, program) } returns none
    }
    private val settings = mockk<LiveTvSettingsDataStore>(relaxed = true) {
        every { favourites } returns flowOf(emptySet())
        every { lastChannel } returns flowOf(null)
        coEvery { genre(any()) } returns null
    }

    @After
    fun tearDown() = LiveTvZapSession.clearForTest()

    private fun TestScope.playing(on: LiveTvProgram, block: (LiveTvPlayerViewModel) -> Unit) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        try {
            LiveTvZapSession.start(listOf(channel), channel, mapOf(channel.key to listOf(on)))
            val viewModel = LiveTvPlayerViewModel(mockk<LiveTvPlayerGuide>(relaxed = true), repository, settings)
            store.put("player", viewModel)
            viewModel.onPanelOpened(channel)
            runCurrent()
            block(viewModel)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `what is on is recorded once per press, and a refusal says why`() = runTest {
        playing(program) { viewModel ->
            assertEquals(none, viewModel.panel.value.record?.schedule)

            coEvery { repository.schedule(channel, program) } returns set
            viewModel.toggleRecording()
            viewModel.toggleRecording()
            runCurrent()
            coVerify(exactly = 1) { repository.toggleRecording(channel, program, none, false) }
            assertEquals(set, viewModel.panel.value.record?.schedule)
            assertFalse(viewModel.panel.value.record!!.busy)

            coEvery { repository.toggleRecording(channel, program, set, false) } throws ServerException(ServerFailure.FORBIDDEN)
            viewModel.toggleRecording()
            runCurrent()
            assertEquals(R.string.live_tv_record_forbidden, viewModel.panel.value.record?.error)
        }
    }

    @Test
    fun `a programme its source can't record offers nothing`() = runTest {
        playing(program.copy(recordId = null)) { viewModel ->
            assertNull(viewModel.panel.value.record)
            viewModel.toggleRecording()
            runCurrent()
            coVerify(exactly = 0) { repository.toggleRecording(any(), any(), any(), any()) }
        }
    }

    @Test
    fun `a press that can't be read back is checked before anything else is sent`() = runTest {
        playing(program) { viewModel ->
            coEvery { repository.schedule(channel, program) } throws ServerException(ServerFailure.UNREACHABLE)
            viewModel.toggleRecording()
            runCurrent()
            assertEquals(R.string.live_tv_record_unconfirmed, viewModel.panel.value.record?.error)

            coEvery { repository.schedule(channel, program) } returns set
            viewModel.toggleRecording()
            runCurrent()
            coVerify(exactly = 1) { repository.toggleRecording(any(), any(), any(), any()) }
            assertEquals(set, viewModel.panel.value.record?.schedule)
            assertNull(viewModel.panel.value.record?.error)
        }
    }

    @Test
    fun `reopened while a press is on its way, the panel waits for it`() = runTest {
        playing(program) { viewModel ->
            val answer = CompletableDeferred<Unit>()
            coEvery { repository.toggleRecording(channel, program, none, false) } coAnswers { answer.await() }
            viewModel.toggleRecording()
            runCurrent()
            viewModel.onPanelOpened(channel)
            runCurrent()
            assertNull(viewModel.panel.value.record)

            coEvery { repository.schedule(channel, program) } returns set
            answer.complete(Unit)
            runCurrent()
            assertEquals(set, viewModel.panel.value.record?.schedule)
        }
    }

    @Test
    fun `left open past the programme's end, the next one is offered once the guide has it`() = runTest {
        val next = LiveTvProgram(channel.key, "Film", program.endMs, program.endMs + 3_600_000L, recordId = "p2")
        coEvery { repository.schedule(channel, any()) } returns none
        playing(program) { viewModel ->
            assertEquals("News", viewModel.panel.value.record?.program?.title)
            viewModel.nowMs = { program.endMs + 1_000L }
            viewModel.onShown(listOf(channel))
            runCurrent()
            assertNull(viewModel.panel.value.record)

            LiveTvZapSession.start(listOf(channel), channel, mapOf(channel.key to listOf(program, next)))
            viewModel.onShown(listOf(channel))
            runCurrent()
            assertEquals("Film", viewModel.panel.value.record?.program?.title)
        }
    }
}
