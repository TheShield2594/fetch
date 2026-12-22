package com.fetch.tv.domain.livetv

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream

/**
 * Reads an XMLTV document from [input] as it arrives, gzipped or not and in the encoding it
 * declares, keeping the programmes that overlap [fromMs] to [toMs] (see [XmltvReader]). The
 * caller closes [input].
 */
fun XmltvParser.parse(
    input: InputStream,
    fromMs: Long,
    toMs: Long,
    keepDescriptions: Boolean = true,
    catchUpFromMs: Long = fromMs
): XmltvGuide {
    val stream = ungzipped(input)
    val reader = XmltvReader(fromMs, toMs, keepDescriptions, catchUpFromMs)
    val text = InputStreamReader(stream, declaredCharset(stream))
    val buffer = CharArray(PIECE_CHARS)
    while (true) {
        val read = text.read(buffer)
        if (read < 0) break
        reader.feed(String(buffer, 0, read))
    }
    return reader.finish()
}

private const val PIECE_CHARS = 32 * 1024

/** Enough of the file to hold its `<?xml …?>` line. */
private const val DECLARATION_BYTES = 256

private val DECLARED_ENCODING = Regex("""^[^<]*<\?xml[^>]*?encoding\s*=\s*["']([A-Za-z0-9._:-]+)["']""")

private fun ungzipped(input: InputStream): BufferedInputStream {
    val buffered = BufferedInputStream(input)
    val start = buffered.peek(2)
    // The gzip magic number: providers serve `guide.xml.gz` with any content type.
    val zipped = start.size == 2 && start[0] == 0x1f.toByte() && start[1] == 0x8b.toByte()
    return if (zipped) BufferedInputStream(GZIPInputStream(buffered)) else buffered
}

/** The encoding in the byte order mark or the XML declaration; UTF-8 without either, as XML says. */
private fun declaredCharset(stream: BufferedInputStream): Charset {
    val start = stream.peek(DECLARATION_BYTES)
    if (start.size >= 2) {
        val mark = ((start[0].toInt() and 0xff) shl 8) or (start[1].toInt() and 0xff)
        if (mark == 0xFEFF || mark == 0xFFFE) return Charsets.UTF_16
    }
    val name = DECLARED_ENCODING.find(String(start, Charsets.ISO_8859_1))?.groupValues?.get(1) ?: return Charsets.UTF_8
    val charset = runCatching { Charset.forName(name) }.getOrNull() ?: return Charsets.UTF_8
    // This line was readable a byte at a time, so the file isn't UTF-16 whatever it says.
    return if (charset.name().startsWith("UTF-16") || charset.name().startsWith("UTF-32")) Charsets.UTF_8 else charset
}

/** Up to [count] of the next bytes, left to be read again. */
private fun BufferedInputStream.peek(count: Int): ByteArray {
    mark(count)
    val bytes = ByteArray(count)
    var size = 0
    while (size < count) {
        val read = read(bytes, size, count - size)
        if (read < 0) break
        size += read
    }
    reset()
    return bytes.copyOf(size)
}
