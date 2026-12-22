package com.fetch.tv.core.nativelibs

import androidx.media3.common.C
import androidx.media3.decoder.av1.Gav1Decoder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The AV1 decoder decodes a real stream (#1728). Loading isn't enough: the arm64 library loaded, but
 * refused to start on every device ("Neon is not supported"), because of how it was compiled.
 *
 * CI's emulators are x86, so there this guards the other ABIs; run it on an arm64 device after
 * rebuilding the library. `sample_av1.ivf` is a generated test pattern, 24 frames of 160x90.
 */
@RunWith(AndroidJUnit4::class)
class Av1DecodeTest {
    @Test
    fun decodesEveryFrame() {
        val units = temporalUnits(
            InstrumentationRegistry.getInstrumentation().context.assets.open("media/sample_av1.ivf").use { it.readBytes() }
        )
        val decoder = Gav1Decoder(4, 4, units.maxOf { it.size }, 1)
        try {
            decoder.setOutputMode(C.VIDEO_OUTPUT_MODE_YUV)
            var sent = 0
            val sizes = mutableListOf<Pair<Int, Int>>()
            val deadline = System.nanoTime() + 30_000_000_000L
            while (sizes.size < units.size && System.nanoTime() < deadline) {
                if (sent < units.size) {
                    decoder.dequeueInputBuffer()?.let { input ->
                        val unit = units[sent]
                        input.timeUs = sent * 41_666L
                        input.ensureSpaceForWrite(unit.size)
                        input.data!!.put(unit)
                        input.flip()
                        decoder.queueInputBuffer(input)
                        sent++
                    }
                }
                val output = decoder.dequeueOutputBuffer()
                if (output == null) {
                    Thread.sleep(2)
                } else {
                    sizes += output.width to output.height
                    output.release()
                }
            }
            assertEquals(List(units.size) { 160 to 90 }, sizes)
        } finally {
            decoder.release()
        }
    }

    /** The AV1 data in an IVF file: a 32-byte header, then each unit after its size and timestamp. */
    private fun temporalUnits(ivf: ByteArray): List<ByteArray> {
        val data = ByteBuffer.wrap(ivf).order(ByteOrder.LITTLE_ENDIAN)
        data.position(32)
        return buildList {
            while (data.remaining() > 12) {
                val unit = ByteArray(data.getInt())
                data.position(data.position() + 8)
                data.get(unit)
                add(unit)
            }
        }
    }
}
