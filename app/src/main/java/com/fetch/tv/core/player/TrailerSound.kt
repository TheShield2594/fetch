package com.fetch.tv.core.player

import android.view.KeyEvent

/** The sound toggle of a playing trailer (#747). */
object TrailerSound {
    /**
     * Keys that flip a playing trailer's sound. Remotes differ: some have a mute key the system
     * leaves to the app, some an audio-track key. No letter key: a trailer can play behind a
     * search field.
     */
    fun isToggleKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_MUTE,
        KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> true
        else -> false
    }

    /** The caller's mute setting, unless the sound key was pressed this session. */
    fun isMuted(callerMuted: Boolean, soundOn: Boolean?): Boolean = soundOn?.not() ?: callerMuted
}
