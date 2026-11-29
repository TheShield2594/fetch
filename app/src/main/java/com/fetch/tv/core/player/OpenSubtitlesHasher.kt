package com.fetch.tv.core.player

import com.fetch.tv.ui.screens.player.PlayerMediaSourceFactory
import com.fetch.tv.ui.screens.player.PlayerPlaybackNetworking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InputStream

/**
 * Calculates the OpenSubtitles file hash for a video stream.
 * Algorithm: hash = fileSize + sum of first 64KB longs + sum of last 64KB longs (little-endian)
 * https://trac.opensubtitles.org/projects/opensubtitles/wiki/HashSourceCodes
 */
object OpenSubtitlesHasher {

    private const val CHUNK_SIZE = 65536L // 64 KB
    private const val LONG_SIZE = 8

    data class Result(val hash: String, val fileSize: Long)

    suspend fun compute(
        url: String,
        headers: Map<String, String>,
        client: OkHttpClient = PlayerPlaybackNetworking.createHttpClient(headers)
    ): Result? = withContext(Dispatchers.IO) {
        try {
            val fileSize = getContentLength(url, headers, client) ?: return@withContext null
            if (fileSize < CHUNK_SIZE * 2) return@withContext null

            var hash = fileSize
            hash += readChunkSum(url, headers, offset = 0, length = CHUNK_SIZE, client = client)
            hash += readChunkSum(url, headers, offset = fileSize - CHUNK_SIZE, length = CHUNK_SIZE, client = client)

            Result(
                hash = "%016x".format(hash),
                fileSize = fileSize
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun getContentLength(
        url: String,
        headers: Map<String, String>,
        client: OkHttpClient
    ): Long? {
        val requestBuilder = Request.Builder()
            .url(url)
            .head()
        headers.forEach { (k, v) ->
            if (!k.equals("Range", ignoreCase = true)) {
                requestBuilder.header(k, v)
            }
        }
        if (headers.none { it.key.equals("User-Agent", ignoreCase = true) }) {
            requestBuilder.header("User-Agent", PlayerMediaSourceFactory.DEFAULT_USER_AGENT)
        }

        return try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return null
                val lenStr = response.header("Content-Length")
                val len = lenStr?.toLongOrNull() ?: response.body?.contentLength()
                if (len == null) return null
                if (len > 0) len else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readChunkSum(
        url: String,
        headers: Map<String, String>,
        offset: Long,
        length: Long,
        client: OkHttpClient
    ): Long {
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
            .header("Range", "bytes=$offset-${offset + length - 1}")
        headers.forEach { (k, v) ->
            if (!k.equals("Range", ignoreCase = true)) {
                requestBuilder.header(k, v)
            }
        }
        if (headers.none { it.key.equals("User-Agent", ignoreCase = true) }) {
            requestBuilder.header("User-Agent", PlayerMediaSourceFactory.DEFAULT_USER_AGENT)
        }

        val request = requestBuilder.build()
        client.newCall(request).execute().use { response ->
            // A failed chunk fails the hash (#727): summing 0, or the file's first 64 KB from a
            // server that ignored Range, gives a wrong hash that is then saved.
            if (!rangeResponseUsable(response.code, response.header("Content-Range"), offset)) {
                throw java.io.IOException("Range $offset not honoured (HTTP ${response.code})")
            }
            val stream: InputStream = response.body?.byteStream()
                ?: throw java.io.IOException("Empty body for range $offset")
            return chunkSum(stream, length)
                ?: throw java.io.IOException("Short read for range $offset")
        }
    }

    /**
     * Whether a response to `Range: bytes=[offset]-…` holds the bytes from [offset]: a 206 whose
     * Content-Range starts there, or a plain 200 only for offset 0 (the whole file from its start).
     * A 206 that does not say where its bytes start is not trusted past offset 0.
     */
    internal fun rangeResponseUsable(code: Int, contentRange: String?, offset: Long): Boolean = when (code) {
        206 -> {
            val start = contentRange
                ?.let { CONTENT_RANGE_START.find(it)?.groupValues?.get(1)?.toLongOrNull() }
            if (start == null) offset == 0L else start == offset
        }
        200 -> offset == 0L
        else -> false
    }

    /** Sum of the little-endian longs in the first [length] bytes, or null if the stream ends first. */
    internal fun chunkSum(stream: InputStream, length: Long): Long? {
        val buf = ByteArray(LONG_SIZE)
        var sum = 0L
        var remaining = length
        while (remaining >= LONG_SIZE) {
            var read = 0
            while (read < LONG_SIZE) {
                val n = stream.read(buf, read, LONG_SIZE - read)
                if (n < 0) return null
                read += n
            }
            sum += buf.toLongLE()
            remaining -= LONG_SIZE
        }
        return sum
    }

    private val CONTENT_RANGE_START = Regex("""bytes\s+(\d+)-""", RegexOption.IGNORE_CASE)

    private fun ByteArray.toLongLE(): Long {
        var v = 0L
        for (i in 0 until LONG_SIZE) v = v or ((this[i].toLong() and 0xFF) shl (i * 8))
        return v
    }
}
