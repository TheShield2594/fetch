package com.fetch.tv.ui.screens.youtube

import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.data.local.YouTubeAuthDataStore
import com.fetch.tv.data.local.PlayerSettingsDataStore
import com.fetch.tv.data.local.SubtitleStyleSettings
import com.fetch.tv.data.local.YouTubeResumeStore
import com.fetch.tv.data.local.YouTubeSettingsDataStore
import com.fetch.tv.data.youtube.DeArrowService
import com.fetch.tv.data.youtube.ReturnYouTubeDislikeService
import com.fetch.tv.data.youtube.SponsorBlockCategory
import com.fetch.tv.data.youtube.SponsorBlockMode
import com.fetch.tv.data.youtube.YouTubeBranding
import com.fetch.tv.data.youtube.YouTubeChapter
import com.fetch.tv.data.youtube.YouTubeInnerTube
import com.fetch.tv.data.youtube.YouTubePlayRequests
import com.fetch.tv.data.youtube.YouTubeQueueStore
import com.fetch.tv.data.youtube.YouTubePlaylistContext
import com.fetch.tv.data.youtube.YouTubeStoryboard
import com.fetch.tv.data.youtube.YouTubeVoteCounts
import com.fetch.tv.data.youtube.withBranding
import com.fetch.tv.data.youtube.YouTubeCaptionCue
import com.fetch.tv.data.youtube.YouTubeCaptionService
import com.fetch.tv.data.youtube.YouTubeCaptionTrack
import com.fetch.tv.data.youtube.pickDefaultCaptionTrack
import com.fetch.tv.data.trailer.YouTubeAudioTrack
import com.fetch.tv.core.di.YouTubeSectionExtractor
import com.fetch.tv.core.parental.ParentalControls
import com.fetch.tv.core.parental.ScreenTimeManager
import com.fetch.tv.core.parental.ScreenTimeStatus
import com.fetch.tv.ui.screens.player.effectiveStillWatching
import com.fetch.tv.data.trailer.InAppYouTubeExtractor
import com.fetch.tv.data.youtube.SponsorBlockService
import com.fetch.tv.data.youtube.YouTubeBrowseTarget
import com.fetch.tv.data.youtube.YouTubeChannelRef
import com.fetch.tv.data.youtube.YouTubeChannelTab
import com.fetch.tv.data.youtube.YouTubeFeed
import com.fetch.tv.data.youtube.YouTubeKidsTab
import com.fetch.tv.data.youtube.YouTubeLikeStatus
import com.fetch.tv.data.youtube.YouTubeLinkKind
import com.fetch.tv.data.youtube.YouTubePage
import com.fetch.tv.data.youtube.YouTubePlaylistOption
import com.fetch.tv.data.youtube.YouTubePlaylistPrivacy
import com.fetch.tv.data.youtube.YouTubeService
import com.fetch.tv.data.youtube.YouTubeShelf
import com.fetch.tv.data.youtube.YouTubeSignedOutException
import com.fetch.tv.data.youtube.YouTubeSkipSegment
import com.fetch.tv.data.youtube.YouTubeVideoActions
import com.fetch.tv.data.youtube.YouTubeSearchFilter
import com.fetch.tv.data.youtube.YouTubeVideo
import com.fetch.tv.data.youtube.YouTubeVideoDetails
import com.fetch.tv.data.youtube.YouTubeWatchSession
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import javax.inject.Inject
import com.fetch.tv.data.trailer.YouTubeExtractionFailure
import com.fetch.tv.data.trailer.YouTubeExtractionResult

data class YouTubeFeedState(
    val shelves: List<YouTubeShelf> = emptyList(),
    val continuation: String? = null,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val loadingShelves: Set<Int> = emptySet(),
    val failed: Boolean = false,
    val loaded: Boolean = false,
    /** When it last loaded; a tab older than [YouTubeViewModel.FEED_STALE_MS] loads again as it shows. */
    val loadedAtMs: Long = 0L
)

data class YouTubePlaybackState(
    val video: YouTubeVideo,
    /** Counts plays of the same video in a row (a Retry), so each starts its resume afresh. */
    val attempt: Int = 0,
    val videoUrl: String? = null,
    val audioUrl: String? = null,
    val isLoading: Boolean = true,
    val failed: Boolean = false,
    /** Why no stream was found, when [failed] came from extraction; null for a playback error. */
    val failureReason: YouTubeExtractionFailure? = null,
    val skipSegments: List<YouTubeSkipSegment> = emptyList(),
    val captionTracks: List<YouTubeCaptionTrack> = emptyList(),
    /** The track showing; null while captions are off. */
    val selectedCaption: YouTubeCaptionTrack? = null,
    val captionCues: List<YouTubeCaptionCue> = emptyList(),
    val captionsLoading: Boolean = false,
    /** The selected track gave no captions from any of its links. */
    val captionsFailed: Boolean = false,
    val captionStyle: SubtitleStyleSettings = SubtitleStyleSettings(),
    /** YouTube's pick to play next: the playlist's next video, or its suggestion. */
    val suggestedNext: YouTubeVideo? = null,
    /** The first video the user queued ("Play next", "Add to queue"); it plays before YouTube's pick. */
    val queuedNext: YouTubeVideo? = null,
    val related: List<YouTubeVideo> = emptyList(),
    val autoplay: Boolean = YouTubeSettingsDataStore.DEFAULT_AUTOPLAY_ENABLED,
    /** Videos autoplay has started in a row, this one included, since one was picked by hand. */
    val autoplayStreak: Int = 0,
    /**
     * After how many autoplayed videos the end card asks "Are you still watching?" instead of
     * counting down: the player's own setting (Playback › Are You Still Watching?), or a kids
     * profile's autoplay cap when that is lower or the setting is off; null when off.
     */
    val stillWatchingAfter: Int? = null,
    /**
     * A kids profile's screen time ran out or it's bedtime: the limit dialog shows over the
     * player. Set instead of starting a video, or mid-video when the parent chose "stop right away".
     */
    val screenTimeBlock: ScreenTimeStatus? = null,
    /** The like and subscribe state, once the watch page has loaded. */
    val actions: YouTubeVideoActions? = null,
    /** YouTube refused the last like or subscribe; the change was undone. */
    val actionFailed: Boolean = false,
    /**
     * The playlists to save the video to, read when the player's Save list opens rather than
     * with every video. Null until then, and while loading or when they couldn't be read.
     */
    val playlists: List<YouTubePlaylistOption>? = null,
    val playlistsFailed: Boolean = false,
    /** What playback does with each SponsorBlock category's segments. */
    val sponsorBlockModes: Map<SponsorBlockCategory, SponsorBlockMode> = YouTubeSettingsDataStore.DEFAULT_SPONSOR_BLOCK_MODES,
    /** Where Fetch last left this video, when it's worth resuming from; else YouTube's percent is used. */
    val resumeFromMs: Long? = null,
    val chapters: List<YouTubeChapter> = emptyList(),
    /** Frames to preview while seeking, when YouTube made them. */
    val storyboard: YouTubeStoryboard? = null,
    /** The playlist the video plays in; Up Next is its next video. */
    val playlist: YouTubePlaylistContext? = null,
    /** From Return YouTube Dislike, when the profile turned it on. */
    val votes: YouTubeVoteCounts? = null,
    /** The quality picked for this video, as the tallest height; null follows Settings' cap. */
    val quality: Int? = null,
    /** Settings' cap, which Auto uses. */
    val defaultQuality: Int = YouTubeSettingsDataStore.DEFAULT_MAX_VIDEO_HEIGHT,
    /** Where to carry on after a quality change, exactly; the stream restarts there. */
    val continueFromMs: Long? = null,
    /** A quality or audio track change is fetching its stream. */
    val qualityLoading: Boolean = false,
    /** The video's audio tracks (the original and each dub), when it has more than one. */
    val audioTracks: List<YouTubeAudioTrack> = emptyList(),
    /** The track playing, when [audioTracks] isn't empty. */
    val audioTrackId: String? = null,
    /** The quality class of the stream playing ("1080" for 1080p), when known. */
    val playingHeight: Int? = null,
    /** The qualities this video offers on this device, tallest first; empty when unknown. */
    val availableQualities: List<Int> = emptyList(),
    /** What's under the player: the description, numbers and comments. Null until asked for. */
    val details: YouTubeVideoDetails? = null,
    val detailsLoading: Boolean = false,
    val detailsFailed: Boolean = false,
    val commentsLoadingMore: Boolean = false
) {
    /** What plays next; the end card counts down to it when autoplay is on. */
    val upNext: YouTubeVideo?
        get() = queuedNext ?: suggestedNext
}

/**
 * [queue] with [video] added: first for "Play next", last for "Add to queue". A video already
 * queued moves rather than being queued twice.
 */
internal fun youTubeQueueWith(queue: List<YouTubeVideo>, video: YouTubeVideo, playNext: Boolean): List<YouTubeVideo> {
    val others = queue.filterNot { it.videoId == video.videoId }
    return if (playNext) listOf(video) + others else others + video
}


/**
 * A video's long-press menu, and what it learns about the video once open: the channel's
 * playlists (to save it to, or take it out of) and whether the channel is subscribed to.
 */
data class YouTubeVideoMenuState(
    val video: YouTubeVideo,
    /** The page under the menu, when it's a playlist; the menu can take the video out of it. */
    val openPlaylist: YouTubeBrowseTarget? = null,
    /** Null while loading, and when they couldn't be read ([playlistsFailed]). */
    val playlists: List<YouTubePlaylistOption>? = null,
    val playlistsFailed: Boolean = false,
    /** The subscribe state of the video's channel, once the watch page has loaded. */
    val actions: YouTubeVideoActions? = null,
    /** The list of playlists to save to is showing, in place of the menu. */
    val pickingPlaylist: Boolean = false
) {
    val watchLater: YouTubePlaylistOption?
        get() = playlists?.firstOrNull { it.isWatchLater }

    /** The video is in Watch Later; before the playlists load, only known on Watch Later's own page. */
    val inWatchLater: Boolean
        get() = watchLater?.containsVideo ?: (openPlaylist?.browseId == YouTubeInnerTube.WATCH_LATER_BROWSE_ID)

    /** The open playlist, when it's one of the channel's own: only those can be edited. */
    val editablePlaylist: YouTubePlaylistOption?
        get() = openPlaylist?.let { page ->
            playlists?.firstOrNull { YouTubeInnerTube.PLAYLIST_BROWSE_PREFIX + it.playlistId == page.browseId }
        }

    /** The open page is Liked videos, which the video leaves by being unliked. */
    val inLikedVideos: Boolean
        get() = openPlaylist?.browseId == YouTubeInnerTube.LIKED_BROWSE_ID
}

/** Where a list of playlists to save a video to shows: the long-press menu, or the player. */
enum class YouTubeSaveList { MENU, PLAYER }

/** A short message about something done from the menu, shown once. */
sealed interface YouTubeNotice {
    data class Saved(val playlist: String) : YouTubeNotice
    data class Removed(val playlist: String) : YouTubeNotice
    data object RemovedFromLiked : YouTubeNotice
    data object RemovedFromHistory : YouTubeNotice
    data object NotInterested : YouTubeNotice
    data class Subscribed(val channel: String?) : YouTubeNotice
    data class Unsubscribed(val channel: String?) : YouTubeNotice
    /** The video was queued: to play straight after this one ([playNext]) or after the rest of the queue. */
    data class Queued(val playNext: Boolean) : YouTubeNotice
    data object Unqueued : YouTubeNotice
    data object Failed : YouTubeNotice
    /** No stream came back at the quality picked; the video carries on as it was. */
    data object QualityFailed : YouTubeNotice
}

/** A page opened over the tabs: a channel, a playlist, or all of a row. Back closes it. */
data class YouTubeBrowsePage(
    val target: YouTubeBrowseTarget,
    val feed: YouTubeFeedState = YouTubeFeedState()
)

/**
 * YouTube Kids (#972), on a kids profile whose parent turned it on: the kids home's tabs and the
 * videos of each tab loaded so far. Only these videos play here, and Up Next comes from them.
 */
data class YouTubeKidsState(
    val tabs: List<YouTubeKidsTab> = emptyList(),
    val selectedTab: Int = 0,
    /** Each loaded tab's videos, by its index in [tabs]; [UNLISTED_TAB] for an opening section that isn't one. */
    val videos: Map<Int, List<YouTubeVideo>> = emptyMap(),
    val isLoading: Boolean = true,
    /** The tab showing couldn't be loaded, or had nothing: "YouTube Kids isn't available right now". */
    val failed: Boolean = false
) {
    val currentVideos: List<YouTubeVideo>
        get() = videos[selectedTab].orEmpty()

    companion object {
        /** [selectedTab] when the home opened on a section its tab list doesn't name. */
        const val UNLISTED_TAB = -1
    }
}

data class YouTubeUiState(
    val selectedFeed: YouTubeFeed = YouTubeFeed.HOME,
    val feeds: Map<YouTubeFeed, YouTubeFeedState> = emptyMap(),
    val searchQuery: String = "",
    val signedOut: Boolean = false,
    val playback: YouTubePlaybackState? = null,
    /** Pages opened from the feeds, the one showing last. */
    val browse: List<YouTubeBrowsePage> = emptyList(),
    val menu: YouTubeVideoMenuState? = null,
    /** Videos to play after the current one, in order, before YouTube's own pick. Kept by [YouTubeQueueStore] until the app closes. */
    val queue: List<YouTubeVideo> = emptyList(),
    val notice: YouTubeNotice? = null,
    /** What YouTube suggests for the query being typed on the Search tab. */
    val searchSuggestions: List<String> = emptyList(),
    /** The profile's last searches, newest first, for when the query is empty. */
    val recentSearches: List<String> = emptyList(),
    /** YouTube's search filters (sort, upload date, type, length), applied to each search. */
    val searchFilter: YouTubeSearchFilter = YouTubeSearchFilter(),
    /** How fast videos play; kept from one video to the next, as on YouTube. */
    val playbackSpeed: Float = 1f,
    /** Set on the YouTube Kids screen, which shows only this; null on the regular YouTube screen. */
    val kids: YouTubeKidsState? = null
) {
    val currentFeed: YouTubeFeedState
        get() = browse.lastOrNull()?.feed ?: feeds[selectedFeed] ?: YouTubeFeedState()
}

/** Which list a load is for: one of the tabs, or the page opened [Browse.depth] deep over them. */
private sealed interface FeedKey {
    /** The feed it pages and filters as. Opened pages page through browse, as the home feed does. */
    val feed: YouTubeFeed

    data class Tab(override val feed: YouTubeFeed) : FeedKey

    data class Browse(val depth: Int, val target: YouTubeBrowseTarget) : FeedKey {
        override val feed: YouTubeFeed
            get() = YouTubeFeed.HOME
    }
}

@HiltViewModel
class YouTubeViewModel @Inject constructor(
    private val youTubeService: YouTubeService,
    @YouTubeSectionExtractor private val extractor: InAppYouTubeExtractor,
    private val sponsorBlock: SponsorBlockService,
    private val settings: YouTubeSettingsDataStore,
    private val captionService: YouTubeCaptionService,
    private val playerSettings: PlayerSettingsDataStore,
    private val resumeStore: YouTubeResumeStore,
    private val deArrow: DeArrowService,
    private val returnDislike: ReturnYouTubeDislikeService,
    private val playRequests: YouTubePlayRequests,
    private val queueStore: YouTubeQueueStore,
    private val screenTime: ScreenTimeManager,
    private val parentalControls: ParentalControls,
    authDataStore: YouTubeAuthDataStore,
    savedStateHandle: SavedStateHandle = SavedStateHandle()
) : ViewModel() {
    /**
     * The YouTube Kids screen (#972): the kids feed only, always signed out, and none of regular
     * YouTube's calls (feeds, search, Up Next, history, likes, subscriptions, playlists, comments,
     * channels). Every action that would reach them does nothing here. Set by the route's
     * [KIDS_ARG]; fixed for the view model's life.
     */
    private val kidsMode: Boolean = savedStateHandle.get<Boolean>(KIDS_ARG) == true
    private var kidsJob: Job? = null

    // Videos the end card's countdown started in a row; a video picked by hand resets it.
    private var autoplayStreak = 0
    /** The video screen time refused to start, with its autoplay streak: it starts if a parent adds time. */
    private var refusedStart: Pair<YouTubeVideo, Int>? = null
    private var screenTimeJob: Job? = null
    private var lastScreenTimeTickMs = 0L
    /** The monotonic clock screen time is counted with; tests replace it. */
    internal var elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() }

    internal companion object {
        /**
         * How long a tab's feed stays as loaded. Coming back to a tab later than this (or to the
         * screen) loads it again, so Home's recommendations and the subscriptions keep up.
         */
        const val FEED_STALE_MS = 15 * 60 * 1000L

        /** Waits before each try at a feed's next page; the first goes at once. */
        val LOAD_MORE_RETRY_DELAYS_MS = listOf(0L, 2_000L, 5_000L)

        /** How often a playing video's position is sent to YouTube history. */
        const val HISTORY_REPORT_INTERVAL_MS = 30_000L

        /** How often a playing video's position is kept for resuming it in Fetch. */
        const val RESUME_SAVE_INTERVAL_MS = 15_000L

        /** How long a found stream waits on SponsorBlock, so a segment at 0:00 is skipped. */
        const val SEGMENTS_WAIT_MS = 1_500L

        /** How long typing pauses before YouTube is asked for suggestions. */
        const val SUGGEST_DEBOUNCE_MS = 250L

        /** The speeds the player offers, as YouTube's does. */
        val PLAYBACK_SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

        /** How many pages in a row the feed filter may hide entirely before loading stops for now. */
        const val MAX_HIDDEN_PAGES = 3

        /** How often playing time is counted against a kids profile's screen time, as in the main player. */
        const val SCREEN_TIME_TICK_MS = 5_000L

        /** The route argument that opens the screen as YouTube Kids. */
        const val KIDS_ARG = "kids"

        /** How many of the kids feed's next videos the end card offers besides Up Next. */
        const val KIDS_UP_NEXT_COUNT = 8
    }

    private val _uiState = MutableStateFlow(
        if (kidsMode) YouTubeUiState(kids = YouTubeKidsState()) else YouTubeUiState(queue = queueStore.get())
    )
    val uiState: StateFlow<YouTubeUiState> = _uiState.asStateFlow()

    private val loadJobs = mutableMapOf<FeedKey, Job>()
    private val loadMoreJobs = mutableListOf<Job>()
    private var playbackJob: Job? = null
    private var captionJob: Job? = null
    /** The caption languages to try, best first: the last one picked, then Settings' languages. */
    private var captionLanguages: List<String> = emptyList()
    private var menuJob: Job? = null
    private var playingPlaylistsJob: Job? = null
    private var watchSession: YouTubeWatchSession? = null
    private var lastPositionMs = 0L
    private var lastDurationMs = 0L
    private var lastReportAtMs = 0L
    private var lastResumeSaveAtMs = 0L
    /** Where the playing video resumed, once it has; the history session starts there. */
    private var resumedAtMs: Long? = null
    private var suggestJob: Job? = null
    private var qualityJob: Job? = null
    private var detailsJob: Job? = null
    private var deArrowEnabled = YouTubeSettingsDataStore.DEFAULT_DEARROW_ENABLED
    private val brandingJobs = mutableListOf<Job>()
    private var lastIdentity: Pair<String?, String?>? = null
    private var feedFilter = YouTubeSettingsDataStore.DEFAULT_FEED_FILTER

    init {
        if (kidsMode) {
            loadKidsHome()
        } else {
            startRegularYouTube(authDataStore)
        }
    }

    private fun startRegularYouTube(authDataStore: YouTubeAuthDataStore) {
        viewModelScope.launch {
            // Signing in, out, or switching channel or profile shows other feeds; start them over.
            authDataStore.state.collect { auth ->
                val signedIn = auth.isSignedIn
                val identity = auth.refreshToken to auth.pageId
                if (identity == lastIdentity && _uiState.value.signedOut == !signedIn) return@collect
                lastIdentity = identity
                // Nothing the old account asked for may land in the new one's feeds.
                cancelFeedLoads()
                menuJob?.cancel()
                _uiState.update {
                    it.copy(signedOut = !signedIn, feeds = emptyMap(), searchQuery = "", browse = emptyList(), menu = null)
                }
                val selected = _uiState.value.selectedFeed
                if (signedIn && selected != YouTubeFeed.SEARCH) load(FeedKey.Tab(selected))
            }
        }
        viewModelScope.launch {
            // Turning Shorts, live streams or watched videos on or off loads the feeds again with the new choice.
            settings.feedFilter.collect { filter ->
                if (filter == feedFilter) return@collect
                feedFilter = filter
                reloadFeeds()
            }
        }
        viewModelScope.launch {
            // Turning DeArrow on or off shows the feeds again with or without its titles.
            settings.deArrowEnabled.collect { enabled ->
                if (enabled == deArrowEnabled) return@collect
                deArrowEnabled = enabled
                reloadFeeds()
            }
        }
        viewModelScope.launch {
            settings.recentSearches.collect { recent -> _uiState.update { it.copy(recentSearches = recent) } }
        }
        viewModelScope.launch {
            // A video picked elsewhere (Home's YouTube row) plays as the screen opens.
            playRequests.pending.collect { if (it != null) playRequests.take()?.let(::play) }
        }
    }

    // --- YouTube Kids ---

    /** Loads the kids home: its tabs, and the videos of the tab it opens on. */
    private fun loadKidsHome() {
        kidsJob?.cancel()
        _uiState.update { it.copy(kids = YouTubeKidsState(isLoading = true)) }
        kidsJob = viewModelScope.launch {
            val home = try {
                youTubeService.loadKidsHome()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Unreadable, empty or offline alike: the screen says it isn't available, and
                // nothing from regular YouTube takes its place.
                _uiState.update { it.copy(kids = YouTubeKidsState(isLoading = false, failed = true)) }
                return@launch
            }
            // Videos from a section that isn't one of the tabs are kept apart from them, so no
            // tab is labelled with them and every tab still loads its own.
            val selected = home.selectedTab ?: YouTubeKidsState.UNLISTED_TAB
            val tabs = home.tabs
            _uiState.update {
                it.copy(
                    kids = YouTubeKidsState(
                        tabs = tabs,
                        selectedTab = selected,
                        videos = mapOf(selected to home.videos),
                        isLoading = false
                    )
                )
            }
        }
    }

    /** Shows the kids tab at [index], loading it the first time or after it failed. */
    fun selectKidsTab(index: Int) {
        val kids = _uiState.value.kids ?: return
        val tab = kids.tabs.getOrNull(index) ?: return
        val loaded = kids.videos[index]
        _uiState.update { state -> state.copy(kids = state.kids?.copy(selectedTab = index, failed = false, isLoading = loaded == null)) }
        if (loaded != null) return
        kidsJob?.cancel()
        kidsJob = viewModelScope.launch {
            val videos = try {
                youTubeService.loadKidsTab(tab.params)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            _uiState.update { state ->
                val current = state.kids ?: return@update state
                if (current.selectedTab != index) return@update state
                state.copy(
                    kids = if (videos == null) {
                        current.copy(isLoading = false, failed = true)
                    } else {
                        current.copy(isLoading = false, failed = false, videos = current.videos + (index to videos))
                    }
                )
            }
        }
    }

    /** Retry after "isn't available": the tab showing again, or the whole home when it never loaded. */
    fun retryKids() {
        val kids = _uiState.value.kids ?: return
        if (kids.tabs.isEmpty() || kids.videos.isEmpty() || kids.selectedTab !in kids.tabs.indices) {
            loadKidsHome()
        } else {
            selectKidsTab(kids.selectedTab)
        }
    }

    /** Whether [video] is one the kids feed showed; only those play on the YouTube Kids screen. */
    private fun isKidsFeedVideo(video: YouTubeVideo): Boolean =
        _uiState.value.kids?.videos?.values?.any { videos -> videos.any { it.videoId == video.videoId } } == true

    /**
     * What follows [video] in the kids feed: the videos after it in the tab it's in, in order. Up
     * Next is the first; the end card offers the rest. Empty at the end of the tab.
     */
    private fun kidsFeedAfter(video: YouTubeVideo): List<YouTubeVideo> {
        val kids = _uiState.value.kids ?: return emptyList()
        val tabVideos = kids.videos[kids.selectedTab]?.takeIf { list -> list.any { it.videoId == video.videoId } }
            ?: kids.videos.values.firstOrNull { list -> list.any { it.videoId == video.videoId } }
            ?: return emptyList()
        val index = tabVideos.indexOfFirst { it.videoId == video.videoId }
        return tabVideos.drop(index + 1).take(KIDS_UP_NEXT_COUNT + 1)
    }

    /** Loads what's showing again, and drops the rest to load when it next shows. */
    private fun reloadFeeds() {
        cancelFeedLoads()
        val state = _uiState.value
        val selected = state.selectedFeed
        val reload = state.browse.isNotEmpty() || state.feeds[selected] != null &&
            (selected != YouTubeFeed.SEARCH || state.searchQuery.isNotBlank())
        // Opened pages stay open; each loads again when it next shows.
        _uiState.update { it.copy(feeds = emptyMap(), browse = it.browse.map { page -> YouTubeBrowsePage(page.target) }) }
        if (!state.signedOut && reload) load(currentKey())
    }

    private fun cancelFeedLoads() {
        loadJobs.values.forEach { it.cancel() }
        loadJobs.clear()
        loadMoreJobs.forEach { it.cancel() }
        loadMoreJobs.clear()
        brandingJobs.forEach { it.cancel() }
        brandingJobs.clear()
    }

    /**
     * Shows [feed]'s tab. Its feed loads when it hasn't yet, failed, or is older than
     * [FEED_STALE_MS]; picking the tab that's already showing loads it again (the TV's refresh).
     */
    fun selectFeed(feed: YouTubeFeed) {
        if (kidsMode) return // Not part of YouTube Kids.
        val before = _uiState.value
        val reselected = before.selectedFeed == feed && before.browse.isEmpty()
        // A tab closes the pages opened over the tabs.
        loadJobs.keys.filterIsInstance<FeedKey.Browse>().forEach { loadJobs.remove(it)?.cancel() }
        _uiState.update { it.copy(selectedFeed = feed, browse = emptyList()) }
        val state = _uiState.value.feeds[feed]
        val reload = when {
            feed == YouTubeFeed.SEARCH -> reselected && state?.loaded == true && _uiState.value.searchQuery.isNotBlank()
            state == null || state.failed -> true
            state.isLoading -> false
            else -> reselected || isStale(state)
        }
        if (reload) load(FeedKey.Tab(feed))
    }

    fun refresh() = if (kidsMode) retryKids() else load(currentKey())

    /** The screen is showing again (back from elsewhere in the app, or the TV woke): a stale tab loads again. */
    fun onScreenResumed() {
        if (kidsMode) return // Not part of YouTube Kids.
        val state = _uiState.value
        if (state.signedOut || state.browse.isNotEmpty() || state.playback != null || state.selectedFeed == YouTubeFeed.SEARCH) return
        val feed = state.feeds[state.selectedFeed] ?: return
        if (!feed.isLoading && isStale(feed)) load(currentKey())
    }

    private fun isStale(feed: YouTubeFeedState): Boolean =
        feed.loaded && !feed.failed && System.currentTimeMillis() - feed.loadedAtMs >= FEED_STALE_MS

    /**
     * After watching, Home's recommendations and the history have moved on: the tabs not showing
     * load again when next picked. The one showing stays put, so focus stays on the video watched.
     */
    private fun markFeedsStaleAfterWatching() {
        val showing = _uiState.value.selectedFeed
        _uiState.update { state ->
            state.copy(feeds = state.feeds.mapValues { (feed, feedState) ->
                if (feed != showing && (feed == YouTubeFeed.HOME || feed == YouTubeFeed.HISTORY)) feedState.copy(loadedAtMs = 0L) else feedState
            })
        }
    }

    /** Opens [target] over the tabs: a channel, a playlist, or all of a row. */
    fun openBrowse(target: YouTubeBrowseTarget) {
        if (kidsMode) return // Not part of YouTube Kids.
        _uiState.update { it.copy(browse = it.browse + YouTubeBrowsePage(target)) }
        load(currentKey())
    }

    /** Opens [channel], one of a collaboration's, or else the video's uploader. */
    fun openChannel(video: YouTubeVideo, channel: YouTubeChannelRef? = null) {
        if (kidsMode) return // Not part of YouTube Kids.
        val channelId = channel?.channelId ?: video.channelId ?: video.channels.firstOrNull()?.channelId ?: return
        // A collaboration's byline names all of its channels; the channel's own name is better.
        val name = channel?.name ?: video.channels.firstOrNull { it.channelId == channelId }?.name ?: video.channelName
        openBrowse(YouTubeBrowseTarget(browseId = channelId, title = name))
    }

    /** Back from an opened page, to the page or tab under it. */
    fun closeBrowse() {
        val key = currentKey() as? FeedKey.Browse ?: return
        loadJobs.remove(key)?.cancel()
        _uiState.update { it.copy(browse = it.browse.dropLast(1)) }
        // The filter changing while it was covered leaves what's under it to load now.
        val below = currentKey()
        val state = feedState(below)
        val needsLoad = if (state == null) {
            below is FeedKey.Tab && (below.feed != YouTubeFeed.SEARCH || _uiState.value.searchQuery.isNotBlank())
        } else {
            !state.loaded && !state.isLoading
        }
        if (needsLoad && !_uiState.value.signedOut) load(below)
    }

    fun onSearchQueryChange(query: String) {
        if (kidsMode) return // Not part of YouTube Kids.
        _uiState.update { it.copy(searchQuery = query) }
        suggestJob?.cancel()
        if (query.isBlank()) {
            _uiState.update { it.copy(searchSuggestions = emptyList()) }
            return
        }
        suggestJob = viewModelScope.launch {
            delay(SUGGEST_DEBOUNCE_MS)
            val suggestions = orNull { youTubeService.searchSuggestions(query) }.orEmpty()
            // Only for the query still typed.
            _uiState.update { if (it.searchQuery == query) it.copy(searchSuggestions = suggestions) else it }
        }
    }

    fun submitSearch() {
        if (kidsMode) return // Not part of YouTube Kids.
        val query = _uiState.value.searchQuery.trim()
        if (query.isEmpty()) return
        suggestJob?.cancel()
        _uiState.update { it.copy(searchSuggestions = emptyList()) }
        viewModelScope.launch { orNull { settings.addRecentSearch(query) } }
        load(FeedKey.Tab(YouTubeFeed.SEARCH))
    }

    /** Searches for a suggestion or a recent search. */
    fun searchFor(query: String) {
        if (kidsMode) return // Not part of YouTube Kids.
        _uiState.update { it.copy(searchQuery = query) }
        submitSearch()
    }

    /** Changes the search filters; a search already made runs again with them. */
    fun setSearchFilter(filter: YouTubeSearchFilter) {
        if (kidsMode) return // Not part of YouTube Kids.
        if (filter == _uiState.value.searchFilter) return
        _uiState.update { it.copy(searchFilter = filter) }
        // A search still loading is replaced too, so its results match the filters shown.
        val search = _uiState.value.feeds[YouTubeFeed.SEARCH]
        if (_uiState.value.searchQuery.isNotBlank() && (search?.loaded == true || search?.isLoading == true)) {
            load(FeedKey.Tab(YouTubeFeed.SEARCH))
        }
    }

    fun clearRecentSearches() {
        if (kidsMode) return // Not part of YouTube Kids.
        viewModelScope.launch { orNull { settings.clearRecentSearches() } }
    }

    /** Loads the feed's next page, when the user nears its end. */
    fun loadMore() {
        if (kidsMode) return // Not part of YouTube Kids.
        val key = currentKey()
        val state = feedState(key) ?: return
        // Search sends its results as one row that pages on its own, rather than the page.
        if (state.continuation == null && state.shelves.singleOrNull()?.continuation != null) return loadMoreInShelf(0)
        val token = state.continuation ?: return
        if (state.isLoading || state.isLoadingMore) return
        updateFeed(key) { it.copy(isLoadingMore = true) }
        trackLoadMore(viewModelScope.launch {
            val page = fetchMore(key.feed, token)?.let { visiblePage(key, it) { next -> next.continuation } }
            updateExistingFeed(key) { current ->
                when {
                    // The feed was reloaded (a new search, a refresh) while this page loaded; it isn't theirs.
                    current.continuation != token -> current
                    page == null -> current.copy(isLoadingMore = false)
                    else -> current.copy(
                        shelves = appendPage(current.shelves, page),
                        continuation = page.continuation,
                        isLoadingMore = false
                    )
                }
            }
            page?.let { brandFeeds(it.shelves.flatMap { shelf -> shelf.videos }) }
        })
    }

    /** Loads more of one row, when focus nears its last video. */
    fun loadMoreInShelf(shelfIndex: Int) {
        if (kidsMode) return // Not part of YouTube Kids.
        val key = currentKey()
        val state = feedState(key) ?: return
        val token = state.shelves.getOrNull(shelfIndex)?.continuation ?: return
        if (shelfIndex in state.loadingShelves) return
        updateFeed(key) { it.copy(loadingShelves = it.loadingShelves + shelfIndex) }
        trackLoadMore(viewModelScope.launch {
            val page = fetchMore(key.feed, token)?.let { first ->
                visiblePage(key, first) { next -> next.continuation ?: next.shelves.firstNotNullOfOrNull { it.continuation } }
            }
            updateExistingFeed(key) { current ->
                val shelves = current.shelves.toMutableList()
                // After a reload the index may name another row; only the row that asked takes the page.
                val shelf = shelves.getOrNull(shelfIndex)?.takeIf { it.continuation == token }
                if (page != null && shelf != null) {
                    shelves[shelfIndex] = shelf.copy(
                        videos = (shelf.videos + page.shelves.flatMap { it.videos }).distinctBy { it.videoId },
                        links = (shelf.links + page.shelves.flatMap { it.links }).distinctBy { it.target },
                        continuation = page.continuation ?: page.shelves.firstNotNullOfOrNull { it.continuation }
                    )
                }
                current.copy(shelves = shelves, loadingShelves = current.loadingShelves - shelfIndex)
            }
            page?.let { brandFeeds(it.shelves.flatMap { shelf -> shelf.videos }) }
        })
    }

    private fun trackLoadMore(job: Job) {
        loadMoreJobs.removeAll { !it.isActive }
        loadMoreJobs += job
    }

    /** Plays a video picked by hand: the autoplay streak starts over. */
    fun play(video: YouTubeVideo) {
        // On YouTube Kids only the kids feed's own videos play, whatever asks.
        if (kidsMode && !isKidsFeedVideo(video)) return
        startPlayback(video, streak = 0)
    }

    /**
     * Starts [video], [streak] being the autoplay streak it plays with. A kids profile out of
     * screen time (or at bedtime) gets the limit dialog instead, and the video is kept to start
     * if a parent adds time.
     */
    private fun startPlayback(video: YouTubeVideo, streak: Int) {
        // Up Next picked while a video plays (MEDIA_NEXT) gets here before the player reports it
        // stopped: count what played since the last tick, so the check sees it. Tracking carries on.
        if (screenTimeJob?.isActive == true) countScreenTime()
        val status = screenTime.status()
        if (status.isBlocked) {
            refuseForScreenTime(video, streak, status)
            return
        }
        refusedStart = null
        autoplayStreak = streak
        qualityJob?.cancel()
        detailsJob?.cancel()
        playbackJob?.cancel()
        captionJob?.cancel()
        playingPlaylistsJob?.cancel()
        // Retry of the video that just failed: carry on from where it stopped, rather than wait on
        // the resume point it saved in the background.
        val retryFromMs = _uiState.value.playback?.takeIf { it.video.videoId == video.videoId }
            ?.let { _ -> lastPositionMs.takeIf { it > 0L } }
        finishWatchSession()
        resumedAtMs = null
        lastResumeSaveAtMs = 0L
        _uiState.update { state ->
            // Playing the same video again (Retry) is a new attempt: it resumes from the saved place.
            val attempt = state.playback?.takeIf { it.video.videoId == video.videoId }?.attempt?.plus(1) ?: 0
            // A queued video that is played, by hand or in its turn, leaves the queue.
            val queue = state.queue.filterNot { it.videoId == video.videoId }
            // YouTube Kids has no queue, and must not empty the regular screen's.
            if (!kidsMode) queueStore.set(queue)
            state.copy(
                queue = queue,
                playback = YouTubePlaybackState(video, attempt = attempt, autoplayStreak = autoplayStreak, queuedNext = queue.firstOrNull())
            )
        }
        playbackJob = viewModelScope.launch {
            val modes = setting(YouTubeSettingsDataStore.DEFAULT_SPONSOR_BLOCK_MODES) { settings.sponsorBlockModes.first() }
            val segments = async {
                val categories = modes.filterValues { it != SponsorBlockMode.OFF }.keys.map { it.apiName }
                if (setting(true) { settings.isSponsorBlockEnabled() }) sponsorBlock.segments(video.videoId, categories) else emptyList()
            }
            // YouTube Kids asks regular YouTube nothing: no signed-in player info (history,
            // captions), and no watch page, whose Up Next and related videos aren't the kids feed's.
            val playerInfo = async { if (kidsMode) null else youTubeService.loadPlayerInfo(video.videoId) }
            val watchNext = async {
                if (kidsMode) null else orNull { youTubeService.loadWatchNext(video.videoId, video.playlistId, video.playlistIndex) }
            }
            val autoplay = async { setting(YouTubeSettingsDataStore.DEFAULT_AUTOPLAY_ENABLED) { settings.autoplayEnabled.first() } }
            val votes = async {
                if (!kidsMode && setting(false) { settings.returnDislikeEnabled.first() }) returnDislike.votes(video.videoId) else null
            }
            val maxHeight = setting(YouTubeSettingsDataStore.DEFAULT_MAX_VIDEO_HEIGHT) { settings.maxVideoHeight.first() }
            // Read before the stream, so the player can start from it on its first frame.
            val resumePoint = orNull { resumeStore.get(video.videoId) }
            updatePlayback(video) { it.copy(sponsorBlockModes = modes, resumeFromMs = resumePoint?.positionMs, continueFromMs = retryFromMs, defaultQuality = maxHeight) }
            val extraction = try {
                extractor.extractPlaybackSourceResult(video.watchUrl, maxVideoHeight = maxHeight)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                YouTubeExtractionResult.Failure(YouTubeExtractionFailure.FAILED)
            }
            val source = (extraction as? YouTubeExtractionResult.Success)?.source
            // SponsorBlock usually answers before the stream is found. Give it a moment more, so a
            // segment at 0:00 is known before the first frame; otherwise it is applied on arrival,
            // without waiting on the watch page and captions (#787).
            val earlySegments = if (source == null) null else withTimeoutOrNull(SEGMENTS_WAIT_MS) { segments.await() }
            if (earlySegments == null) {
                launch {
                    val skipSegments = segments.await()
                    updatePlayback(video) { it.copy(skipSegments = skipSegments) }
                }
            }
            // Finding the stream takes a while: Play pressed just before bedtime can be ready after
            // it. Check again before the player gets the stream, and keep the video for a grant.
            if (source != null && source.videoUrl.isNotBlank()) {
                val readyStatus = screenTime.status()
                if (readyStatus.isBlocked) {
                    updatePlayback(video) { it.copy(isLoading = false) }
                    refuseForScreenTime(video, streak, readyStatus)
                    coroutineContext.cancelChildren()
                    return@launch
                }
            }
            updatePlayback(video) { playback ->
                if (source == null || source.videoUrl.isBlank()) {
                    playback.copy(
                        isLoading = false,
                        failed = true,
                        failureReason = (extraction as? YouTubeExtractionResult.Failure)?.reason
                            ?: YouTubeExtractionFailure.NO_PLAYABLE_STREAM
                    )
                } else {
                    playback.copy(
                        skipSegments = earlySegments ?: playback.skipSegments,
                        videoUrl = source.videoUrl,
                        audioUrl = source.audioUrl,
                        isLoading = false,
                        playingHeight = source.videoHeight,
                        availableQualities = source.videoQualities,
                        audioTracks = source.audioTracks,
                        audioTrackId = source.audioTrackId
                    )
                }
            }
            val info = playerInfo.await()
            if (!kidsMode && setting(true) { settings.isWatchHistoryEnabled() }) {
                // When playback already resumed, history starts from there rather than from 0.
                watchSession = youTubeService.newWatchSession(
                    video.videoId,
                    info,
                    startPositionSec = (resumedAtMs ?: 0L) / 1000f
                )
            }
            val storyboard = YouTubeStoryboard.parse(info?.storyboardSpec ?: source?.storyboardSpec)
            updatePlayback(video) { it.copy(storyboard = storyboard) }
            // Captions are extra: if setting them up fails, the video plays without them.
            if (source != null) orNull { setUpCaptions(video, source.captionsJson, info?.captions) }
            val next = watchNext.await()?.let { feedFilter.apply(it) }
            val autoplayEnabled = autoplay.await()
            val playerStillWatching = setting<Pair<Boolean, Int>?>(null) {
                playerSettings.playerSettings.first().let { it.stillWatchingEnabled to it.stillWatchingEpisodeThreshold }
            }
            val stillWatchingAfter = youTubeStillWatchingAfter(
                settingEnabled = playerStillWatching?.first ?: false,
                threshold = playerStillWatching?.second ?: Int.MAX_VALUE,
                kidsAutoplayCap = parentalControls.autoplayEpisodeCap()
            )
            // On YouTube Kids, what plays next is the kids feed's next video, in order.
            val kidsAfter = if (kidsMode) kidsFeedAfter(video) else emptyList()
            updatePlayback(video) {
                it.copy(
                    suggestedNext = if (kidsMode) kidsAfter.firstOrNull() else next?.next,
                    related = if (kidsMode) kidsAfter else next?.related.orEmpty(),
                    autoplay = autoplayEnabled,
                    stillWatchingAfter = stillWatchingAfter,
                    actions = next?.actions,
                    playlist = next?.playlist,
                    chapters = next?.chapters.orEmpty()
                )
            }
            // The TV watch page doesn't always carry chapters; the web one does.
            if (!kidsMode && next?.chapters.isNullOrEmpty()) {
                val chapters = orNull { youTubeService.loadChapters(video.videoId) }.orEmpty()
                if (chapters.isNotEmpty()) updatePlayback(video) { it.copy(chapters = chapters) }
            }
            // Counts are extra: they show when they come, without holding up the rest.
            votes.await()?.let { counts -> updatePlayback(video) { it.copy(votes = counts) } }
            next?.let { brandPlayback(video, it.related + listOfNotNull(it.next)) }
        }
    }

    /** Playback started at [positionMs] instead of the beginning: history counts from there. */
    fun onResumed(positionMs: Long) {
        resumedAtMs = positionMs
        watchSession?.startAt(positionMs / 1000f)
    }

    fun setPlaybackSpeed(speed: Float) {
        _uiState.update { it.copy(playbackSpeed = speed) }
    }

    /** Shows [track], or turns captions off with null. Remembered for the next video. */
    fun selectCaption(track: YouTubeCaptionTrack?) {
        val video = _uiState.value.playback?.video ?: return
        captionJob?.cancel()
        viewModelScope.launch { orNull { settings.setCaptionPreference(track != null, track?.languageCode) } }
        // Turning captions off forgets the language in Settings; CC brings this one back.
        track?.let { captionLanguages = (listOf(it.languageCode) + captionLanguages).distinct() }
        updatePlayback(video) {
            it.copy(selectedCaption = track, captionCues = emptyList(), captionsFailed = false, captionsLoading = track != null)
        }
        if (track == null) return
        captionJob = viewModelScope.launch {
            val cues = captionService.cues(track)
            updatePlayback(video) { playback ->
                if (playback.selectedCaption?.id != track.id) return@updatePlayback playback
                playback.copy(captionCues = cues, captionsLoading = false, captionsFailed = cues.isEmpty())
            }
        }
    }

    private suspend fun setUpCaptions(video: YouTubeVideo, extractorCaptions: String?, signedInCaptions: JsonElement?) {
        val style = playerSettings.playerSettings.first().subtitleStyle
        val (enabled, savedLanguage) = settings.captionPreference()
        // The last language picked here, then the subtitle languages from Fetch's playback settings.
        val languages = listOfNotNull(savedLanguage, style.preferredLanguage, style.secondaryPreferredLanguage)
        captionLanguages = languages
        val blocks = listOf(
            extractorCaptions?.let { runSuspendCatching { Json.parseToJsonElement(it) }.getOrNull() },
            signedInCaptions
        )
        val tracks = captionService.tracks(blocks, translateInto = languages)
        updatePlayback(video) { it.copy(captionTracks = tracks, captionStyle = style) }
        if (enabled) pickDefaultCaptionTrack(tracks, languages)?.let(::selectCaption)
    }

    /** Called about every quarter second while a video plays. */
    fun onPlaybackProgress(positionMs: Long, durationMs: Long) {
        if (durationMs <= 0L || positionMs <= 0L) return
        lastPositionMs = positionMs
        lastDurationMs = durationMs
        val now = System.currentTimeMillis()
        if (watchSession != null && now - lastReportAtMs >= HISTORY_REPORT_INTERVAL_MS) {
            lastReportAtMs = now
            reportHistory()
        }
        if (now - lastResumeSaveAtMs >= RESUME_SAVE_INTERVAL_MS) {
            lastResumeSaveAtMs = now
            saveResumePoint()
        }
    }

    /** Keeps the playing video's position for resuming it later, outliving this screen. */
    private fun saveResumePoint() {
        val video = _uiState.value.playback?.video ?: return
        if (lastDurationMs <= 0L) return
        resumeStore.saveInBackground(video.videoId, lastPositionMs, lastDurationMs)
    }

    /**
     * Plays the video at another quality: [height] is the tallest stream wanted, or null for
     * Settings' cap. The stream is fetched again at that cap and carries on where it was. When
     * no stream comes back, the current one keeps playing.
     */
    fun setQuality(height: Int?) {
        val playback = _uiState.value.playback ?: return
        if (playback.quality == height || playback.videoUrl.isNullOrBlank()) return
        val video = playback.video
        qualityJob?.cancel()
        updatePlayback(video) { it.copy(qualityLoading = true) }
        qualityJob = viewModelScope.launch {
            val cap = height ?: playback.defaultQuality
            val source = try {
                // A picked dub carries over to the new quality.
                extractor.extractPlaybackSource(video.watchUrl, maxVideoHeight = cap, audioTrackId = playback.audioTrackId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            // A quality that only comes with another audio track is not the one asked for.
            val lostAudioTrack = playback.audioTrackId != null && source?.audioTrackId != playback.audioTrackId
            if (source == null || source.videoUrl.isBlank() || lostAudioTrack) {
                updatePlayback(video) { it.copy(qualityLoading = false) }
                notify(YouTubeNotice.QualityFailed)
                return@launch
            }
            updatePlayback(video) {
                it.copy(
                    videoUrl = source.videoUrl,
                    audioUrl = source.audioUrl,
                    quality = height,
                    playingHeight = source.videoHeight,
                    availableQualities = source.videoQualities.ifEmpty { it.availableQualities },
                    audioTracks = source.audioTracks,
                    audioTrackId = source.audioTrackId,
                    // Where playback is as the new stream arrives; it kept playing meanwhile.
                    continueFromMs = lastPositionMs,
                    qualityLoading = false
                )
            }
        }
    }

    /**
     * Plays the video's audio in another of its languages (a dub, or back to the original) from
     * where it is. The stream is found again with that track; if it doesn't come back with it,
     * the current one keeps playing.
     */
    fun setAudioTrack(trackId: String) {
        val playback = _uiState.value.playback ?: return
        if (playback.videoUrl.isNullOrBlank()) return
        val video = playback.video
        if (playback.audioTrackId == trackId) {
            // Back to the playing track while another was loading: that switch is called off.
            if (playback.qualityLoading) {
                qualityJob?.cancel()
                updatePlayback(video) { it.copy(qualityLoading = false) }
            }
            return
        }
        qualityJob?.cancel()
        updatePlayback(video) { it.copy(qualityLoading = true) }
        qualityJob = viewModelScope.launch {
            val source = try {
                extractor.extractPlaybackSource(
                    video.watchUrl,
                    maxVideoHeight = playback.quality ?: playback.defaultQuality,
                    audioTrackId = trackId
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (source == null || source.videoUrl.isBlank() || source.audioTrackId != trackId) {
                updatePlayback(video) { it.copy(qualityLoading = false) }
                notify(YouTubeNotice.Failed)
                return@launch
            }
            updatePlayback(video) {
                it.copy(
                    videoUrl = source.videoUrl,
                    audioUrl = source.audioUrl,
                    playingHeight = source.videoHeight,
                    availableQualities = source.videoQualities.ifEmpty { it.availableQualities },
                    audioTracks = source.audioTracks,
                    audioTrackId = source.audioTrackId,
                    continueFromMs = lastPositionMs,
                    qualityLoading = false
                )
            }
        }
    }

    /** Loads what's under the player (description, numbers, first comments) the first time it's opened. */
    fun loadDetails() {
        if (kidsMode) return // Not part of YouTube Kids.
        val playback = _uiState.value.playback ?: return
        if (playback.details != null || playback.detailsLoading) return
        val video = playback.video
        updatePlayback(video) { it.copy(detailsLoading = true, detailsFailed = false) }
        detailsJob?.cancel()
        detailsJob = viewModelScope.launch {
            val details = youTubeService.loadVideoDetails(video.videoId)
            updatePlayback(video) { it.copy(details = details, detailsLoading = false, detailsFailed = details == null) }
        }
    }

    /** The next page of comments, as the list nears its end. */
    fun loadMoreComments() {
        if (kidsMode) return // Not part of YouTube Kids.
        val playback = _uiState.value.playback ?: return
        val details = playback.details ?: return
        val token = details.commentsContinuation ?: return
        if (playback.commentsLoadingMore) return
        val video = playback.video
        updatePlayback(video) { it.copy(commentsLoadingMore = true) }
        detailsJob = viewModelScope.launch {
            val page = youTubeService.loadComments(token)
            updatePlayback(video) { current ->
                val shown = current.details ?: return@updatePlayback current.copy(commentsLoadingMore = false)
                if (shown.commentsContinuation != token) return@updatePlayback current.copy(commentsLoadingMore = false)
                current.copy(
                    commentsLoadingMore = false,
                    details = if (page == null) shown else shown.copy(
                        comments = (shown.comments + page.comments).distinctBy { it.id },
                        commentsContinuation = page.continuation
                    )
                )
            }
        }
    }

    /**
     * The player stopped on an error mid-video (the stream link expired or was refused, or the
     * network dropped). Keeps the place, so Retry picks up there with a fresh link.
     */
    fun onPlaybackError() {
        val video = _uiState.value.playback?.video ?: return
        saveResumePoint()
        reportHistory()
        updatePlayback(video) { it.copy(isLoading = false, failed = true, failureReason = null) }
    }

    fun retryPlayback() {
        _uiState.value.playback?.video?.let { startPlayback(it, autoplayStreak) }
    }

    fun closePlayback() {
        stopScreenTimeTracking()
        refusedStart = null
        qualityJob?.cancel()
        detailsJob?.cancel()
        playbackJob?.cancel()
        captionJob?.cancel()
        playingPlaylistsJob?.cancel()
        playbackJob = null
        val watched = lastPositionMs > 0L
        markProgressOnCard()
        _uiState.update { it.copy(playback = null) }
        if (watched) markFeedsStaleAfterWatching()
    }

    /** Rates the playing video. Shown at once, and undone if YouTube refuses. */
    fun rate(status: YouTubeLikeStatus) {
        if (kidsMode) return // Not part of YouTube Kids.
        val playback = _uiState.value.playback ?: return
        val actions = playback.actions?.takeIf { it.likeStatus != null } ?: return
        changeActions(playback.video, actions, actions.copy(likeStatus = status)) {
            youTubeService.setLikeStatus(playback.video.videoId, status)
        }
    }

    /** Subscribes to the playing video's channel, or unsubscribes. Shown at once, and undone if YouTube refuses. */
    fun toggleSubscription() {
        if (kidsMode) return // Not part of YouTube Kids.
        val playback = _uiState.value.playback ?: return
        val actions = playback.actions ?: return
        val channelId = actions.channelId ?: return
        val subscribed = actions.subscribed ?: return
        changeActions(playback.video, actions, actions.copy(subscribed = !subscribed)) {
            youTubeService.setSubscribed(
                channelId,
                subscribed = !subscribed,
                params = if (subscribed) actions.unsubscribeParams else actions.subscribeParams
            )
        }
    }

    /** Leaves the player for the playing video's channel. */
    fun openPlayingChannel() {
        if (kidsMode) return // Not part of YouTube Kids.
        val playback = _uiState.value.playback ?: return
        val channelId = playback.actions?.channelId ?: playback.video.channelId ?: return
        val name = playback.actions?.channelName ?: playback.video.channelName
        closePlayback()
        openBrowse(YouTubeBrowseTarget(browseId = channelId, title = name))
    }

    private fun changeActions(
        video: YouTubeVideo,
        before: YouTubeVideoActions,
        after: YouTubeVideoActions,
        request: suspend () -> Unit
    ) {
        updatePlayback(video) { it.copy(actions = after, actionFailed = false) }
        viewModelScope.launch {
            val done = orNull { request() } != null
            if (!done) updatePlayback(video) { playback ->
                // Only undone if nothing changed it since.
                if (playback.actions == after) playback.copy(actions = before, actionFailed = true) else playback
            }
        }
    }

    /** Opens [video]'s long-press menu, and reads its playlists and channel for the actions that need them. */
    fun openMenu(video: YouTubeVideo) {
        if (kidsMode) return // Not part of YouTube Kids.
        menuJob?.cancel()
        val openPlaylist = _uiState.value.browse.lastOrNull()?.target
            ?.takeIf { it.browseId.startsWith(YouTubeInnerTube.PLAYLIST_BROWSE_PREFIX) }
        _uiState.update { it.copy(menu = YouTubeVideoMenuState(video, openPlaylist)) }
        menuJob = viewModelScope.launch {
            val actions = async { orNull { youTubeService.loadWatchNext(video.videoId).actions } }
            val playlists = orNull { youTubeService.loadPlaylistOptions(video.videoId) }
            updateMenu(video) { it.copy(playlists = playlists, playlistsFailed = playlists == null) }
            val loaded = actions.await()
            updateMenu(video) { it.copy(actions = loaded) }
        }
    }

    /** Queues the menu's video: to play straight after the current one, or after the rest of the queue. */
    fun queueMenuVideo(playNext: Boolean) {
        if (kidsMode) return // Not part of YouTube Kids.
        val video = _uiState.value.menu?.video ?: return
        closeMenu()
        setQueue(youTubeQueueWith(_uiState.value.queue, video, playNext))
        notify(YouTubeNotice.Queued(playNext))
    }

    fun unqueueMenuVideo() {
        if (kidsMode) return // Not part of YouTube Kids.
        val video = _uiState.value.menu?.video ?: return
        closeMenu()
        setQueue(_uiState.value.queue.filterNot { it.videoId == video.videoId })
        notify(YouTubeNotice.Unqueued)
    }

    /** Replaces the queue; the video playing shows its new head as Up Next. */
    private fun setQueue(queue: List<YouTubeVideo>) {
        _uiState.update { state ->
            val playing = state.playback?.video?.videoId
            val upcoming = queue.filterNot { it.videoId == playing }
            state.copy(queue = upcoming, playback = state.playback?.copy(queuedNext = upcoming.firstOrNull()))
        }
        queueStore.set(_uiState.value.queue)
    }

    fun closeMenu() {
        menuJob?.cancel()
        menuJob = null
        _uiState.update { it.copy(menu = null) }
    }

    /** Shows the list of playlists to save the menu's video to, or goes back to the menu. */
    fun showPlaylistPicker(show: Boolean) {
        if (kidsMode) return // Not part of YouTube Kids.
        _uiState.update { state -> state.copy(menu = state.menu?.copy(pickingPlaylist = show)) }
    }

    /**
     * Saves the menu's video to [option], or takes it out when it's there already. Shown at once,
     * and undone if YouTube refuses. Taken out of the playlist that's open, it leaves its page too.
     */
    fun togglePlaylist(option: YouTubePlaylistOption, closeMenu: Boolean = false) {
        if (kidsMode) return // Not part of YouTube Kids.
        val video = _uiState.value.menu?.video ?: return
        editPlaylist(YouTubeSaveList.MENU, video, option, closeMenu)
    }

    /** Saves the playing video to [option], or takes it out, from the player's Save list. */
    fun togglePlayingPlaylist(option: YouTubePlaylistOption) {
        if (kidsMode) return // Not part of YouTube Kids.
        val video = _uiState.value.playback?.video ?: return
        editPlaylist(YouTubeSaveList.PLAYER, video, option, closeMenu = false)
    }

    private fun editPlaylist(list: YouTubeSaveList, video: YouTubeVideo, option: YouTubePlaylistOption, closeMenu: Boolean) {
        val add = !option.containsVideo
        fun mark(contains: Boolean) = updatePlaylists(list, video) { playlists ->
            playlists?.map { if (it.playlistId == option.playlistId) it.copy(containsVideo = contains) else it }
        }
        mark(add)
        if (closeMenu) closeMenu()
        viewModelScope.launch {
            val done = orNull { youTubeService.setInPlaylist(option.playlistId, video.videoId, inPlaylist = add) } != null
            if (!done) {
                mark(!add)
                notify(YouTubeNotice.Failed)
                return@launch
            }
            if (!add) removeFromPage(YouTubeInnerTube.PLAYLIST_BROWSE_PREFIX + option.playlistId, video.videoId)
            notify(if (add) YouTubeNotice.Saved(option.title) else YouTubeNotice.Removed(option.title))
        }
    }

    /**
     * Reads the playing video's playlists for the player's Save list, each time it opens: only
     * then, so starting a video doesn't make the request.
     */
    fun loadPlayingPlaylists() {
        if (kidsMode) return // Not part of YouTube Kids.
        val video = _uiState.value.playback?.video ?: return
        playingPlaylistsJob?.cancel()
        updatePlayback(video) { it.copy(playlists = null, playlistsFailed = false) }
        playingPlaylistsJob = viewModelScope.launch {
            val playlists = orNull { youTubeService.loadPlaylistOptions(video.videoId) }
            updatePlayback(video) { it.copy(playlists = playlists, playlistsFailed = playlists == null) }
        }
    }

    /**
     * Makes a playlist named [title] with the video of [list] in it, then reads the playlists
     * again so the new one shows, ticked.
     */
    fun createPlaylist(list: YouTubeSaveList, title: String, privacy: YouTubePlaylistPrivacy) {
        if (kidsMode) return // Not part of YouTube Kids.
        val video = when (list) {
            YouTubeSaveList.MENU -> _uiState.value.menu?.video
            YouTubeSaveList.PLAYER -> _uiState.value.playback?.video
        } ?: return
        val name = title.trim().takeIf { it.isNotEmpty() } ?: return
        // The list shows as loading until it's read again.
        setPlaylists(list, video, playlists = null, failed = false)
        viewModelScope.launch {
            val created = orNull { youTubeService.createPlaylist(name, video.videoId, privacy) } != null
            notify(if (created) YouTubeNotice.Saved(name) else YouTubeNotice.Failed)
            val playlists = orNull { youTubeService.loadPlaylistOptions(video.videoId) }
            setPlaylists(list, video, playlists, failed = playlists == null)
        }
    }

    /** Saves the menu's video to Watch Later, or takes it out, and closes the menu. */
    fun toggleWatchLater() {
        if (kidsMode) return // Not part of YouTube Kids.
        val menu = _uiState.value.menu ?: return
        // Before the playlists load, untitled: the screen names it.
        val option = menu.watchLater
            ?: YouTubePlaylistOption(YouTubeInnerTube.WATCH_LATER_PLAYLIST_ID, title = "", containsVideo = menu.inWatchLater)
        togglePlaylist(option, closeMenu = true)
    }

    /** Takes the menu's video out of Liked videos by clearing its like, and closes the menu. */
    fun removeFromLiked() {
        if (kidsMode) return // Not part of YouTube Kids.
        val video = _uiState.value.menu?.video ?: return
        closeMenu()
        viewModelScope.launch {
            val done = orNull { youTubeService.setLikeStatus(video.videoId, YouTubeLikeStatus.INDIFFERENT) } != null
            if (done) removeFromPage(YouTubeInnerTube.LIKED_BROWSE_ID, video.videoId)
            notify(if (done) YouTubeNotice.RemovedFromLiked else YouTubeNotice.Failed)
        }
    }

    /** Takes the menu's video out of the watch history, and its card off the page, and closes the menu. */
    fun removeFromHistory() {
        if (kidsMode) return // Not part of YouTube Kids.
        val video = _uiState.value.menu?.video ?: return
        sendFeedback(video, video.removeFromHistoryToken ?: return, YouTubeNotice.RemovedFromHistory)
    }

    /** Tells YouTube the menu's video isn't of interest, takes its card off the page, and closes the menu. */
    fun markNotInterested() {
        if (kidsMode) return // Not part of YouTube Kids.
        val video = _uiState.value.menu?.video ?: return
        sendFeedback(video, video.notInterestedToken ?: return, YouTubeNotice.NotInterested)
    }

    /** Sends one of the tile menu's feedback tokens; once YouTube takes it, the card leaves the page it was on. */
    private fun sendFeedback(video: YouTubeVideo, token: String, done: YouTubeNotice) {
        // The page under the menu, which the card leaves.
        val key = currentKey()
        closeMenu()
        viewModelScope.launch {
            val sent = orNull { youTubeService.sendFeedback(token) } != null
            if (sent) removeFromFeed(key, video.videoId)
            notify(if (sent) done else YouTubeNotice.Failed)
        }
    }

    /** Subscribes to the menu's video's channel, or unsubscribes, and closes the menu. */
    fun toggleMenuSubscription() {
        if (kidsMode) return // Not part of YouTube Kids.
        val actions = _uiState.value.menu?.actions ?: return
        val channelId = actions.channelId ?: return
        val subscribed = actions.subscribed ?: return
        closeMenu()
        viewModelScope.launch {
            val done = orNull {
                youTubeService.setSubscribed(
                    channelId,
                    subscribed = !subscribed,
                    params = if (subscribed) actions.unsubscribeParams else actions.subscribeParams
                )
            } != null
            notify(
                when {
                    !done -> YouTubeNotice.Failed
                    subscribed -> YouTubeNotice.Unsubscribed(actions.channelName)
                    else -> YouTubeNotice.Subscribed(actions.channelName)
                }
            )
        }
    }

    /** The notice was shown. */
    fun consumeNotice() {
        _uiState.update { it.copy(notice = null) }
    }

    private fun notify(notice: YouTubeNotice) {
        _uiState.update { it.copy(notice = notice) }
    }

    private fun updatePlaylists(
        list: YouTubeSaveList,
        video: YouTubeVideo,
        transform: (List<YouTubePlaylistOption>?) -> List<YouTubePlaylistOption>?
    ) = when (list) {
        YouTubeSaveList.MENU -> updateMenu(video) { it.copy(playlists = transform(it.playlists)) }
        YouTubeSaveList.PLAYER -> updatePlayback(video) { it.copy(playlists = transform(it.playlists)) }
    }

    private fun setPlaylists(list: YouTubeSaveList, video: YouTubeVideo, playlists: List<YouTubePlaylistOption>?, failed: Boolean) =
        when (list) {
            YouTubeSaveList.MENU -> updateMenu(video) { it.copy(playlists = playlists, playlistsFailed = failed) }
            YouTubeSaveList.PLAYER -> updatePlayback(video) { it.copy(playlists = playlists, playlistsFailed = failed) }
        }

    private fun updateMenu(video: YouTubeVideo, transform: (YouTubeVideoMenuState) -> YouTubeVideoMenuState) {
        _uiState.update { state ->
            val menu = state.menu?.takeIf { it.video.videoId == video.videoId } ?: return@update state
            state.copy(menu = transform(menu))
        }
    }

    /** Drops [videoId] from the open pages of [browseId], once it's been taken out of that playlist. */
    private fun removeFromPage(browseId: String, videoId: String) {
        _uiState.update { state ->
            state.copy(browse = state.browse.map { page ->
                if (page.target.browseId != browseId) page else page.copy(feed = page.feed.without(videoId))
            })
        }
    }

    /**
     * Drops [videoId] from the list [key] names: a tab's feed (History, Home…) or an opened page.
     * A feed reset since stays reset.
     */
    private fun removeFromFeed(key: FeedKey, videoId: String) = updateExistingFeed(key) { it.without(videoId) }

    private fun YouTubeFeedState.without(videoId: String): YouTubeFeedState = copy(
        shelves = shelves
            .map { shelf -> shelf.copy(videos = shelf.videos.filterNot { it.videoId == videoId }) }
            .filterNot { it.isEmpty() }
    )

    /** A video picked on the end card: the autoplay streak starts over. */
    fun playNext(next: YouTubeVideo) {
        if (kidsMode && !isKidsFeedVideo(next)) return
        markProgressOnCard()
        startPlayback(next, streak = 0)
    }

    /** Up Next, started by the end card's countdown. */
    fun autoplayNext(next: YouTubeVideo) {
        if (kidsMode && !isKidsFeedVideo(next)) return
        markProgressOnCard()
        startPlayback(next, streak = autoplayStreak + 1)
    }

    /**
     * The player started or stopped actually playing. While it plays, the time counts against a
     * kids profile's screen time every [SCREEN_TIME_TICK_MS], as the main player's does; when it
     * stops, what was counted is saved.
     */
    fun onPlayingChanged(playing: Boolean) {
        if (playing) startScreenTimeTracking() else stopScreenTimeTracking()
    }

    private fun startScreenTimeTracking() {
        if (screenTimeJob?.isActive == true) return
        lastScreenTimeTickMs = elapsedRealtimeMs()
        screenTimeJob = viewModelScope.launch {
            while (isActive) {
                delay(SCREEN_TIME_TICK_MS)
                countScreenTime()
                // At the limit or bedtime with "stop right away", the video pauses under the
                // dialog; otherwise it plays to its end and the next one is refused.
                if (!screenTime.hardStop() || _uiState.value.playback?.screenTimeBlock != null) continue
                val status = screenTime.status()
                if (status.isBlocked) {
                    _uiState.update { state -> state.copy(playback = state.playback?.copy(screenTimeBlock = status)) }
                }
            }
        }
    }

    private fun stopScreenTimeTracking() {
        val job = screenTimeJob ?: return
        job.cancel()
        screenTimeJob = null
        countScreenTime()
        screenTime.save()
    }

    private fun countScreenTime() {
        val now = elapsedRealtimeMs()
        screenTime.recordPlayback(now - lastScreenTimeTickMs)
        lastScreenTimeTickMs = now
    }

    private fun refuseForScreenTime(video: YouTubeVideo, streak: Int, status: ScreenTimeStatus) {
        refusedStart = video to streak
        _uiState.update { state ->
            // Over the video that was playing (its end card), or an empty player for one picked from the feeds.
            val playback = state.playback ?: YouTubePlaybackState(video, isLoading = false, autoplayStreak = streak)
            state.copy(playback = playback.copy(screenTimeBlock = status))
        }
    }

    /** "That's all for today" was acknowledged: leave the player. */
    fun onScreenTimeExit() {
        closePlayback()
    }

    /** A parent added time: start the video that was refused, or carry on with the one that paused. */
    fun onScreenTimeGranted() {
        val refused = refusedStart
        _uiState.update { state -> state.copy(playback = state.playback?.copy(screenTimeBlock = null)) }
        if (refused != null) startPlayback(refused.first, refused.second)
    }

    /** Sends the last position to history and shows it on the video's card, without reloading the feed. */
    private fun markProgressOnCard() {
        val video = _uiState.value.playback?.video
        saveResumePoint()
        finishWatchSession()
        if (video != null && lastDurationMs > 0L) {
            val percent = (lastPositionMs * 100 / lastDurationMs).toInt().coerceIn(0, 100)
            fun YouTubeFeedState.marked() = copy(shelves = shelves.map { shelf ->
                shelf.copy(videos = shelf.videos.map {
                    if (it.videoId == video.videoId) it.copy(watchedPercent = percent) else it
                })
            })
            _uiState.update { state ->
                state.copy(
                    feeds = state.feeds.mapValues { (_, feed) -> feed.marked() },
                    browse = state.browse.map { it.copy(feed = it.feed.marked()) }
                )
            }
        }
        lastPositionMs = 0L
        lastDurationMs = 0L
    }

    override fun onCleared() {
        stopScreenTimeTracking()
        saveResumePoint()
        finishWatchSession()
        super.onCleared()
    }

    private fun finishWatchSession() {
        if (watchSession != null && lastDurationMs > 0L) reportHistory()
        watchSession = null
        lastReportAtMs = 0L
    }

    private fun reportHistory() {
        val session = watchSession ?: return
        val positionSec = lastPositionMs / 1000f
        val lengthSec = lastDurationMs / 1000f
        // In the service's scope, so the last position still reaches YouTube after this screen is gone.
        youTubeService.reportWatchTimeInBackground(session, positionSec, lengthSec)
    }

    /** A setting's value, or [default] if it can't be read; playback goes on either way. */
    private suspend fun <T> setting(default: T, read: suspend () -> T): T = orNull { read() } ?: default

    /** [block]'s result, or null if it fails for any reason but cancellation. */
    private suspend fun <T> orNull(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * The page after [token]. A failure is tried again after a short wait, twice, since the screen
     * only asks again once focus moves on: a network blip shouldn't end the feed for good.
     */
    private suspend fun fetchMore(feed: YouTubeFeed, token: String): YouTubePage? {
        for ((attempt, wait) in LOAD_MORE_RETRY_DELAYS_MS.withIndex()) {
            if (wait > 0) delay(wait)
            try {
                return youTubeService.loadMore(feed, token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: YouTubeSignedOutException) {
                _uiState.update { it.copy(signedOut = true) }
                return null
            } catch (e: Exception) {
                if (attempt == LOAD_MORE_RETRY_DELAYS_MS.lastIndex) return null
            }
        }
        return null
    }

    /**
     * [page] as the feed filter shows it, with the token after it from [nextToken]. When the filter
     * hides all of a page, the pages after it are read in its place, up to [MAX_HIDDEN_PAGES].
     */
    private suspend fun visiblePage(
        key: FeedKey,
        page: YouTubePage,
        nextToken: (YouTubePage) -> String?
    ): YouTubePage {
        var current = page
        repeat(MAX_HIDDEN_PAGES) {
            val shown = shown(key, current)
            val token = nextToken(current)
            if (shown.shelves.isNotEmpty() || token == null) return shown.copy(continuation = token)
            current = fetchMore(key.feed, token) ?: return shown.copy(continuation = token)
        }
        return shown(key, current).copy(continuation = nextToken(current))
    }

    /**
     * [page] through the feed filter. An opened page also drops "View all" links back to itself:
     * the TV client answers a channel's Videos link with the channel page it's on. A channel's
     * row of its own tabs (Videos, Shorts, Playlists), which YouTube sends last, goes first,
     * without the Releases tab: its albums aren't tiles Fetch reads yet, so it would open empty.
     */
    private fun shown(key: FeedKey, page: YouTubePage): YouTubePage {
        val filtered = feedFilter.apply(page, key.feed)
        if (key !is FeedKey.Browse) return filtered
        val shelves = filtered.shelves.mapNotNull { shelf ->
            val links = shelf.links.filter { it.tab != YouTubeChannelTab.RELEASES }
            val viewAll = shelf.viewAll?.takeIf { it.browseId != key.target.browseId }
            shelf.copy(viewAll = viewAll, links = links).takeIf { !it.isEmpty() }
        }
        val (tabs, rest) = shelves.partition { shelf ->
            shelf.videos.isEmpty() && shelf.links.isNotEmpty() &&
                shelf.links.all { it.kind == YouTubeLinkKind.CHANNEL && it.target.browseId == key.target.browseId }
        }
        return filtered.copy(shelves = tabs + rest)
    }

    private fun currentKey(): FeedKey {
        val state = _uiState.value
        val depth = state.browse.lastIndex
        return if (depth >= 0) FeedKey.Browse(depth, state.browse[depth].target) else FeedKey.Tab(state.selectedFeed)
    }

    private fun feedState(key: FeedKey): YouTubeFeedState? {
        val state = _uiState.value
        return when (key) {
            is FeedKey.Tab -> state.feeds[key.feed]
            is FeedKey.Browse -> state.browse.getOrNull(key.depth)?.takeIf { it.target == key.target }?.feed
        }
    }

    private fun load(key: FeedKey) {
        loadJobs[key]?.cancel()
        val query = _uiState.value.searchQuery
        val filter = _uiState.value.searchFilter
        updateFeed(key) { it.copy(isLoading = true, failed = false) }
        loadJobs[key] = viewModelScope.launch {
            try {
                val first = when (key) {
                    is FeedKey.Tab -> youTubeService.loadFeed(key.feed, query, filter)
                    is FeedKey.Browse -> youTubeService.loadBrowse(key.target)
                }
                val page = visiblePage(key, first) { it.continuation }
                updateFeed(key) {
                    YouTubeFeedState(
                        shelves = page.shelves,
                        continuation = page.continuation,
                        loaded = true,
                        loadedAtMs = System.currentTimeMillis()
                    )
                }
                brandFeeds(page.shelves.flatMap { it.videos })
            } catch (e: CancellationException) {
                throw e
            } catch (e: YouTubeSignedOutException) {
                updateFeed(key) { it.copy(isLoading = false) }
                _uiState.update { it.copy(signedOut = true) }
            } catch (e: Exception) {
                updateFeed(key) { it.copy(isLoading = false, failed = true, loaded = true) }
            }
        }
    }

    /**
     * With DeArrow on, swaps [videos]' titles and thumbnails for its community ones wherever they
     * show, once they arrive. The feed shows YouTube's own meanwhile.
     */
    private fun brandFeeds(videos: List<YouTubeVideo>) {
        if (!deArrowEnabled || videos.isEmpty()) return
        brandingJobs.removeAll { !it.isActive }
        brandingJobs += viewModelScope.launch {
            val branding = orNull { deArrow.branding(videos.map { it.videoId }) }.orEmpty()
            if (branding.isEmpty()) return@launch
            fun YouTubeFeedState.branded() = copy(shelves = shelves.map { shelf ->
                shelf.copy(videos = shelf.videos.map { it.withBranding(branding[it.videoId]) })
            })
            _uiState.update { state ->
                state.copy(
                    feeds = state.feeds.mapValues { (_, feed) -> feed.branded() },
                    browse = state.browse.map { it.copy(feed = it.feed.branded()) }
                )
            }
        }
    }

    /** [brandFeeds] for the end card's videos. */
    private suspend fun brandPlayback(video: YouTubeVideo, videos: List<YouTubeVideo>) {
        if (!deArrowEnabled || videos.isEmpty()) return
        val branding: Map<String, YouTubeBranding> = orNull { deArrow.branding(videos.map { it.videoId }) }.orEmpty()
        if (branding.isEmpty()) return
        updatePlayback(video) { playback ->
            playback.copy(
                suggestedNext = playback.suggestedNext?.withBranding(branding[playback.suggestedNext.videoId]),
                related = playback.related.map { it.withBranding(branding[it.videoId]) }
            )
        }
    }

    /** The remote's CC button: off when on, else the saved or preferred language's track. */
    fun toggleCaptions() {
        val playback = _uiState.value.playback ?: return
        if (playback.captionTracks.isEmpty()) return
        if (playback.selectedCaption != null) {
            selectCaption(null)
            return
        }
        val track = pickDefaultCaptionTrack(playback.captionTracks, captionLanguages)
            ?: playback.captionTracks.first()
        selectCaption(track)
    }

    private fun updatePlayback(video: YouTubeVideo, transform: (YouTubePlaybackState) -> YouTubePlaybackState) {
        _uiState.update { state ->
            val playback = state.playback?.takeIf { it.video.videoId == video.videoId } ?: return@update state
            state.copy(playback = transform(playback))
        }
    }

    /** Like [updateFeed], but leaves a feed that's gone (reset since) gone, so it loads afresh when opened. */
    private fun updateExistingFeed(key: FeedKey, transform: (YouTubeFeedState) -> YouTubeFeedState) =
        updateFeedState(key, create = false, transform)

    private fun updateFeed(key: FeedKey, transform: (YouTubeFeedState) -> YouTubeFeedState) =
        updateFeedState(key, create = true, transform)

    /** An opened page is only ever updated while it's still open; closing it drops what it was loading. */
    private fun updateFeedState(key: FeedKey, create: Boolean, transform: (YouTubeFeedState) -> YouTubeFeedState) {
        _uiState.update { state ->
            when (key) {
                is FeedKey.Tab -> {
                    val current = state.feeds[key.feed] ?: if (create) YouTubeFeedState() else return@update state
                    state.copy(feeds = state.feeds + (key.feed to transform(current)))
                }
                is FeedKey.Browse -> {
                    val page = state.browse.getOrNull(key.depth)?.takeIf { it.target == key.target }
                        ?: return@update state
                    state.copy(browse = state.browse.toMutableList().also { it[key.depth] = page.copy(feed = transform(page.feed)) })
                }
            }
        }
    }
}

/**
 * Adds the next page to a feed. Titled rows are new rows; untitled videos continue the feed's
 * untitled row (subscriptions and history are one long untitled row), or the only row there is.
 */
/**
 * After how many autoplayed videos in a row the end card asks "Are you still watching?", or null
 * when it never does: the player's setting, with a kids profile's autoplay cap turning it on
 * whatever the setting, at the cap or the setting's threshold, whichever is lower.
 */
internal fun youTubeStillWatchingAfter(settingEnabled: Boolean, threshold: Int, kidsAutoplayCap: Int?): Int? {
    val (enabled, after) = effectiveStillWatching(settingEnabled, threshold, kidsAutoplayCap)
    return if (enabled) after.coerceAtLeast(1) else null
}

internal fun appendPage(shelves: List<YouTubeShelf>, page: YouTubePage): List<YouTubeShelf> {
    val result = shelves.toMutableList()
    page.shelves.forEach { shelf ->
        val target = if (shelf.title == null) {
            result.indexOfFirst { it.title == null && it.isShorts == shelf.isShorts }.takeIf { it >= 0 }
                ?: result.singleOrNull()?.let { 0 }
        } else {
            null
        }
        if (target != null) {
            val existing = result[target]
            result[target] = existing.copy(
                videos = (existing.videos + shelf.videos).distinctBy { it.videoId },
                links = (existing.links + shelf.links).distinctBy { it.target }
            )
        } else {
            result += shelf
        }
    }
    return result
}
