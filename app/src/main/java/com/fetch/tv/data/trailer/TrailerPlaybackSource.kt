package com.fetch.tv.data.trailer

data class TrailerPlaybackSource(
    val videoUrl: String,
    val audioUrl: String? = null,
    /** The player response's `captions` block as JSON, for callers that show subtitles. */
    val captionsJson: String? = null,
    /** The player response's storyboard spec, for callers that preview frames while seeking. */
    val storyboardSpec: String? = null,
    /** The quality class of the video stream picked ("1080" for 1080p), when known. */
    val videoHeight: Int? = null,
    /**
     * The quality classes this video has that the device can play, tallest first. Empty when the
     * source is not a set of adaptive streams (an HLS manifest adapts by itself).
     */
    val videoQualities: List<Int> = emptyList(),
    /**
     * The video's audio tracks (its original language and each dub), when it has more than one.
     * Empty for single-track videos and for sources that carry their own audio.
     */
    val audioTracks: List<YouTubeAudioTrack> = emptyList(),
    /** The id of the track [audioUrl] plays, when [audioTracks] isn't empty. */
    val audioTrackId: String? = null
)

/** One of a multi-language video's audio tracks, as YouTube names it ("French", "English original"). */
data class YouTubeAudioTrack(
    val id: String,
    val name: String,
    /** The language the video was made in, which plays unless another is picked. */
    val isDefault: Boolean
)
