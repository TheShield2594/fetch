package com.fetch.tv.core.livetv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the player zaps through (#751). */
class LiveTvLineupTest {
    private val one = LiveTvChannel("s", "a", "tv", "One", number = "101")
    private val two = LiveTvChannel("s", "b", "tv", "Two", number = "102")
    private val three = LiveTvChannel("s", "c", "tv", "Three")
    private val lineup = LiveTvLineup(listOf(one, two, three), currentKey = one.key)

    @After
    fun tearDown() = LiveTvZapSession.clearForTest()

    @Test
    fun `channel up and down step through the guide's order and wrap`() {
        assertEquals(two, lineup.step(1))
        assertEquals(three, lineup.step(-1))
        assertEquals(one, lineup.tunedTo(three).step(1))
    }

    @Test
    fun `a typed number is the channel's own number among numbered channels`() {
        assertEquals(two, lineup.byNumber("102"))
        assertEquals(two, lineup.byNumber("0102"))
        // No place in the list among numbered channels: "3" isn't Three, and Three shows no number.
        assertNull(lineup.byNumber("3"))
        assertNull(lineup.byNumber("9"))
        assertNull(lineup.numberOf(three))
        assertEquals("101", lineup.numberOf(one))
    }

    @Test
    fun `channels without numbers go by their place in the list`() {
        val a = LiveTvChannel("s", "a", "tv", "A")
        val b = LiveTvChannel("s", "b", "tv", "B")
        val unnumbered = LiveTvLineup(listOf(a, b), currentKey = a.key)
        assertEquals(b, unnumbered.byNumber("2"))
        assertEquals("2", unnumbered.numberOf(b))
        assertNull(unnumbered.byNumber("3"))
    }

    @Test
    fun `the number the banner shows tunes that channel`() {
        // A channel numbered 2 and an unnumbered one second in the list: typing 2 can only mean one.
        val numbered = LiveTvChannel("s", "n", "tv", "Numbered", number = "2")
        val plain = LiveTvChannel("s", "p", "tv", "Plain")
        val mixed = LiveTvLineup(listOf(numbered, plain), currentKey = numbered.key)
        mixed.channels.forEach { channel ->
            mixed.numberOf(channel)?.let { shown -> assertEquals(channel, mixed.byNumber(shown)) }
        }
    }

    @Test
    fun `channel 0 is found by typing 0`() {
        val zero = LiveTvChannel("s", "z", "tv", "Zero", number = "00")
        val withZero = LiveTvLineup(listOf(zero, one), currentKey = one.key)
        assertEquals(zero, withZero.byNumber("0"))
        assertEquals(zero, withZero.byNumber("000"))
    }

    @Test
    fun `last channel is the one tuned before`() {
        val tuned = lineup.tunedTo(two)
        assertEquals(one, tuned.previous)
        assertEquals(two, tuned.tunedTo(two).current)
        assertEquals(one, tuned.tunedTo(two).previous)
    }

    @Test
    fun `now and next come from the guide handed over`() {
        val now = LiveTvProgram(one.key, "Now", 0L, 100L)
        val next = LiveTvProgram(one.key, "Next", 100L, 200L)
        val withGuide = lineup.copy(programs = mapOf(one.key to listOf(next, now)))
        assertEquals(now to next, withGuide.nowAndNext(one, 50L))
    }

    @Test
    fun `the session zaps only for the channel it tuned`() {
        LiveTvZapSession.start(listOf(one, two), one, emptyMap())
        assertEquals(one, LiveTvZapSession.lineupFor("a")?.current)
        assertNull(LiveTvZapSession.lineupFor("z"))
        LiveTvZapSession.tuned(two)
        assertEquals(one, LiveTvZapSession.lineupFor("b")?.previous)
    }
}
