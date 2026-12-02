package com.fetch.tv.core.player

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The display-mode switch counts as settled only after two readings that both reach the target (#954). */
class DisplayModeConfirmationTest {
    private val ticks = flow {
        while (true) {
            emit(Unit)
            delay(500)
        }
    }

    private suspend fun confirm(reads: List<Int?>): Int? {
        val queue = ArrayDeque(reads)
        return FrameRateUtils.awaitConfirmedMode(
            checks = ticks,
            // Past the scripted reads the display keeps reporting the start mode (0).
            readMode = { if (queue.isEmpty()) 0 else queue.removeFirst() },
            reached = { it == 24 },
            timeoutMs = 4_000,
            confirmDelayMs = 120
        )
    }

    @Test
    fun `two readings at the target confirm it`() = runTest {
        assertEquals(24, confirm(listOf(0, 24, 24)))
    }

    @Test
    fun `a mode that flips back is not confirmed`() = runTest {
        assertNull(confirm(listOf(24, 0)))
    }

    @Test
    fun `a missing confirmation read is no confirmation`() = runTest {
        // Reached, then nothing to confirm with, then the display falls back to the start mode.
        assertNull(confirm(listOf(24, null)))
    }

    @Test
    fun `the display stopping to answer ends the wait unconfirmed`() = runTest {
        assertNull(confirm(listOf(0, null)))
    }

    @Test
    fun `a mode that never arrives times out unconfirmed`() = runTest {
        assertNull(confirm(emptyList()))
    }
}
