package com.fetch.tv.core.livetv

/**
 * The ids of channels about to play live (#660), so the player treats them as live from the
 * first frame: no resume point, no Continue Watching entry, and the Go live control.
 *
 * Kept in memory. Addon channels come with whatever Stremio type their addon declares, so their
 * type alone can't say they are live, and the player's own live signal arrives only once a stream
 * has loaded — and never for a plain MPEG-TS feed with no duration. So the guide marks a channel
 * when it opens it, and every stream hand-off to the player marks one through
 * [markIfLiveChannel] (#750): a channel opened from Home, Discover or Search, or after the
 * process was restarted, is marked the same way as one opened from the guide.
 */
object LiveTvChannels {
    /**
     * At most this many ids are kept (#954): the most recently marked or looked up. Being live
     * belongs to the channel, so an id dropped here is simply marked again the next time the
     * channel is opened.
     */
    internal const val MAX_IDS = 512

    private val ids = object : LinkedHashMap<String, Unit>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean = size > MAX_IDS
    }

    fun markLive(id: String) {
        if (id.isBlank()) return
        synchronized(ids) { ids[id] = Unit }
    }

    fun isLiveChannel(id: String?): Boolean = id != null && synchronized(ids) { ids[id] != null }

    internal fun clearForTest() = synchronized(ids) { ids.clear() }

    /**
     * Whether a title about to play is a live channel: the Stremio `tv` type with no season or
     * episode. Fetch also uses `tv` as a series synonym (TMDB's name for shows), but a show always
     * plays an episode, so it never matches.
     */
    fun isLiveChannelPlayback(contentType: String?, season: Int?, episode: Int?): Boolean =
        contentType?.trim().equals(LiveTvRepository.LIVE_TYPE, ignoreCase = true) && season == null && episode == null

    /** Marks [contentId] and [videoId] live when [isLiveChannelPlayback] says this is a channel. */
    fun markIfLiveChannel(contentType: String?, contentId: String?, videoId: String?, season: Int?, episode: Int?) {
        if (!isLiveChannelPlayback(contentType, season, episode)) return
        contentId?.let(::markLive)
        videoId?.let(::markLive)
    }
}
