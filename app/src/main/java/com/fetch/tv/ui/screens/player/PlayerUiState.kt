@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.TrackGroup
import com.fetch.tv.core.streams.StreamBadgePlacement
import com.fetch.tv.data.local.FrameRateMatchingMode
import com.fetch.tv.data.local.InternalPlayerEngine
import com.fetch.tv.data.local.LibassRenderType
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.StreamAutoPlayMode
import com.fetch.tv.data.local.SubtitleStyleSettings
import com.fetch.tv.data.repository.SkipInterval
import com.fetch.tv.domain.model.EpisodeOptionsOverlayStyle
import com.fetch.tv.domain.model.MetaCastMember
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.Subtitle
import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.ui.components.SourceChipItem

enum class PlayerExitReason {
    StillWatchingPrompt,
    /** A kids profile's screen time ran out, or bedtime started. */
    ScreenTimeLimit,
    /** The sleep timer ran out, or stopped playback at the end of the title. */
    SleepTimer
}

sealed interface PostPlayMode {
    val nextEpisode: NextEpisodeInfo

    data class AutoPlay(
        override val nextEpisode: NextEpisodeInfo,
        val searching: Boolean = false,
        val sourceName: String? = null,
        val countdownSec: Int? = null,
        /** Length of the whole countdown, which the up-next fill is paced against. */
        val countdownTotalSec: Int = AUTO_PLAY_COUNTDOWN_SECONDS,
        /**
         * A source is picked and the countdown waits for the end of the file: there are no credits
         * markers, so the card's threshold says nothing about where the episode's content ends (#693).
         */
        val waitingForEnd: Boolean = false,
    ) : PostPlayMode

    data class StillWatching(
        override val nextEpisode: NextEpisodeInfo,
        val countdownSec: Int? = null,
    ) : PostPlayMode

    fun copyWithNextEpisode(nextEpisode: NextEpisodeInfo): PostPlayMode {
        if (nextEpisode == this.nextEpisode) return this
        return when (this) {
            is AutoPlay -> copy(nextEpisode = nextEpisode)
            is StillWatching -> copy(nextEpisode = nextEpisode)
        }
    }

    fun blocksNaturalCompletion(): Boolean = when (this) {
        is StillWatching -> true
        is AutoPlay -> searching || countdownSec != null || waitingForEnd
    }
}

/**
 * Seconds the autoplay countdown runs once the next episode's source is chosen, unless the
 * profile set its own length (Settings › Up next).
 */
internal const val AUTO_PLAY_COUNTDOWN_SECONDS = PlayerSettings.DEFAULT_AUTO_PLAY_COUNTDOWN_SECONDS
/** Interval between autoplay countdown ticks; the up-next fill animates over each one. */
internal const val POST_PLAY_COUNTDOWN_TICK_MS = 1_000

data class PlayerUiState(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = true,
    /** The network dropped mid-stream: playback waits for it instead of failing (#934). */
    val waitingForNetwork: Boolean = false,
    val playbackEnded: Boolean = false,
    val pendingExitReason: PlayerExitReason? = null,
    /** Set while the "That's all for today" dialog is up. */
    val screenTimeBlock: com.fetch.tv.core.parental.ScreenTimeStatus? = null,
    /** The sleep timer as the More row's button shows it; null while it is off. */
    val sleepTimer: SleepTimerLabel? = null,
    /** Seconds until the player closes, while the sleep timer's "Still watching?" prompt is up. */
    val sleepTimerPromptSec: Int? = null,
    val title: String = "",
    val contentName: String? = null, // Series/show name (for series content)
    val releaseYear: String? = null, // Release year for movies
    val contentType: String? = null,
    val currentStreamName: String? = null, // Name of the current stream source
    val currentStreamUrl: String? = null,
    val currentStreamInfoHash: String? = null, // InfoHash of the currently playing stream (for debrid matching)
    val currentStreamFileIdx: Int? = null, // FileIdx of the currently playing stream (for debrid matching)
    val currentStreamAddonName: String? = null, // Addon name of the currently playing stream
    /** Picture, HDR and sound of the playing stream ("4K", "DV", "Atmos"), set at its first frame. */
    val currentSourceSpecLabels: List<String> = emptyList(),
    val currentSourceIsCached: Boolean = false,
    val backdrop: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val castMembers: List<MetaCastMember> = emptyList(),
    /** Guest stars of the playing episode (TMDB), shown after [castMembers] on the pause overlay. */
    val episodeGuestStars: List<MetaCastMember> = emptyList(),
    val showControls: Boolean = true,
    /**
     * The one panel, dialog or row open over playback, or null. Opening one closes the others,
     * so the screen never has to agree on lists of visibility flags.
     */
    val activeOverlay: PlayerOverlay? = null,
    /** What [PlayerOverlay.STREAM_INFO] was opened over (the More row), restored when it closes. */
    val overlayBeneathStreamInfo: PlayerOverlay? = null,
    val showSeekOverlay: Boolean = false,
    /** The one pair of seek steps the keys and on-screen buttons use (#407). */
    val seekSteps: SeekSteps = SeekSteps(),
    val playbackSpeed: Float = 1f,
    val loadingOverlayEnabled: Boolean = true,
    val showPlayerLoadingStatus: Boolean = false,
    val showLoadingOverlay: Boolean = true,
    val loadingMessage: String? = null,
    val loadingProgress: Float? = null,
    val pauseOverlayEnabled: Boolean = true,
    val osdClockEnabled: Boolean = true,
    val transparentLetterbox: Boolean = false,
    val playerStatsHudEnabled: Boolean = false,
    val playerStatsHudButtonAvailable: Boolean = false,
    val showPauseOverlay: Boolean = false,
    val audioTracks: List<TrackInfo> = emptyList(),
    val serverAudioTracks: List<TrackInfo> = emptyList(),
    val serverSubtitleTracks: List<TrackInfo> = emptyList(),
    val isServerStream: Boolean = false,
    /** This live channel's stream from last time didn't start: the screen looks for one again (#1686). */
    val findLiveStreamAgain: Boolean = false,
    val subtitleTracks: List<TrackInfo> = emptyList(),
    val selectedAudioTrackIndex: Int = -1,
    val selectedSubtitleTrackIndex: Int = -1,
    val audioDelayMs: Int = 0,
    val audioAmplificationDb: Int = 0,
    val isAudioAmplificationAvailable: Boolean = false,
    val persistAudioAmplification: Boolean = false,
    val centerMixLevelDb: Int = 0,
    val isCenterMixAvailable: Boolean = false,
    /** Night mode (#633): compress loud scenes and limit the boost, on both engines. */
    val nightModeEnabled: Boolean = false,
    val subtitleDelayMs: Int = 0,
    val subtitleAutoSyncCues: List<SubtitleSyncCue> = emptyList(),
    val subtitleAutoSyncCapturedVideoMs: Long? = null,
    val subtitleAutoSyncStatus: String? = null,
    val subtitleAutoSyncError: String? = null,
    val subtitleAutoSyncLoading: Boolean = false,
    val subtitleAutoSyncLoadedTrackKey: String? = null,
    /** A short list opened from the More row (sleep timer or aspect), or null. */
    val choiceDialog: PlayerChoiceDialog? = null,
    /** Picture heights an adaptive stream offers, highest first; empty when there's no choice (#775). */
    val videoQualityOptions: List<Int> = emptyList(),
    /** The height picked from [videoQualityOptions], or [VideoQualityPolicy.AUTO]. */
    val videoQualityChoice: Int = VideoQualityPolicy.AUTO,
    // Subtitle style settings
    val subtitleStyle: SubtitleStyleSettings = SubtitleStyleSettings(),
    // Current video is HDR10/HDR10+/HLG/Dolby Vision; selects the HDR subtitle style when enabled
    val isHdrVideo: Boolean = false,
    // Addon subtitles
    val addonSubtitles: List<Subtitle> = emptyList(),
    val isLoadingAddonSubtitles: Boolean = false,
    /** The last addon-subtitle fetch failed; the subtitle panel offers a retry (#715). */
    val addonSubtitlesFailed: Boolean = false,
    /** URL of the addon subtitle mpv is still downloading after a pick; its row shows a spinner. */
    val loadingAddonSubtitleUrl: String? = null,
    val selectedAddonSubtitle: Subtitle? = null,
    /** Addon subtitle URLs with no .ass/.ssa extension found to be ASS by their body or Content-Type (#951). */
    val assAddonSubtitleUrls: Set<String> = emptySet(),
    val installedSubtitleAddonOrder: List<String> = emptyList(),
    // Episodes/streams side panel (for series)
    val isLoadingEpisodes: Boolean = false,
    val episodesError: String? = null,
    val episodesAll: List<Video> = emptyList(),
    val episodesAvailableSeasons: List<Int> = emptyList(),
    val episodesSelectedSeason: Int? = null,
    val episodes: List<Video> = emptyList(),
    val currentSeason: Int? = null,
    val currentEpisode: Int? = null,
    val currentVideoId: String? = null,
    val currentEpisodeTitle: String? = null,
    val blurUnwatchedEpisodes: Boolean = false,
    val episodeOptionsOverlayStyle: EpisodeOptionsOverlayStyle = EpisodeOptionsOverlayStyle.BLUR,
    /** The right-hand time label counts down what is left instead of showing the length (#776). */
    val showTimeRemaining: Boolean = false,
    /** This item started from saved progress, so "Start from beginning" is offered (#776). */
    val resumedFromPosition: Boolean = false,
    /** Set while playback offers this device's resume position over a synced one (#937). */
    val resumeChoice: ResumeChoicePrompt? = null,
    val episodeWatchProgressMap: Map<Pair<Int, Int>, WatchProgress> = emptyMap(),
    val watchedEpisodeKeys: Set<Pair<Int, Int>> = emptySet(),
    val showEpisodeStreams: Boolean = false,
    val isLoadingEpisodeStreams: Boolean = false,
    val episodeStreamsError: String? = null,
    val episodeAllStreams: List<Stream> = emptyList(),
    val episodeSelectedAddonFilter: String? = null, // null means "All"
    val episodeFilteredStreams: List<Stream> = emptyList(),
    /** Why each episode stream was passed over, keyed by [Stream.stableKey]; mirrors [sourceStreamExclusions]. */
    val episodeStreamExclusions: Map<String, com.fetch.tv.core.streams.ranking.ExclusionReason> = emptyMap(),
    val episodeAvailableAddons: List<String> = emptyList(),
    val episodeSourceChips: List<SourceChipItem> = emptyList(),
    val episodeStreamsForVideoId: String? = null,
    val episodeStreamsSeason: Int? = null,
    val episodeStreamsEpisode: Int? = null,
    val episodeStreamsTitle: String? = null,
    // Stream sources side panel (for switching streams during playback)
    /** The profile's episode queue, including the video playing now if it was queued. */
    val queueItems: List<com.fetch.tv.data.local.QueueItem> = emptyList(),
    /** A queue item the player cannot start in place; the screen hands it to navigation once. */
    val pendingQueuePlayback: com.fetch.tv.data.local.QueueItem? = null,
    val isLoadingSourceStreams: Boolean = false,
    val sourceStreamsError: String? = null,
    val sourceAllStreams: List<Stream> = emptyList(),
    val sourceSelectedAddonFilter: String? = null, // null means "All"
    val sourceFilteredStreams: List<Stream> = emptyList(),
    /** Why Best match passed over a source, keyed by [Stream.stableKey]. */
    val sourceStreamExclusions: Map<String, com.fetch.tv.core.streams.ranking.ExclusionReason> = emptyMap(),
    val sourceAvailableAddons: List<String> = emptyList(),
    val sourceChips: List<SourceChipItem> = emptyList(),
    val showFileSizeBadges: Boolean = true,
    val showAddonLogo: Boolean = true,
    val streamBadgePlacement: StreamBadgePlacement = StreamBadgePlacement.BOTTOM,
    val error: String? = null,
    /** What [error] means for the user, when that is known; see [currentErrorKind]. */
    val errorTag: PlayerErrorTag? = null,
    val showSwitchToMpvErrorAction: Boolean = false,
    /** An mpv failure offers ExoPlayer, as an ExoPlayer failure offers mpv (#767). */
    val showSwitchToExoPlayerErrorAction: Boolean = false,
    /** The error is a mid-playback failure that recovery couldn't fix: Retry, Try next source, All sources. */
    val showErrorRecoveryActions: Boolean = false,
    // Parental guide overlay
    val parentalWarnings: List<ParentalWarning> = emptyList(),
    val showParentalGuide: Boolean = false,
    val parentalGuideHasShown: Boolean = false,
    // Skip intro
    val activeSkipInterval: SkipInterval? = null,
    /** Intro, recap and credits segments for the title, drawn on the scrubber. */
    val skipSegments: List<SkipInterval> = emptyList(),
    /** Chapters of the playing stream, sorted; drawn as ticks on the scrubber and stepped through with Previous / Next chapter. */
    val chapters: List<com.fetch.tv.core.player.Chapter> = emptyList(),
    val activeSkipTargetsPostCredits: Boolean = false,
    val skipIntervalDismissed: Boolean = false,
    /** Whether the viewer can record and submit a skip marker for this title (IntroDB API key set). */
    val markerSubmissionAvailable: Boolean = false,
    /** Segment the viewer is marking: "intro" for episodes, "outro" (end credits) for movies. */
    val markerSegmentType: String = "intro",
    /** Start of the segment the viewer is marking, in seconds, until they mark its end. */
    val markerStartSec: Double? = null,
    // Next episode card
    val nextEpisode: NextEpisodeInfo? = null,
    val isNextEpisodeMetadataResolved: Boolean = false,
    val postPlayMode: PostPlayMode? = null,
    val postPlayDismissedForCurrentEpisode: Boolean = false,
    val streamAutoPlayMode: StreamAutoPlayMode = StreamAutoPlayMode.MANUAL,
    val streamAutoPlayNextEpisodeEnabled: Boolean = false,
    val streamAutoPlayPreferBingeGroupForNextEpisode: Boolean = false,
    // Stream source badge
    val showStreamSourceIndicator: Boolean = false,
    val streamSourceIndicatorText: String = "",
    val showPlayerEngineSwitchInfo: Boolean = false,
    val playerEngineSwitchInfoText: String = "",
    /** [playerEngineSwitchInfoText] is a one-line note after a quiet recovery, not an engine switch. */
    val playerEngineSwitchInfoIsNote: Boolean = false,
    // Frame rate matching
    val detectedFrameRateRaw: Float = 0f,
    val detectedFrameRateSource: FrameRateSource? = null,
    val detectedFrameRate: Float = 0f,
    val internalPlayerEngine: InternalPlayerEngine = InternalPlayerEngine.EXOPLAYER,
    val frameRateMatchingMode: FrameRateMatchingMode = FrameRateMatchingMode.OFF,
    val useLibass: Boolean = false,
    val libassRenderType: LibassRenderType = LibassRenderType.OVERLAY_OPEN_GL,
    val displayModeInfo: DisplayModeInfo? = null,
    val showDisplayModeInfo: Boolean = false,
    // Aspect ratio
    val aspectMode: AspectMode = AspectMode.ORIGINAL,
    val tunneledSurfaceFill: Boolean = false,
    val tunnelingEnabled: Boolean = false,
    val showAspectRatioIndicator: Boolean = false,
    val aspectRatioIndicatorText: String = "",
    // Stream info overlay
    val streamInfoData: StreamInfoData? = null,
    val isLive: Boolean = false,
    /** A live stream with a seekable (DVR) window, so seeking shows where it lands (#714). */
    val isLiveSeekable: Boolean = false
) {
    val showAudioOverlay: Boolean get() = activeOverlay == PlayerOverlay.AUDIO
    val showSubtitleOverlay: Boolean get() = activeOverlay == PlayerOverlay.SUBTITLES
    val showQuickTracks: Boolean get() = activeOverlay == PlayerOverlay.QUICK_TRACKS
    val showSubtitleTimingDialog: Boolean get() = activeOverlay == PlayerOverlay.SUBTITLE_TIMING
    val showSubtitleDelayOverlay: Boolean get() = activeOverlay == PlayerOverlay.SUBTITLE_DELAY

    /**
     * The delay overlay is on screen. Not tied to [showControls]: Play/Pause turns that on, and
     * the controls stay away while the overlay is open, so hiding it left neither on screen and
     * the arrow keys doing nothing.
     */
    val isSubtitleDelayOverlayVisible: Boolean
        get() = showSubtitleDelayOverlay && error == null && !showLoadingOverlay && !showPauseOverlay
    val showSpeedDialog: Boolean get() = activeOverlay == PlayerOverlay.SPEED
    val showMoreDialog: Boolean get() = activeOverlay == PlayerOverlay.MORE
    val showEpisodesPanel: Boolean get() = activeOverlay == PlayerOverlay.EPISODES
    val showSourcesPanel: Boolean get() = activeOverlay == PlayerOverlay.SOURCES
    val showChannelsPanel: Boolean get() = activeOverlay == PlayerOverlay.CHANNELS
    val showQueuePanel: Boolean get() = activeOverlay == PlayerOverlay.QUEUE
    val showStreamInfoOverlay: Boolean get() = activeOverlay == PlayerOverlay.STREAM_INFO

    /** A side panel or dialog has the keys: anything open except the More row and stream info. */
    val isPanelOpen: Boolean get() = activeOverlay?.isPanel == true

    /**
     * Something is open over playback (any [PlayerOverlay], the More row and stream info
     * included, or a choice dialog). The controls stay up and the pause overlay waits while it
     * is; derived from [activeOverlay] so a new overlay cannot be left out (#710).
     */
    val hasOpenOverlay: Boolean get() = activeOverlay != null || choiceDialog != null

    /** Subtitle style to render with, after applying the HDR override for the current video. */
    val effectiveSubtitleStyle: SubtitleStyleSettings
        get() = subtitleStyle.forVideo(isHdrVideo)

    /** In-player style edits to the text color go to the HDR override while this is true. */
    val isEditingHdrSubtitleStyle: Boolean
        get() = isHdrVideo && subtitleStyle.hdrStyleEnabled

    val editableSubtitleStyle: SubtitleStyleSettings
        get() = subtitleStyle.editableForVideo(isHdrVideo)
}

internal fun PlayerUiState.clearFrameRateDetection(): PlayerUiState = copy(
    detectedFrameRateRaw = 0f,
    detectedFrameRate = 0f,
    detectedFrameRateSource = null
)

data class PlaybackTimelineState(
    val currentPosition: Long = 0L,
    val duration: Long = 0L,
    /** Position (ms) up to which the player has buffered ahead of the playhead. */
    val bufferedPosition: Long = 0L,
    /** True for live windows (Live TV / live HLS), not VOD HLS. */
    val isLive: Boolean = false,
    /** Wall-clock time spent playing the current live stream. */
    val watchedDurationMs: Long = 0L,
    /** [isLive] with a seekable (DVR) window (#714). */
    val isLiveSeekable: Boolean = false,
    /** The live edge of a DVR window, in [currentPosition]'s scale; 0 while unknown (#714). */
    val liveEdgeMs: Long = 0L
) {
    /** How far behind the live edge playback is; 0 at the edge or when it isn't known. */
    val behindLiveMs: Long get() = LivePlaybackUiPolicy.behindLiveMs(currentPosition, liveEdgeMs)
}

data class TrackInfo(
    val index: Int,
    val name: String,
    val language: String?,
    val trackId: String? = null,
    val codec: String? = null,
    val channelCount: Int? = null,
    val isForced: Boolean = false,
    val isSelected: Boolean = false,
    val sampleRate: Int? = null,
    /** An audio-description track: narration of what's on screen, flagged by the stream. */
    val describesVideo: Boolean = false,
    /** Subtitles for the deaf and hard of hearing, flagged by the stream or named so (#774). */
    val isSdh: Boolean = false,
    /** A commentary track, flagged by the stream or named so (#774). */
    val isCommentary: Boolean = false,
    /** False when the device can't decode the track; it can't be picked (#774). */
    val isSupported: Boolean = true
)

data class NextEpisodeInfo(
    val videoId: String,
    val season: Int,
    val episode: Int,
    val title: String,
    val thumbnail: String?,
    val overview: String?,
    val released: String?,
    val hasAired: Boolean,
    val available: Boolean? = null,
    val unairedMessage: String?,
    val isOtherType: Boolean = false
)

sealed class PlayerEvent {
    data object OnPlayPause : PlayerEvent()
    /** Resume only if not already set to play (MEDIA_PLAY); a no-op while buffering with play intent. */
    data object OnPlay : PlayerEvent()
    /** Pause only if set to play (MEDIA_PAUSE); also pauses while ExoPlayer is buffering. */
    data object OnPause : PlayerEvent()
    data object OnSeekForward : PlayerEvent()
    data object OnSeekBackward : PlayerEvent()
    data class OnSeekBy(val deltaMs: Long) : PlayerEvent()
    data class OnPreviewSeekBy(val deltaMs: Long) : PlayerEvent()
    data object OnCommitPreviewSeek : PlayerEvent()
    /** Commits a held FF/Rewind preview with one exact seek (#711); a no-op without a preview. */
    data object OnCommitKeySeek : PlayerEvent()
    data class OnSeekTo(val position: Long) : PlayerEvent()
    /** Back to the live edge of a live stream that was paused or rewound (#660). */
    data object OnGoLive : PlayerEvent()
    data class OnSelectAudioTrack(val index: Int) : PlayerEvent()
    data class OnSetAudioDelayMs(val delayMs: Int) : PlayerEvent()
    data class OnSetAudioAmplificationDb(val db: Int) : PlayerEvent()
    data class OnSetPersistAudioAmplification(val enabled: Boolean) : PlayerEvent()
    data class OnSetCenterMixLevelDb(val db: Int) : PlayerEvent()
    data class OnSetNightMode(val enabled: Boolean) : PlayerEvent()
    data class OnSelectSubtitleTrack(val index: Int) : PlayerEvent()
    data object OnDisableSubtitles : PlayerEvent()
    /** Right-hand time label: total length or time left (#776). */
    data object OnToggleTimeRemaining : PlayerEvent()
    /** Back to 0:00 on a title that resumed part-way (#776). */
    data object OnStartFromBeginning : PlayerEvent()
    /**
     * The answer to the resume prompt (#937): true for this device's position, false for the
     * synced one, null when it was dismissed unanswered.
     */
    data class OnResumeChoice(val useThisDevice: Boolean?) : PlayerEvent()
    /** The Auto / Off / On switch at the top of the subtitle panel (#771). */
    data class OnSetSubtitleMode(val mode: com.fetch.tv.data.local.SubtitleMode) : PlayerEvent()
    data class OnSelectAddonSubtitle(val subtitle: Subtitle) : PlayerEvent()
    data class OnSetPlaybackSpeed(val speed: Float) : PlayerEvent()
    data object OnToggleControls : PlayerEvent()
    data object OnShowAudioOverlay : PlayerEvent()
    data object OnShowSubtitleOverlay : PlayerEvent()
    data object OnShowQuickTracks : PlayerEvent()
    data object OnShowSubtitleTimingDialog : PlayerEvent()
    data object OnDismissSubtitleTimingDialog : PlayerEvent()
    data object OnCaptureSubtitleAutoSyncTime : PlayerEvent()
    data class OnApplySubtitleAutoSyncCue(val cueStartTimeMs: Long) : PlayerEvent()
    data object OnShowSubtitleDelayOverlay : PlayerEvent()
    data object OnRetryAddonSubtitles : PlayerEvent()
    data object OnHideSubtitleDelayOverlay : PlayerEvent()
    data class OnAdjustSubtitleDelay(val deltaMs: Int, val showOverlay: Boolean = true) : PlayerEvent()
    data class OnResetSubtitleDelay(val showOverlay: Boolean = true) : PlayerEvent()
    data object OnShowSpeedDialog : PlayerEvent()
    data object OnShowMoreDialog : PlayerEvent()
    data object OnDismissMoreDialog : PlayerEvent()
    data object OnShowEpisodesPanel : PlayerEvent()
    data object OnDismissEpisodesPanel : PlayerEvent()
    data object OnBackFromEpisodeStreams : PlayerEvent()
    data class OnEpisodeSeasonSelected(val season: Int) : PlayerEvent()
    data class OnEpisodeSelected(val video: Video) : PlayerEvent()
    data object OnReloadEpisodeStreams : PlayerEvent()
    data class OnEpisodeAddonFilterSelected(val addonName: String?) : PlayerEvent()
    data class OnEpisodeStreamSelected(val stream: Stream) : PlayerEvent()
    data object OnShowSourcesPanel : PlayerEvent()
    data object OnDismissSourcesPanel : PlayerEvent()
    data object OnShowChannelsPanel : PlayerEvent()
    data object OnDismissChannelsPanel : PlayerEvent()
    data object OnShowQueuePanel : PlayerEvent()
    data object OnDismissQueuePanel : PlayerEvent()
    data class OnPlayQueueItem(val item: com.fetch.tv.data.local.QueueItem) : PlayerEvent()
    data class OnRemoveQueueItem(val videoId: String) : PlayerEvent()
    data class OnRestoreQueueItem(val item: com.fetch.tv.data.local.QueueItem, val index: Int) : PlayerEvent()
    data class OnMoveQueueItem(val videoId: String, val up: Boolean) : PlayerEvent()
    data object OnQueuePlaybackHandled : PlayerEvent()
    data object OnReloadSourceStreams : PlayerEvent()
    data class OnSourceAddonFilterSelected(val addonName: String?) : PlayerEvent()
    data class OnSourceStreamSelected(val stream: Stream) : PlayerEvent()
    data object OnDismissTransientOverlay : PlayerEvent()
    data object OnRetry : PlayerEvent()
    data object OnErrorTryNextSource : PlayerEvent()
    data object OnErrorShowAllSources : PlayerEvent()
    data object OnParentalGuideHide : PlayerEvent()
    data object OnHideDisplayModeInfo : PlayerEvent()
    data object OnDismissPauseOverlay : PlayerEvent()
    data object OnSkipIntro : PlayerEvent()
    data object OnDismissSkipIntro : PlayerEvent()
    data object OnReportSkipMarker : PlayerEvent()
    data object OnMarkSkipSegment : PlayerEvent()
    /** Previous chapter; with [orRestart], back to the start when the title has no chapters. */
    data class OnPreviousChapter(val orRestart: Boolean = false) : PlayerEvent()
    /** Next chapter; with [orNextEpisode], the next episode when there is no later chapter. */
    data class OnNextChapter(val orNextEpisode: Boolean = false) : PlayerEvent()
    data object OnPlayNextEpisode : PlayerEvent()
    data object OnDismissNextEpisodeCard : PlayerEvent()
    data object OnStillWatchingContinue : PlayerEvent()
    data object OnDismissStillWatchingPrompt : PlayerEvent()

    // Subtitle style events (for in-player style tab)
    data class OnSetSubtitleSize(val size: Int) : PlayerEvent()
    data class OnSetSubtitleHdrBrightness(val brightness: Int) : PlayerEvent()
    data class OnSetSubtitleTextColor(val color: Int) : PlayerEvent()
    data class OnSetSubtitleBold(val bold: Boolean) : PlayerEvent()
    data class OnSetSubtitleOutlineEnabled(val enabled: Boolean) : PlayerEvent()
    data class OnSetSubtitleOutlineColor(val color: Int) : PlayerEvent()
    data class OnSetSubtitleVerticalOffset(val offset: Int) : PlayerEvent()
    data object OnResetSubtitleDefaults : PlayerEvent()
    data object OnToggleAspectRatio : PlayerEvent()
    data object OnSwitchInternalPlayerEngine : PlayerEvent()
    data object OnSwitchToMpvPlayer : PlayerEvent()
    data object OnSwitchToExoPlayer : PlayerEvent()
    data object OnShowStreamInfo : PlayerEvent()
    data object OnDismissStreamInfo : PlayerEvent()
    data object OnTogglePlayerStatsHud : PlayerEvent()
    data object OnShowSleepTimerDialog : PlayerEvent()
    data class OnSelectSleepTimer(val choice: com.fetch.tv.core.player.SleepTimerChoice?) : PlayerEvent()
    data object OnShowAspectDialog : PlayerEvent()
    data class OnSelectAspectMode(val mode: AspectMode) : PlayerEvent()
    data object OnShowVideoQualityDialog : PlayerEvent()
    /** A height from [PlayerUiState.videoQualityOptions], or [VideoQualityPolicy.AUTO] (#775). */
    data class OnSelectVideoQuality(val height: Int) : PlayerEvent()
    data object OnDismissChoiceDialog : PlayerEvent()
    data object OnSleepTimerKeepWatching : PlayerEvent()
    data object OnSleepTimerExtend : PlayerEvent()
    data object OnSleepTimerStop : PlayerEvent()
}

/** The short lists the More row opens in place of buttons that cycled on each press. */
enum class PlayerChoiceDialog { SLEEP_TIMER, ASPECT, VIDEO_QUALITY }

/** What the sleep timer button says: minutes left (rounded up), or that it stops at the end. */
sealed interface SleepTimerLabel {
    data class MinutesLeft(val minutes: Int) : SleepTimerLabel
    data object EndOfTitle : SleepTimerLabel
}

data class ParentalWarning(
    val label: String,
    val severity: String
)

data class DisplayModeInfo(
    val width: Int,
    val height: Int,
    val refreshRate: Float,
    val statusMessage: String? = null,
    /** False when no mode suited the video or the switch timed out short of the rate it asked for. */
    val refreshMatched: Boolean = false
)

enum class FrameRateSource {
    TRACK,
    PROBE
}

val PLAYBACK_SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)

data class StreamInfoData(
    // Stream source
    val addonName: String? = null,
    val addonLogo: String? = null,
    val streamName: String? = null,
    val streamDescription: String? = null,
    // File info
    val filename: String? = null,
    val fileSize: Long? = null,
    // Video
    val videoCodec: String? = null,
    val videoWidth: Int? = null,
    val videoHeight: Int? = null,
    val videoFrameRate: Float? = null,
    val videoBitrate: Int? = null,
    val fileBitrate: Int? = null,
    // Audio
    val audioCodec: String? = null,
    val audioChannels: String? = null,
    val audioSampleRate: Int? = null,
    val audioLanguage: String? = null,
    // Subtitle
    val subtitleName: String? = null,
    val subtitleCodec: String? = null,
    val subtitleLanguage: String? = null,
    val subtitleSource: String? = null,
    val playerEngine: String? = null,
    val serverPlayback: String? = null
)

/** What is open over playback; [PlayerUiState.activeOverlay] holds at most one. */
enum class PlayerOverlay(
    /** Takes the keys and covers the controls, unlike the More row (part of the controls) and stream info. */
    val isPanel: Boolean = true,
) {
    AUDIO,
    SUBTITLES,
    /** The short audio and subtitles list a long press of OK opens (#772). */
    QUICK_TRACKS,
    SUBTITLE_TIMING,
    SUBTITLE_DELAY,
    SPEED,
    MORE(isPanel = false),
    EPISODES,
    SOURCES,
    QUEUE,
    /** The live channels of the guide's lineup (#1684). */
    CHANNELS,
    STREAM_INFO(isPanel = false),
}

/** This overlay, or null when it is one of [overlays] (closing those, leaving any other open). */
fun PlayerOverlay?.closing(vararg overlays: PlayerOverlay): PlayerOverlay? =
    if (this != null && this in overlays) null else this
