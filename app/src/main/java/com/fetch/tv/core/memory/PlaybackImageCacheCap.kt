package com.fetch.tv.core.memory

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache

/**
 * Holds the artwork memory cache to [cappedBytes] while a player is open, so Home's posters don't
 * sit in memory next to the video buffer for a whole film.
 *
 * Coil only shrinks its cache on `onTrimMemory`, and Android 14 stopped sending the foreground
 * levels, so without this the cache stays full during playback. Images on screen are safe: Coil
 * keeps weak references to what it evicts, and evicted artwork comes back from the disk cache.
 */
class PlaybackImageCacheCap(
    private val cappedBytes: Long = CAPPED_BYTES,
    private val cache: () -> MemoryCache?
) {
    // The next episode's player can open before the last one is cleared, so the size goes back
    // only when no player holds the cap.
    private val holders = HashSet<Any>()
    private var fullSizeBytes: Long? = null

    @Synchronized
    fun acquire(holder: Any) {
        if (!holders.add(holder) || fullSizeBytes != null) return
        val memoryCache = cache() ?: return
        val full = memoryCache.maxSize
        if (full <= cappedBytes) return
        val before = memoryCache.size
        fullSizeBytes = full
        memoryCache.maxSize = cappedBytes
        Log.i(TAG, "Artwork cache ${before / MB} MB -> ${memoryCache.size / MB} MB for playback")
    }

    @Synchronized
    fun release(holder: Any) {
        if (!holders.remove(holder) || holders.isNotEmpty()) return
        val full = fullSizeBytes ?: return
        fullSizeBytes = null
        cache()?.maxSize = full
    }

    companion object {
        private const val TAG = "PlaybackImageCacheCap"
        private const val MB = 1024L * 1024L

        /** Room for the player's own art: a 1080p backdrop is about 8 MB, plus logo and thumbnails. */
        internal const val CAPPED_BYTES = 16L * MB

        /** Devices above this have memory to spare, so Home keeps its posters for the way back. */
        private const val MAX_CAPPED_RAM_BYTES = 3L * 1024L * MB

        internal fun appliesTo(totalRamBytes: Long): Boolean = totalRamBytes <= MAX_CAPPED_RAM_BYTES

        @Volatile
        private var shared: PlaybackImageCacheCap? = null

        /** The app's one cap over the shared image loader; it does nothing on devices with ample RAM. */
        fun get(context: Context): PlaybackImageCacheCap = shared ?: synchronized(this) {
            shared ?: create(context.applicationContext).also { shared = it }
        }

        private fun create(context: Context): PlaybackImageCacheCap {
            val info = ActivityManager.MemoryInfo()
            (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(info)
            val applies = appliesTo(info.totalMem)
            return PlaybackImageCacheCap {
                if (applies) SingletonImageLoader.get(context).memoryCache else null
            }
        }
    }
}
