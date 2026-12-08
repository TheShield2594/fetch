package com.fetch.tv.ui.screens.home

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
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

    @Test
    fun `an old pass's delayed snapshot save cannot overwrite the new window's snapshot`() = runBlocking {
        val gate = OlderSeedPublishGate()
        val generation = gate.generation.get()
        var snapshot = "initial"

        // The old pass has passed its check and is mid-save when the window narrows.
        val saving = CompletableDeferred<Unit>()
        val releaseSave = CompletableDeferred<Unit>()
        val oldSave = async(Dispatchers.Default) {
            gate.persistIfCurrent(generation) {
                saving.complete(Unit)
                releaseSave.await()
                snapshot = "old-window"
            }
        }
        saving.await()
        gate.bump()

        // The new window's save waits for the write already under way instead of racing it.
        val newSave = async(Dispatchers.Default) {
            gate.persistIfCurrent(expected = null) { snapshot = "new-window" }
        }
        assertEquals(null, withTimeoutOrNull(200) { newSave.await() })
        releaseSave.complete(Unit)
        assertTrue(oldSave.await())
        assertTrue(newSave.await())
        assertEquals("new-window", snapshot)

        // A save the old pass starts after the change is refused outright.
        assertFalse(gate.persistIfCurrent(generation) { snapshot = "old-window" })
        assertEquals("new-window", snapshot)
    }
}
