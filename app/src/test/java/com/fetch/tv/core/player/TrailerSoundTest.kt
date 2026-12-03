package com.fetch.tv.core.player

import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailerSoundTest {
    @Test
    fun `caller's mute applies until the sound key is pressed`() {
        assertTrue(TrailerSound.isMuted(callerMuted = true, soundOn = null))
        assertFalse(TrailerSound.isMuted(callerMuted = false, soundOn = null))
    }

    @Test
    fun `the sound key overrides the caller's mute either way`() {
        assertFalse(TrailerSound.isMuted(callerMuted = true, soundOn = true))
        assertTrue(TrailerSound.isMuted(callerMuted = false, soundOn = false))
    }

    @Test
    fun `mute and audio-track keys toggle, letters and D-pad do not`() {
        assertTrue(TrailerSound.isToggleKey(KeyEvent.KEYCODE_MUTE))
        assertTrue(TrailerSound.isToggleKey(KeyEvent.KEYCODE_VOLUME_MUTE))
        assertTrue(TrailerSound.isToggleKey(KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK))
        assertFalse(TrailerSound.isToggleKey(KeyEvent.KEYCODE_M))
        assertFalse(TrailerSound.isToggleKey(KeyEvent.KEYCODE_DPAD_CENTER))
    }
}
