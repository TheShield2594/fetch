package com.fetch.tv.data.mediaserver

/**
 * Where a media server keeps scrub thumbnails for the item playing (#659), so the seek bubble
 * shows the server's own pictures instead of decoding frames from the stream.
 */
sealed interface ServerSeekThumbnails {
    /**
     * Jellyfin trickplay (10.9+): JPEG tiles of [columns] × [rows] thumbnails of [width] × [height]
     * pixels, one every [intervalMs]. [tileUrl] has `{index}` where the tile number goes.
     */
    data class Tiles(
        val tileUrl: String,
        val headers: Map<String, String>,
        val width: Int,
        val height: Int,
        val columns: Int,
        val rows: Int,
        val thumbnailCount: Int,
        val intervalMs: Long
    ) : ServerSeekThumbnails {
        fun urlForTile(index: Int): String = tileUrl.replace("{index}", index.toString())
        override fun toString(): String = "Tiles(${width}x$height, ${columns}x$rows, count=$thumbnailCount, every=${intervalMs}ms)"
    }

    /** A Roku BIF index (Plex "indexes/sd", Emby): every thumbnail in one file. */
    data class Bif(val url: String, val headers: Map<String, String>) : ServerSeekThumbnails {
        override fun toString(): String = "Bif"
    }
}
