@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The player's volume boost and Night mode for ExoPlayer's PCM path (#633). The boost goes through
 * a soft-knee peak limiter instead of being hard-clipped, and Night mode adds an RMS compressor
 * ahead of it; see [AudioDynamics]. Handles 16-bit and float PCM in any channel count, adds no
 * latency, and holds no audio back, so flush, reset and end of stream lose nothing.
 */
internal class GainAudioProcessor : BaseAudioProcessor() {

    @Volatile
    private var gainDb: Int = AUDIO_AMPLIFICATION_MIN_DB

    @Volatile
    private var gainScale: Float = 1f

    @Volatile
    private var nightMode: Boolean = false

    private val dynamics = AudioDynamics()

    fun setGainDb(db: Int) {
        val clampedDb = db.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
        gainDb = clampedDb
        gainScale = AudioDynamics.boostDbToLinear(clampedDb)
    }

    fun setNightModeEnabled(enabled: Boolean) {
        nightMode = enabled
    }

    fun isGainEnabled(): Boolean {
        return gainDb != AUDIO_AMPLIFICATION_MIN_DB
    }

    fun isNightModeEnabled(): Boolean = nightMode

    /** Whether the processor changes the audio at all; a change here needs the sink reconfigured. */
    fun isProcessingEnabled(): Boolean = isGainEnabled() || nightMode

    override fun isActive(): Boolean {
        return super.isActive() && isProcessingEnabled()
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_FLOAT -> inputAudioFormat
            else -> AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return

        val outputBuffer = replaceOutputBuffer(inputBuffer.remaining())
        val scale = gainScale
        val night = nightMode

        if (scale == 1f && !night) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> processPcm16(inputBuffer, outputBuffer, channels, scale, night)
            C.ENCODING_PCM_FLOAT -> processPcmFloat(inputBuffer, outputBuffer, channels, scale, night)
            else -> outputBuffer.put(inputBuffer)
        }
        // A trailing partial frame (never expected) passes through untouched.
        if (inputBuffer.hasRemaining()) {
            outputBuffer.put(inputBuffer)
        }
        outputBuffer.flip()
    }

    private fun processPcm16(
        input: ByteBuffer,
        output: ByteBuffer,
        channels: Int,
        boost: Float,
        night: Boolean
    ) {
        val frameBytes = channels * 2
        var position = input.position()
        val end = position + (input.remaining() / frameBytes) * frameBytes
        while (position < end) {
            var peak = 0f
            var maxSquare = 0f
            for (channel in 0 until channels) {
                val sample = input.getShort(position + channel * 2) * PCM16_TO_FLOAT
                val magnitude = abs(sample)
                if (magnitude > peak) peak = magnitude
                val square = sample * sample
                if (square > maxSquare) maxSquare = square
            }
            val gain = dynamics.frameGain(peak, maxSquare, night, boost)
            for (channel in 0 until channels) {
                val scaled = (input.getShort(position + channel * 2) * gain).roundToInt()
                output.putShort(scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
            position += frameBytes
        }
        input.position(end)
    }

    private fun processPcmFloat(
        input: ByteBuffer,
        output: ByteBuffer,
        channels: Int,
        boost: Float,
        night: Boolean
    ) {
        val frameBytes = channels * 4
        var position = input.position()
        val end = position + (input.remaining() / frameBytes) * frameBytes
        while (position < end) {
            var peak = 0f
            var maxSquare = 0f
            for (channel in 0 until channels) {
                val sample = finiteOrSilence(input.getFloat(position + channel * 4))
                val magnitude = abs(sample)
                if (magnitude > peak) peak = magnitude
                val square = sample * sample
                if (square > maxSquare) maxSquare = square
            }
            val gain = dynamics.frameGain(peak, maxSquare, night, boost)
            for (channel in 0 until channels) {
                output.putFloat(finiteOrSilence(input.getFloat(position + channel * 4)) * gain)
            }
            position += frameBytes
        }
        input.position(end)
    }

    override fun onFlush() {
        // inputAudioFormat is the newly applied format here; nothing is buffered, so nothing to drain.
        dynamics.configure(inputAudioFormat.sampleRate)
    }

    override fun onReset() {
        // The boost and Night mode are the user's settings and outlive a sink reset.
        dynamics.reset()
    }

    private companion object {
        const val PCM16_TO_FLOAT = 1f / 32768f

        fun finiteOrSilence(sample: Float): Float = if (sample.isFinite()) sample else 0f
    }
}
