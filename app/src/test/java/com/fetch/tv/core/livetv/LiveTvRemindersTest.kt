package com.fetch.tv.core.livetv

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reminders for a programme (#1680): what is kept, and when the prompt shows. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvRemindersTest {
    private val minute = 60_000L
    private val espn = LiveTvChannel(sourceKey = "iptv", videoId = "espn", type = "tv", name = "ESPN", number = "7", logo = "https://img/espn.png")

    private fun reminder(title: String, start: Long, end: Long, channel: LiveTvChannel = espn) =
        LiveTvReminder.of(channel, LiveTvProgram(channel.key, title, start, end))

    @Test
    fun `a reminder keeps all it takes to tune, and survives storage`() {
        val game = reminder("Bears at Packers", 10, 20)
        assertEquals(espn, game.channel)
        assertEquals(listOf(game), LiveTvReminder.decode(LiveTvReminder.encode(listOf(game))))
        assertEquals(emptyList<LiveTvReminder>(), LiveTvReminder.decode("not json"))
    }

    @Test
    fun `asking twice takes it back, and past ones go`() {
        val past = reminder("Yesterday", 1, 5)
        val game = reminder("Bears at Packers", 20, 30)
        val early = reminder("Pregame", 10, 20)
        val set = LiveTvReminder.toggled(listOf(past, game), early, nowMs = 6)
        assertEquals(listOf(early, game), set)
        // The guide has renamed it since: still the same slot.
        assertEquals(listOf(early), LiveTvReminder.toggled(set, reminder("NFL", 20, 30), nowMs = 6))
    }

    private fun TestScope.shown(
        reminders: MutableStateFlow<List<LiveTvReminder>>,
        enabled: MutableStateFlow<Boolean> = MutableStateFlow(true),
        restricted: MutableStateFlow<Boolean> = MutableStateFlow(false)
    ): Pair<LiveTvReminders, List<String?>> {
        val service = LiveTvReminders(
            enabled = enabled,
            restricted = restricted,
            reminders = reminders,
            remove = { key -> reminders.value = reminders.value.filterNot { it.key == key } },
            clock = { currentTime }
        )
        val seen = mutableListOf<String?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { service.due.collect { seen += it?.title } }
        return service to seen
    }

    @Test
    fun `the prompt shows when the programme starts and goes when it is answered`() = runTest {
        val game = reminder("Bears at Packers", 10 * minute, 60 * minute)
        val (service, seen) = shown(MutableStateFlow(listOf(game)))
        advanceTimeBy(10 * minute - 1)
        assertEquals(listOf<String?>(null), seen)
        advanceTimeBy(2)
        assertEquals(listOf(null, "Bears at Packers"), seen)
        service.done(game)
        runCurrent()
        assertNull(seen.last())
    }

    @Test
    fun `an unanswered prompt goes when the programme ends`() = runTest {
        val (_, seen) = shown(MutableStateFlow(listOf(reminder("Short", 1 * minute, 2 * minute))))
        advanceTimeBy(3 * minute)
        assertEquals(listOf(null, "Short", null), seen)
    }

    @Test
    fun `a profile with limits, or with Live TV off, is never prompted`() = runTest {
        val reminders = MutableStateFlow(listOf(reminder("Bears at Packers", 0, 60 * minute)))
        val restricted = MutableStateFlow(true)
        val enabled = MutableStateFlow(true)
        val (_, seen) = shown(reminders, enabled, restricted)
        runCurrent()
        assertNull(seen.last())
        restricted.value = false
        runCurrent()
        assertEquals("Bears at Packers", seen.last())
        enabled.value = false
        runCurrent()
        assertNull(seen.last())
    }
}
