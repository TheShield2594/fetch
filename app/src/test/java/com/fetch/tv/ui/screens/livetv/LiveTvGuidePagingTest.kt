package com.fetch.tv.ui.screens.livetv

import androidx.lifecycle.ViewModelStore
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvProgram
import com.fetch.tv.core.livetv.LiveTvRepository
import com.fetch.tv.core.livetv.LiveTvSource
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.ContentType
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scrolling the guide through the day, and loading only what it shows (#684). */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvGuidePagingTest {
    private val slot = LiveTvGuideWindow.SLOT_MS
    private val now = 1_796_000_000_000L + 7 * 60_000L
    private val nowSlot = LiveTvGuideWindow.startFor(now)

    @Test
    fun `the window moves by half hours between now and a day ahead`() {
        assertEquals(nowSlot + slot, LiveTvGuideWindow.shift(nowSlot, 1, now))
        assertEquals(nowSlot, LiveTvGuideWindow.shift(nowSlot, -1, now))
        val last = LiveTvGuideWindow.latestStart(now)
        assertEquals(nowSlot + LiveTvGuideWindow.MAX_AHEAD_MS, last + LiveTvGuideWindow.WIDTH_MS)
        assertEquals(last, LiveTvGuideWindow.shift(last, 1, now))
        assertEquals(nowSlot, LiveTvGuideWindow.clamp(nowSlot - 4 * slot, now))
        assertEquals(last, LiveTvGuideWindow.clamp(last + 10 * slot, now))
    }

    @Test
    fun `left at the first block and right at the last move the window, others move focus`() {
        val later = nowSlot + 4 * slot
        assertEquals(later - slot, LiveTvGuideWindow.edgeShift(left = true, firstBlock = true, lastBlock = false, windowStartMs = later, nowMs = now))
        assertEquals(later + slot, LiveTvGuideWindow.edgeShift(left = false, firstBlock = false, lastBlock = true, windowStartMs = later, nowMs = now))
        assertNull(LiveTvGuideWindow.edgeShift(left = true, firstBlock = false, lastBlock = true, windowStartMs = later, nowMs = now))
        assertNull(LiveTvGuideWindow.edgeShift(left = false, firstBlock = true, lastBlock = false, windowStartMs = later, nowMs = now))
        // At either end the press goes on to move focus (to the channel column, say).
        assertNull(LiveTvGuideWindow.edgeShift(left = true, firstBlock = true, lastBlock = true, windowStartMs = nowSlot, nowMs = now))
        val last = LiveTvGuideWindow.latestStart(now)
        assertNull(LiveTvGuideWindow.edgeShift(left = false, firstBlock = true, lastBlock = true, windowStartMs = last, nowMs = now))
    }

    @Test
    fun `loaded programmes are merged by channel and start`() {
        val old = mapOf("a" to listOf(LiveTvProgram("a", "Old", 0, 10), LiveTvProgram("a", "Keep", 10, 20)))
        val merged = LiveTvGuideWindow.merge(old, listOf(LiveTvProgram("a", "New", 0, 10), LiveTvProgram("a", "Later", 20, 30), LiveTvProgram("b", "B", 5, 6)))
        assertEquals(listOf("New", "Keep", "Later"), merged["a"]?.map { it.title })
        assertEquals(listOf("B"), merged["b"]?.map { it.title })
        assertEquals(old, LiveTvGuideWindow.merge(old, emptyList()))
    }

    @Test
    fun `an addon's guide is asked for the rows on screen once per window`() {
        val channels = (1..30).map { LiveTvChannel("addon", "c$it", "tv", "C$it") }
        // A server's guide is one request for every channel.
        assertEquals(30, LiveTvGuideWindow.channelsToLoad(channels, perRow = false, visibleKeys = null, requested = emptySet(), windowStartMs = 0).size)
        // Before layout, the first screenful.
        assertEquals(LiveTvGuideWindow.FIRST_SCREENFUL, LiveTvGuideWindow.channelsToLoad(channels, true, null, emptySet(), 0).size)
        val visible = channels.subList(12, 18).map { it.key }.toSet()
        val requested = setOf(LiveTvGuideWindow.requestKey(0, channels[12].key))
        assertEquals(channels.subList(13, 18), LiveTvGuideWindow.channelsToLoad(channels, true, visible, requested, 0))
        // A new window asks again.
        assertEquals(6, LiveTvGuideWindow.channelsToLoad(channels, true, visible, requested, slot).size)
    }

    private val addonSource = LiveTvSource.AddonCatalog(
        Addon(
            id = "iptv", name = "IPTV", version = "1", description = null, logo = null,
            baseUrl = "https://iptv.example", catalogs = emptyList(), types = emptyList(), resources = emptyList()
        ),
        CatalogDescriptor(type = ContentType.fromString("tv"), rawType = "tv", id = "channels", name = "Channels")
    )
    private val addonChannels = (1..25).map { LiveTvChannel(addonSource.key, "iptv:$it", "tv", "Ch $it") }

    private fun TestScope.withViewModel(repository: LiveTvRepository, block: (LiveTvViewModel) -> Unit) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        try {
            val settings = mockk<com.fetch.tv.core.livetv.LiveTvSettingsDataStore>(relaxed = true) {
                every { favourites } returns kotlinx.coroutines.flow.flowOf(emptySet())
                coEvery { genre(any()) } returns null
            }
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
        coEvery { sources() } returns listOf(addonSource)
        coEvery { channels(addonSource) } returns addonChannels
        coEvery { recordings() } returns emptyList()
        coEvery { programs(addonSource, any(), any(), any()) } answers {
            val asked = secondArg<List<LiveTvChannel>>()
            val from = thirdArg<Long>()
            asked.map { LiveTvProgram(it.key, "On ${it.name}", from, from + 3_600_000L) }
        }
    }

    @Test
    fun `an addon guide loads the first screenful, then rows as they scroll into view`() = runTest {
        val repository = repository()
        withViewModel(repository) { viewModel ->
            val start = viewModel.state.value.windowStartMs
            coVerify(exactly = 1) { repository.programs(addonSource, addonChannels.take(LiveTvGuideWindow.FIRST_SCREENFUL), start, any()) }

            viewModel.onVisibleChannels(addonChannels.subList(8, 16).map { it.key }.toSet())
            runCurrent()
            // Rows 9 and 10 were already loaded.
            coVerify(exactly = 1) { repository.programs(addonSource, addonChannels.subList(10, 16), start, any()) }
            assertEquals(16, viewModel.state.value.programs.size)

            // The same rows again ask for nothing.
            viewModel.onVisibleChannels(addonChannels.subList(8, 16).map { it.key }.toSet() + addonChannels[0].key)
            runCurrent()
            coVerify(exactly = 2) { repository.programs(addonSource, any(), any(), any()) }
        }
    }

    @Test
    fun `right at a row's end moves the window on and loads it, left back again`() = runTest {
        val repository = repository()
        withViewModel(repository) { viewModel ->
            val start = viewModel.state.value.windowStartMs
            val clock = start + 60_000L
            assertFalse(viewModel.onGuideEdge(left = true, firstBlock = true, lastBlock = false, nowMs = clock))

            assertTrue(viewModel.onGuideEdge(left = false, firstBlock = false, lastBlock = true, nowMs = clock))
            runCurrent()
            assertEquals(start + slot, viewModel.state.value.windowStartMs)
            coVerify { repository.programs(addonSource, any(), start + slot, start + slot + LiveTvGuideWindow.WIDTH_MS) }
            // Programmes from both windows are kept, so moving back shows them at once.
            assertEquals(2, viewModel.state.value.programs[addonChannels[0].key]?.size)

            assertFalse(viewModel.onGuideEdge(left = false, firstBlock = false, lastBlock = false, nowMs = clock))
            assertTrue(viewModel.onGuideEdge(left = true, firstBlock = true, lastBlock = false, nowMs = clock))
            runCurrent()
            assertEquals(start, viewModel.state.value.windowStartMs)
        }
    }

    @Test
    fun `the guide goes back before now only with programmes to watch again, and a moved window stays`() = runTest {
        val repository = repository()
        var catchUp: String? = null
        coEvery { repository.programs(addonSource, any(), any(), any()) } answers {
            val from = thirdArg<Long>()
            secondArg<List<LiveTvChannel>>().map { LiveTvProgram(it.key, "On ${it.name}", from, from + 3_600_000L, catchUpUrl = catchUp) }
        }
        withViewModel(repository) { viewModel ->
            val start = viewModel.state.value.windowStartMs
            assertFalse(viewModel.onGuidePage(back = true, nowMs = start))
            assertEquals(0L, viewModel.state.value.behindMs)

            catchUp = "https://iptv/again.m3u8"
            viewModel.retryGuide()
            runCurrent()
            assertEquals(LiveTvGuideWindow.CATCH_UP_MS, viewModel.state.value.behindMs)
            assertTrue(viewModel.onGuideEdge(left = true, firstBlock = true, lastBlock = false, nowMs = start))
            runCurrent()
            assertEquals(start - slot, viewModel.state.value.windowStartMs)

            // The half hour passes: a window moved back stays where it is.
            viewModel.refreshGuideIfStale(start + slot + 1)
            runCurrent()
            assertEquals(start - slot, viewModel.state.value.windowStartMs)
        }
    }
}
