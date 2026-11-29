package com.fetch.tv.ui.screens.player

/**
 * Whether a speed change must restart the ExoPlayer audio path.
 *
 * A passthrough (bitstream) track cannot change speed, so [PlaybackSpeedAwareAudioSink] decodes it
 * to PCM away from 1x. Media3 only picks passthrough or decode when the audio renderer is enabled:
 * a capabilities change that keeps the same track selected is a no-op, so without a restart the
 * renderer keeps the bitstream (speed stays 1x) or keeps PCM after returning to 1x.
 */
internal object PlaybackSpeedAudioPathPolicy {
    fun needsRestart(
        oldSpeed: Float,
        newSpeed: Float,
        encodedOutputActive: Boolean,
        canRestorePassthrough: Boolean
    ): Boolean {
        val wasNormal = oldSpeed == 1f
        val isNormal = newSpeed == 1f
        return when {
            wasNormal && !isNormal -> encodedOutputActive
            !wasNormal && isNormal -> canRestorePassthrough && !encodedOutputActive
            else -> false
        }
    }
}

/**
 * Whether a Bluetooth route change must restart the ExoPlayer audio path (#737).
 *
 * Same reason as [PlaybackSpeedAudioPathPolicy]: re-announcing capabilities while the same track
 * stays selected does not re-pick passthrough or decode. Joining Bluetooth while a bitstream plays
 * must switch it to PCM; leaving Bluetooth while decoding a passthrough-capable track at 1x should
 * hand it back to the receiver (Atmos, DTS).
 */
internal object BluetoothAudioPathPolicy {
    fun needsRestart(
        wasBluetooth: Boolean,
        isBluetooth: Boolean,
        encodedOutputActive: Boolean,
        canRestorePassthrough: Boolean,
        playbackSpeed: Float
    ): Boolean = when {
        !wasBluetooth && isBluetooth -> encodedOutputActive
        wasBluetooth && !isBluetooth -> canRestorePassthrough && !encodedOutputActive && playbackSpeed == 1f
        else -> false
    }
}
