package com.fetch.tv.core.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** #727: one cap and gzip/zip unwrapping for subtitle bodies. */
class SubtitleBodyBytesTest {
    private val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray()

    private fun gzip(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray =
        ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                entries.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }.toByteArray()

    @Test
    fun `plain text is returned as is`() {
        assertSame(srt, SubtitleBodyBytes.unwrap(srt))
    }

    @Test
    fun `a gzip body is inflated`() {
        assertArrayEquals(srt, SubtitleBodyBytes.unwrap(gzip(srt)))
    }

    @Test
    fun `a zip gives its subtitle entry, skipping other files`() {
        val archive = zip("readme.nfo" to "release notes".toByteArray(), "Movie.en.srt" to srt)
        assertArrayEquals(srt, SubtitleBodyBytes.unwrap(archive))
    }

    @Test
    fun `a zip with no subtitle extension gives its first file`() {
        assertArrayEquals(srt, SubtitleBodyBytes.unwrap(zip("subtitle" to srt)))
    }

    @Test
    fun `reading stops past the cap`() {
        assertThrows(SubtitleTooLargeException::class.java) {
            SubtitleBodyBytes.readLimited(ByteArray(1025).inputStream(), maxBytes = 1024)
        }
        assertEquals(1024, SubtitleBodyBytes.readLimited(ByteArray(1024).inputStream(), maxBytes = 1024).size)
    }

    @Test
    fun `a gzip that inflates past the cap is refused`() {
        assertThrows(SubtitleTooLargeException::class.java) {
            SubtitleBodyBytes.unwrap(gzip(ByteArray(64 * 1024)), maxBytes = 1024)
        }
    }

    @Test
    fun `skipped zip entries count against the decompression budget`() {
        val archive = zip(".hidden" to ByteArray(64 * 1024), "Movie.srt" to srt)
        assertThrows(SubtitleTooLargeException::class.java) {
            SubtitleBodyBytes.unwrap(archive, maxBytes = 1024)
        }
        assertArrayEquals(srt, SubtitleBodyBytes.unwrap(zip(".hidden" to ByteArray(100), "Movie.srt" to srt), maxBytes = 1024))
    }

    @Test
    fun `only 408, 429 and server errors are retried`() {
        assertEquals(false, SubtitleHttpException(404, "").retryable)
        assertEquals(false, SubtitleHttpException(403, "").retryable)
        assertEquals(true, SubtitleHttpException(408, "").retryable)
        assertEquals(true, SubtitleHttpException(429, "").retryable)
        assertEquals(true, SubtitleHttpException(503, "").retryable)
    }
}
