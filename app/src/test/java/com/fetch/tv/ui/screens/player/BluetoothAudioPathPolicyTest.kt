package com.fetch.tv.ui.screens.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #737: a Bluetooth route change restarts the audio path only when passthrough must move. */
class BluetoothAudioPathPolicyTest {

    private fun needsRestart(
        wasBluetooth: Boolean,
        isBluetooth: Boolean,
        encodedOutputActive: Boolean = false,
        canRestorePassthrough: Boolean = false,
        playbackSpeed: Float = 1f
    ) = BluetoothAudioPathPolicy.needsRestart(
        wasBluetooth, isBluetooth, encodedOutputActive, canRestorePassthrough, playbackSpeed
    )

    @Test
    fun `joining Bluetooth during passthrough switches to PCM`() {
        assertTrue(needsRestart(wasBluetooth = false, isBluetooth = true, encodedOutputActive = true))
    }

    @Test
    fun `joining Bluetooth while already decoding keeps playing`() {
        assertFalse(needsRestart(wasBluetooth = false, isBluetooth = true, encodedOutputActive = false))
    }

    @Test
    fun `leaving Bluetooth with an Atmos track brings passthrough back`() {
        assertTrue(needsRestart(wasBluetooth = true, isBluetooth = false, canRestorePassthrough = true))
    }

    @Test
    fun `leaving Bluetooth with a stereo track keeps playing`() {
        assertFalse(needsRestart(wasBluetooth = true, isBluetooth = false, canRestorePassthrough = false))
    }

    @Test
    fun `leaving Bluetooth away from 1x stays decoded`() {
        assertFalse(
            needsRestart(wasBluetooth = true, isBluetooth = false, canRestorePassthrough = true, playbackSpeed = 1.5f)
        )
    }

    @Test
    fun `no route change, no restart`() {
        assertFalse(needsRestart(wasBluetooth = true, isBluetooth = true, encodedOutputActive = true))
        assertFalse(needsRestart(wasBluetooth = false, isBluetooth = false, canRestorePassthrough = true))
    }
}
