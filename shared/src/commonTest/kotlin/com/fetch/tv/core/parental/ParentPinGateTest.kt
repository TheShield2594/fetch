package com.fetch.tv.core.parental

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ParentPinGateTest {
    private var clock = 0L
    private val gate = ParentPinGate { clock }

    @Test
    fun `only a restricted profile other than the main one is guarded - and only when the main profile has a PIN`() {
        assertTrue(ParentPinGate.guarded(profileSlot = 2, profileRestricted = true, parentHasPin = true))
        assertFalse(ParentPinGate.guarded(profileSlot = 2, profileRestricted = true, parentHasPin = false))
        assertFalse(ParentPinGate.guarded(profileSlot = 2, profileRestricted = false, parentHasPin = true))
        assertFalse(ParentPinGate.guarded(profileSlot = 1, profileRestricted = true, parentHasPin = true))
    }

    @Test
    fun `an unlock times out after the window when no guarded screen is open`() {
        gate.markUnlocked(2)
        clock = 60_000L
        assertFalse(gate.needsPin(2, profileRestricted = true, parentHasPin = true))
        clock = ParentPinGate.UNLOCK_WINDOW_MS
        assertTrue(gate.needsPin(2, profileRestricted = true, parentHasPin = true))
    }

    @Test
    fun `an unlock stays open past the window while a guarded screen is open - and locks when the last closes`() {
        gate.markUnlocked(2)
        gate.openScreen("settings")
        gate.openScreen("addons")
        clock = 60 * 60_000L
        assertTrue(gate.isUnlocked(2))
        gate.closeScreen("settings")
        assertTrue(gate.isUnlocked(2))
        gate.closeScreen("addons")
        assertFalse(gate.isUnlocked(2))
        assertEquals(1, gate.locks)
    }

    @Test
    fun `holding a screen open never unlocks a locked gate`() {
        gate.openScreen("settings")
        assertFalse(gate.isUnlocked(2))
        gate.markUnlocked(2)
        gate.lock()
        assertFalse(gate.isUnlocked(2))
    }

    @Test
    fun `an unlock doesn't carry over to another profile`() {
        gate.markUnlocked(2)
        gate.openScreen("settings")
        assertFalse(gate.isUnlocked(3))
        assertTrue(gate.needsPin(3, profileRestricted = true, parentHasPin = true))
    }

    @Test
    fun `a one-off action locks the gate again unless a guarded screen is open`() {
        gate.markUnlocked(2)
        gate.finishedOneOff()
        assertFalse(gate.isUnlocked(2))

        gate.markUnlocked(2)
        gate.openScreen("settings")
        gate.finishedOneOff()
        assertTrue(gate.isUnlocked(2))
    }

    @Test
    fun `locking counts only a gate that was unlocked`() {
        gate.lock()
        assertEquals(0, gate.locks)
        gate.markUnlocked(2)
        gate.lock()
        gate.lock()
        assertEquals(1, gate.locks)
    }

    @Test
    fun `nothing is asked of a profile that isn't guarded`() {
        assertFalse(gate.needsPin(2, profileRestricted = false, parentHasPin = true))
        assertFalse(gate.needsPin(1, profileRestricted = true, parentHasPin = true))
    }
}
