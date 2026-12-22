package com.fetch.tv.domain.livetv

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Reading an XMLTV file as it downloads (#684, #1693): gzip, encodings, and memory. */
class XmltvStreamTest {
    // 2026-12-02T12:00:00Z to 2026-12-03T12:00:00Z
    private val from = 1_796_212_800_000L
    private val to = from + 24 * 3_600_000L

    private fun document(encoding: String, title: String) = """<?xml version="1.0" encoding="$encoding"?>
        <tv><channel id="one"><display-name>One</display-name></channel>
        <programme start="20261202180000 +0000" stop="20261202190000 +0000" channel="one"><title>$title</title></programme></tv>"""

    private fun titles(bytes: ByteArray) =
        XmltvParser.parse(ByteArrayInputStream(bytes), from, to).programmesFor("one").map { it.title }

    private fun gzip(bytes: ByteArray) =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    @Test
    fun `a gzipped guide is read the same`() {
        val bytes = document("UTF-8", "Télé").toByteArray()
        assertEquals(listOf("Télé"), titles(bytes))
        assertEquals(listOf("Télé"), titles(gzip(bytes)))
        // Some guides are several gzip files one after the other.
        assertEquals(listOf("Télé"), titles(gzip(bytes.copyOf(100)) + gzip(bytes.copyOfRange(100, bytes.size))))
    }

    @Test
    fun `the encoding the file declares is used`() {
        assertEquals(listOf("Новости"), titles(document("windows-1251", "Новости").toByteArray(charset("windows-1251"))))
        assertEquals(listOf("Télé"), titles(document("ISO-8859-1", "Télé").toByteArray(Charsets.ISO_8859_1)))
        // Java's UTF-16 writes a byte order mark.
        assertEquals(listOf("Новости"), titles(document("UTF-16", "Новости").toByteArray(Charsets.UTF_16)))
        // One nobody knows, or that can't be true, is read as UTF-8.
        assertEquals(listOf("Télé"), titles(document("made-up", "Télé").toByteArray()))
        assertEquals(listOf("Télé"), titles(document("utf-16", "Télé").toByteArray()))
    }

    @Test
    fun `a broken gzip or an empty file is an error`() {
        assertTrue(runCatching { titles(gzip(document("UTF-8", "x").toByteArray()).copyOf(60)) }.isFailure)
        assertFailsWith<IllegalArgumentException> { titles(ByteArray(0)) }
    }

    @Test
    fun `a guide bigger than the memory there is reads as it arrives`() {
        // As many bytes as the whole heap: only a reader that lets go of what it has read gets through.
        val outside = """<programme start="20261101180000 +0000" stop="20261101190000 +0000" channel="one"><title>Old</title><desc>${"x".repeat(4_000)}</desc></programme>
""".toByteArray()
        val head = document("UTF-8", "Now").substringBefore("</tv>").toByteArray()
        val count = (Runtime.getRuntime().maxMemory() / outside.size + 1).coerceAtMost(300_000)
        val guide = XmltvParser.parse(Repeating(head, outside, count, "</tv>".toByteArray()), from, to)
        assertEquals(listOf("Now"), guide.programmesFor("one").map { it.title })
    }

    /** [head], then [body] [count] times, then [tail], made as it is read. */
    private class Repeating(head: ByteArray, private val body: ByteArray, private var count: Long, private val tail: ByteArray) : InputStream() {
        private var current = head
        private var at = 0
        private var ended = false

        private fun ready(): Boolean {
            while (at >= current.size) {
                at = 0
                when {
                    count > 0 -> { count--; current = body }
                    !ended -> { ended = true; current = tail }
                    else -> return false
                }
            }
            return true
        }

        override fun read(): Int = if (ready()) current[at++].toInt() and 0xff else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (!ready()) return -1
            val size = minOf(len, current.size - at)
            current.copyInto(b, off, at, at + size)
            at += size
            return size
        }
    }
}
