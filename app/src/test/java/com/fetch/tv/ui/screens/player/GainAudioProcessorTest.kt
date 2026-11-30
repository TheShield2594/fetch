@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** The boost's limiter and Night mode's compressor (#633). */
class GainAudioProcessorTest {

    private val sampleRate = 48_000

    private fun processor(encoding: Int, channels: Int, gainDb: Int, nightMode: Boolean = false) =
        GainAudioProcessor().apply {
            setGainDb(gainDb)
            setNightModeEnabled(nightMode)
            configure(AudioProcessor.AudioFormat(sampleRate, channels, encoding))
            flush()
        }

    private fun sine(amplitude: Float, frames: Int, frequency: Double = 1_000.0) =
        FloatArray(frames) { amplitude * sin(2 * PI * frequency * it / sampleRate).toFloat() }

    /** Interleaves [mono] into [channels] identical channels. */
    private fun interleave(mono: FloatArray, channels: Int) =
        FloatArray(mono.size * channels) { mono[it / channels] }

    // Chunks hold whole frames for every channel count used here (1, 2, 6, 8), as Media3's buffers do.
    private fun runFloat(processor: GainAudioProcessor, samples: FloatArray, chunk: Int = 4_800): FloatArray {
        val out = ArrayList<Float>(samples.size)
        var offset = 0
        while (offset < samples.size) {
            val count = minOf(chunk, samples.size - offset)
            val input = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder())
            for (i in 0 until count) input.putFloat(samples[offset + i])
            input.flip()
            processor.queueInput(input)
            assertFalse("input fully consumed", input.hasRemaining())
            val output = processor.output
            while (output.hasRemaining()) out += output.float
            offset += count
        }
        return out.toFloatArray()
    }

    private fun runPcm16(processor: GainAudioProcessor, samples: ShortArray, chunk: Int = 4_800): ShortArray {
        val out = ArrayList<Short>(samples.size)
        var offset = 0
        while (offset < samples.size) {
            val count = minOf(chunk, samples.size - offset)
            val input = ByteBuffer.allocateDirect(count * 2).order(ByteOrder.nativeOrder())
            for (i in 0 until count) input.putShort(samples[offset + i])
            input.flip()
            processor.queueInput(input)
            val output = processor.output
            while (output.hasRemaining()) out += output.short
            offset += count
        }
        return out.toShortArray()
    }

    private fun rmsDb(samples: FloatArray, from: Int = 0, to: Int = samples.size): Double {
        var sum = 0.0
        for (i in from until to) sum += samples[i].toDouble() * samples[i]
        return 20 * log10(sqrt(sum / (to - from)))
    }

    @Test
    fun `a full-scale sine at the maximum boost never exceeds full scale, float`() {
        for (channels in listOf(1, 2, 6, 8)) {
            for (night in listOf(false, true)) {
                val p = processor(C.ENCODING_PCM_FLOAT, channels, AUDIO_AMPLIFICATION_MAX_DB, night)
                val out = runFloat(p, interleave(sine(1f, sampleRate), channels))
                assertEquals(sampleRate * channels, out.size)
                val peak = out.maxOf { abs(it) }
                assertTrue("channels=$channels night=$night peak=$peak", peak < 1f)
                // The ceiling, give or take float rounding.
                assertTrue("channels=$channels night=$night peak=$peak", peak <= AudioDynamics.LIMITER_CEILING + 1e-5f)
            }
        }
    }

    @Test
    fun `a full-scale sine at the maximum boost never clips, 16-bit`() {
        for (channels in listOf(1, 2, 6)) {
            val mono = sine(1f, sampleRate, frequency = 50.0)
            val samples = ShortArray(mono.size * channels) {
                (mono[it / channels] * Short.MAX_VALUE).toInt().toShort()
            }
            val p = processor(C.ENCODING_PCM_16BIT, channels, AUDIO_AMPLIFICATION_MAX_DB)
            val out = runPcm16(p, samples)
            assertEquals(samples.size, out.size)
            val ceiling = (AudioDynamics.LIMITER_CEILING * 32768).toInt() + 1
            val peak = out.maxOf { abs(it.toInt()) }
            assertTrue("channels=$channels peak=$peak", peak <= ceiling)
            // Clipped audio would sit at the rails for runs of samples.
            assertTrue(out.none { it == Short.MAX_VALUE || it == Short.MIN_VALUE })
        }
    }

    @Test
    fun `a quiet signal gets the configured boost`() {
        val input = sine(0.05f, sampleRate)
        for (db in listOf(3, 6, 10)) {
            val out = runFloat(processor(C.ENCODING_PCM_FLOAT, 1, db), input)
            assertEquals(db.toDouble(), rmsDb(out) - rmsDb(input), 0.05)
        }
        val pcm16 = ShortArray(input.size) { (input[it] * 32767).toInt().toShort() }
        val out16 = runPcm16(processor(C.ENCODING_PCM_16BIT, 2, 6), pcm16)
        val ratio = out16.maxOf { abs(it.toInt()) }.toDouble() / pcm16.maxOf { abs(it.toInt()) }
        assertEquals(6.0, 20 * log10(ratio), 0.1)
    }

    @Test
    fun `night mode narrows the gap between quiet and loud passages`() {
        val quietIn = sine(0.02f, sampleRate) // about -37 dBFS RMS
        val loudIn = sine(0.9f, sampleRate) // about -4 dBFS RMS
        val inputRange = rmsDb(loudIn) - rmsDb(quietIn)

        val night = processor(C.ENCODING_PCM_FLOAT, 2, 0, nightMode = true)
        val quietOut = runFloat(night, interleave(quietIn, 2))
        val loudOut = runFloat(night, interleave(loudIn, 2))
        // Measured after the attack and release have settled.
        val settled = sampleRate // half of each 2-channel second
        val outputRange = rmsDb(loudOut, from = settled) - rmsDb(quietOut, from = settled)

        assertTrue("range in=$inputRange out=$outputRange", outputRange < inputRange - 15)
        // Quiet passages come up by the makeup gain.
        assertEquals(
            AudioDynamics.NIGHT_MODE_MAKEUP_DB.toDouble(),
            rmsDb(quietOut, from = settled) - rmsDb(quietIn),
            0.5
        )
    }

    @Test
    fun `no boost and no night mode leaves the processor out of the chain`() {
        val p = processor(C.ENCODING_PCM_FLOAT, 2, 0)
        assertFalse(p.isActive)
        assertFalse(p.isProcessingEnabled())
        p.setNightModeEnabled(true)
        assertTrue(p.isProcessingEnabled())
        p.setNightModeEnabled(false)
        p.setGainDb(4)
        assertTrue(p.isProcessingEnabled())
    }

    @Test
    fun `unsupported encodings are not processed`() {
        val p = GainAudioProcessor().apply { setGainDb(6) }
        p.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_24BIT))
        p.flush()
        assertFalse(p.isActive)
    }

    @Test
    fun `flush forgets the limiter's gain reduction`() {
        val p = processor(C.ENCODING_PCM_FLOAT, 1, AUDIO_AMPLIFICATION_MAX_DB)
        runFloat(p, sine(1f, sampleRate / 10))
        val quiet = FloatArray(32) { 0.05f }

        // Right after a loud burst the limiter is still holding the gain down...
        val held = runFloat(p, quiet)
        assertTrue(held.first() < 0.05f * 3.1f)

        // ...but a flush (a seek) starts from unity, with the full boost on the first sample.
        p.flush()
        val fresh = runFloat(p, quiet)
        assertEquals(0.05f * AudioDynamics.boostDbToLinear(AUDIO_AMPLIFICATION_MAX_DB), fresh.first(), 1e-4f)
    }

    @Test
    fun `reset keeps the settings but clears the state`() {
        val p = processor(C.ENCODING_PCM_FLOAT, 2, 6, nightMode = true)
        runFloat(p, interleave(sine(1f, sampleRate / 10), 2))
        p.reset()
        assertTrue(p.isGainEnabled())
        assertTrue(p.isNightModeEnabled())
        p.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_FLOAT))
        p.flush()
        assertTrue(p.isActive)
        val out = runFloat(p, floatArrayOf(0.01f, 0.01f))
        val expected = 0.01f * AudioDynamics.boostDbToLinear(6) *
            AudioDynamics.dbToLinear(AudioDynamics.NIGHT_MODE_MAKEUP_DB)
        assertEquals(expected, out[0], 1e-4f)
    }

    @Test
    fun `nothing is held back, so end of stream loses no samples`() {
        val p = processor(C.ENCODING_PCM_FLOAT, 2, 10, nightMode = true)
        val input = interleave(sine(0.5f, 1_001), 2)
        val out = runFloat(p, input, chunk = 334) // odd chunks: frames never straddle
        assertEquals(input.size, out.size)
        p.queueEndOfStream()
        assertFalse(p.output.hasRemaining())
        assertTrue(p.isEnded)
    }

    @Test
    fun `non-finite float samples come out as silence`() {
        val p = processor(C.ENCODING_PCM_FLOAT, 1, 6)
        val out = runFloat(p, floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, 0.1f))
        assertEquals(0f, out[0])
        assertEquals(0f, out[1])
        assertTrue(out[2].isFinite())
    }
}
