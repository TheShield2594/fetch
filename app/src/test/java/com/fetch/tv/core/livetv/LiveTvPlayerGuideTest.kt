package com.fetch.tv.core.livetv

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The player's now/next kept current, and its lineup rebuilt after the app was closed (#1688). */
class LiveTvPlayerGuideTest {
    private val source = LiveTvSource.MediaServer("jf", "Jellyfin")
    private val one = LiveTvChannel(source.key, "jf:1", "tv", "One")
    private val two = LiveTvChannel(source.key, "jf:2", "tv", "Two")
    private val hour = 60 * 60 * 1000L
    private var now = 100 * hour
    private var elapsed = 0L

    private val repository = mockk<LiveTvRepository> {
        coEvery { source(source.key) } returns source
        coEvery { channels(source, any()) } returns listOf(one, two)
    }
    private val settings = mockk<LiveTvSettingsDataStore> {
        every { lastChannel } returns flowOf(two)
        coEvery { genre(any()) } returns null
    }
    private val guide = LiveTvPlayerGuide(repository, settings, { elapsed }, { now })

    private fun program(title: String, start: Long) = LiveTvProgram(one.key, title, start, start + hour)

    @After
    fun tearDown() = LiveTvZapSession.clearForTest()

    @Test
    fun `now and next are read again once the copy from tuning runs out`() = runTest {
        LiveTvZapSession.start(listOf(one), one, mapOf(one.key to listOf(program("A", now), program("B", now + hour))))
        guide.refresh(listOf(one))
        coVerify(exactly = 0) { repository.programs(any(), any(), any(), any(), any()) }

        now += hour
        coEvery { repository.programs(source, listOf(one), now, any(), any()) } returns
            listOf(program("B, live", now), program("C", now + hour))
        guide.refresh(listOf(one))
        val lineup = LiveTvZapSession.lineup.value!!
        assertEquals("B, live" to "C", lineup.nowAndNext(one, now).let { it.first?.title to it.second?.title })
        assertEquals(listOf("B, live", "C"), lineup.programs[one.key]?.map { it.title })
    }

    @Test
    fun `a channel whose guide has nothing more is not asked at every banner`() = runTest {
        LiveTvZapSession.start(listOf(one), one, emptyMap())
        coEvery { repository.programs(any(), any(), any(), any(), any()) } throws IllegalStateException("offline")
        guide.refresh(listOf(one))
        guide.refresh(listOf(one))
        coVerify(exactly = 1) { repository.programs(any(), any(), any(), any(), any()) }
        elapsed += 5 * 60 * 1000L
        guide.refresh(listOf(one))
        coVerify(exactly = 2) { repository.programs(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `the lineup is rebuilt around the last channel, and only when that is what plays`() = runTest {
        guide.restoreLineup("something else")
        assertNull(LiveTvZapSession.lineup.value)

        guide.restoreLineup(two.videoId)
        val lineup = LiveTvZapSession.lineupFor(two.videoId)!!
        assertEquals(listOf(one, two), lineup.channels)
        assertEquals(two, lineup.current)
    }

    @Test
    fun `the last channel survives being stored`() {
        val channel = LiveTvLastChannel.of(one.copy(number = "4", logo = "https://logo"))
        assertEquals(channel, LiveTvLastChannel.decode(LiveTvLastChannel.encode(channel)))
        assertNull(LiveTvLastChannel.decode("not json"))
    }
}
