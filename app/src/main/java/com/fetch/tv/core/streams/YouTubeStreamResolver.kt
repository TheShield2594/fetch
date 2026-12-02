package com.fetch.tv.core.streams

import com.fetch.tv.data.trailer.InAppYouTubeExtractor
import com.fetch.tv.domain.model.Stream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Makes streams that only carry a YouTube id ([Stream.ytId]) playable: the video is resolved on
 * the device to a URL the player can open.
 */
@Singleton
class YouTubeStreamResolver internal constructor(
    private val extractSingleUrl: suspend (String) -> String?
) {
    @Inject
    constructor(extractor: InAppYouTubeExtractor) : this(
        extractSingleUrl = extractor::extractSingleUrl
    )

    /**
     * Returns [stream] unchanged when it doesn't need resolving, a copy that can be played
     * when it does, or null when the video couldn't be resolved.
     */
    suspend fun resolve(stream: Stream): Stream? {
        val videoId = stream.youTubeIdToResolve() ?: return stream
        val watchUrl = watchUrl(videoId)
        val url = extractSingleUrl(watchUrl)?.takeIf { it.isNotBlank() } ?: return null
        return stream.copy(url = url)
    }

    companion object {
        fun watchUrl(videoId: String): String = "https://www.youtube.com/watch?v=$videoId"
    }
}
