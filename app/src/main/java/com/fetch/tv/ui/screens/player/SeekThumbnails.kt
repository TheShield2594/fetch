package com.fetch.tv.ui.screens.player

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val TAG = "SeekThumbnails"

/** A frame of the playing stream near [positionMs], for the seek bubble (#769). */
data class SeekThumbnailFrame(val positionMs: Long, val image: ImageBitmap)

/** The rules of [SeekThumbnails], kept free of Android so they can be tested. */
internal object SeekThumbnailPolicy {
    /** Frames are taken at most once per this stretch of the title, at its start. */
    const val BUCKET_MS = 10_000L

    /** A frame further than this from the seek target isn't shown: it would mislead. */
    const val SHOW_WITHIN_MS = 30_000L

    /** Failed frames in a row before a stream is given up on (a decoder playback holds, say). */
    const val MAX_CONSECUTIVE_FAILURES = 3

    fun bucketOf(positionMs: Long): Long = positionMs.coerceAtLeast(0L) / BUCKET_MS * BUCKET_MS

    /**
     * Whether a frame of [url] may be fetched. Never for live streams or adaptive manifests
     * (HLS, DASH, Smooth Streaming), which the platform's frame retriever can't read; over a
     * metered network only for a local file, as each frame means fetching part of the stream.
     */
    fun canThumbnail(url: String, isLive: Boolean, meteredNetwork: Boolean): Boolean {
        if (isLive) return false
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
        val path = uri.path?.lowercase().orEmpty()
        if (path.endsWith(".m3u8") || path.endsWith(".mpd") || path.contains(".ism")) return false
        return when (uri.scheme?.lowercase()) {
            "http", "https" -> !meteredNetwork
            "file", "content" -> true
            else -> false
        }
    }

    /** [frame] when it is close enough to [targetMs] to show, else null. */
    fun frameFor(frame: SeekThumbnailFrame?, targetMs: Long): SeekThumbnailFrame? =
        frame?.takeIf { abs(it.positionMs - targetMs) <= SHOW_WITHIN_MS }
}

/**
 * Scrub thumbnails for addon and debrid streams, for both engines (#769). Frames come from the
 * platform's [MediaMetadataRetriever] on a connection of its own, at the keyframe nearest each
 * 10 s of the title, scaled down and kept in a small cache.
 *
 * So the extra connection doesn't compete with playback (debrid hosts limit connections):
 * frames are only fetched while a seek is in progress, one at a time, for the latest target
 * only, and the retriever is closed [IDLE_RELEASE_MS] after the last one. Never on a low-RAM
 * device or a metered network, and a stream that fails [SeekThumbnailPolicy.MAX_CONSECUTIVE_FAILURES]
 * times running (no decoder free beside playback, a format the retriever can't read) is left
 * alone for the rest of its playback.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SeekThumbnails(private val context: Context) {
    /**
     * One ask for a frame. [seq] makes each distinct, so asking again for the same stream and
     * bucket (after [clear], or after a frame that failed) still reaches the worker.
     */
    private data class Request(val url: String, val headers: Map<String, String>, val bucketMs: Long, val seq: Long)

    private class Source(val url: String, val retriever: MediaMetadataRetriever)

    // One thread: the retriever is not thread-safe, and only one frame is fetched at a time.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val cache = LruCache<Long, SeekThumbnailFrame>(CACHE_ENTRIES)
    private val wanted = MutableStateFlow<Request?>(null)
    private val requestSeq = java.util.concurrent.atomic.AtomicLong()
    private val _frame = MutableStateFlow<SeekThumbnailFrame?>(null)

    /** The latest frame fetched for the playing stream; see [SeekThumbnailPolicy.frameFor]. */
    val frame: StateFlow<SeekThumbnailFrame?> = _frame.asStateFlow()

    // The playing stream's URL and the bucket last asked for, guarded with the cache by [lock]
    // so a frame for one stream or target is never cached or shown for another.
    private val lock = Any()
    private var cacheUrl: String? = null
    private var latestBucketMs: Long? = null
    @Volatile private var failedUrl: String? = null
    private var worker: Job? = null
    private var idleRelease: Job? = null
    // Touched only on [scope]'s thread.
    private var source: Source? = null
    private var consecutiveFailures = 0
    private var failuresUrl: String? = null
    // The media server's own thumbnails for one stream URL (#659), used instead of the retriever.
    @Volatile private var serverIndex: Pair<String, ServerSeekThumbnailIndex>? = null

    private val lowRamDevice: Boolean by lazy {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice ?: true
    }

    /**
     * The media server's thumbnails for the stream at [url] (#659). Frames for [url] then come
     * from [index] rather than from decoding the stream, which also covers server transcodes
     * (HLS) the retriever can't read and needs no second connection to the video.
     */
    fun useServerIndex(url: String, index: ServerSeekThumbnailIndex) {
        serverIndex = url to index
        // A retriever failure recorded before the index arrived doesn't apply to it.
        if (failedUrl == url) failedUrl = null
    }

    /** Asks for a frame near [targetMs] of [url]; [frame] gets it when it arrives. */
    fun request(url: String, headers: Map<String, String>, targetMs: Long, isLive: Boolean) {
        val bucket = SeekThumbnailPolicy.bucketOf(targetMs)
        synchronized(lock) {
            // A new stream drops the last one's frames first, whether or not this one gets any.
            if (url != cacheUrl) {
                cache.evictAll()
                cacheUrl = url
                _frame.value = null
            }
            latestBucketMs = bucket
        }
        if (isGivenUp(url) || isLive) return
        val fromServer = serverIndex?.first == url
        if (fromServer) {
            // Server thumbnails cover adaptive streams too, but are still downloads: not on metered data.
            if (isMeteredNetwork()) return
        } else {
            if (lowRamDevice) return
            if (!SeekThumbnailPolicy.canThumbnail(url, isLive, isMeteredNetwork())) return
        }
        synchronized(lock) {
            cache.get(bucket)?.let {
                _frame.value = it
                return
            }
        }
        wanted.value = Request(url, headers, bucket, requestSeq.incrementAndGet())
        ensureWorker()
    }

    /** Drops the frames and any fetch in flight, as when the setting is turned off. */
    fun clear() {
        synchronized(lock) {
            cache.evictAll()
            cacheUrl = null
            latestBucketMs = null
            _frame.value = null
        }
        wanted.value = null
    }

    /** Ends every fetch and frees the retriever and the frames; the instance can't be reused. */
    fun close() {
        worker?.cancel()
        idleRelease?.cancel()
        cache.evictAll()
        _frame.value = null
        scope.launch {
            releaseSource()
            scope.cancel()
        }
    }

    private fun ensureWorker() {
        if (worker?.isActive == true) return
        // A StateFlow collector skips values it was too busy for: only the latest target is fetched.
        worker = scope.launch {
            wanted.filterNotNull().collect { request ->
                idleRelease?.cancel()
                fetch(request)
                idleRelease = scope.launch {
                    delay(IDLE_RELEASE_MS)
                    releaseSource()
                }
            }
        }
    }

    private fun fetch(request: Request) {
        if (isGivenUp(request.url)) return
        synchronized(lock) {
            if (request.url != cacheUrl || request.bucketMs != latestBucketMs) return
            cache.get(request.bucketMs)?.let {
                _frame.value = it
                return
            }
        }
        if (request.url != failuresUrl) {
            failuresUrl = request.url
            consecutiveFailures = 0
        }
        val server = serverIndex?.takeIf { it.first == request.url }?.second
        // A server thumbnail keeps its own time, which can be well before the bucket asked for,
        // so the bubble can tell when it is too far from the target to show (#659).
        var framePositionMs = request.bucketMs
        val bitmap = if (server != null) {
            runCatching { server.frameAt(request.bucketMs) }
                .onFailure { Log.d(TAG, "No server thumbnail at ${request.bucketMs} ms", it) }
                .getOrNull()
                ?.also { framePositionMs = it.positionMs }
                ?.bitmap
        } else {
            val retriever = retrieverFor(request) ?: return
            runCatching { grab(retriever, request.bucketMs) }
                .onFailure { Log.d(TAG, "No frame at ${request.bucketMs} ms", it) }
                .getOrNull()
        }
        if (bitmap == null) {
            // A server index paces its own retries (DownloadRetryGate): a miss there, often just a
            // download waiting out its cooldown, mustn't give up on the stream before the retry.
            if (server == null && ++consecutiveFailures >= SeekThumbnailPolicy.MAX_CONSECUTIVE_FAILURES) giveUp(request.url)
            return
        }
        consecutiveFailures = 0
        val frame = SeekThumbnailFrame(framePositionMs, bitmap.asImageBitmap())
        synchronized(lock) {
            if (request.url != cacheUrl) return
            cache.put(request.bucketMs, frame)
            // Shown only while it is still the target; a later seek's frame isn't overwritten.
            if (request.bucketMs == latestBucketMs) _frame.value = frame
        }
    }

    private fun retrieverFor(request: Request): MediaMetadataRetriever? {
        source?.takeIf { it.url == request.url }?.let { return it.retriever }
        releaseSource()
        val retriever = MediaMetadataRetriever()
        return try {
            val scheme = Uri.parse(request.url).scheme?.lowercase()
            if (scheme == "http" || scheme == "https") {
                retriever.setDataSource(request.url, request.headers)
            } else {
                retriever.setDataSource(context, Uri.parse(request.url))
            }
            // The failure count survives reopening the same stream after an idle release.
            source = Source(request.url, retriever)
            retriever
        } catch (error: Exception) {
            Log.d(TAG, "Can't read frames from this stream; no seek thumbnails for it", error)
            runCatching { retriever.release() }
            giveUp(request.url)
            null
        }
    }

    private fun grab(retriever: MediaMetadataRetriever, positionMs: Long): Bitmap? {
        val timeUs = positionMs * 1_000L
        val option = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(timeUs, option, FRAME_WIDTH_PX, FRAME_HEIGHT_PX)
        } else {
            retriever.getFrameAtTime(timeUs, option)?.let { full ->
                val scale = minOf(FRAME_WIDTH_PX / full.width.toFloat(), FRAME_HEIGHT_PX / full.height.toFloat(), 1f)
                Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true)
                    .also { if (it !== full) full.recycle() }
            }
        }
    }

    private fun giveUp(url: String) {
        releaseSource()
        // A server index for this stream doesn't depend on the retriever: a retriever failure that
        // lands after the index was installed must not shut it out (#659).
        if (serverIndex?.first == url) return
        failedUrl = url
    }

    /** Whether [url] was given up on, unless a server index now serves it. */
    private fun isGivenUp(url: String): Boolean = url == failedUrl && serverIndex?.first != url

    private fun releaseSource() {
        val current = source ?: return
        source = null
        runCatching { current.retriever.release() }
    }

    private fun isMeteredNetwork(): Boolean =
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.isActiveNetworkMetered ?: true

    private companion object {
        const val CACHE_ENTRIES = 24
        const val FRAME_WIDTH_PX = 320
        const val FRAME_HEIGHT_PX = 180
        const val IDLE_RELEASE_MS = 15_000L
    }
}
