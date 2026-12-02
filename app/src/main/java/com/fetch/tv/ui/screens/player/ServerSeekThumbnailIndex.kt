package com.fetch.tv.ui.screens.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.fetch.tv.data.mediaserver.ServerSeekThumbnails
import java.nio.ByteBuffer
import java.nio.ByteOrder
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A media server's own scrub thumbnails for the item playing (#659): Jellyfin trickplay tiles,
 * or a BIF index from Plex or Emby. Read on the seek-thumbnail worker's thread only.
 */
internal interface ServerSeekThumbnailIndex {
    /** The thumbnail nearest at or before [positionMs], with its own time; null when there is none. */
    fun frameAt(positionMs: Long): ServerThumbnail?

    companion object {
        fun create(
            source: ServerSeekThumbnails,
            http: OkHttpClient,
            retries: () -> DownloadRetryGate = { DownloadRetryGate() }
        ): ServerSeekThumbnailIndex = when (source) {
            is ServerSeekThumbnails.Tiles -> TrickplayTileIndex(source, http, retries())
            is ServerSeekThumbnails.Bif -> BifFileIndex(source, http, retries())
        }
    }
}

/** A server thumbnail and the time in the title it shows, which can be before the time asked for. */
internal class ServerThumbnail(val positionMs: Long, val bitmap: Bitmap)

/**
 * Downloads that failed, retried a few times with a pause between, so a server that answered 503
 * once still gives thumbnails once it recovers (#659). Successful downloads are cached elsewhere.
 */
internal class DownloadRetryGate(
    private val nowMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val maxFailures: Int = 3,
    private val retryAfterMs: Long = 15_000L
) {
    private val failures = mutableMapOf<Int, Pair<Int, Long>>()

    /** Whether [key] may be fetched now. */
    fun mayTry(key: Int): Boolean {
        val (count, at) = failures[key] ?: return true
        return count < maxFailures && nowMs() - at >= retryAfterMs
    }

    fun failed(key: Int) {
        val count = (failures[key]?.first ?: 0) + 1
        failures[key] = count to nowMs()
    }

    fun succeeded(key: Int) {
        failures.remove(key)
    }
}

/** Where one trickplay thumbnail sits: its tile, and its top-left corner in that tile. */
internal data class TrickplaySpot(val tile: Int, val x: Int, val y: Int, val positionMs: Long)

internal object TrickplayLayout {
    fun locate(layout: ServerSeekThumbnails.Tiles, positionMs: Long): TrickplaySpot? {
        if (layout.thumbnailCount <= 0 || layout.intervalMs <= 0 || layout.columns <= 0 || layout.rows <= 0) return null
        val index = (positionMs.coerceAtLeast(0L) / layout.intervalMs).toInt().coerceAtMost(layout.thumbnailCount - 1)
        val perTile = layout.columns * layout.rows
        val within = index % perTile
        return TrickplaySpot(
            tile = index / perTile,
            x = (within % layout.columns) * layout.width,
            y = (within / layout.columns) * layout.height,
            positionMs = index * layout.intervalMs
        )
    }
}

private class TrickplayTileIndex(
    private val layout: ServerSeekThumbnails.Tiles,
    private val http: OkHttpClient,
    private val retries: DownloadRetryGate
) : ServerSeekThumbnailIndex {
    // A tile holds up to 100 thumbnails: a few cover most scrubbing.
    private val tiles = LruCache<Int, Bitmap>(3)

    override fun frameAt(positionMs: Long): ServerThumbnail? {
        val spot = TrickplayLayout.locate(layout, positionMs) ?: return null
        val tile = tiles.get(spot.tile) ?: run {
            if (!retries.mayTry(spot.tile)) return null
            val decoded = downloadBytes(http, layout.urlForTile(spot.tile), layout.headers, MAX_TILE_BYTES)
                ?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            if (decoded == null) {
                retries.failed(spot.tile)
                return null
            }
            retries.succeeded(spot.tile)
            tiles.put(spot.tile, decoded)
            decoded
        }
        val width = minOf(layout.width, tile.width - spot.x)
        val height = minOf(layout.height, tile.height - spot.y)
        if (width <= 0 || height <= 0) return null
        return ServerThumbnail(spot.positionMs, Bitmap.createBitmap(tile, spot.x, spot.y, width, height))
    }
}

/**
 * A Roku BIF file: an 8-byte magic, then version, image count and the time between images (ms;
 * 0 means one second), and from byte 64 a table of (timestamp, offset) pairs ending in
 * 0xFFFFFFFF, all little-endian. Each image is a JPEG.
 */
internal class BifIndex private constructor(
    private val bytes: ByteArray,
    private val timestampsMs: LongArray,
    private val offsets: IntArray
) {
    val size: Int get() = timestampsMs.size

    /** The image at or before [positionMs], as JPEG bytes with its time; null when none. */
    fun imageAt(positionMs: Long): Pair<Long, ByteArray>? {
        if (timestampsMs.isEmpty()) return null
        var low = 0
        var high = timestampsMs.size - 1
        var found = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (timestampsMs[mid] <= positionMs) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        val start = offsets[found]
        val end = offsets[found + 1]
        if (start < 0 || end > bytes.size || end <= start) return null
        return timestampsMs[found] to bytes.copyOfRange(start, end)
    }

    companion object {
        private val MAGIC = byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0d, 0x0a, 0x1a, 0x0a)
        private const val HEADER_SIZE = 64
        private const val END_MARKER = 0xFFFFFFFFL

        fun parse(bytes: ByteArray): BifIndex? {
            if (bytes.size < HEADER_SIZE || !bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val count = buffer.getInt(12).toLong() and 0xFFFFFFFFL
            val separationMs = (buffer.getInt(16).toLong() and 0xFFFFFFFFL).takeIf { it > 0 } ?: 1_000L
            if (count <= 0 || HEADER_SIZE + (count + 1) * 8 > bytes.size) return null
            val times = LongArray(count.toInt())
            val offsets = IntArray(count.toInt() + 1)
            for (i in 0..count.toInt()) {
                val at = HEADER_SIZE + i * 8
                val timestamp = buffer.getInt(at).toLong() and 0xFFFFFFFFL
                val offset = buffer.getInt(at + 4).toLong() and 0xFFFFFFFFL
                if (offset > bytes.size) return null
                offsets[i] = offset.toInt()
                if (i < count) {
                    if (timestamp == END_MARKER) return null
                    times[i] = timestamp * separationMs
                }
            }
            return BifIndex(bytes, times, offsets)
        }
    }
}

private class BifFileIndex(
    private val source: ServerSeekThumbnails.Bif,
    private val http: OkHttpClient,
    private val retries: DownloadRetryGate
) : ServerSeekThumbnailIndex {
    private var index: BifIndex? = null

    override fun frameAt(positionMs: Long): ServerThumbnail? {
        val bif = index ?: run {
            if (!retries.mayTry(0)) return null
            // The whole file once: an SD index for a film is a few megabytes.
            val parsed = downloadBytes(http, source.url, source.headers, MAX_BIF_BYTES)?.let(BifIndex::parse)
            if (parsed == null) {
                retries.failed(0)
                return null
            }
            retries.succeeded(0)
            index = parsed
            parsed
        }
        val (timeMs, jpeg) = bif.imageAt(positionMs) ?: return null
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        return ServerThumbnail(timeMs, bitmap)
    }
}

private const val MAX_TILE_BYTES = 4L * 1024 * 1024
private const val MAX_BIF_BYTES = 64L * 1024 * 1024

/** [url]'s body, or null on any failure or when it is larger than [limit] bytes. */
private fun downloadBytes(http: OkHttpClient, url: String, headers: Map<String, String>, limit: Long): ByteArray? =
    runCatching {
        val request = Request.Builder().url(url).apply { headers.forEach { (name, value) -> header(name, value) } }.build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body ?: return@use null
            if (body.contentLength() > limit) return@use null
            val bytes = body.byteStream().use { input -> input.readNBytesCompat(limit + 1) }
            bytes.takeIf { it.size <= limit }
        }
    }.getOrNull()

private fun java.io.InputStream.readNBytesCompat(max: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    var total = 0L
    while (total < max) {
        val read = read(buffer, 0, minOf(buffer.size.toLong(), max - total).toInt())
        if (read < 0) break
        out.write(buffer, 0, read)
        total += read
    }
    return out.toByteArray()
}
