package com.fetch.tv.data.youtube

import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile

/** One video tile from a YouTube feed, search result or shelf. */
data class YouTubeVideo(
    val videoId: String,
    val title: String,
    val channelName: String? = null,
    val detail: String? = null,
    val thumbnailUrl: String,
    val duration: String? = null,
    val watchedPercent: Int? = null,
    /** A Short; its thumbnail is portrait when it comes from a Shorts shelf. */
    val isShort: Boolean = false,
    /** Streaming now; [duration] then holds YouTube's "LIVE" label. */
    val isLive: Boolean = false,
    /** The uploader's channel (a UC… browse id), when the tile links to it. */
    val channelId: String? = null,
    /**
     * Every channel the tile links to, the uploader first. A collaboration ("YouTube and 3 more")
     * credits several and may have no [channelId]; its byline or long-press menu lists them.
     */
    val channels: List<YouTubeChannelRef> = emptyList(),
    /**
     * The playlist the tile plays from, when it was opened from one (a playlist page, Watch Later,
     * a mix). Sent with the watch request so Up Next continues the list instead of related videos.
     */
    val playlistId: String? = null,
    /** Where in [playlistId] the video sits, when YouTube says. */
    val playlistIndex: Int? = null,
    /**
     * The feedback token of the tile menu's "Remove from watch history", on the History feed.
     * Sent to InnerTube's `feedback` endpoint, it takes the video out of the history.
     */
    val removeFromHistoryToken: String? = null,
    /**
     * The feedback token of the tile menu's "Not interested" (the subscriptions feed calls it
     * "Hide"). Sent to InnerTube's `feedback` endpoint, it drops the video from the feed.
     */
    val notInterestedToken: String? = null
) {
    val watchUrl: String
        get() = "https://www.youtube.com/watch?v=$videoId"
}

/** A channel a video is credited to. */
data class YouTubeChannelRef(
    val channelId: String,
    val name: String? = null
)

/** A tile that opens a page instead of playing: a channel, a playlist, or one of a channel's tabs. */
data class YouTubeLink(
    val target: YouTubeBrowseTarget,
    val kind: YouTubeLinkKind,
    /** Null for the library shortcuts, which the screen names. */
    val title: String?,
    val subtitle: String? = null,
    val thumbnailUrl: String? = null,
    /** The channel tab a channel page's shortcut opens, when it's one of those. */
    val tab: YouTubeChannelTab? = null
)

/** The tabs of a channel page that its row of shortcuts opens. */
enum class YouTubeChannelTab {
    VIDEOS,
    SHORTS,
    LIVE,
    PLAYLISTS,
    RELEASES,
    PODCASTS,
    COMMUNITY
}

enum class YouTubeLinkKind {
    CHANNEL,
    PLAYLIST,
    WATCH_LATER,
    LIKED
}

/** A titled row of videos. Videos YouTube sends outside any shelf go in one with no title. */
data class YouTubeShelf(
    val title: String?,
    val videos: List<YouTubeVideo>,
    /** Loads more of this row, when YouTube pages it on its own. */
    val continuation: String? = null,
    /** A row of Shorts, shown with portrait cards. */
    val isShorts: Boolean = false,
    /** The page with all of this row, when YouTube links its header to one. */
    val viewAll: YouTubeBrowseTarget? = null,
    /** Channels and playlists in the row, after its videos. */
    val links: List<YouTubeLink> = emptyList()
) {
    fun isEmpty() = videos.isEmpty() && links.isEmpty()
}

/** A YouTube page Fetch can open on its own: a channel, a playlist, or all of a row. */
data class YouTubeBrowseTarget(
    val browseId: String,
    val params: String? = null,
    val title: String? = null
)

/** A tab of the YouTube Kids home ("Shows", "Music"…), named by YouTube in the request's language. */
data class YouTubeKidsTab(
    val title: String,
    /** Sent with [YouTubeInnerTube.KIDS_HOME_BROWSE_ID] to load this tab's videos. */
    val params: String
)

/**
 * The YouTube Kids home: its tabs, and the videos of the one YouTube opened it on ([selectedTab],
 * an index into [tabs], or null when that tab isn't one of them). Only videos, and only what plays
 * them: no playlists, and no links to channels, other playlists or feedback.
 */
data class YouTubeKidsHome(
    val tabs: List<YouTubeKidsTab>,
    val selectedTab: Int?,
    val videos: List<YouTubeVideo>
)

/** The YouTube Kids feed couldn't be read, or had no videos. Never a reason to show regular YouTube. */
class YouTubeKidsUnavailableException(message: String) : Exception(message)

/** One page of a feed. [continuation] loads the next page; null on the last one. */
data class YouTubePage(
    val shelves: List<YouTubeShelf>,
    val continuation: String?
)

/** The signed-in Google account, as YouTube names it. */
data class YouTubeAccount(
    val name: String?,
    val handle: String?,
    val photoUrl: String?,
    val email: String? = null,
    /** Set for a brand account; sent as X-Goog-Pageid so requests act as that channel. */
    val pageId: String? = null,
    val isSelected: Boolean = false
)

/** A part of a video SponsorBlock users marked, which playback skips, offers to skip, or marks. */
data class YouTubeSkipSegment(
    val startMs: Long,
    val endMs: Long,
    val category: String
) {
    val sponsorBlockCategory: SponsorBlockCategory?
        get() = SponsorBlockCategory.fromApi(category)
}

/** The kinds of segment SponsorBlock users mark. [apiName] is SponsorBlock's own name. */
enum class SponsorBlockCategory(val apiName: String, val defaultMode: SponsorBlockMode) {
    SPONSOR("sponsor", SponsorBlockMode.SKIP),
    SELF_PROMO("selfpromo", SponsorBlockMode.SKIP),
    INTERACTION("interaction", SponsorBlockMode.SKIP),
    INTRO("intro", SponsorBlockMode.OFF),
    OUTRO("outro", SponsorBlockMode.OFF),
    PREVIEW("preview", SponsorBlockMode.OFF),
    MUSIC_OFFTOPIC("music_offtopic", SponsorBlockMode.OFF),
    FILLER("filler", SponsorBlockMode.OFF);

    companion object {
        fun fromApi(name: String): SponsorBlockCategory? = entries.firstOrNull { it.apiName == name }
    }
}

/** What playback does with a SponsorBlock category's segments. */
@Serializable
enum class SponsorBlockMode {
    /** Jumps past it, with a notice that can undo the jump. */
    SKIP,
    /** Offers a skip; OK takes it. */
    ASK,
    /** Only marks it on the seek bar. */
    SHOW,
    /** Not fetched or shown. */
    OFF
}

/** A chapter of a video, from the uploader's description or YouTube's automatic ones. */
data class YouTubeChapter(
    val startMs: Long,
    val title: String
)

/** The playlist a video plays in, from the watch page: Up Next goes on to its next video. */
data class YouTubePlaylistContext(
    val playlistId: String,
    val title: String?,
    /** Zero-based. */
    val currentIndex: Int?,
    val totalVideos: Int?
)

/** YouTube's Up Next for a video. [next] falls back to the first related video. */
data class YouTubeWatchNext(
    val next: YouTubeVideo?,
    val related: List<YouTubeVideo>,
    val actions: YouTubeVideoActions? = null,
    /** Set when the video plays from a playlist; [next] is then the playlist's next video. */
    val playlist: YouTubePlaylistContext? = null,
    val chapters: List<YouTubeChapter> = emptyList()
)

/** Like and dislike counts from Return YouTube Dislike, which estimates the hidden dislikes. */
data class YouTubeVoteCounts(
    val likes: Long,
    val dislikes: Long
)

/** A community title and thumbnail for a video, from DeArrow. Either may be missing. */
data class YouTubeBranding(
    val title: String?,
    val thumbnailUrl: String?
)

/** Where the signed-in channel stands with a video and its uploader, from the TV watch page. */
data class YouTubeVideoActions(
    /** Null when YouTube offers no like button, as for a video with ratings turned off. */
    val likeStatus: YouTubeLikeStatus?,
    val channelId: String?,
    val channelName: String?,
    /** Null when there's no subscribe button, as on the account's own videos. */
    val subscribed: Boolean?,
    /** What the subscribe button's own requests send along, as YouTube's TV app does. */
    val subscribeParams: String? = null,
    val unsubscribeParams: String? = null
)

/** One of the signed-in channel's playlists a video can be saved to, Watch Later among them. */
data class YouTubePlaylistOption(
    /** The playlist's own id: "WL" for Watch Later, otherwise a PL… id. Its page is "VL" + this. */
    val playlistId: String,
    val title: String,
    /** The video is already in it. */
    val containsVideo: Boolean
) {
    val isWatchLater: Boolean
        get() = playlistId == YouTubeInnerTube.WATCH_LATER_PLAYLIST_ID
}

/** Who can see a new playlist. [apiValue] is InnerTube's `privacyStatus`. */
enum class YouTubePlaylistPrivacy(val apiValue: String) {
    PRIVATE("PRIVATE"),
    UNLISTED("UNLISTED"),
    PUBLIC("PUBLIC")
}

enum class YouTubeLikeStatus {
    LIKE,
    DISLIKE,
    INDIFFERENT
}

/** What the signed-in TV player says about a video, beyond the streams Fetch gets elsewhere. */
data class YouTubePlayerInfo(
    val trackingLinks: Pair<String, String>?,
    val captions: kotlinx.serialization.json.JsonElement? = null,
    /** The `playerStoryboardSpecRenderer` spec, for thumbnails while seeking. */
    val storyboardSpec: String? = null,
    /** The sign-in the tracking links were issued to. */
    val signIn: YouTubeSignInId? = null
)

/** One playback that YouTube is told about, so it shows in the account's history. */
class YouTubeWatchSession(
    val videoId: String,
    val playbackUrl: String,
    val watchtimeUrl: String,
    val clientPlaybackNonce: String,
    @Volatile var lastPositionSec: Float,
    /** The sign-in its links were issued to; reports are skipped once another is stored. Null: any. */
    val signIn: YouTubeSignInId? = null
) {
    /** A report has been sent; set by the client that sends it. */
    @Volatile
    var recorded: Boolean = false

    /**
     * Playback resumed at [positionSec] rather than the start, so the first report covers what's
     * watched from there. Like SmartTube, a start in the first three minutes counts from the
     * beginning. Ignored once a report has been sent.
     */
    fun startAt(positionSec: Float) {
        if (recorded) return
        lastPositionSec = if (positionSec < YouTubeInnerTube.HISTORY_START_THRESHOLD_SEC) 0f else positionSec
    }
}

/** The sections of the YouTube screen, in tab order. */
enum class YouTubeFeed {
    HOME,
    SUBSCRIPTIONS,
    HISTORY,
    LIBRARY,
    SEARCH
}

/** A pending sign-in: the code the user enters at [verificationUrl]. */
data class YouTubeDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSeconds: Int,
    val intervalSeconds: Int,
    /** The TV client the code was asked for; the token request must use the same one. */
    val clientId: String = YouTubeInnerTube.CLIENT_ID,
    val clientSecret: String = YouTubeInnerTube.CLIENT_SECRET
)

data class YouTubeToken(
    val accessToken: String,
    val refreshToken: String?,
    val expiresInSeconds: Int
)

sealed interface YouTubeTokenPollResult {
    data object Pending : YouTubeTokenPollResult
    data class SlowDown(val intervalSeconds: Int) : YouTubeTokenPollResult
    data object Expired : YouTubeTokenPollResult
    data object Denied : YouTubeTokenPollResult
    data class Approved(val accountName: String?) : YouTubeTokenPollResult
    data class Failed(val reason: String) : YouTubeTokenPollResult
}

/** Thrown when YouTube no longer accepts the saved sign-in, so the user must sign in again. */
class YouTubeSignedOutException : Exception("YouTube sign-in expired")

/** [this] with DeArrow's community title and thumbnail in place of YouTube's, where it has them. */
fun YouTubeVideo.withBranding(branding: YouTubeBranding?): YouTubeVideo {
    if (branding == null) return this
    return copy(title = branding.title ?: title, thumbnailUrl = branding.thumbnailUrl ?: thumbnailUrl)
}
