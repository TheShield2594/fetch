@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.app.Activity
import android.content.Context
import android.media.AudioDeviceCallback
import androidx.lifecycle.SavedStateHandle
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import com.fetch.tv.core.player.BitrateAwareLoadControl
import com.fetch.tv.core.player.LastPlaybackDiagnostics
import com.fetch.tv.core.player.MpvMidPlaybackStallPolicy
import com.fetch.tv.core.tracking.TrackingMediaReference
import com.fetch.tv.core.tracking.TrackingScrobbleCoordinator
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.data.local.AutoSkipSegmentType
import com.fetch.tv.data.local.InternalPlayerEngine
import com.fetch.tv.data.local.MpvHardwareDecodeMode
import com.fetch.tv.data.local.NextEpisodeThresholdMode
import com.fetch.tv.data.local.AudioDelayRouteDataStore
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.PlayerSettingsDataStore
import com.fetch.tv.data.local.DeviceLocalPlayerPreferences
import com.fetch.tv.data.local.StreamLinkCacheDataStore
import com.fetch.tv.data.local.StreamBadgeSettingsDataStore
import com.fetch.tv.data.local.BingeGroupCacheDataStore
import com.fetch.tv.data.local.StreamAutoPlayMode
import com.fetch.tv.data.mediaserver.ServerPlayback
import com.fetch.tv.data.mediaserver.ServerStreams
import com.fetch.tv.data.repository.ParentalGuideRepository
import com.fetch.tv.data.repository.SkipIntroRepository
import com.fetch.tv.data.repository.SkipInterval
import com.fetch.tv.data.repository.TraktEpisodeMappingService
import com.fetch.tv.domain.model.Subtitle
import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.domain.repository.AddonRepository
import com.fetch.tv.domain.repository.MetaRepository
import com.fetch.tv.domain.repository.StreamRepository
import com.fetch.tv.domain.repository.WatchProgressRepository
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.fetch.tv.core.util.withAppLocale
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class PlayerRuntimeController(
    context: Context,
    internal val watchProgressRepository: WatchProgressRepository,
    internal val metaRepository: MetaRepository,
    internal val streamRepository: StreamRepository,
    internal val addonRepository: AddonRepository,
    internal val subtitleRepository: com.fetch.tv.domain.repository.SubtitleRepository,
    internal val parentalGuideRepository: ParentalGuideRepository,
    internal val trackingScrobbleCoordinator: TrackingScrobbleCoordinator,
    internal val traktEpisodeMappingService: TraktEpisodeMappingService,
    internal val skipIntroRepository: SkipIntroRepository,
    internal val playerSettingsDataStore: PlayerSettingsDataStore,
    internal val deviceLocalPlayerPreferences: DeviceLocalPlayerPreferences,
    internal val streamLinkCacheDataStore: StreamLinkCacheDataStore,
    internal val bestMatchCacheDataStore: com.fetch.tv.data.local.BestMatchCacheDataStore,
    internal val episodeQueueStore: com.fetch.tv.data.local.EpisodeQueueStore,
    internal val streamBadgeSettingsDataStore: StreamBadgeSettingsDataStore,
    internal val bingeGroupCacheDataStore: BingeGroupCacheDataStore,
    internal val layoutPreferenceDataStore: com.fetch.tv.data.local.LayoutPreferenceDataStore,
    internal val episodeShufflePlayback: com.fetch.tv.core.player.EpisodeShufflePlayback,
    internal val watchedItemsPreferences: com.fetch.tv.data.local.WatchedItemsPreferences,
    internal val trackPreferenceDataStore: com.fetch.tv.data.local.TrackPreferenceDataStore,
    internal val audioDelayRouteDataStore: AudioDelayRouteDataStore,
    internal val tmdbService: com.fetch.tv.core.tmdb.TmdbService,
    internal val tmdbMetadataService: com.fetch.tv.core.tmdb.TmdbMetadataService,
    internal val tmdbSettingsDataStore: com.fetch.tv.data.local.TmdbSettingsDataStore,
    internal val youTubeStreamResolver: com.fetch.tv.core.streams.YouTubeStreamResolver,
    internal val streamBadgePresentation: com.fetch.tv.core.streams.StreamBadgePresentation,
    internal val tvRecommendationManager: com.fetch.tv.core.recommendations.TvRecommendationManager,
    internal val serverPlayback: ServerPlayback,
    internal val serverStreams: ServerStreams,
    internal val parentalControls: com.fetch.tv.core.parental.ParentalControls,
    internal val screenTime: com.fetch.tv.core.parental.ScreenTimeManager,
    internal val sleepTimer: com.fetch.tv.core.player.SleepTimer,
    internal val profileId: Int,
    internal val savedStateHandle: SavedStateHandle,
    internal val scope: CoroutineScope
) {

    /** Resolved once so every `context.getString(...)` here follows the app language. */
    internal val context: Context = context.withAppLocale()

    companion object {
        private val CONVERTIBLE_DV_PROFILES = setOf("5", "7")
        internal const val TAG = "PlayerViewModel"
        internal const val FIRST_FRAME_TIMEOUT_MS = 12_000L
        // Stall watchdog: re-seeks past the buffered edge if bufferedPosition stops
        // advancing during STATE_BUFFERING. Fires before OkHttp's readTimeout.
        internal const val STALL_WATCHDOG_THRESHOLD_MS = 15_000L
        internal const val STALL_WATCHDOG_POLL_INTERVAL_MS = 1_000L
        internal const val MAX_TIMEOUT_RECOVERY_ATTEMPTS = 2
        internal const val ADDON_SUBTITLE_TRACK_ID_PREFIX = "fetch-addon-sub:"
    }

    internal data class PendingAudioSelection(
        val language: String?,
        val name: String?,
        val streamUrl: String,
        val trackId: String? = null
    )

    internal data class RememberedTrackSelection(
        val language: String?,
        val name: String?,
        val trackId: String? = null,
        val indexHint: Int? = null,
        val languageIndexHint: Int? = null,
        val isForcedHint: Boolean? = null
    )

    internal sealed class RememberedSubtitleSelection {
        data object Disabled : RememberedSubtitleSelection()
        data class Internal(
            val track: RememberedTrackSelection
        ) : RememberedSubtitleSelection()
        data class Addon(
            val id: String,
            val url: String,
            val language: String,
            val addonName: String
        ) : RememberedSubtitleSelection()
    }

    internal data class TrackPreference(
        val audio: RememberedTrackSelection? = null,
        val subtitle: RememberedSubtitleSelection? = null
    )

    internal data class PendingEngineSwitchTrackPreference(
        val streamUrl: String,
        val preference: TrackPreference,
        val sourceEngine: InternalPlayerEngine
    )

    internal data class ExplicitSubtitleSelectionForEngineSwitch(
        val streamUrl: String,
        val selection: RememberedSubtitleSelection
    )

    internal val navigationArgs = PlayerNavigationArgs.from(savedStateHandle)
    internal val initialStreamUrl: String = navigationArgs.streamUrl
    internal val title: String = navigationArgs.title
    internal val streamName: String? = navigationArgs.streamName
    internal val year: String? = navigationArgs.year
    internal val headersJson: String? = navigationArgs.headersJson
    internal val contentId: String? = navigationArgs.contentId
    internal val contentType: String? = navigationArgs.contentType
    internal val contentName: String? = navigationArgs.contentName
    internal val poster: String? = navigationArgs.poster
    internal val backdrop: String? = navigationArgs.backdrop
    internal val logo: String? = navigationArgs.logo
    internal val videoId: String? = navigationArgs.videoId
    internal val initialSeason: Int? = navigationArgs.initialSeason
    internal val initialEpisode: Int? = navigationArgs.initialEpisode
    internal val initialEpisodeTitle: String? = navigationArgs.initialEpisodeTitle
    internal val launchStartedAtElapsedMs: Long? = navigationArgs.launchStartedAtMs
    internal val mediaSourceFactory = PlayerMediaSourceFactory(context.applicationContext).apply {
        onStreamRedirected = { requestedUrl, resolvedUrl -> handleStreamRedirect(requestedUrl, resolvedUrl) }
    }

    // The file rate is the only one every container reports, so the playhead is placed in the
    // file by how far through it is rather than by any declared bitrate.
    private val vodCachePlayheadBytesProvider: () -> Long = {
        val timeline = playbackTimeline.value
        val sizeBytes = currentVideoSize ?: 0L
        if (timeline.duration > 0L && sizeBytes > 0L && timeline.currentPosition > 0L) {
            (sizeBytes.toDouble() * timeline.currentPosition / timeline.duration).toLong()
        } else {
            0L
        }
    }

    init {
        PlayerMediaSourceFactory.vodCachePlayheadBytesProvider = vodCachePlayheadBytesProvider
    }

    // Closed on exit (stopAndRelease) or when the ViewModel is cleared, whichever comes first.
    private val playerSession = com.fetch.tv.core.player.PlayerSessionTracker.open()

    internal var currentVideoHash: String? = navigationArgs.videoHash
    internal var currentVideoSize: Long? = navigationArgs.videoSize
    internal var currentFilename: String? = navigationArgs.filename
        ?: streamFilenameFromUrl(initialStreamUrl)
    internal var currentAddonName: String? = navigationArgs.addonName
    internal var currentAddonLogo: String? = navigationArgs.addonLogo
    internal var currentStreamDescription: String? = navigationArgs.streamDescription
    internal var contentLanguage: String? = navigationArgs.contentLanguage
    internal var currentVideoCodec: String? = null
    internal var currentVideoWidth: Int? = null
    internal var currentVideoHeight: Int? = null
    internal var currentVideoBitrate: Int? = null
    internal var currentStreamUrl: String
    internal var reportedServerUrl: String? = null
    internal var serverAudioChosenByUser = false
    internal var currentStreamResponseHeaders: Map<String, String> = emptyMap()
    internal var currentStreamCacheKey: String? = null
    internal var currentStreamMimeType: String?
    internal var currentHeaders: Map<String, String>
    internal var streamSubtitles: List<Subtitle> = emptyList()

    init {
        val initialPlaybackRequest = PlayerMediaSourceFactory.normalizePlaybackRequest(
            initialStreamUrl,
            PlayerMediaSourceFactory.parseHeaders(headersJson)
        )
        currentStreamUrl = initialPlaybackRequest.url
        currentStreamMimeType = PlayerMediaSourceFactory.inferMimeType(
            url = initialPlaybackRequest.url,
            filename = currentFilename,
            responseHeaders = currentStreamResponseHeaders
        )
        currentHeaders = initialPlaybackRequest.headers
        streamSubtitles = StreamSidecarSubtitles.forUrl(initialStreamUrl)
            .ifEmpty { StreamSidecarSubtitles.forUrl(currentStreamUrl) }
    }

    fun getCurrentStreamUrl(): String = currentStreamUrl
    fun getCurrentHeaders(): Map<String, String> = currentHeaders

    fun stopAndRelease() {
        // Cache counters only reach the card on a natural finish, so capture them when the user exits too.
        val diagnostics = lastPlaybackDiagnosticsForReport
        if (diagnostics.timestampMs > 0L) {
            // Only a profile 5 or 7 source that actually converted counts; every other playback
            // still runs the bridge self-test and would otherwise stamp a conversion that never ran.
            val converted = diagnostics.dv7DoviSuccess > 0 &&
                diagnostics.dvSourceProfile in CONVERTIBLE_DV_PROFILES
            val updated = diagnostics.copy(
                vodCacheStats = mediaSourceFactory.vodCacheStatsLabel(context),
                dvConvertEndedAtMs = if (converted) {
                    System.currentTimeMillis()
                } else {
                    diagnostics.dvConvertEndedAtMs
                }
            )
            lastPlaybackDiagnosticsForReport = updated
            scope.launch {
                runSuspendCatching { playerSettingsDataStore.setLastPlaybackDiagnostics(updated) }
            }
        }
        mediaSourceFactory.logVodCacheStats()
        // Title-scoped work that releasePlayer() leaves running across stream switches.
        metaFetchJob?.cancel()
        metaFetchJob = null
        nextSourceJob?.cancel()
        nextSourceJob = null
        releaseProcessWideReferences()
        com.fetch.tv.core.memory.MemoryTrim.unregister(playbackMemoryTrimmable)
        stopNetworkWatch()
        mediaSourceFactory.evictCachedSession()
        releasePlayer()
        playerSession.close()
    }

    // These are process wide, so without this the exited player stays reachable until the next one
    // replaces them; the identity checks keep a player that has already started from losing its own.
    private fun releaseProcessWideReferences() {
        if (PlayerMediaSourceFactory.vodCachePlayheadBytesProvider === vodCachePlayheadBytesProvider) {
            PlayerMediaSourceFactory.vodCachePlayheadBytesProvider = null
        }
        val ownAllocator = _loadControl?.allocator
        if (ownAllocator != null && FetchExoPlayerPerformanceHelper.liveAllocator === ownAllocator) {
            FetchExoPlayerPerformanceHelper.liveAllocator = null
        }
    }

    internal var currentVideoId: String? = videoId
    internal var currentSeason: Int? = initialSeason
    internal var currentEpisode: Int? = initialEpisode
    internal var currentEpisodeTitle: String? = initialEpisodeTitle

    internal val _uiState = MutableStateFlow(
        PlayerUiState(
            title = title,
            contentName = contentName,
            currentStreamName = streamName,
            currentStreamUrl = currentStreamUrl,
            currentStreamInfoHash = navigationArgs.infoHash,
            currentStreamFileIdx = navigationArgs.fileIdx,
            currentStreamAddonName = navigationArgs.addonName,
            releaseYear = year,
            contentType = contentType,
            backdrop = backdrop,
            logo = logo,
            showLoadingOverlay = true,
            currentSeason = currentSeason,
            currentEpisode = currentEpisode,
            currentVideoId = currentVideoId,
            currentEpisodeTitle = currentEpisodeTitle
        )
    )

    init {
        startScreenTimeTracking()
        observeSessionNextEpisode()
        startSleepTimerTracking()
    }

    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            _uiState
                .map { it.isPlaying }
                .distinctUntilChanged()
                .collect { isPlaying ->
                    com.fetch.tv.core.recommendations.TvRecommendationManager.setPlaybackActive(
                        this@PlayerRuntimeController,
                        isPlaying
                    )
                }
        }
    }

    internal fun consumePendingExitReason() {
        _uiState.update { it.copy(pendingExitReason = null) }
    }

    internal val _playbackTimeline = MutableStateFlow(PlaybackTimelineState())
    val playbackTimeline: StateFlow<PlaybackTimelineState> = _playbackTimeline.asStateFlow()

    internal val _seekPreview = MutableStateFlow(SeekPreviewState())
    val seekPreview: StateFlow<SeekPreviewState> = _seekPreview.asStateFlow()

    /** Frames for the seek bubble (#769); fetched only while a seek is in progress. */
    internal val seekThumbnails = SeekThumbnails(context)
    val seekThumbnail: StateFlow<SeekThumbnailFrame?> get() = seekThumbnails.frame

    internal val liveWatchClock = LivePlaybackWatchClock()
    internal val liveEdgeTracker = LiveEdgeTracker()
    internal var livePlaybackLatched: Boolean = false

    internal fun updatePlaybackTimeline(
        currentPosition: Long = _playbackTimeline.value.currentPosition,
        duration: Long = _playbackTimeline.value.duration,
        bufferedPosition: Long = _playbackTimeline.value.bufferedPosition,
        isLive: Boolean = _playbackTimeline.value.isLive,
        watchedDurationMs: Long = _playbackTimeline.value.watchedDurationMs,
        isLiveSeekable: Boolean = _playbackTimeline.value.isLiveSeekable,
        liveEdgeMs: Long = _playbackTimeline.value.liveEdgeMs
    ) {
        val liveSeekable = isLive && isLiveSeekable
        if (_uiState.value.isLive != isLive || _uiState.value.isLiveSeekable != liveSeekable) {
            _uiState.update { it.copy(isLive = isLive, isLiveSeekable = liveSeekable) }
        }
        // The first known duration decides whether a stream is a stand-in clip (#969).
        if (duration > 0L && placeholderCheckedUrl != currentStreamUrl && hasRenderedFirstFrame) {
            checkForPlaceholderClip(durationMs = duration)
        }
        _playbackTimeline.update {
            it.copy(
                currentPosition = currentPosition.coerceAtLeast(0L),
                duration = duration.coerceAtLeast(0L),
                bufferedPosition = bufferedPosition.coerceAtLeast(0L),
                isLive = isLive,
                watchedDurationMs = watchedDurationMs.coerceAtLeast(0L),
                isLiveSeekable = liveSeekable,
                liveEdgeMs = if (liveSeekable) liveEdgeMs.coerceAtLeast(0L) else 0L
            )
        }
    }

    internal fun publishPlaybackTimeline(
        currentPosition: Long,
        duration: Long,
        bufferedPosition: Long,
        playerReportsLive: Boolean,
        isPlaying: Boolean
    ) {
        livePlaybackLatched = LivePlaybackUiPolicy.nextLiveLatch(
            playerReportsLive = playerReportsLive,
            previouslyLatched = livePlaybackLatched
        )
        val isLive = LivePlaybackUiPolicy.isLivePlayback(
            playerReportsLive = playerReportsLive,
            contentType = contentType,
            latchedLive = livePlaybackLatched,
            contentId = contentId
        )
        val watched = liveWatchClock.watchedDurationMs(
            isLive = isLive,
            isPlaying = isPlaying,
            nowElapsedMs = android.os.SystemClock.elapsedRealtime()
        )
        // A live stream the player can seek in has a DVR window: find its edge so the controls
        // can say how far behind live playback is (#714).
        val liveSeekable = isLive && duration > 0L && isCurrentPlaybackSeekable()
        val liveEdge = if (liveSeekable) {
            liveEdgeTracker.liveEdgeMs(
                positionMs = currentPosition,
                durationMs = duration,
                isPlaying = isPlaying,
                measure = pendingPreviewSeekPosition == null
            )
        } else {
            liveEdgeTracker.reset()
            0L
        }
        updatePlaybackTimeline(
            currentPosition = currentPosition,
            duration = duration,
            bufferedPosition = bufferedPosition,
            isLive = isLive,
            watchedDurationMs = watched,
            isLiveSeekable = liveSeekable,
            liveEdgeMs = liveEdge
        )
    }

    internal fun resetPlaybackTimeline() {
        livePlaybackLatched = false
        liveWatchClock.reset()
        liveEdgeTracker.reset()
        pendingPreviewSeekPosition = null
        if (_uiState.value.isLive || _uiState.value.isLiveSeekable) {
            _uiState.update { it.copy(isLive = false, isLiveSeekable = false) }
        }
        _playbackTimeline.value = PlaybackTimelineState()
    }

    internal var _exoPlayer: ExoPlayer? = null
    val exoPlayer: ExoPlayer?
        get() = _exoPlayer
    @Volatile var videoAspectRatio: Float = 0f
    @Volatile var exoPlayerView: androidx.media3.ui.PlayerView? = null
    internal var _loadControl: DefaultLoadControl? = null
    internal var playbackSpeedAwareAudioSink: PlaybackSpeedAwareAudioSink? = null

    internal var progressJob: Job? = null
    internal var firstFrameWatchdogJob: Job? = null
    internal var stallWatchdogJob: Job? = null
    internal var seekSourceLogJob: Job? = null
    internal var hideControlsJob: Job? = null
    internal var hideSeekOverlayJob: Job? = null
    internal var previewSeekFallbackJob: Job? = null
    internal var seekFeedbackJob: Job? = null
    internal var watchProgressSaveJob: Job? = null
    internal var seekProgressSyncJob: Job? = null
    internal val afrPreflightGate = AfrPreflightGate()
    internal var hideAspectRatioIndicatorJob: Job? = null
    internal var hideStreamSourceIndicatorJob: Job? = null
    internal var hidePlayerEngineSwitchInfoJob: Job? = null
    internal var hideSubtitleDelayOverlayJob: Job? = null
    internal var subtitleAutoSyncLoadJob: Job? = null
    internal var automaticSubtitleSyncJob: Job? = null // AutoSync hook
    /** mpv: the add-on subtitle download and sub-add in flight, which AutoSync lets land first. */
    internal var mpvAddonSubtitleSelectionJob: Job? = null // AutoSync hook
    /** Moves on with every mpv addon-subtitle pick or cancel; a pick clears its spinner only while it still matches (#726). */
    internal var mpvAddonSubtitlePickToken: Long = 0L
    /** ExoPlayer sidecar path: external addon cues without setMediaSource (preserves buffer). */
    internal var sidecarSubtitleJob: Job? = null
    internal var sidecarGenerationCounter: Long = 0L // AutoSync hook
    internal var activeSidecarGeneration: Long = 0L // AutoSync hook
    internal var activeSidecarSubtitleKey: String? = null
    internal var sidecarTimedCues: List<androidx.media3.extractor.text.CuesWithTiming> = emptyList()
    internal var lastSidecarCueSignature: Long? = null
    internal var exoSubtitleViewRef: WeakReference<androidx.media3.ui.SubtitleView>? = null
    /** Cancels previous TEXT-track bounce jobs when subtitle delay is adjusted repeatedly. */
    internal var subtitleTimingRefreshJob: Job? = null
    /** The addon subtitle fetch in flight; replaced by the next fetch and cancelled on release (#703). */
    internal var addonSubtitleFetchJob: Job? = null
    internal var nextEpisodeAutoPlayJob: Job? = null
    /** Whether [nextEpisodeAutoPlayJob] was started by the user (Next, the card's Play) rather than the card (#694). */
    internal var nextEpisodeAutoPlayUserInitiated: Boolean = false
    /**
     * Completed when the user asks to start the next episode while autoplay waits for the end of
     * a file with no credits markers (#693), so it starts at once instead of at the end.
     */
    internal var nextEpisodeStartNowSignal: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    internal var streamResolveJob: Job? = null
    internal var stillWatchingPromptJob: Job? = null
    internal var sourceStreamsJob: Job? = null
    internal var sourceFilterFullList: List<com.fetch.tv.domain.model.Stream> = emptyList()
    internal var sourceBadgedAddonNames: Set<String> = emptySet()
    internal var sourceStreamsScope: kotlinx.coroutines.CoroutineScope? = null
    internal var episodeStreamsScope: kotlinx.coroutines.CoroutineScope? = null
    internal var episodeBadgeJob: Job? = null
    internal var sourceStreamsCacheRequestKey: String? = null
    internal var sourceStreamsFetchCompleted: Boolean = false
    internal var hostActivityRef: WeakReference<Activity>? = null
    internal var initialPlaybackStarted: Boolean = false
    internal var lastPlaybackDiagnosticsForReport: LastPlaybackDiagnostics =
        LastPlaybackDiagnostics.EMPTY
    internal val playbackAnalyticsDiagnostics = PlayerPlaybackAnalyticsDiagnostics()
    internal val loadingDiagnosticEvents: ArrayDeque<PlayerLoadingDiagnosticEvent> = ArrayDeque()
    internal val loadingDiagnosticRawEventLines: ArrayDeque<String> = ArrayDeque()
    internal val pendingPlaybackRawEventLines: ArrayDeque<String> = ArrayDeque()
    internal var loadingDiagnosticsStartedAtMs: Long = 0L
    internal var currentLoadingPhase: String = "idle"
    internal var currentLoadingPhaseStartedAtMs: Long = 0L
    internal var lastLoadingDiagnosticSignature: String = ""
    internal var startupPhaseSequence: Int = 0

    internal var lastSavedPosition: Long = 0L
    internal val saveThresholdMs = 5000L
    private var playbackItemGeneration: Long = 0L
    private var _playbackItem: PlaybackItemState? = null

    /**
     * The item playing now (#777). Looked up from the episode identity on every read, so the first
     * read after [currentVideoId], [currentSeason] or [currentEpisode] change starts the new item:
     * its flags start clear, and the old item's coroutines are cancelled.
     */
    internal val playbackItem: PlaybackItemState
        get() {
            val key = PlaybackItemKey(currentVideoId, currentSeason, currentEpisode)
            _playbackItem?.takeIf { it.key == key }?.let { return it }
            _playbackItem?.cancel()
            return PlaybackItemState(key, ++playbackItemGeneration, scope.coroutineContext[kotlinx.coroutines.Job])
                .also { _playbackItem = it }
        }

    /** Work that belongs to the item on screen; cancelled when the item changes. */
    internal val itemScope: CoroutineScope
        get() = scope.childScopeFor(playbackItem)

    internal var hasMarkedCurrentEpisodeCompleted: Boolean
        get() = playbackItem.hasMarkedCompleted
        set(value) { playbackItem.hasMarkedCompleted = value }
    /** The completion mark came from the natural end, so later in-progress saves are stale. */
    internal var currentEpisodeCompletionIsFinal: Boolean
        get() = playbackItem.completionIsFinal
        set(value) { playbackItem.completionIsFinal = value }
    /**
     * Which item the completion flags above belong to. A save captures it synchronously, and only
     * touches the flags if it still matches after its suspensions, so a late save for the previous
     * episode can't mark the new one (TheShield2594/fetch#708).
     */
    internal val watchProgressFlagsGeneration: Long
        get() = playbackItem.let { it.generation * PASSES_PER_ITEM + it.passGeneration }
    /** Serializes watch-progress saves so a later save never lands before an earlier one. */
    internal val watchProgressSaveMutex = kotlinx.coroutines.sync.Mutex()
    // Queue restores run one at a time, in the order requested (see restoreQueueItem).
    internal val queueRestoreMutex = kotlinx.coroutines.sync.Mutex()
    internal var lastKnownDuration: Long = 0L

    internal var playbackStartedForParentalGuide = false
    internal var hasRenderedFirstFrame = false
        set(value) {
            field = value
            if (value) firstFramePlayedUrl = currentStreamUrl
        }
    /** The stream that last showed a frame, kept across retries that re-create the player. */
    internal var firstFramePlayedUrl: String? = null
    // Prevent the previous stream's end from completing the new stream.
    internal var endDetectionArmed = false
    // Ignore EOF until MPV has reported a non-EOF state for this stream.
    internal var mpvEofSeenClear = false
    internal var shouldEnforceAutoplayOnFirstReady = true

    internal var rebufferCount: Int = 0
    internal var rebufferTotalMs: Long = 0L
    internal var rebufferStartedAtMs: Long = 0L
    /** Back buffer (ms) currently in force, after the first-frame DV7/low-RAM resolution. */
    internal var effectiveBackBufferDurationMs: Int = 0
    /** Custom LoadControl for this playback (null when using stock); used to resolve the back buffer at first frame. */
    internal var currentBitrateAwareLoadControl: BitrateAwareLoadControl? = null
    /** Parallel chunk buffer overhead (MB) currently deducted from the target buffer size. */
    internal var currentParallelChunkOverheadMb: Int = 0
    // Buffer budget for this session, from MemoryBudget.playbackBudgetMb at playback start.
    internal var currentPlaybackBudgetMb: Int = com.fetch.tv.ui.screens.settings.MemoryBudget.budgetMb
    /** Back buffer (ms) the user configured, captured at build to restore once DV7 status is known. */
    internal var configuredBackBufferMs: Int = 0
    /**
     * Set once the system reported TRIM_MEMORY_RUNNING_CRITICAL while this controller played (#935).
     * Kept for the rest of the title, so a rebuild or the first-frame DV7 resolution does not grow
     * the back buffer again on a device already short of memory.
     */
    @Volatile
    internal var playbackMemoryTrimmed: Boolean = false
    /** Watches the default network while a stream is open, so a drop waits instead of failing (#934). */
    internal val connectivityMonitor = com.fetch.tv.core.network.ConnectivityMonitor(context.applicationContext)
    internal var networkWatchJob: Job? = null
    /** Re-reads the network while waiting, in case a short drop never reached the callback. */
    internal var networkRecheckJob: Job? = null
    /** True from a network loss until it comes back; stalls and errors meanwhile are not failures. */
    @Volatile
    internal var waitingForNetwork: Boolean = false
    /**
     * Set when a playback error was held because the network was down: the position to reopen at
     * once it is back (0 before the first frame). Null when nothing is held.
     */
    internal var networkHeldErrorPositionMs: Long? = null
    /** Answers foreground memory pressure while a player is built; see [trimPlaybackMemory]. */
    internal val playbackMemoryTrimmable = com.fetch.tv.core.memory.MemoryTrim.Trimmable { stage ->
        if (stage == com.fetch.tv.core.memory.MemoryTrim.Stage.RUNNING_CRITICAL) {
            scope.launch { trimPlaybackMemory() }
        }
    }
    internal var metaVideos: List<Video> = emptyList()
    internal var playbackShuffleState: com.fetch.tv.core.player.PlaybackShuffleState? = null
    internal var metaGenres: List<String> = emptyList()
    internal var metaCountry: String? = null
    internal var metaFetchJob: Job? = null
    internal var nextEpisodeVideo: Video? = null
    internal var nextEpisodePreloadJob: Job? = null
    internal var nextEpisodePreloadTriggered: Boolean = false
    /** The next episode's source, picked ahead during the last minutes for [playNextEpisode] (#944). */
    internal val nextEpisodePickCache =
        NextEpisodePickCache<kotlinx.coroutines.Deferred<com.fetch.tv.domain.model.Stream?>>(
            nowMs = android.os.SystemClock::elapsedRealtime
        )
    /** The ending episode's display mode, offered to the preflight of a pre-resolved next one. */
    internal var displayModeHandoff: DisplayModeHandoff? = null
    internal var userPausedManually = false
    /** The item and stream the player was last built for, so a re-init of it keeps the pause (#945). */
    internal var lastPlayerInitKey: PlayerInitKey? = null
    /** When the sleep timer's prompt closes the player, on [sleepTimer]'s clock. */
    internal var sleepTimerPromptEndsAtMs: Long = 0L

    internal var isInBackground: Boolean = false
    // Playing when ON_PAUSE arrived, and not hidden (ON_STOP) since: a transient pause such as the
    // Assistant overlay, after which ON_RESUME carries on playing.
    internal var resumePlaybackAfterTransientPause: Boolean = false
    internal var pendingBackgroundCrashRecovery: Boolean = false
    // ExoPlayer stopped on ON_STOP so its codecs are released while the app is hidden.
    internal var exoStoppedForLifecycle: Boolean = false
    // Set when the player is stopped on purpose and prepared again on the same item.
    internal var holdExoTracksAcrossStop: Boolean = false
    // Decoded subtitle bodies, shared by the sidecar, AutoSync and the timing dialog (#727).
    internal val subtitleBodyMemo = com.fetch.tv.core.player.SubtitleBodyMemo()
    // elapsedRealtime of the last ExoPlayer release; 0 until one has been released.
    internal var lastExoPlayerReleaseElapsedMs: Long = 0L
    internal var backgroundCrashSavedPositionMs: Long = 0L

    // Mirrored into the UI state so the scrubber can draw the segments; set once per title, not per tick.
    internal var skipIntervals: List<SkipInterval> = emptyList()
        set(intervals: List<SkipInterval>) {
            field = intervals
            _uiState.update { if (it.skipSegments == intervals) it else it.copy(skipSegments = intervals) }
        }
    // Chapters of the playing stream and the skip segments made from their names (#658).
    internal val chapterState = PlayerChapterState()
    internal var skipIntroEnabled: Boolean = true
    internal var parentalGuideEnabled: Boolean = false
    internal var autoSkipSegmentTypes: Set<AutoSkipSegmentType> = emptySet()
    internal var playerSettingsInitialized: Boolean = false
    internal var skipIntroFetchedKey: String? = null
    internal val autoSkippedIntervalKeys: MutableSet<String> = mutableSetOf()
    // Key of the segment just skipped: until playback leaves it, a late position tick inside it
    // must not bring the button back for a moment.
    internal var skippedIntervalKey: String? = null
    internal var autoSubtitleSelected: Boolean = false
    /** Addon subtitles that failed to load on this stream; auto-selection skips them (#716). */
    internal val failedAutoAddonSubtitleUrls: MutableSet<String> = mutableSetOf()
    internal var isUserExplicitSubtitleSelection: Boolean = false
    internal var lastSubtitlePreferredLanguage: String? = null
    internal var lastSubtitleSecondaryLanguage: String? = null
    internal var lastUseForcedSubtitles: Boolean? = null
    internal var lastSubtitleMode: com.fetch.tv.data.local.SubtitleMode? = null
    internal var pendingAddonSubtitleLanguage: String? = null
    internal var pendingAddonSubtitleTrackId: String? = null
    internal var pendingAudioSelectionAfterSubtitleRefresh: PendingAudioSelection? = null
    internal var rememberedTrackPreference: TrackPreference? = null
    internal var persistedTrackPreference: TrackPreference? = null
    // The preference as loaded from the store for this title. Never consumed: restore drains
    // persistedTrackPreference field by field, so saves fall back to this copy instead (#691).
    internal var loadedTrackPreference: TrackPreference? = null
    internal var pendingEngineSwitchTrackPreference: PendingEngineSwitchTrackPreference? = null
    internal var explicitSubtitleSelectionForEngineSwitch: ExplicitSubtitleSelectionForEngineSwitch? = null
    internal var effectiveSubtitleSelectionForEngineSwitch: ExplicitSubtitleSelectionForEngineSwitch? = null
    // The addon subtitle the user last picked, and the subtitle preference saved before it (#951).
    internal var subtitleBeforeAddonPick: Pair<String, RememberedSubtitleSelection?>? = null
    // Addon subtitle URLs with no .ass/.ssa extension whose body turned out to be ASS (#951).
    internal val assSubtitleUrlsByContent: MutableSet<String> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    // Subtitle URLs whose server sent an ASS/SSA Content-Type (#951); the body sniff above confirms them.
    internal val assSubtitleUrlsByContentType: MutableSet<String> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    internal var subtitleDisabledByPersistedPreference: Boolean = false
    internal var subtitleAddonRestoredByPersistedPreference: Boolean = false
    internal var pendingRestoredAddonSubtitle: com.fetch.tv.domain.model.Subtitle? = null
    internal var attachedAddonSubtitleKeys: Set<String> = emptySet()
    internal var hasScannedTextTracksOnce: Boolean = false
    internal var streamReuseLastLinkEnabled: Boolean = false
    internal var autoSwitchInternalPlayerOnErrorEnabled: Boolean = false
    internal var startupEngineFailoverTriggered: Boolean = false
    internal var nextSourceOnFailureEnabled: Boolean = true
    /** Streams that failed to open for [failedSourcesRequestKey], so the next-source fallback moves on. */
    internal val failedSourceKeys: MutableSet<String> = mutableSetOf()
    internal val failedSourceUrls: MutableSet<String> = mutableSetOf()
    internal var failedSourcesRequestKey: String? = null
    /** Start-up failures per host for [failedSourcesRequestKey]: a host that keeps failing is passed over (#970). */
    internal val failedSourceHosts = com.fetch.tv.core.player.SourceHostFailures()
    internal var nextSourceJob: Job? = null
    /** A stream that failed after it started playing, being recovered at its position. */
    internal var midPlaybackRecovery: MidPlaybackRecovery? = null
    /**
     * The one-line note shown once a quiet recovery (a fresh link for the same source) has played
     * steadily again; null when there is nothing to say.
     */
    internal var pendingRecoveryNote: String? = null
    /** The stream on screen was chosen by hand, so a placeholder clip plays on with a notice (#969). */
    internal var currentStreamPickedByUser: Boolean = !navigationArgs.autoPlayNav && !navigationArgs.autoSelected
    /**
     * The live channel's stream from last time, until it plays or is given up (#1686); see
     * [watchRememberedLiveStream].
     */
    internal var rememberedLiveUrl: String? = navigationArgs.streamUrl.takeIf { navigationArgs.rememberedLive }
    /** The stream url already judged placeholder-or-not, so the check runs once per stream. */
    internal var placeholderCheckedUrl: String? = null
    /** The stream url judged a placeholder clip: never saved for "Reuse last link". */
    internal var placeholderStreamUrl: String? = null
    /** A requested stream url and where it was redirected to (a debrid "downloading" clip, say). */
    internal var lastStreamRedirect: Pair<String, String>? = null
    /** The title's runtime from its meta, for telling a stand-in clip from the title. */
    internal var metaRuntimeMinutes: Int? = null
    /** The error left on screen when the sources panel was opened from it, shown again if nothing is picked. */
    internal var errorBeforeSourcesPanel: String? = null
    /**
     * The engine this playback runs on instead of the settings one, kept across every re-init
     * (retries, crash recovery, track rebuilds) so they stay on it (#696). A startup failover's
     * choice belongs to the stream that failed and is dropped for a new source; a manual
     * switch is the user's and stays for the session.
     */
    internal var runtimeInternalPlayerEngineOverride: InternalPlayerEngine? = null
    internal var runtimeInternalPlayerEngineOverrideIsManual: Boolean = false
    internal var resolvedAutoPlayerEngine: InternalPlayerEngine? = null
    internal var currentInternalPlayerEngine: InternalPlayerEngine = InternalPlayerEngine.EXOPLAYER
    internal var streamAutoPlayModeSetting: StreamAutoPlayMode = StreamAutoPlayMode.MANUAL
    internal var streamRankingRulesSetting: com.fetch.tv.core.streams.ranking.StreamRankingRules =
        com.fetch.tv.core.streams.ranking.StreamRankingRules()
    internal var streamAutoPlayNextEpisodeEnabledSetting: Boolean = false
    internal var streamAutoPlayTimeoutSecondsSetting: Int = 10
    internal var preloadNextEpisodeSourcesSetting: Boolean = false
    internal var nextEpisodeThresholdModeSetting: NextEpisodeThresholdMode = NextEpisodeThresholdMode.PERCENTAGE
    internal var nextEpisodeThresholdPercentSetting: Float = 98f
    internal var nextEpisodeThresholdMinutesBeforeEndSetting: Float = 2f
    internal var stillWatchingEnabledSetting: Boolean = false
    internal var stillWatchingEpisodeThresholdSetting: Int =
        PlayerSettings.DEFAULT_STILL_WATCHING_EPISODE_THRESHOLD
    internal var autoPlayCountdownSecondsSetting: Int = PlayerSettings.DEFAULT_AUTO_PLAY_COUNTDOWN_SECONDS
    /** Settings › Playback › Hide controls after. */
    internal var controlsAutoHideMsSetting: Long = PLAYER_CONTROLS_AUTO_HIDE_MS
    internal var seekStepsSetting: SeekSteps = SeekSteps()
    /** Downmix and Force optical passthrough, as mpv's audio route applies them (#767). */
    internal var mpvDownmixSetting: Boolean = false
    internal var mpvForceOpticalPassthroughSetting: Boolean = false
    /** The passthrough list last given to mpv, so a route change only reloads audio when it differs. */
    internal var mpvAppliedSpdifCodecs: String? = null
    /** The stream whose dynamic range mpv was last checked for (#913), so it's checked once. */
    internal var mpvHdrCheckedStream: String? = null
    internal var mpvHi10pGnextSoftwareFallbackEnabledSetting: Boolean = false
    internal var mpvHardwareDecodeModeSetting: MpvHardwareDecodeMode = MpvHardwareDecodeMode.AUTO_SAFE
    /** The user's own target buffer for mpv's demuxer cache; null leaves it to the memory budget. */
    internal var mpvUserBufferTargetMbSetting: Int? = null
    internal var mpvAllowBufferAboveBudgetSetting: Boolean = false
    internal var mpvPreferredAudioLanguages: List<String> = emptyList()
    internal var currentStreamBingeGroup: String? = navigationArgs.bingeGroup
    // Per-device delay + current stream's behaviorHints.audioDelayMs + the user's tweak on that stream.
    internal var audioDelayParts: AudioDelayParts = AudioDelayParts().withStream(navigationArgs.audioDelayMs ?: 0)
    internal var hasInitializedAudioAmplificationForSession: Boolean = false
    internal var hasInitializedCenterMixForSession: Boolean = false
    internal var rememberAudioDelayPerDeviceEnabled: Boolean = false
    internal var currentAudioOutputRoute: AudioOutputRoute? = null
    internal var audioOutputRouteCallback: AudioDeviceCallback? = null
    internal var audioRouteChangeJob: Job? = null

    internal var lastBufferLogTimeMs: Long = 0L
    internal var suppressBufferingUiForSeek: Boolean = false
    internal var isScrubbingModeActive: Boolean = false
    internal var seekBufferingUiJob: Job? = null
    internal var seekBufferingUiDeferred: Boolean = false
    internal val seekBufferingUiDelayMs = 1000L

    internal val gainAudioProcessor = GainAudioProcessor()
    internal var trackSelector: DefaultTrackSelector? = null
    /** The data-saver limit for adaptive streams, from settings; 0 is none (#775). */
    internal var adaptiveVideoMaxHeightSetting: Int = 0
    internal var currentMediaSession: MediaSession? = null
    internal var ffmpegAudioRenderer: FfmpegAudioRenderer? = null
    internal var mpvView: FetchMpvSurfaceView? = null
    internal var mpvInitializationInProgress: Boolean = false
    internal var mpvMediaLoadPrepared: Boolean = false
    /** mpv's MediaSession player, audio focus and route handling, and the job feeding them (#766). */
    internal var mpvSessionPlayer: MpvSessionPlayer? = null
    /** The wrapper the current MediaSession drives (#768), told when "next" comes and goes. */
    internal var sessionPlayer: SafeMediaSessionPlayer? = null
    internal var mpvAudioFocus: MpvAudioFocusAndRouting? = null
    internal var mpvPlatformJob: Job? = null
    /** mpv's file was stopped in the background to free the decoder; reloaded paused on start. */
    internal var mpvStoppedForLifecycle: Boolean = false
    internal var mpvLifecycleResumePositionMs: Long = 0L
    /** Between ON_STOP and ON_START. An mpv start-up that finishes in this window unloads again. */
    internal var lifecycleStopped: Boolean = false
    internal var mpvTrackRefreshJob: Job? = null
    internal var mpvTrackRefreshInProgress: Boolean = false
    internal val mpvTrackRefreshGate = MpvTrackRefreshGate()
    internal var pendingMpvHardRestartOnNextAttach: Boolean = false
    internal var mpvEventRelay: MpvEventRelay? = null
    internal var mpvEventRelayEpoch: Long = 0
    internal var mpvSurfaceWaitTicks: Int = 0
    internal var mpvIdleActiveTicks: Int = 0
    internal var mpvStartupStallTicks: Int = 0
    internal var mpvStartupAbsoluteTicks: Int = 0
    internal var mpvStartupOpenTicks: Int = 0
    internal var mpvLastDemuxerCacheSec: Double = 0.0
    /** Mid-playback stall clock (#697): see [MpvMidPlaybackStallPolicy]. */
    internal var mpvMidEarlyEofTicks: Int = 0
    internal var mpvMidCacheStallTicks: Int = 0
    internal var mpvMidLastDemuxerCacheSec: Double = 0.0
    internal var mpvActivePlaylistEntryId: Long? = null
    /** mpv sent playback-restart for the current file: its first frame is up (#730). */
    internal var mpvPlaybackRestartSeen: Boolean = false
    /** mpv sent file-loaded for the current file, so the startup stall clock can run (#731). */
    internal var mpvFileLoadedSeen: Boolean = false
    internal var mpvLastFileError: String? = null
    internal var mpvErrorRecoveryArmed: Boolean = false
    internal var mpvStableProgressResetJob: Job? = null
    @Volatile internal var mpvLastErrorLogLine: String? = null
    internal val mpvErrorHandlingInProgress = AtomicBoolean(false)
    internal var delayStartAfterAfrSwitch: Boolean = false
    internal var pauseOverlayJob: Job? = null
    /** From the player settings (#776); the defaults until they load. */
    internal var pauseOverlayDelayMs = PlayerSettings.DEFAULT_PAUSE_OVERLAY_DELAY_SECONDS * 1_000L
    internal var seekFeedbackLingerMs = PlayerSettings.DEFAULT_SEEK_FEEDBACK_LINGER_MS.toLong()
    internal var seekThumbnailsEnabledSetting = true
    internal val seekProgressSyncDebounceMs = 700L
    internal val audioDelayUs = AtomicLong(0L)
    internal val subtitleDelayUs = AtomicLong(0L)
    internal var pendingPreviewSeekPosition: Long?
        get() = _seekPreview.value.pendingPreviewSeekPosition
        set(value) {
            _seekPreview.update { state ->
                if (state.pendingPreviewSeekPosition == value) {
                    state
                } else {
                    state.copy(pendingPreviewSeekPosition = value)
                }
            }
        }
    internal var pendingResumeProgress: WatchProgress? = null
    /** The title the resume prompt is about, so its answer is kept for the session (#937). */
    internal var resumeChoiceKey: String? = null
    /** This device's own progress offered by the resume prompt. */
    internal var resumeChoiceDeviceProgress: WatchProgress? = null
    /**
     * Where the next player start should seek to (saved progress, a retry, an engine or source
     * switch), or null. Only the controller reads it, so it lives here rather than in
     * [PlayerUiState], where every change would recompose the player screen.
     */
    @Volatile
    internal var pendingSeekPosition: Long? = null
    /** An AFR preflight probe is in flight for the current stream. Controller-only, like [pendingSeekPosition]. */
    @Volatile
    internal var afrProbeRunning: Boolean = false
    /** Whether resolution matching was on for the display mode the last preflight applied. */
    internal var afrAppliedWithResolutionMatching: Boolean? = null
    // Retry budgets of the stream playing now: they survive its automatic retries (#777).
    internal var hasRetriedCurrentStreamAfter416: Boolean
        get() = playbackItem.attemptFor(currentStreamUrl).hasRetriedAfter416
        set(value) { playbackItem.attemptFor(currentStreamUrl).hasRetriedAfter416 = value }
    internal var isReleasingPlayer: Boolean = false
    internal var cachedDecoderPriority: Int = 1
    internal var hasTriedAudioPcmFallback: Boolean = false
    internal var pendingAudioPcmFallbackRebuild: Boolean = false
    internal var parsingErrorProbeAttempted: Boolean = false
    internal var hasRetriedCurrentStreamAfterUnexpectedNpe: Boolean
        get() = playbackItem.attemptFor(currentStreamUrl).hasRetriedAfterUnexpectedNpe
        set(value) { playbackItem.attemptFor(currentStreamUrl).hasRetriedAfterUnexpectedNpe = value }
    internal var hasRetriedCurrentStreamAfterMediaPeriodHolderCrash: Boolean
        get() = playbackItem.attemptFor(currentStreamUrl).hasRetriedAfterMediaPeriodHolderCrash
        set(value) { playbackItem.attemptFor(currentStreamUrl).hasRetriedAfterMediaPeriodHolderCrash = value }
    internal var timeoutRecoveryAttempts: Int
        get() = playbackItem.attemptFor(currentStreamUrl).timeoutRecoveryAttempts
        set(value) { playbackItem.attemptFor(currentStreamUrl).timeoutRecoveryAttempts = value }
    internal var errorRetryCount: Int = 0
    internal var consecutiveAutoPlayCount: Int = 0
    internal var errorRetryJob: Job? = null
    internal var stableProgressResetJob: Job? = null
    @Volatile internal var currentPlayerSettingsForReport: PlayerSettings = PlayerSettings()

    internal val dv7ToHevcForcedStreamUrls: MutableSet<String> = mutableSetOf()
    // Streams where manual Convert-to-DV8.1 mode 2 failed to play, so the next
    // attempt is forced to libdovi mode 1 before falling back to HDR10 base layer.
    internal val dv7Mode1ForcedStreamUrls: MutableSet<String> = mutableSetOf()
    internal val vc1TrackSelectionBypassStreamUrls: MutableSet<String> = mutableSetOf()
    internal val safeAudioForcedStreamUrls: MutableSet<String> = mutableSetOf()
    internal val audioDisabledForcedStreamUrls: MutableSet<String> = mutableSetOf()
    /**
     * What one build of the player learned about the stream (#945): the DV7, VC-1, safe-audio and
     * audio-off modes it ran in and the video track it found. Replaced as a whole for every build
     * (see [resetLoadingOverlayForNewStream]), so nothing from one attempt leaks into the next.
     */
    internal var initAttempt: PlayerInitAttempt = PlayerInitAttempt()
    internal var isMapDv7ToHevcActiveForCurrentPlayback: Boolean = false
    internal var isManualDv81Mode2ActiveForCurrentPlayback: Boolean = false
    internal var isExperimentalDv7ToDv81ActiveForCurrentPlayback: Boolean
        get() = initAttempt.experimentalDv7ToDv81Active
        set(value) { initAttempt.experimentalDv7ToDv81Active = value }
    internal var isVc1TrackSelectionBypassActiveForCurrentPlayback: Boolean
        get() = initAttempt.vc1TrackSelectionBypassActive
        set(value) { initAttempt.vc1TrackSelectionBypassActive = value }
    internal var isSafeAudioModeActiveForCurrentPlayback: Boolean
        get() = initAttempt.safeAudioModeActive
        set(value) { initAttempt.safeAudioModeActive = value }
    internal var isAudioDisabledForCurrentPlayback: Boolean
        get() = initAttempt.audioDisabled
        set(value) { initAttempt.audioDisabled = value }
    internal var hasAttemptedDv7ToDv81ForCurrentPlayback: Boolean
        get() = initAttempt.attemptedDv7ToDv81
        set(value) { initAttempt.attemptedDv7ToDv81 = value }
    internal var dv7ToDv81LastProbeReasonForCurrentPlayback: String?
        get() = initAttempt.dv7ToDv81LastProbeReason
        set(value) { initAttempt.dv7ToDv81LastProbeReason = value }

    internal var playerInitializationStartedAtMs: Long
        get() = initAttempt.initializationStartedAtMs
        set(value) { initAttempt.initializationStartedAtMs = value }

    internal var currentScrobbleItem: TrackingMediaReference? = null
    internal var hasSentScrobbleStartForCurrentItem: Boolean = false
    internal var hasRequestedScrobbleStartForCurrentItem: Boolean = false
    internal var scrobbleStartRequestGeneration: Long = 0L
    internal var playbackPreparationJob: Job? = null
    internal var traktMappingJob: Job? = null
    internal var hasSentCompletionScrobbleForCurrentItem: Boolean = false

    internal var requestedUseLibassByUser: Boolean = false
    internal var libassPipelineOverrideForCurrentStream: Boolean? = null
    internal var activePlayerUsesLibass: Boolean = false
    internal var libassPipelineSwitchInFlight: Boolean = false
    internal var hasDetectedAssSsaTrackForCurrentStream: Boolean = false
    internal var libassPipelineDecisionStreamUrl: String? = null

    internal var currentStreamHasVideoTrack: Boolean
        get() = initAttempt.hasVideoTrack
        set(value) { initAttempt.hasVideoTrack = value }
    internal var currentVideoTrackIsLikelyVc1: Boolean
        get() = initAttempt.videoTrackIsLikelyVc1
        set(value) { initAttempt.videoTrackIsLikelyVc1 = value }
    internal var currentVideoTrackMimeType: String?
        get() = initAttempt.videoTrackMimeType
        set(value) { initAttempt.videoTrackMimeType = value }
    internal var currentVideoTrackCodecs: String?
        get() = initAttempt.videoTrackCodecs
        set(value) { initAttempt.videoTrackCodecs = value }
    internal var currentVideoTrackWidth: Int
        get() = initAttempt.videoTrackWidth
        set(value) { initAttempt.videoTrackWidth = value }
    internal var currentVideoTrackHeight: Int
        get() = initAttempt.videoTrackHeight
        set(value) { initAttempt.videoTrackHeight = value }
    internal var currentVideoTrackBitrate: Int
        get() = initAttempt.videoTrackBitrate
        set(value) { initAttempt.videoTrackBitrate = value }
    internal var currentVideoTrackColorTransfer: Int?
        get() = initAttempt.videoTrackColorTransfer
        set(value) { initAttempt.videoTrackColorTransfer = value }
    internal var currentVideoTrackSelected: Boolean
        get() = initAttempt.videoTrackSelected
        set(value) { initAttempt.videoTrackSelected = value }
    internal var currentVideoTrackBestSupport: Int
        get() = initAttempt.videoTrackBestSupport
        set(value) { initAttempt.videoTrackBestSupport = value }
    internal var lastLoggedVideoTrackSignature: String?
        get() = initAttempt.lastLoggedVideoTrackSignature
        set(value) { initAttempt.lastLoggedVideoTrackSignature = value }

    internal var episodeStreamsCacheRequestKey: String? = null
    internal val streamCacheKey: String?
        get() {
            val type = contentType?.lowercase()
            val vid = currentVideoId
            return if (type.isNullOrBlank() || vid.isNullOrBlank()) null else "$type|$vid"
        }

    init {
        // NOTE: Saved watch progress is loaded inside preparePlaybackBeforeStart()
        // via loadSavedProgressSuspend() — NOT here.  Loading it in the init block
        // was a fire-and-forget coroutine that raced against initializePlayer(),
        // causing the resume seek to be silently lost when ExoPlayer's STATE_READY
        // fired before the DB read completed.
        observeSubtitleSettings()
        fetchMetaDetails(contentId, contentType)
        observeBlurUnwatchedEpisodes()
        observeEpisodeOptionsOverlayStyle()
        observeEpisodeWatchProgress()
        observeStreamBadgeSettings()
        observeDeviceLocalAspectMode()
        observeDeviceLocalTransparentLetterbox()
        observeDeviceLocalTunneledSurfaceFill()
        observePlayerStatsHud()
        observeEpisodeQueue()
    }

    private fun observeStreamBadgeSettings() {
        scope.launch {
            streamBadgeSettingsDataStore.settings.collect { settings ->
                _uiState.update {
                    it.copy(
                        showFileSizeBadges = settings.showFileSizeBadges,
                        showAddonLogo = settings.showAddonLogo,
                        streamBadgePlacement = settings.badgePlacement
                    )
                }
            }
        }
    }

    fun onCleared() {
        subtitleBodyMemo.clear()
        seekThumbnails.close()
        screenTime.save()
        // "End of this title" belongs to the title it was set on, not whatever plays next time.
        if (sleepTimer.stopsAtEndOfTitle) sleepTimer.cancel()
        stopServerPlayback()
        // Same teardown as an explicit exit (process-wide references, player and
        // session release). Every step is safe to repeat when the screen already called it.
        stopAndRelease()
        mediaSourceFactory.shutdown()
        sourceStreamsScope?.cancel()
        sourceStreamsScope = null
        episodeStreamsScope?.cancel()
        episodeStreamsScope = null
    }

}

/** Folds an item's restart count into its flags generation; far more than one item will see. */
private const val PASSES_PER_ITEM = 1_000_000L
