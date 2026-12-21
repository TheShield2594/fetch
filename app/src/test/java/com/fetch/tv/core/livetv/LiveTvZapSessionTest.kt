package com.fetch.tv.core.livetv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The lineup handed from the guide to the player (#751). */
class LiveTvZapSessionTest {
    private val one = LiveTvChannel("s", "a", "tv", "One", number = "101")
    private val two = LiveTvChannel("s", "b", "tv", "Two", number = "102")

    @After
    fun tearDown() = LiveTvZapSession.clearForTest()

    @Test
    fun `the session zaps only for the channel it tuned`() {
        LiveTvZapSession.start(listOf(one, two), one, emptyMap())
        assertEquals(one, LiveTvZapSession.lineupFor("a")?.current)
        assertNull(LiveTvZapSession.lineupFor("z"))
        LiveTvZapSession.tuned(two)
        assertEquals(one, LiveTvZapSession.lineupFor("b")?.previous)
    }
}
