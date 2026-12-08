package com.fetch.tv.ui.screens.home

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OlderSeedPublishGateTest {
    @Test
    fun `a pass publishes while its generation is current`() {
        val gate = OlderSeedPublishGate()
        val generation = gate.generation.get()
        var published = false
        assertTrue(gate.publishIfCurrent(generation) { published = true })
        assertTrue(published)
    }

    @Test
    fun `a pass started under the old window cannot publish after a window change`() {
        val gate = OlderSeedPublishGate()
        val generation = gate.generation.get()
        gate.bump()
        var published = false
        assertFalse(gate.publishIfCurrent(generation) { published = true })
        assertFalse(published)
    }

    @Test
    fun `a window change waits for a publication already under way, then blocks the old pass`() {
        val gate = OlderSeedPublishGate()
        val generation = gate.generation.get()
        val publishing = CountDownLatch(1)
        val releasePublish = CountDownLatch(1)
        val cards = mutableListOf<String>()

        val oldPass = Thread {
            gate.publishIfCurrent(generation) {
                publishing.countDown()
                releasePublish.await(5, TimeUnit.SECONDS)
                cards += "out-of-window"
            }
        }
        oldPass.start()
        assertTrue(publishing.await(5, TimeUnit.SECONDS))

        // The window changes while the old pass is mid-publication.
        val windowChange = Thread {
            gate.bump()
            synchronized(cards) { cards.clear() } // The new window publishes its own cards.
        }
        windowChange.start()
        windowChange.join(200)
        assertTrue("the window change must wait for the publication in progress", windowChange.isAlive)

        releasePublish.countDown()
        oldPass.join(5_000)
        windowChange.join(5_000)
        assertFalse(windowChange.isAlive)
        assertEquals(emptyList<String>(), cards)

        // The old pass's next publication is refused, so it can't restore the dropped card.
        assertFalse(gate.publishIfCurrent(generation) { cards += "out-of-window" })
        assertEquals(emptyList<String>(), cards)
    }
}
