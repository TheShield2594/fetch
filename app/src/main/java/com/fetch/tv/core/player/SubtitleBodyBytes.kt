package com.fetch.tv.core.player

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlin.coroutines.resumeWithException

/** A subtitle body larger than [SubtitleBodyBytes.MAX_BYTES], raw or once decompressed. */
class SubtitleTooLargeException(maxBytes: Int) : IOException("Subtitle larger than $maxBytes bytes")

/**
 * Shared byte handling for subtitle downloads (#727): one size cap, and gzip or zip bodies
 * unwrapped by their magic bytes, since a `.srt.gz` or a zipped pack is often served without
 * `Content-Encoding` and otherwise decodes to garbage and parses empty.
 */
object SubtitleBodyBytes {
    /** Same cap as AutoSync and [SubtitleFileCache]: no real subtitle file comes close. */
    const val MAX_BYTES = 4 * 1024 * 1024

    private const val READ_BUFFER_BYTES = 32 * 1024
    private val SUBTITLE_EXTENSIONS = listOf(".srt", ".ass", ".ssa", ".vtt", ".webvtt", ".sub", ".smi", ".ttml", ".dfxp", ".txt")

    /** Reads at most [maxBytes] from [body]; throws [SubtitleTooLargeException] past that. */
    fun readLimited(body: ResponseBody, maxBytes: Int = MAX_BYTES): ByteArray {
        val declared = body.contentLength()
        if (declared > maxBytes) throw SubtitleTooLargeException(maxBytes)
        return body.byteStream().use { readLimited(it, maxBytes) }
    }

    fun readLimited(stream: InputStream, maxBytes: Int = MAX_BYTES): ByteArray {
        val output = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024).coerceAtLeast(0))
        val buffer = ByteArray(READ_BUFFER_BYTES)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw SubtitleTooLargeException(maxBytes)
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    /**
     * The subtitle text bytes inside [bytes]: gzip is inflated, a zip archive gives its first
     * subtitle-looking entry (else its first file), anything else is returned as is. The
     * decompressed size is capped at [maxBytes] too, so a small bomb cannot fill memory.
     */
    fun unwrap(bytes: ByteArray, maxBytes: Int = MAX_BYTES): ByteArray = when {
        isGzip(bytes) -> GZIPInputStream(bytes.inputStream()).use { readLimited(it, maxBytes) }
        isZip(bytes) -> unzipFirstSubtitle(bytes, maxBytes)
        else -> bytes
    }

    fun isGzip(bytes: ByteArray): Boolean =
        bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0x1F && (bytes[1].toInt() and 0xFF) == 0x8B

    fun isZip(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() &&
            bytes[2].toInt() == 3 && bytes[3].toInt() == 4

    private fun unzipFirstSubtitle(bytes: ByteArray, maxBytes: Int): ByteArray {
        var fallback: ByteArray? = null
        // Every entry is inflated through a bounded read, skipped ones included, against one
        // budget for the whole archive: nextEntry() would otherwise inflate a skipped entry unbounded.
        var budget = maxBytes
        fun readEntry(zip: ZipInputStream): ByteArray =
            readLimited(zip, budget).also { budget -= it.size }
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name.lowercase(Locale.ROOT)
                val content = readEntry(zip)
                if (name.startsWith("__macosx/") || name.substringAfterLast('/').startsWith(".")) continue
                if (SUBTITLE_EXTENSIONS.any { name.endsWith(it) }) return content
                if (fallback == null) fallback = content
            }
        }
        return fallback ?: throw IOException("Zip archive holds no subtitle file")
    }
}

/** An HTTP status from a subtitle host; [retryable] only for statuses that may pass on retry. */
class SubtitleHttpException(val code: Int, message: String) : IOException(message) {
    val retryable: Boolean get() = code == 408 || code == 429 || code >= 500
}

/**
 * Runs the call on OkHttp's dispatcher and cancels it with the coroutine, unlike a blocking
 * `execute()`, which keeps a cancelled download reading until its timeout (#727).
 */
suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            // A call timeout also cancels the Call, so isCanceled() does not mean the coroutine
            // was cancelled: keep the IOException so the download can retry. A cancelled
            // continuation is no longer active and ignores this.
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            // Closed if the caller is cancelled before it receives the response.
            continuation.resume(response) { _ -> response.close() }
        }
    })
}
