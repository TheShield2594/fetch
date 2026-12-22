@file:OptIn(
    ExperimentalTvMaterial3Api::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class
)

@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import androidx.compose.runtime.mutableLongStateOf
import com.fetch.tv.core.streams.SpecLine
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.ui.components.SpecStrip
import com.fetch.tv.ui.theme.FetchMotion

import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.theme.accentBrush

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Forward5
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.runtime.Stable
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Timelapse
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.fetch.tv.ui.components.focusLabelEntrance
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.Tracks
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.CardScale
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.fetch.tv.R
import com.fetch.tv.data.repository.SkipInterval
import com.fetch.tv.core.player.PlayerWindowBackdrop
import com.fetch.tv.core.player.SleepTimer
import com.fetch.tv.core.player.SleepTimerChoice
import com.fetch.tv.ui.util.localizeEpisodeTitle
import com.fetch.tv.data.local.InternalPlayerEngine
import com.fetch.tv.data.local.LibassRenderType
import com.fetch.tv.data.local.SubtitleStyleSettings
import com.fetch.tv.data.local.StreamAutoPlayMode
import com.fetch.tv.domain.model.Subtitle
import com.fetch.tv.ui.components.LoadingIndicator
import android.text.format.DateFormat
import com.fetch.tv.ui.util.rememberRawSvgPainter
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.media3.exoplayer.ExoPlayer
import io.github.peerless2012.ass.media.widget.AssSubtitleView
import kotlin.math.abs
import kotlin.math.roundToInt
import com.fetch.tv.ui.theme.FetchPrimitives
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private fun PlayerUiState.returnFocusSeasonEpisode(completed: Boolean): Pair<Int?, Int?> {
    val next = nextEpisode?.takeIf {
        it.hasAired && !(it.released.isNullOrBlank() && it.available == false)
    }
    return if (completed && next != null) {
        next.season to next.episode
    } else {
        currentSeason to currentEpisode
    }
}

internal fun playerBackTreatsSkipAsAutoPlay(
    streamAutoPlayMode: StreamAutoPlayMode,
    preferBingeGroupForNextEpisode: Boolean
): Boolean = streamAutoPlayMode != StreamAutoPlayMode.MANUAL || preferBingeGroupForNextEpisode

internal fun playerBackOpensCurrentEpisodeStreams(
    episodeChangedInPlace: Boolean,
    autoPlayEnabled: Boolean
): Boolean = episodeChangedInPlace && !autoPlayEnabled

@Composable
fun PlayerScreen(
    viewModel: PlayerViewModel = hiltViewModel(),
    onBackPress: (currentVideoId: String?, currentSeason: Int?, currentEpisode: Int?, autoPlayEnabled: Boolean, playbackCompleted: Boolean) -> Unit,
    onPlaybackErrorBack: () -> Unit = { onBackPress(null, null, null, false, false) },
    onPlaybackEnded: ((nextVideoId: String?, nextSeason: Int?, nextEpisode: Int?, exitReason: PlayerExitReason?) -> Unit)? = null,
    onPlayRecommendation: (PostPlayRecommendation, manualSelection: Boolean) -> Unit = { _, _ -> },
    onOpenRecommendationDetails: (PostPlayRecommendation) -> Unit = {},
    onPlayQueueItem: (com.fetch.tv.data.local.QueueItem) -> Unit = {},
    // Called instead of playing when the stream is gone after a process restore; the route is
    // the Stream screen for the episode that was playing, or null when that isn't known.
    onStreamUnavailable: (restoreStreamRoute: String?) -> Unit = { onBackPress(null, null, null, false, false) },
    /** Tunes another channel of the guide's lineup (#751); the caller opens its stream. */
    onZapChannel: (com.fetch.tv.core.livetv.LiveTvChannel) -> Unit = {},
    liveTvViewModel: LiveTvPlayerViewModel = hiltViewModel()
) {
    if (viewModel.isStreamMissing) {
        LaunchedEffect(Unit) { onStreamUnavailable(viewModel.restoreStreamRoute) }
        return
    }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // A live channel's stream from last time didn't start: its addons are asked again (#1686).
    LaunchedEffect(uiState.findLiveStreamAgain) {
        if (uiState.findLiveStreamAgain) onStreamUnavailable(viewModel.findLiveStreamAgainRoute())
    }
    uiState.screenTimeBlock?.let { status ->
        com.fetch.tv.ui.screens.profile.ScreenTimeLimitDialog(
            status = status,
            onExit = viewModel::onScreenTimeExit,
            onGranted = viewModel::onScreenTimeGranted
        )
    }
    uiState.sleepTimerPromptSec?.let { seconds ->
        SleepTimerPrompt(
            secondsLeft = seconds,
            onKeepWatching = { viewModel.onEvent(PlayerEvent.OnSleepTimerKeepWatching) },
            onExtend = { viewModel.onEvent(PlayerEvent.OnSleepTimerExtend) },
            onStop = { viewModel.onEvent(PlayerEvent.OnSleepTimerStop) }
        )
    }
    val postPlayRecommendationState by viewModel.postPlayRecommendationUiState.collectAsStateWithLifecycle()
    val effectiveAutoplayEnabled by viewModel.effectiveAutoplayEnabled.collectAsStateWithLifecycle(initialValue = false)
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val containerFocusRequester = remember { FocusRequester() }
    val playPauseFocusRequester = remember { FocusRequester() }
    val progressBarFocusRequester = remember { FocusRequester() }
    val episodesFocusRequester = remember { FocusRequester() }
    val skipIntroFocusRequester = remember { FocusRequester() }
    val streamInfoFocusRequester = remember { FocusRequester() }
    val postPlayRecommendationFocusRequester = remember { FocusRequester() }
    val postPlayRecommendationPlayerWindowFocusRequester = remember { FocusRequester() }
    var skipButtonActuallyVisible by remember { mutableStateOf(false) }
    var skipPillHasFocus by remember { mutableStateOf(false) }
    var nextEpisodeCardHasFocus by remember { mutableStateOf(false) }
    var preferNextTimeSuggestions by remember {
        mutableStateOf<List<com.fetch.tv.core.streams.ranking.PreferenceSuggestion>?>(null)
    }
    var preferNextTimeFocused by remember { mutableStateOf(false) }
    // The prompt never takes focus on its own: OK keeps pausing, and a deliberate Up reaches it (#709).
    val preferNextTimeFocusRequester = remember { FocusRequester() }
    val dismissPreferNextTime = {
        val hadFocus = preferNextTimeFocused
        preferNextTimeSuggestions = null
        preferNextTimeFocused = false
        if (hadFocus) runCatching { containerFocusRequester.requestFocus() }
    }
    // A few seconds into playback after the user chose a stream over Best match's pick.
    LaunchedEffect(uiState.isPlaying) {
        if (!uiState.isPlaying) return@LaunchedEffect
        kotlinx.coroutines.delay(PREFER_NEXT_TIME_DELAY_MS)
        com.fetch.tv.core.streams.ranking.PreferNextTime.take(PREFER_NEXT_TIME_MAX_AGE_MS)
            ?.let { preferNextTimeSuggestions = it.suggestions }
    }
    LaunchedEffect(preferNextTimeSuggestions) {
        if (preferNextTimeSuggestions == null) return@LaunchedEffect
        kotlinx.coroutines.delay(PREFER_NEXT_TIME_VISIBLE_MS)
        dismissPreferNextTime()
    }
    // "Resume from this TV or from Trakt?" (#937): offered like Prefer next time, Up reaches it.
    var resumeChoiceFocused by remember { mutableStateOf(false) }
    val resumeChoiceFocusRequester = remember { FocusRequester() }
    val answerResumeChoice = { useThisDevice: Boolean? ->
        val hadFocus = resumeChoiceFocused
        resumeChoiceFocused = false
        viewModel.onEvent(PlayerEvent.OnResumeChoice(useThisDevice))
        if (hadFocus) runCatching { containerFocusRequester.requestFocus() }
    }
    // Counted from when playback is on screen, not while the stream still opens.
    LaunchedEffect(uiState.resumeChoice, uiState.showLoadingOverlay) {
        if (uiState.resumeChoice == null || uiState.showLoadingOverlay) return@LaunchedEffect
        kotlinx.coroutines.delay(RESUME_CHOICE_VISIBLE_MS)
        answerResumeChoice(null)
    }
    val resumeChoicePromptShown = uiState.resumeChoice != null &&
        !uiState.showLoadingOverlay &&
        !uiState.isPanelOpen &&
        !uiState.showPauseOverlay &&
        uiState.error == null
    val preferNextTimePromptShown = preferNextTimeSuggestions != null &&
        // Both sit top right; the resume prompt matters more and is up first.
        uiState.resumeChoice == null &&
        !uiState.isPanelOpen &&
        !uiState.showPauseOverlay &&
        uiState.error == null
    var restoreStreamInfoFocus by remember { mutableStateOf(false) }
    var focusPlayAfterMoreBack by remember { mutableStateOf(false) }
    var hideControlsAfterStreamInfo by remember { mutableStateOf(false) }
    val nextEpisodeFocusRequester = remember { FocusRequester() }
    val upNextQueueFocusRequester = remember { FocusRequester() }
    val panelButtonFocus = remember { PlayerPanelButtonFocus() }
    // The button that opened the side panel now open; focus goes back to it when the panel closes.
    var panelReturnFocus by remember { mutableStateOf<FocusRequester?>(null) }
    var subtitleDelayFocusTarget by remember { mutableStateOf(SubtitleDelayFocusTarget.SLIDER) }
    val subtitleDelayResetFocusRequester = remember { FocusRequester() }
    val subtitleDelaySyncLineFocusRequester = remember { FocusRequester() }
    var subtitleTimingConsumeNextConfirmKeyUp by remember { mutableStateOf(false) }
    // OK that toggled playback here on key-down: its key-up must not reach the play/pause button
    // that the controls focus meanwhile, which clicks on key-up and would toggle back (#711).
    var playPauseConsumeNextConfirmKeyUp by remember { mutableStateOf(false) }
    // OK went down with the controls hidden: a tap plays or pauses on release, a long press
    // opens the quick audio and subtitles sheet instead (#772).
    var confirmTapPending by remember { mutableStateOf(false) }
    // Up with the controls hidden opens the playback details bar; each press restarts its timer.
    var showPlaybackDetails by remember { mutableStateOf(false) }
    var playbackDetailsPresses by remember { mutableIntStateOf(0) }
    val playbackDetailsVisible = showPlaybackDetails && !uiState.showControls && uiState.error == null &&
        !uiState.showLoadingOverlay && !postPlayRecommendationState.isVisible
    var exitDispatched by remember { mutableStateOf(false) }
    var externalHandoffInProgress by remember { mutableStateOf(false) }
    val autoPlayEnabledForBack = playerBackTreatsSkipAsAutoPlay(
        streamAutoPlayMode = uiState.streamAutoPlayMode,
        preferBingeGroupForNextEpisode = uiState.streamAutoPlayPreferBingeGroupForNextEpisode
    )

    val exitPlayer: () -> Unit = exitPlayer@{
        if (exitDispatched) return@exitPlayer
        exitDispatched = true
        val timeline = viewModel.playbackTimeline.value
        viewModel.stopAndRelease()
        val completed = postPlayRecommendationState.isVisible || uiState.playbackEnded ||
            (!timeline.isLive && viewModel.isPlaybackFinishedAt(timeline.currentPosition, timeline.duration))
        val (focusSeason, focusEpisode) = uiState.returnFocusSeasonEpisode(completed)
        onBackPress(
            uiState.currentVideoId,
            focusSeason,
            focusEpisode,
            autoPlayEnabledForBack,
            completed
        )
    }
    val exitPlayerFromError: () -> Unit = exitPlayerFromError@{
        if (exitDispatched) return@exitPlayerFromError
        exitDispatched = true
        viewModel.stopAndRelease()
        onPlaybackErrorBack()
    }
    val dismissStreamInfoOverlay = {
        viewModel.onEvent(PlayerEvent.OnDismissStreamInfo)
    }
    val returnToPlayerFromPostPlay = {
        viewModel.returnToPlayerFromPostPlay()
    }

    val currentOnPlaybackEnded by rememberUpdatedState(onPlaybackEnded)
    val currentOnBackPress by rememberUpdatedState(onBackPress)
    val currentOnPlayRecommendation by rememberUpdatedState(onPlayRecommendation)
    val currentOnOpenRecommendationDetails by rememberUpdatedState(onOpenRecommendationDetails)
    val nextEpisodeForEndPrompt = uiState.nextEpisode?.takeIf {
        it.hasAired && !(it.released.isNullOrBlank() && it.available == false)
    }
    val shouldConfirmNextEpisodeOnEnd =
        uiState.playbackEnded &&
            uiState.error == null &&
            (uiState.streamAutoPlayMode != StreamAutoPlayMode.MANUAL ||
                uiState.streamAutoPlayPreferBingeGroupForNextEpisode) &&
            !uiState.streamAutoPlayNextEpisodeEnabled &&
            nextEpisodeForEndPrompt != null
    val returnToDetailsFromEndPrompt: () -> Unit = returnToDetailsFromEndPrompt@{
        if (exitDispatched) return@returnToDetailsFromEndPrompt
        exitDispatched = true
        viewModel.stopAndRelease()
        val (focusSeason, focusEpisode) = uiState.returnFocusSeasonEpisode(completed = true)
        currentOnBackPress(
            uiState.currentVideoId,
            focusSeason,
            focusEpisode,
            true,
            true
        )
    }
    val continueToNextEpisodeFromEndPrompt: () -> Unit = continueToNextEpisodeFromEndPrompt@{
        val next = nextEpisodeForEndPrompt
        if (next != null) {
            if (exitDispatched) return@continueToNextEpisodeFromEndPrompt
            exitDispatched = true
            viewModel.stopAndRelease()
            val cb = currentOnPlaybackEnded
            if (cb != null) {
                cb(next.videoId, next.season, next.episode, null)
            } else {
                val (focusSeason, focusEpisode) = uiState.returnFocusSeasonEpisode(completed = true)
                currentOnBackPress(
                    uiState.currentVideoId,
                    focusSeason,
                    focusEpisode,
                    false,
                    true
                )
            }
        }
    }

    val handleBackPress = handleBackPress@{
        if (externalHandoffInProgress) return@handleBackPress
        if (resumeChoiceFocused) {
            answerResumeChoice(null)
            return@handleBackPress
        }
        if (preferNextTimeFocused) {
            dismissPreferNextTime()
            return@handleBackPress
        }
        if (playbackDetailsVisible) {
            showPlaybackDetails = false
            return@handleBackPress
        }
        if (postPlayRecommendationState.canReturnToPlayer && !uiState.playbackEnded) {
            returnToPlayerFromPostPlay()
            viewModel.hideControls()
        } else if (postPlayRecommendationState.isVisible || postPlayRecommendationState.isLoadingRecommendation) {
            exitPlayer()
        } else if (shouldConfirmNextEpisodeOnEnd) {
            returnToDetailsFromEndPrompt()
        } else if (uiState.error != null) {
            exitPlayerFromError()
        } else if (uiState.showAudioOverlay || uiState.showSubtitleOverlay || uiState.showQuickTracks) {
            viewModel.onEvent(PlayerEvent.OnDismissTransientOverlay)
        } else if (uiState.showStreamInfoOverlay) {
            dismissStreamInfoOverlay()
            if (hideControlsAfterStreamInfo) {
                viewModel.hideControls()
            } else if (uiState.showControls) {
                restoreStreamInfoFocus = true
                viewModel.onEvent(PlayerEvent.OnShowMoreDialog)
            }
            hideControlsAfterStreamInfo = false
        } else if (uiState.showPauseOverlay) {
            viewModel.onEvent(PlayerEvent.OnDismissPauseOverlay)
        } else if (uiState.showMoreDialog) {
            focusPlayAfterMoreBack = true
            viewModel.onEvent(PlayerEvent.OnDismissMoreDialog)
        } else if (uiState.showSubtitleTimingDialog) {
            viewModel.onEvent(PlayerEvent.OnDismissSubtitleTimingDialog)
        } else if (uiState.showSubtitleDelayOverlay) {
            viewModel.onEvent(PlayerEvent.OnHideSubtitleDelayOverlay)
        } else if (uiState.showChannelsPanel) {
            viewModel.onEvent(PlayerEvent.OnDismissChannelsPanel)
        } else if (uiState.showQueuePanel) {
            viewModel.onEvent(PlayerEvent.OnDismissQueuePanel)
        } else if (uiState.showSourcesPanel) {
            if (uiState.currentStreamUrl.isNullOrBlank()) {
                exitPlayer()
            } else {
                viewModel.onEvent(PlayerEvent.OnDismissSourcesPanel)
            }
        } else if (uiState.showEpisodesPanel) {
            if (uiState.showEpisodeStreams) {
                viewModel.onEvent(PlayerEvent.OnBackFromEpisodeStreams)
            } else {
                viewModel.onEvent(PlayerEvent.OnDismissEpisodesPanel)
            }
        } else if (uiState.postPlayMode is PostPlayMode.AutoPlay &&
            postPlayRecommendationState.recommendation == null
        ) {
            viewModel.onEvent(PlayerEvent.OnDismissNextEpisodeCard)
            if (skipButtonActuallyVisible) {
                runCatching { skipIntroFocusRequester.requestFocus() }
            } else {
                runCatching { containerFocusRequester.requestFocus() }
            }
        } else if (skipButtonActuallyVisible && !uiState.showControls) {
            viewModel.onEvent(PlayerEvent.OnDismissSkipIntro)
        } else if (uiState.postPlayMode is PostPlayMode.StillWatching) {
            viewModel.onEvent(PlayerEvent.OnDismissStillWatchingPrompt)
        } else if (uiState.showControls) {
            viewModel.hideControls()
        } else {
            exitPlayer()
        }
    }

    BackHandler {
        handleBackPress()
    }

    val currentOnPlayQueueItem by rememberUpdatedState(onPlayQueueItem)
    LaunchedEffect(uiState.pendingQueuePlayback) {
        val item = uiState.pendingQueuePlayback ?: return@LaunchedEffect
        viewModel.onEvent(PlayerEvent.OnQueuePlaybackHandled)
        if (exitDispatched) return@LaunchedEffect
        exitDispatched = true
        viewModel.stopAndRelease()
        currentOnPlayQueueItem(item)
    }

    LaunchedEffect(
        uiState.playbackEnded,
        uiState.error,
        uiState.pendingExitReason,
        shouldConfirmNextEpisodeOnEnd,
        postPlayRecommendationState.blocksNaturalCompletion,
        // Dismissing the next-episode card after playback ended must re-check completion, or
        // the ended frame stays up until a second Back.
        uiState.postPlayMode?.blocksNaturalCompletion() == true
    ) {
        val explicitReason = uiState.pendingExitReason
        val shouldDispatchNatural = uiState.playbackEnded &&
            uiState.error == null &&
            uiState.postPlayMode?.blocksNaturalCompletion() != true &&
            !postPlayRecommendationState.blocksNaturalCompletion &&
            !shouldConfirmNextEpisodeOnEnd &&
            explicitReason == null
        when {
            explicitReason != null -> {
                if (exitDispatched) {
                    viewModel.consumePendingExitReason()
                    return@LaunchedEffect
                }
                exitDispatched = true
                viewModel.stopAndRelease()
                val cb = currentOnPlaybackEnded
                if (cb != null) {
                    cb(null, null, null, explicitReason)
                } else {
                    val (focusSeason, focusEpisode) = uiState.returnFocusSeasonEpisode(completed = true)
                    currentOnBackPress(
                        uiState.currentVideoId,
                        focusSeason,
                        focusEpisode,
                        autoPlayEnabledForBack,
                        true
                    )
                }
                viewModel.consumePendingExitReason()
            }
            shouldDispatchNatural -> {
                if (exitDispatched) return@LaunchedEffect
                exitDispatched = true
                viewModel.stopAndRelease()
                val next = uiState.nextEpisode?.takeIf {
                    it.hasAired && !(it.released.isNullOrBlank() && it.available == false)
                }
                val cb = currentOnPlaybackEnded
                if (cb != null) {
                    cb(next?.videoId, next?.season, next?.episode, null)
                } else {
                    val (focusSeason, focusEpisode) = uiState.returnFocusSeasonEpisode(completed = true)
                    currentOnBackPress(
                        uiState.currentVideoId,
                        focusSeason,
                        focusEpisode,
                        autoPlayEnabledForBack,
                        true
                    )
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    viewModel.pauseForLifecycle()
                }
                Lifecycle.Event.ON_STOP -> {
                    // Hidden: let go of the decoders so other apps can use them.
                    viewModel.stopForLifecycle()
                }
                Lifecycle.Event.ON_START -> {
                    viewModel.startForLifecycle()
                }
                Lifecycle.Event.ON_RESUME -> {
                    // Re-create the MediaSession so media controls work in foreground.
                    // Playback resumes only after a transient pause (no ON_STOP, e.g. the
                    // Assistant overlay); after the app was hidden the user presses play.
                    viewModel.resumeForLifecycle()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Bump UI thread priority to THREAD_PRIORITY_DISPLAY (-4) while the player is active.
    // The Linux scheduler favors the thread under CPU pressure (background addon prefetch,
    // Trakt sync, image decode), reducing dropped frames at scene cuts and during decoder
    // spin-up. Restored on dispose so non-player screens stay at default priority.
    DisposableEffect(Unit) {
        val tid = android.os.Process.myTid()
        val previousPriority = runCatching { android.os.Process.getThreadPriority(tid) }.getOrDefault(0)
        runCatching {
            android.os.Process.setThreadPriority(tid, android.os.Process.THREAD_PRIORITY_DISPLAY)
        }
        onDispose {
            runCatching {
                android.os.Process.setThreadPriority(tid, previousPriority)
            }
        }
    }

    // Frame rate matching lifecycle.
    // LocalActivity still finds the Activity if LocalContext is ever a ContextWrapper, where a cast
    // would give null and silently turn frame rate matching off.
    val activity = LocalActivity.current
    LaunchedEffect(activity) {
        viewModel.attachHostActivity(activity)
        viewModel.startInitialPlaybackIfNeeded()
    }
    DisposableEffect(activity) {
        onDispose {
            viewModel.attachHostActivity(null)
        }
    }
    LaunchedEffect(uiState.frameRateMatchingMode) {
        if (activity != null &&
            uiState.frameRateMatchingMode == com.fetch.tv.data.local.FrameRateMatchingMode.OFF
        ) {
            com.fetch.tv.core.player.FrameRateUtils.restoreOriginalDisplayMode(activity)
        }
    }
    // Restore original display mode when leaving the player
    val currentFrameRateMatchingMode by rememberUpdatedState(uiState.frameRateMatchingMode)
    DisposableEffect(activity) {
        onDispose {
            if (activity != null) {
                if (currentFrameRateMatchingMode == com.fetch.tv.data.local.FrameRateMatchingMode.START_STOP) {
                    com.fetch.tv.core.player.FrameRateUtils.restoreOriginalDisplayMode(activity)
                } else {
                    com.fetch.tv.core.player.FrameRateUtils.clearOriginalDisplayMode()
                }
            }
        }
    }

    // Request focus for key events when controls visibility or panel state changes
    LaunchedEffect(
        uiState.showControls,
        // Which panel, not only whether one is open: moving from one to another (the timing
        // dialog applying a cue opens the delay overlay) has to bring focus back too. The More
        // row and stream info are left out so opening them doesn't take focus from them.
        uiState.activeOverlay?.takeIf { it.isPanel },
        shouldConfirmNextEpisodeOnEnd,
        postPlayRecommendationState.isVisible,
    ) {
        if (shouldConfirmNextEpisodeOnEnd || postPlayRecommendationState.isVisible) return@LaunchedEffect
        if (uiState.error != null) return@LaunchedEffect
        if (uiState.showControls && !uiState.isPanelOpen) {
            // Focus as soon as the controls' content is attached; it can take focus while it
            // is still fading in. A fixed wait let early D-pad presses land elsewhere first.
            val returnTo = panelReturnFocus
            val restored = returnTo != null && requestFocusWithinFrames {
                returnTo.requestFocus(androidx.compose.ui.focus.FocusDirection.Enter)
            }
            // Cleared only once the attempt finishes, so a restart during the frame retries keeps
            // the target, and only if no newer panel has set one meanwhile.
            if (panelReturnFocus === returnTo) panelReturnFocus = null
            if (!restored) {
                requestFocusWithinFrames { playPauseFocusRequester.requestFocus() }
            }
        } else if (!uiState.showControls) {
            panelReturnFocus = null
            // When controls are hidden, let skip intro button take focus if visible
            val skipVisible = uiState.activeSkipInterval != null && !uiState.skipIntervalDismissed
            // The still-watching prompt focuses its own Continue button too; taking focus back to
            // the container here left the prompt unreachable by D-pad/OK (NuvioTV#3768).
            val nextEpisodeVisible = uiState.postPlayMode is PostPlayMode.AutoPlay ||
                uiState.postPlayMode is PostPlayMode.StillWatching
            if (!skipVisible && !nextEpisodeVisible) {
                try {
                    containerFocusRequester.requestFocus()
                } catch (e: Exception) {
                    // Focus requester may not be ready yet
                }
            }
            // If skip or next episode card is visible, their own LaunchedEffect will request focus
        }
    }

    // The Skip pill or next-episode card leaving while it held focus (intro over, card
    // dismissed or timed out) took focus with it, and OK did nothing until a D-pad press.
    // Hand focus back to the container when the last of them goes with the controls hidden.
    val transportOverlayVisible = skipButtonActuallyVisible ||
        uiState.postPlayMode is PostPlayMode.AutoPlay ||
        uiState.postPlayMode is PostPlayMode.StillWatching
    var transportOverlayWasVisible by remember { mutableStateOf(false) }
    val currentShouldConfirmNextEpisodeOnEnd by rememberUpdatedState(shouldConfirmNextEpisodeOnEnd)
    // Read when each request runs, not when the effect starts: a panel opened during the frame
    // wait must keep its focus.
    val transportFocusBlocked = {
        uiState.showControls || uiState.isPanelOpen || uiState.error != null ||
            currentShouldConfirmNextEpisodeOnEnd || postPlayRecommendationState.isVisible ||
            preferNextTimeFocused
    }
    LaunchedEffect(transportOverlayVisible) {
        val wasVisible = transportOverlayWasVisible
        transportOverlayWasVisible = transportOverlayVisible
        if (transportOverlayVisible || !wasVisible) return@LaunchedEffect
        requestFocusWithinFrames {
            // Returning true ends the retries when something else now owns focus.
            if (transportFocusBlocked()) true else containerFocusRequester.requestFocus()
        }
    }

    // The Skip pill can stay up for the whole segment (up to 120 s) and the next-episode card
    // for the credits; while either holds focus, OK means skip/next instead of pause. They take
    // focus only for a short window, then hand it back to the container so OK pauses again.
    // Both stay reachable: Down shows the controls, Up from the seek bar goes back to them.
    val nextEpisodeCardVisible = uiState.postPlayMode is PostPlayMode.AutoPlay
    LaunchedEffect(skipButtonActuallyVisible, nextEpisodeCardVisible, uiState.showControls) {
        if (uiState.showControls) return@LaunchedEffect
        if (!skipButtonActuallyVisible && !nextEpisodeCardVisible) return@LaunchedEffect
        delay(TRANSPORT_OVERLAY_FOCUS_HOLD_MS)
        if (!uiState.showControls && !uiState.isPanelOpen &&
            (skipPillHasFocus ||
                (uiState.postPlayMode is PostPlayMode.AutoPlay && nextEpisodeCardHasFocus))
        ) {
            runCatching { containerFocusRequester.requestFocus() }
        }
    }

    // Initial focus on container - the LaunchedEffect above will handle focusing controls
    LaunchedEffect(Unit) {
        if (uiState.error == null) {
            containerFocusRequester.requestFocus()
        }
    }
    LaunchedEffect(uiState.showSubtitleDelayOverlay) {
        subtitleDelayFocusTarget = SubtitleDelayFocusTarget.SLIDER
    }
    LaunchedEffect(uiState.showSubtitleTimingDialog) {
        if (!uiState.showSubtitleTimingDialog) {
            subtitleTimingConsumeNextConfirmKeyUp = false
        }
    }
    LaunchedEffect(uiState.showStreamInfoOverlay, uiState.showControls, uiState.showMoreDialog) {
        if (!uiState.showStreamInfoOverlay && uiState.showControls && uiState.showMoreDialog && restoreStreamInfoFocus) {
            // Back on the More row's Info button as soon as it is attached, not after a fixed wait.
            requestFocusWithinFrames { streamInfoFocusRequester.requestFocus() }
            restoreStreamInfoFocus = false
        }
    }
    val moreDialogOpen by rememberUpdatedState(uiState.showMoreDialog)
    val controlsVisibleForMoreBack by rememberUpdatedState(uiState.showControls)
    val playerHasError by rememberUpdatedState(uiState.error != null)
    LaunchedEffect(focusPlayAfterMoreBack) {
        if (!focusPlayAfterMoreBack) return@LaunchedEffect
        runCatching { playPauseFocusRequester.requestFocus() }
        delay(200)
        if (!moreDialogOpen && controlsVisibleForMoreBack && !playerHasError) {
            playPauseFocusRequester.requestFocusAfterFrames(frames = 0)
        }
        focusPlayAfterMoreBack = false
    }

    val transparentLetterbox = uiState.transparentLetterbox &&
        uiState.internalPlayerEngine != InternalPlayerEngine.MPV_PLAYER
    // The guide's channels, while one of them is playing (#751): Channel Up/Down, numbers and Last zap.
    val zapLineupState by com.fetch.tv.core.livetv.LiveTvZapSession.lineup.collectAsStateWithLifecycle()
    val zapLineup = zapLineupState?.takeIf { lineup -> lineup.current?.videoId == uiState.currentVideoId }
    val zapState = remember { LiveChannelZapState() }
    val zapTo: (com.fetch.tv.core.livetv.LiveTvChannel) -> Unit = { channel -> tuneFromPlayer(channel, onZapChannel) }
    // A channel just tuned shows its banner, so a zap lands with the channel's name and what's on.
    LaunchedEffect(zapLineup?.currentKey) { zapLineup?.current?.let(zapState::show) }
    LaunchedEffect(uiState.currentVideoId) { liveTvViewModel.onPlaying(uiState.currentVideoId) }
    // The banner's now and next are the guide's, not only what it held when the channel was tuned (#1688).
    LaunchedEffect(zapState.bannerToken) { zapState.bannerChannel?.let { liveTvViewModel.onShown(listOf(it)) } }
    // The guide over the video (#1685): the Guide key, or OK while the banner shows.
    val openMiniGuide = {
        zapState.hide()
        panelReturnFocus = null
        viewModel.onEvent(PlayerEvent.OnShowChannelsPanel)
    }
    // The channel list goes with its lineup: an open panel nobody sees would keep every key.
    LaunchedEffect(zapLineup == null, uiState.showChannelsPanel) {
        if (zapLineup == null && uiState.showChannelsPanel) viewModel.onEvent(PlayerEvent.OnDismissChannelsPanel)
    }
    DisposableEffect(transparentLetterbox) {
        if (!transparentLetterbox) {
            return@DisposableEffect onDispose {}
        }
        PlayerWindowBackdrop.acquireTransparent()
        onDispose { PlayerWindowBackdrop.releaseTransparent() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (transparentLetterbox) Modifier else Modifier.background(FetchPrimitives.black))
            .focusRequester(containerFocusRequester)
            .focusable(enabled = uiState.error == null)
            .onPreviewKeyEvent { keyEvent ->
                // Consume the confirm KEY_UP that opened the subtitle timing dialog before
                // the newly focused "Sync" button can treat it as a second click. Preview
                // is required: after open, focus moves into the dialog so onKeyEvent on
                // this container no longer receives the release.
                if (subtitleTimingConsumeNextConfirmKeyUp &&
                    keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_UP &&
                    (keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                        keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER ||
                        keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
                ) {
                    subtitleTimingConsumeNextConfirmKeyUp = false
                    return@onPreviewKeyEvent true
                }
                if (playPauseConsumeNextConfirmKeyUp &&
                    keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_UP &&
                    isConfirmKey(keyEvent.nativeKeyEvent.keyCode)
                ) {
                    playPauseConsumeNextConfirmKeyUp = false
                    return@onPreviewKeyEvent true
                }
                if (confirmTapPending &&
                    keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_UP &&
                    isConfirmKey(keyEvent.nativeKeyEvent.keyCode)
                ) {
                    confirmTapPending = false
                    // Up and Down change the channel here, so OK is what brings up the controls
                    // (with Play/Pause focused) while a channel plays (#1684).
                    val showsControls = zapLineup != null && (uiState.isPlaying || uiState.isBuffering)
                    if (showsControls && zapState.showsChannel) {
                        openMiniGuide()
                        return@onPreviewKeyEvent true
                    }
                    viewModel.onEvent(if (showsControls) PlayerEvent.OnToggleControls else PlayerEvent.OnPlayPause)
                    return@onPreviewKeyEvent true
                }

                val postPlayHandlesBack = postPlayRecommendationState.isVisible ||
                    postPlayRecommendationState.isLoadingRecommendation ||
                    postPlayRecommendationState.isTrailerPlaying
                if (keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ESCAPE ||
                    (keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK && !postPlayHandlesBack)
                ) {
                    return@onPreviewKeyEvent when (keyEvent.nativeKeyEvent.action) {
                        KeyEvent.ACTION_DOWN -> true
                        KeyEvent.ACTION_UP -> {
                            handleBackPress()
                            true
                        }
                        else -> true
                    }
                }

                if (keyEvent.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_CAPTIONS) {
                    return@onPreviewKeyEvent false
                }

                if (keyEvent.nativeKeyEvent.action != KeyEvent.ACTION_UP) {
                    return@onPreviewKeyEvent true
                }

                if (uiState.showSubtitleDelayOverlay) {
                    viewModel.onEvent(PlayerEvent.OnHideSubtitleDelayOverlay)
                } else if (!uiState.isPanelOpen) {
                    viewModel.onEvent(PlayerEvent.OnShowSubtitleOverlay)
                }
                true
            }
            .onKeyEvent { keyEvent ->
                // KEY_UP confirm for Sync Line is consumed in onPreviewKeyEvent so it still
                // runs after focus moves into the timing dialog.
                if (uiState.showSubtitleDelayOverlay) {
                    if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                        when (subtitleDelayFocusTarget) {
                            SubtitleDelayFocusTarget.SLIDER -> {
                                when (keyEvent.nativeKeyEvent.keyCode) {
                                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                                        viewModel.onEvent(PlayerEvent.OnAdjustSubtitleDelay(-SUBTITLE_DELAY_STEP_MS))
                                        return@onKeyEvent true
                                    }
                                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                        viewModel.onEvent(PlayerEvent.OnAdjustSubtitleDelay(SUBTITLE_DELAY_STEP_MS))
                                        return@onKeyEvent true
                                    }
                                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                                        subtitleDelayFocusTarget = SubtitleDelayFocusTarget.SYNC_LINE
                                        return@onKeyEvent true
                                    }
                                    KeyEvent.KEYCODE_DPAD_CENTER,
                                    KeyEvent.KEYCODE_ENTER,
                                    KeyEvent.KEYCODE_NUMPAD_ENTER,
                                    KeyEvent.KEYCODE_DPAD_UP -> {
                                        return@onKeyEvent true
                                    }
                                }
                            }
                            SubtitleDelayFocusTarget.RESET -> {
                                val towardSyncLine = if (isRtl) {
                                    KeyEvent.KEYCODE_DPAD_LEFT
                                } else {
                                    KeyEvent.KEYCODE_DPAD_RIGHT
                                }
                                val awayFromSyncLine = if (isRtl) {
                                    KeyEvent.KEYCODE_DPAD_RIGHT
                                } else {
                                    KeyEvent.KEYCODE_DPAD_LEFT
                                }
                                when (keyEvent.nativeKeyEvent.keyCode) {
                                    KeyEvent.KEYCODE_DPAD_CENTER,
                                    KeyEvent.KEYCODE_ENTER,
                                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                        viewModel.onEvent(PlayerEvent.OnResetSubtitleDelay())
                                        subtitleDelayFocusTarget = SubtitleDelayFocusTarget.SLIDER
                                        return@onKeyEvent true
                                    }
                                    KeyEvent.KEYCODE_DPAD_UP -> {
                                        subtitleDelayFocusTarget = SubtitleDelayFocusTarget.SLIDER
                                        return@onKeyEvent true
                                    }
                                    towardSyncLine -> {
                                        subtitleDelayFocusTarget = SubtitleDelayFocusTarget.SYNC_LINE
                                        return@onKeyEvent true
                                    }
                                    KeyEvent.KEYCODE_DPAD_DOWN,
                                    awayFromSyncLine -> {
                                        return@onKeyEvent true
                                    }
                                }
                            }
                            SubtitleDelayFocusTarget.SYNC_LINE -> {
                                val towardReset = if (isRtl) {
                                    KeyEvent.KEYCODE_DPAD_RIGHT
                                } else {
                                    KeyEvent.KEYCODE_DPAD_LEFT
                                }
                                val awayFromReset = if (isRtl) {
                                    KeyEvent.KEYCODE_DPAD_LEFT
                                } else {
                                    KeyEvent.KEYCODE_DPAD_RIGHT
                                }
                                when (keyEvent.nativeKeyEvent.keyCode) {
                                    KeyEvent.KEYCODE_DPAD_CENTER,
                                    KeyEvent.KEYCODE_ENTER,
                                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                        subtitleDelayFocusTarget = SubtitleDelayFocusTarget.SLIDER
                                        // KEY_DOWN open: swallow the trailing KEY_UP so the
                                        // dialog's Sync control does not treat it as a click.
                                        subtitleTimingConsumeNextConfirmKeyUp = true
                                        viewModel.onEvent(PlayerEvent.OnShowSubtitleTimingDialog)
                                        return@onKeyEvent true
                                    }
                                    KeyEvent.KEYCODE_DPAD_UP -> {
                                        subtitleDelayFocusTarget = SubtitleDelayFocusTarget.SLIDER
                                        return@onKeyEvent true
                                    }
                                    towardReset -> {
                                        subtitleDelayFocusTarget = SubtitleDelayFocusTarget.RESET
                                        return@onKeyEvent true
                                    }
                                    KeyEvent.KEYCODE_DPAD_DOWN,
                                    awayFromReset -> {
                                        return@onKeyEvent true
                                    }
                                }
                            }
                        }
                    }
                    if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_UP &&
                        (keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                            keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                    ) {
                        return@onKeyEvent true
                    }
                    // Volume and mute belong to the system, and media keys still drive playback (#713).
                    if (isSystemVolumeKey(keyEvent.nativeKeyEvent.keyCode)) return@onKeyEvent false
                    if (isTransportMediaKey(keyEvent.nativeKeyEvent.keyCode)) {
                        return@onKeyEvent handleTransportKey(keyEvent.nativeKeyEvent, uiState, viewModel)
                    }
                    if (keyEvent.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_BACK) {
                        // While open, consume all other non-back keys to avoid accidental dismissal.
                        return@onKeyEvent true
                    }
                }

                // When a side panel or dialog is open, let it handle all keys
                val panelOrDialogOpen = uiState.isPanelOpen ||
                        shouldConfirmNextEpisodeOnEnd ||
                        uiState.postPlayMode is PostPlayMode.StillWatching ||
                        postPlayRecommendationState.isVisible ||
                        uiState.error != null
                if (panelOrDialogOpen) {
                    // A panel opened during a held FF/Rewind: still commit its preview on release,
                    // or the stale target lingers on the timeline (#711).
                    if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_UP &&
                        (keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ||
                            keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND)
                    ) {
                        viewModel.onEvent(PlayerEvent.OnCommitKeySeek)
                    }
                    // The same for a held D-pad Left/Right preview (#712).
                    if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_UP &&
                        (keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                            keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) &&
                        viewModel.seekPreview.value.pendingPreviewSeekPosition != null
                    ) {
                        viewModel.onEvent(PlayerEvent.OnCommitPreviewSeek)
                    }
                    return@onKeyEvent false
                }
                // The More row is an inline row, not a modal: it keeps D-pad/Enter for its own
                // focus handling, but hardware media keys still drive playback while it is open.
                if (uiState.showMoreDialog &&
                    !isTransportMediaKey(keyEvent.nativeKeyEvent.keyCode) &&
                    keyEvent.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_MENU
                ) {
                    return@onKeyEvent false
                }
                // Nothing is playing yet behind the loading overlay: OK would flip playWhenReady
                // and Left/Right would preview-seek from 0, so the transport keys wait for it.
                if (uiState.showLoadingOverlay && !uiState.showControls &&
                    isLoadingGatedTransportKey(keyEvent.nativeKeyEvent.keyCode)
                ) {
                    return@onKeyEvent true
                }

                if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_UP) {
                    if (isTransportMediaKey(keyEvent.nativeKeyEvent.keyCode)) {
                        return@onKeyEvent handleTransportKey(keyEvent.nativeKeyEvent, uiState, viewModel)
                    }
                    when (keyEvent.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT,
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (!uiState.showControls) {
                                viewModel.onEvent(PlayerEvent.OnCommitPreviewSeek)
                                return@onKeyEvent true
                            }
                            // The controls came up mid-hold (OK pressed before the release): the
                            // preview still commits, or the scrubber stays on its target (#712).
                            if (viewModel.seekPreview.value.pendingPreviewSeekPosition != null) {
                                viewModel.onEvent(PlayerEvent.OnCommitPreviewSeek)
                            }
                        }
                    }
                    return@onKeyEvent false
                }

                if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                    val keyCode = keyEvent.nativeKeyEvent.keyCode
                    // A held key repeats ACTION_DOWN; toggles and opens act on the first press only (#711).
                    val firstPress = keyEvent.nativeKeyEvent.repeatCount == 0
                    // Volume and mute belong to the system, even over the pause overlay (#713).
                    if (isSystemVolumeKey(keyCode)) return@onKeyEvent false
                    if (zapLineup != null &&
                        handleLiveZapKey(
                            keyCode = keyCode,
                            repeatCount = keyEvent.nativeKeyEvent.repeatCount,
                            lineup = zapLineup,
                            state = zapState,
                            // Over the pause overlay any key only dismisses it.
                            dpadSteps = !uiState.showControls && !uiState.showPauseOverlay,
                            onOpenGuide = openMiniGuide,
                            onZap = zapTo
                        )
                    ) {
                        return@onKeyEvent true
                    }
                    if (uiState.showPauseOverlay) {
                        when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_CENTER,
                            KeyEvent.KEYCODE_ENTER,
                            KeyEvent.KEYCODE_NUMPAD_ENTER,
                            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                                // Resume directly from pause overlay in one click.
                                if (firstPress) {
                                    viewModel.onEvent(PlayerEvent.OnPlayPause)
                                    if (isConfirmKey(keyCode)) playPauseConsumeNextConfirmKeyUp = true
                                }
                                return@onKeyEvent true
                            }
                            KeyEvent.KEYCODE_MEDIA_PAUSE,
                            KeyEvent.KEYCODE_MEDIA_STOP -> {
                                // Already paused, so OnPause changes nothing here, except that it
                                // cancels mpv's resume after a transient audio focus loss (#766).
                                if (firstPress) viewModel.onEvent(PlayerEvent.OnPause)
                                return@onKeyEvent true
                            }
                            else -> {
                                viewModel.onEvent(PlayerEvent.OnDismissPauseOverlay)
                                // Other keys only dismiss, but FF/Rewind, skip and next/previous
                                // also do their job (#713).
                                if (!isTransportMediaKey(keyCode)) return@onKeyEvent true
                            }
                        }
                    }
                    if (isTransportMediaKey(keyCode)) {
                        return@onKeyEvent handleTransportKey(keyEvent.nativeKeyEvent, uiState, viewModel)
                    }
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            if (!uiState.showControls) {
                                if (firstPress) {
                                    // Decided on release: a tap plays or pauses (#772).
                                    confirmTapPending = true
                                } else if (confirmTapPending &&
                                    QuickTracksKeyRules.isLongPress(
                                        repeatCount = keyEvent.nativeKeyEvent.repeatCount,
                                        flaggedLongPress = keyEvent.nativeKeyEvent.isLongPress
                                    )
                                ) {
                                    confirmTapPending = false
                                    playPauseConsumeNextConfirmKeyUp = true
                                    viewModel.onEvent(PlayerEvent.OnShowQuickTracks)
                                }
                                true
                            } else {
                                // Let the focused button handle it
                                false
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT,
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            val overlayButtonsCoexist = (skipButtonActuallyVisible &&
                                uiState.postPlayMode is PostPlayMode.AutoPlay) || preferNextTimeFocused
                            if (!uiState.showControls && !overlayButtonsCoexist) {
                                val isLeft =
                                    keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                val deltaMs = PlayerScrubRates.deltaMsForKeyRepeat(
                                    repeatCount = keyEvent.nativeKeyEvent.repeatCount,
                                    forward = !isLeft,
                                    steps = uiState.seekSteps
                                )
                                viewModel.onEvent(PlayerEvent.OnPreviewSeekBy(deltaMs))
                                true
                            } else {
                                // Let focus system handle navigation when controls are visible
                                // or both skip and next-episode buttons are on screen
                                false
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_UP -> {
                                if (!uiState.showControls) {
                                    if (!firstPress) {
                                        // Held Up: the first event opened the details; don't go on to Sources.
                                    } else if (resumeChoicePromptShown && !resumeChoiceFocused &&
                                        runCatching { resumeChoiceFocusRequester.requestFocus() }.isSuccess
                                    ) {
                                        // Up reaches the resume prompt while it is offered (#937).
                                    } else if (preferNextTimePromptShown && !preferNextTimeFocused &&
                                        runCatching { preferNextTimeFocusRequester.requestFocus() }.isSuccess
                                    ) {
                                        // Up reaches the "Prefer next time" prompt while it is offered (#709).
                                    } else if (playbackDetailsVisible) {
                                        // The second Up goes on to the sources behind the details.
                                        showPlaybackDetails = false
                                        panelReturnFocus = panelButtonFocus.sources
                                        viewModel.onEvent(PlayerEvent.OnShowSourcesPanel)
                                    } else {
                                        showPlaybackDetails = true
                                        playbackDetailsPresses++
                                    }
                                } else {
                                    try {
                                        progressBarFocusRequester.requestFocus()
                                    } catch (_: Exception) {
                                        val skipVisible = skipButtonActuallyVisible
                                        if (skipVisible) {
                                            try {
                                                skipIntroFocusRequester.requestFocus()
                                            } catch (_: Exception) {
                                            }
                                        } else if (uiState.postPlayMode is PostPlayMode.AutoPlay) {
                                            try {
                                                nextEpisodeFocusRequester.requestFocus()
                                            } catch (_: Exception) {
                                            }
                                        } else {
                                            viewModel.hideControls()
                                        }
                                    }
                                }
                                true
                            }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            if (!uiState.showControls) {
                                viewModel.onEvent(PlayerEvent.OnToggleControls)
                                true
                            } else {
                                // Let focus system handle navigation when controls are visible
                                false
                            }
                        }
                        // Menu opens the More row (showing the controls if needed) and closes it again.
                        KeyEvent.KEYCODE_MENU -> {
                            if (keyEvent.nativeKeyEvent.repeatCount == 0) {
                                if (uiState.showMoreDialog) {
                                    viewModel.onEvent(PlayerEvent.OnDismissMoreDialog)
                                } else {
                                    viewModel.onEvent(PlayerEvent.OnShowMoreDialog)
                                }
                            }
                            true
                        }
                        // Number keys jump to that tenth of the title: 0 is the start, 5 the middle.
                        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                            val timeline = viewModel.playbackTimeline.value
                            val target = numberKeySeekTargetMs(
                                digit = keyEvent.nativeKeyEvent.keyCode - KeyEvent.KEYCODE_0,
                                durationMs = timeline.duration,
                                isLive = timeline.isLive
                            )
                            if (target != null && keyEvent.nativeKeyEvent.repeatCount == 0) {
                                viewModel.onEvent(PlayerEvent.OnSeekTo(target))
                            }
                            target != null
                        }
                        KeyEvent.KEYCODE_INFO -> {
                            if (uiState.showStreamInfoOverlay) {
                                viewModel.onEvent(PlayerEvent.OnDismissStreamInfo)
                                if (hideControlsAfterStreamInfo) {
                                    viewModel.hideControls()
                                } else if (uiState.showControls) {
                                    restoreStreamInfoFocus = true
                                    viewModel.onEvent(PlayerEvent.OnShowMoreDialog)
                                }
                                hideControlsAfterStreamInfo = false
                            } else {
                                hideControlsAfterStreamInfo = !uiState.showControls
                                viewModel.onEvent(PlayerEvent.OnShowStreamInfo)
                            }
                            true
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        // 0 = full screen, 1 = docked beside the recommendation. Read only while measuring,
        // placing and drawing the surface, so the shrink never recomposes PlayerScreen.
        val postPlayShrink = animateFloatAsState(
            targetValue = if (postPlayRecommendationState.isVisible) 1f else 0f,
            animationSpec = if (FetchTheme.fullMotion) FetchMotion.moveTween() else snap(),
            label = "postPlayShrink"
        )
        val postPlayVisible = postPlayRecommendationState.isVisible
        val postPlayInsetPx = with(LocalDensity.current) { FetchTheme.spacing.xxl.toPx() }
        val postPlayCornerRadiusPx = with(LocalDensity.current) { POST_PLAY_PLAYER_CORNER_RADIUS.toPx() }
        val postPlayBorderWidthPx = with(LocalDensity.current) { POST_PLAY_PLAYER_BORDER_WIDTH.toPx() }
        var subtitleControlsClearancePx by remember { mutableFloatStateOf(0f) }
        var skipClearancePx by remember { mutableFloatStateOf(0f) }
        var postPlayClearancePx by remember { mutableFloatStateOf(0f) }
        var seekClearancePx by remember { mutableFloatStateOf(0f) }
        val subtitleClearanceGapPx = with(LocalDensity.current) { SUBTITLE_CONTROLS_GAP.toPx() }
        val skipButtonControlsLiftPx = with(LocalDensity.current) { SKIP_BUTTON_CONTROLS_LIFT.toPx() }
        val postPlayOverlayMode = uiState.postPlayMode.takeIf {
            uiState.error == null &&
                !postPlayRecommendationState.isVisible &&
                postPlayRecommendationState.recommendation == null &&
                !shouldConfirmNextEpisodeOnEnd &&
                !uiState.showLoadingOverlay &&
                !uiState.showPauseOverlay &&
                uiState.activeOverlay == null
        }
        val seekOverlayVisible = uiState.showSeekOverlay && !uiState.showControls && uiState.error == null &&
            !uiState.showLoadingOverlay && !uiState.showPauseOverlay &&
            !uiState.showSubtitleDelayOverlay && !uiState.showSubtitleTimingDialog &&
            !uiState.showMoreDialog &&
            // A live stream with a DVR window shows where a seek lands too (#714).
            (!uiState.isLive || uiState.isLiveSeekable)
        val playerControlsVisible = uiState.showControls && uiState.error == null &&
            !uiState.showLoadingOverlay && !uiState.showPauseOverlay &&
            // The More row is part of the controls, and the timing dialog sits above them.
            (uiState.activeOverlay == null ||
                uiState.activeOverlay == PlayerOverlay.MORE ||
                uiState.activeOverlay == PlayerOverlay.SUBTITLE_TIMING) &&
            !postPlayRecommendationState.isVisible &&
            uiState.postPlayMode !is PostPlayMode.StillWatching
        val fallbackSubtitleLiftPx = with(LocalDensity.current) { SUBTITLE_CONTROLS_LIFT.toPx() }
        val playerSurfaceModifier = Modifier
            .align(Alignment.TopEnd)
            // Same geometry as padding(end, top) + fillMaxWidth(fraction), from one value.
            .layout { measurable, constraints ->
                val t = postPlayShrink.value
                val insetPx = (postPlayInsetPx * t).roundToInt()
                val availableWidth = (constraints.maxWidth - insetPx).coerceAtLeast(0)
                val widthFraction = 1f - (1f - POST_PLAY_PLAYER_WIDTH_FRACTION) * t
                val width = (availableWidth * widthFraction).roundToInt()
                val maxHeight = if (constraints.hasBoundedHeight) {
                    (constraints.maxHeight - insetPx).coerceAtLeast(0)
                } else {
                    Constraints.Infinity
                }
                val placeable = measurable.measure(
                    Constraints(minWidth = width, maxWidth = width, minHeight = 0, maxHeight = maxHeight)
                )
                layout(placeable.width + insetPx, placeable.height + insetPx) {
                    // placeRelative mirrors in RTL, so the inset stays on the screen-edge side.
                    placeable.placeRelative(
                        x = 0,
                        y = insetPx,
                        zIndex = if (postPlayVisible || t >= 0.001f) 2.2f else 0f
                    )
                }
            }
            .aspectRatio(16f / 9f)
            .graphicsLayer {
                val t = postPlayShrink.value
                shape = if (t > 0f) RoundedCornerShape(postPlayCornerRadiusPx * t) else RectangleShape
                clip = true
            }
            .drawWithContent {
                val t = postPlayShrink.value
                val fullscreen = !postPlayVisible && t < 0.001f
                if (!(transparentLetterbox && fullscreen)) drawRect(FetchPrimitives.black)
                drawContent()
                val borderAlpha = POST_PLAY_PLAYER_BORDER_ALPHA * t
                if (borderAlpha > 0f) {
                    val half = postPlayBorderWidthPx / 2f
                    val radius = (postPlayCornerRadiusPx * t - half).coerceAtLeast(0f)
                    drawRoundRect(
                        color = FetchPrimitives.white.copy(alpha = borderAlpha),
                        topLeft = Offset(half, half),
                        size = Size(size.width - postPlayBorderWidthPx, size.height - postPlayBorderWidthPx),
                        cornerRadius = CornerRadius(radius),
                        style = Stroke(width = postPlayBorderWidthPx)
                    )
                }
            }

        if (!exitDispatched &&
            !postPlayRecommendationState.isTrailerPlaying &&
            (!postPlayRecommendationState.isVisible || !postPlayRecommendationState.hasAutoPlayedTrailer)
        ) {
            LaunchedEffect(postPlayRecommendationState.isVisible) {
                val playerView = viewModel.controller.exoPlayerView
                val vis = if (postPlayRecommendationState.isVisible) {
                    View.GONE
                } else {
                    View.VISIBLE
                }
                playerView?.subtitleView?.visibility = vis
                playerView?.setAssOverlayVisibility(vis)
            }

            Box(modifier = playerSurfaceModifier) {
                val subtitleLiftPx = computeSubtitleLiftPx(
                    previewConfiguredPosition = uiState.showSubtitleOverlay,
                    controlsVisible = playerControlsVisible,
                    controlsClearancePx = subtitleControlsClearancePx,
                    fallbackControlsLiftPx = fallbackSubtitleLiftPx,
                    skipVisible = skipButtonActuallyVisible,
                    // Reported at the un-lifted layout position; add the lift the button rests at.
                    skipClearancePx = if (uiState.showControls) {
                        skipClearancePx + skipButtonControlsLiftPx
                    } else {
                        skipClearancePx
                    },
                    postPlayVisible = postPlayOverlayMode != null,
                    // Reported at the card's resting position; add the lift it rides up with the controls.
                    postPlayClearancePx = if (uiState.showControls) {
                        postPlayClearancePx + skipButtonControlsLiftPx
                    } else {
                        postPlayClearancePx
                    },
                    seekVisible = seekOverlayVisible,
                    seekClearancePx = seekClearancePx
                )
                if (uiState.internalPlayerEngine == InternalPlayerEngine.MPV_PLAYER) {
                    MpvPlayerSurface(
                        viewModel = viewModel,
                        isPlaying = uiState.isPlaying,
                        isBuffering = uiState.isBuffering,
                        aspectMode = uiState.aspectMode,
                        subtitleStyle = uiState.effectiveSubtitleStyle,
                        subtitleLiftPx = subtitleLiftPx,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    viewModel.exoPlayer?.let { player ->
                        ExoPlayerSurface(
                            player = player,
                            controller = viewModel.controller,
                            isPlaying = uiState.isPlaying,
                            isBuffering = uiState.isBuffering,
                            aspectMode = uiState.aspectMode,
                            tunnelingEnabled = uiState.tunnelingEnabled,
                            tunneledSurfaceFill = uiState.tunneledSurfaceFill,
                            useLibass = uiState.useLibass,
                            libassRenderType = uiState.libassRenderType,
                            subtitleStyle = uiState.effectiveSubtitleStyle,
                            subtitleLiftPx = subtitleLiftPx,
                            onBindSubtitleView = viewModel::bindExoSubtitleView,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                if (postPlayRecommendationState.canReturnToPlayer) {
                    PostPlayRecommendationPlayerWindow(
                        focusRequester = postPlayRecommendationPlayerWindowFocusRequester,
                        downFocusRequester = postPlayRecommendationFocusRequester,
                        onBack = handleBackPress,
                        onClick = {
                            returnToPlayerFromPostPlay()
                            if (!uiState.showControls) {
                                viewModel.onEvent(PlayerEvent.OnToggleControls)
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        if (!exitDispatched) {
            PostPlayRecommendationOverlay(
                state = postPlayRecommendationState,
                currentTitle = uiState.contentName ?: uiState.title,
                showManualPlayOption = effectiveAutoplayEnabled,
                playFocusRequester = postPlayRecommendationFocusRequester,
                playerWindowFocusRequester = postPlayRecommendationPlayerWindowFocusRequester,
                onBack = handleBackPress,
                onStopTrailer = viewModel::onPostPlayTrailerEnded,
                onPlay = { recommendation ->
                    if (!exitDispatched) {
                        exitDispatched = true
                        viewModel.stopAndRelease()
                        currentOnPlayRecommendation(recommendation, false)
                    }
                },
                onPlayManually = { recommendation ->
                    if (!exitDispatched) {
                        exitDispatched = true
                        viewModel.stopAndRelease()
                        currentOnPlayRecommendation(recommendation, true)
                    }
                },
                onOpenDetails = { recommendation ->
                    if (!exitDispatched) {
                        exitDispatched = true
                        viewModel.stopAndRelease()
                        currentOnOpenRecommendationDetails(recommendation)
                    }
                },
                onPlayTrailer = viewModel::playPostPlayTrailer,
                onTrailerEnded = viewModel::onPostPlayTrailerEnded,
                onPreviousRecommendation = viewModel::showPreviousPostPlayRecommendation,
                onNextRecommendation = viewModel::showNextPostPlayRecommendation,
                mdbListRatingOrder = postPlayRecommendationState.mdbListRatingOrder,
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(1f)
            )
        }

        LoadingOverlay(
            visible = uiState.showLoadingOverlay && uiState.error == null && !postPlayRecommendationState.isVisible,
            backdropUrl = uiState.backdrop,
            logoUrl = uiState.logo,
            title = uiState.title,
            message = uiState.loadingMessage.takeIf { uiState.showPlayerLoadingStatus },
            progress = uiState.loadingProgress,
            modifier = Modifier
                .fillMaxSize()
                .zIndex(2f)
        )

        PauseOverlay(
            visible = uiState.showPauseOverlay && uiState.error == null &&
                !uiState.showLoadingOverlay && !postPlayRecommendationState.isVisible,
            onClose = { viewModel.onEvent(PlayerEvent.OnDismissPauseOverlay) },
            title = uiState.title,
            logo = uiState.logo,
            episodeTitle = uiState.currentEpisodeTitle,
            season = uiState.currentSeason,
            episode = uiState.currentEpisode,
            year = uiState.releaseYear,
            type = uiState.contentType,
            description = uiState.description,
            cast = uiState.castMembers,
            episodeGuestStars = uiState.episodeGuestStars,
            showClock = uiState.osdClockEnabled && !uiState.isLive,
            modifier = Modifier
                .fillMaxSize()
                .zIndex(2.5f)
        )

        StreamInfoOverlay(
            visible = uiState.showStreamInfoOverlay && uiState.error == null &&
                !uiState.showLoadingOverlay && !postPlayRecommendationState.isVisible,
            onClose = dismissStreamInfoOverlay,
            data = uiState.streamInfoData,
            hudEnabled = uiState.playerStatsHudEnabled,
            hudButtonShown = uiState.playerStatsHudButtonAvailable,
            onToggleHud = { viewModel.onEvent(PlayerEvent.OnTogglePlayerStatsHud) },
            modifier = Modifier
                .fillMaxSize()
                .zIndex(2.6f)
        )

        if (uiState.playerStatsHudEnabled && uiState.playerStatsHudButtonAvailable && uiState.error == null) {
            PlayerDebugStatsOverlay(
                viewModel = viewModel,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = FetchTheme.spacing.xl, top = FetchTheme.spacing.xl)
                    .zIndex(2.75f)
            )
        }

        // Buffering indicator — isolated in its own composable scope so that
        // isBuffering state changes only recompose this small subtree instead
        // of the entire PlayerScreen.
        PlayerBufferingIndicator(
            isBuffering = uiState.isBuffering && !postPlayRecommendationState.isVisible,
            showLoadingOverlay = uiState.showLoadingOverlay,
            waitingForNetwork = uiState.waitingForNetwork && uiState.error == null
        )

        // Error state
        if (uiState.error != null) {
            ErrorOverlay(
                display = playerErrorDisplay(uiState.error!!, uiState.currentErrorKind()),
                showSwitchToMpvAction = (uiState.showSwitchToMpvErrorAction &&
                    uiState.internalPlayerEngine != InternalPlayerEngine.MPV_PLAYER) ||
                    (uiState.showSwitchToExoPlayerErrorAction &&
                        uiState.internalPlayerEngine == InternalPlayerEngine.MPV_PLAYER),
                switchEngineLabel = stringResource(
                    if (uiState.internalPlayerEngine == InternalPlayerEngine.MPV_PLAYER) {
                        R.string.player_switch_to_exoplayer
                    } else {
                        R.string.player_switch_to_mpv
                    }
                ),
                onSwitchToMpv = {
                    viewModel.onEvent(
                        if (uiState.internalPlayerEngine == InternalPlayerEngine.MPV_PLAYER) {
                            PlayerEvent.OnSwitchToExoPlayer
                        } else {
                            PlayerEvent.OnSwitchToMpvPlayer
                        }
                    )
                },
                onBack = exitPlayerFromError,
                showRecoveryActions = uiState.showErrorRecoveryActions,
                onRetry = { viewModel.onEvent(PlayerEvent.OnRetry) },
                onTryNextSource = { viewModel.onEvent(PlayerEvent.OnErrorTryNextSource) },
                onAllSources = { viewModel.onEvent(PlayerEvent.OnErrorShowAllSources) }
            )
        }

        val endPromptEpisode = nextEpisodeForEndPrompt.takeIf { shouldConfirmNextEpisodeOnEnd }
        if (endPromptEpisode != null) {
            NextEpisodeEndPromptOverlay(
                nextEpisode = endPromptEpisode,
                onContinue = continueToNextEpisodeFromEndPrompt,
                onReturnToDetails = returnToDetailsFromEndPrompt
            )
        }

        // 1 = lifted above the controls, 0 = resting near the bottom edge. Read only in the
        // button's graphicsLayer so the lift neither relayouts nor recomposes this screen.
        val skipButtonLift = animateFloatAsState(
            targetValue = if (uiState.showControls) 1f else 0f,
            animationSpec = if (FetchTheme.fullMotion) {
                tween(durationMillis = FetchMotion.tokens.durations.fast)
            } else {
                snap()
            },
            label = "skipButtonLift"
        )

        // Skip Intro button (bottom-left, lifted when controls are visible)
        val skipIntroCanFocus = isSkipIntroCanFocus(
            subtitleOverlayVisible = uiState.showSubtitleOverlay,
        )
        SkipIntroButton(
            interval = if (uiState.showPauseOverlay || uiState.showLoadingOverlay || postPlayRecommendationState.isVisible) {
                null
            } else {
                uiState.activeSkipInterval
            },
            dismissed = uiState.skipIntervalDismissed,
            targetsPostCredits = uiState.activeSkipTargetsPostCredits,
            controlsVisible = uiState.showControls,
            // Autoplay next-episode card owns focus; subtitle menu must keep D-pad focus (#2874).
            suppressFocus = (uiState.postPlayMode is PostPlayMode.AutoPlay &&
                postPlayRecommendationState.recommendation == null) || !skipIntroCanFocus,
            canFocus = skipIntroCanFocus,
            onSkip = {
                if (uiState.showControls) {
                    runCatching { playPauseFocusRequester.requestFocus() }
                }
                viewModel.onEvent(PlayerEvent.OnSkipIntro)
            },
            onDismiss = { viewModel.onEvent(PlayerEvent.OnDismissSkipIntro) },
            onReport = { viewModel.onEvent(PlayerEvent.OnReportSkipMarker) },
            onVisibilityChanged = { skipButtonActuallyVisible = it },
            onFocused = { viewModel.scheduleHideControls() },
            focusRequester = skipIntroFocusRequester,
            downFocusRequester = if (uiState.showControls) progressBarFocusRequester else null,
            upFocusRequester = if (uiState.showSubtitleDelayOverlay || uiState.showSubtitleTimingDialog) {
                if (subtitleDelayFocusTarget == SubtitleDelayFocusTarget.RESET) {
                    subtitleDelayResetFocusRequester
                } else {
                    subtitleDelaySyncLineFocusRequester
                }
            } else {
                null
            },
            endFocusRequester = if (uiState.postPlayMode is PostPlayMode.AutoPlay) nextEpisodeFocusRequester else null,
            onHideControls = {
                if (uiState.showControls) viewModel.hideControls()
                else viewModel.onEvent(PlayerEvent.OnToggleControls)
            },
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = FetchTheme.spacing.xxl, bottom = SKIP_BUTTON_BOTTOM_PADDING)
                .zIndex(2.1f)
                // Must stay outside (before) the graphicsLayer: it reports the resting layout position.
                .reportSubtitleClearance(subtitleClearanceGapPx) { skipClearancePx = it }
                .graphicsLayer {
                    translationY = -skipButtonLift.value * SKIP_BUTTON_CONTROLS_LIFT.toPx()
                }
                .onFocusChanged { skipPillHasFocus = it.hasFocus }
        )
        PostPlayOverlay(
            mode = postPlayOverlayMode,
            controlsVisible = uiState.showControls,
            blurUnwatchedEpisodes = uiState.blurUnwatchedEpisodes,
            nextEpisodeFocusRequester = nextEpisodeFocusRequester,
            progressBarFocusRequester = if (uiState.showControls) progressBarFocusRequester else null,
            startFocusRequester = if (skipButtonActuallyVisible) skipIntroFocusRequester else null,
            onPlayNext = { viewModel.onEvent(PlayerEvent.OnPlayNextEpisode) },
            onContinueStillWatching = { viewModel.onEvent(PlayerEvent.OnStillWatchingContinue) },
            onDismissStillWatching = { viewModel.onEvent(PlayerEvent.OnDismissStillWatchingPrompt) },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 26.dp, bottom = SKIP_BUTTON_BOTTOM_PADDING)
                .zIndex(2.1f)
                // Before the graphicsLayer, as on the Skip pill: it reports the resting position.
                .reportSubtitleClearance(subtitleClearanceGapPx) { postPlayClearancePx = it }
                // Rides up with the controls on the Skip pill's animation instead of jumping (#776).
                .graphicsLayer {
                    translationY = -skipButtonLift.value * SKIP_BUTTON_CONTROLS_LIFT.toPx()
                }
                .onFocusChanged { nextEpisodeCardHasFocus = it.hasFocus },
        )

        val resumeChoice = uiState.resumeChoice
        if (resumeChoice != null && resumeChoicePromptShown) {
            ResumeChoicePromptCard(
                prompt = resumeChoice,
                focusRequester = resumeChoiceFocusRequester,
                hasFocus = resumeChoiceFocused,
                onChoose = { useThisDevice -> answerResumeChoice(useThisDevice) },
                onFocusChanged = { resumeChoiceFocused = it },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = FetchTheme.spacing.xxl, end = FetchTheme.spacing.xxl)
                    .zIndex(2.25f)
            )
        }

        val preferSuggestions = preferNextTimeSuggestions
        if (preferSuggestions != null && preferNextTimePromptShown) {
            PreferNextTimePrompt(
                suggestions = preferSuggestions,
                focusRequester = preferNextTimeFocusRequester,
                hasFocus = preferNextTimeFocused,
                onPrefer = { suggestion ->
                    viewModel.preferNextTime(suggestion)
                    dismissPreferNextTime()
                },
                onDismiss = dismissPreferNextTime,
                onFocusChanged = { preferNextTimeFocused = it },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = FetchTheme.spacing.xxl, end = FetchTheme.spacing.xxl)
                    .zIndex(2.2f)
            )
        }

        // Parental guide overlay (shows when video first starts playing)
        ParentalGuideOverlay(
            warnings = uiState.parentalWarnings,
            isVisible = uiState.showParentalGuide,
            onAnimationComplete = {
                viewModel.onEvent(PlayerEvent.OnParentalGuideHide)
            },
            modifier = Modifier.align(Alignment.TopStart)
        )

        LaunchedEffect(showPlaybackDetails, playbackDetailsPresses) {
            if (showPlaybackDetails) {
                delay(PLAYBACK_DETAILS_VISIBLE_MS)
                showPlaybackDetails = false
            }
        }
        // Anything that hides the bar (the controls, which carry the same spec line, an error,
        // loading, post-play) also closes it, so it does not reappear later or swallow a Back.
        LaunchedEffect(showPlaybackDetails, playbackDetailsVisible, uiState.showPauseOverlay) {
            if (showPlaybackDetails && (!playbackDetailsVisible || uiState.showPauseOverlay)) {
                showPlaybackDetails = false
            }
        }
        val detailsCachedLabel = stringResource(R.string.best_match_cached)
        val detailsSpecLine = remember(uiState.currentSourceSpecLabels, uiState.currentSourceIsCached, detailsCachedLabel) {
            playerSourceSpecLine(uiState.currentSourceSpecLabels, uiState.currentSourceIsCached, detailsCachedLabel)
        }
        PlaybackDetailsBar(
            visible = playbackDetailsVisible,
            specLine = detailsSpecLine,
            displayModeInfo = uiState.displayModeInfo,
            frameRateMatchingMode = uiState.frameRateMatchingMode,
            snapshot = viewModel::playbackDetailsSnapshot,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .zIndex(2.8f)
        )

        DisplayModeOverlay(
            info = uiState.displayModeInfo,
            isVisible = uiState.showDisplayModeInfo,
            onAnimationComplete = {
                viewModel.onEvent(PlayerEvent.OnHideDisplayModeInfo)
            },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .zIndex(2.2f)
        )

        val showClockOverlay = uiState.showControls &&
            uiState.osdClockEnabled &&
            uiState.error == null &&
            !uiState.showLoadingOverlay &&
            !uiState.showPauseOverlay &&
            uiState.activeOverlay == null &&
            !uiState.showDisplayModeInfo &&
            !postPlayRecommendationState.isVisible

        AnimatedVisibility(
            visible = showClockOverlay,
            enter = fadeIn(animationSpec = tween(FetchMotion.tokens.durations.quick)),
            exit = fadeOut(animationSpec = tween(FetchMotion.tokens.durations.quick)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 28.dp, top = FetchTheme.spacing.xl)
                .zIndex(2.15f)
        ) {
            PlayerClockOverlayHost(
                viewModel = viewModel,
                playbackSpeed = uiState.playbackSpeed
            )
        }

        zapLineup?.let { lineup ->
            LiveChannelBanner(
                lineup = lineup,
                state = zapState,
                onZap = zapTo,
                modifier = Modifier.align(Alignment.BottomStart)
            )
        }

        // Controls overlay
        AnimatedVisibility(
            visible = playerControlsVisible,
            enter = fadeIn(animationSpec = tween(FetchMotion.tokens.durations.fast)),
            exit = fadeOut(animationSpec = tween(FetchMotion.tokens.durations.fast))
        ) {
            val context = LocalContext.current
            PlayerControlsOverlay(
                uiState = uiState,
                viewModel = viewModel,
                onSubtitleClearanceChanged = { subtitleControlsClearancePx = it },
                playPauseFocusRequester = playPauseFocusRequester,
                progressBarFocusRequester = progressBarFocusRequester,
                streamInfoFocusRequester = streamInfoFocusRequester,
                panelButtonFocus = panelButtonFocus,
                upNextFocusRequester = upNextQueueFocusRequester,
                progressBarUpFocusRequester = when {
                    skipButtonActuallyVisible -> skipIntroFocusRequester
                    uiState.postPlayMode is PostPlayMode.AutoPlay -> nextEpisodeFocusRequester
                    uiState.postPlayMode == null &&
                        upcomingQueueItems(uiState.queueItems, uiState.currentVideoId).isNotEmpty() ->
                        upNextQueueFocusRequester
                    else -> null
                },
                onPlayPause = { viewModel.onEvent(PlayerEvent.OnPlayPause) },
                onPlayNextEpisode = { viewModel.onEvent(PlayerEvent.OnPlayNextEpisode) },
                onSeekBy = { viewModel.onEvent(PlayerEvent.OnSeekBy(it)) },
                onGoLive = { viewModel.onEvent(PlayerEvent.OnGoLive) },
                onShowEpisodesPanel = {
                    panelReturnFocus = panelButtonFocus.episodes
                    viewModel.onEvent(PlayerEvent.OnShowEpisodesPanel)
                },
                onShowSourcesPanel = {
                    panelReturnFocus = panelButtonFocus.sources
                    viewModel.onEvent(PlayerEvent.OnShowSourcesPanel)
                },
                onShowChannelsPanel = if (zapLineup != null) {
                    {
                        panelReturnFocus = panelButtonFocus.channels
                        viewModel.onEvent(PlayerEvent.OnShowChannelsPanel)
                    }
                } else {
                    null
                },
                onShowQueuePanel = {
                    panelReturnFocus = panelButtonFocus.queue
                    viewModel.onEvent(PlayerEvent.OnShowQueuePanel)
                },
                onPlayQueueItem = { viewModel.onEvent(PlayerEvent.OnPlayQueueItem(it)) },
                onShowAudioDialog = {
                    panelReturnFocus = panelButtonFocus.audio
                    viewModel.onEvent(PlayerEvent.OnShowAudioOverlay)
                },
                onShowSubtitleDialog = {
                    panelReturnFocus = panelButtonFocus.subtitles
                    viewModel.onEvent(PlayerEvent.OnShowSubtitleOverlay)
                },
                onShowSpeedDialog = { viewModel.onEvent(PlayerEvent.OnShowSpeedDialog) },
                onOpenAspectList = { viewModel.onEvent(PlayerEvent.OnShowAspectDialog) },
                onSwitchPlayerEngine = { viewModel.onEvent(PlayerEvent.OnSwitchInternalPlayerEngine) },
                onMarkSkipSegment = { viewModel.onEvent(PlayerEvent.OnMarkSkipSegment) },
                onOpenSleepTimerList = { viewModel.onEvent(PlayerEvent.OnShowSleepTimerDialog) },
                onToggleMoreActions = {
                    if (uiState.showMoreDialog) {
                        viewModel.onEvent(PlayerEvent.OnDismissMoreDialog)
                    } else {
                        viewModel.onEvent(PlayerEvent.OnShowMoreDialog)
                    }
                },
                onOpenInExternalPlayer = {
                    if (!externalHandoffInProgress) {
                        externalHandoffInProgress = true
                        val timeline = viewModel.playbackTimeline.value
                        val completed = !timeline.isLive &&
                            viewModel.isPlaybackFinishedAt(timeline.currentPosition, timeline.duration)
                        viewModel.launchInExternalPlayer(context, timeline.currentPosition) { launched ->
                            externalHandoffInProgress = false
                            if (launched && !exitDispatched) {
                                exitDispatched = true
                                val (focusSeason, focusEpisode) = uiState.returnFocusSeasonEpisode(completed)
                                currentOnBackPress(
                                    uiState.currentVideoId,
                                    focusSeason,
                                    focusEpisode,
                                    autoPlayEnabledForBack,
                                    completed
                                )
                            }
                        }
                    }
                }.takeUnless { uiState.isServerStream },
                onShowStreamInfo = {
                    restoreStreamInfoFocus = true
                    viewModel.onEvent(PlayerEvent.OnShowStreamInfo)
                },
                onResetHideTimer = {
                    viewModel.scheduleHideControls()
                    viewModel.onUserInteraction()
                },
                onHideControls = { viewModel.hideControls() }
            )
        }

        // Aspect ratio indicator (floating pill)
        AnimatedVisibility(
            visible = uiState.showAspectRatioIndicator,
            enter = fadeIn(animationSpec = tween(FetchMotion.tokens.durations.fast)),
            exit = fadeOut(animationSpec = tween(FetchMotion.tokens.durations.fast)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 80.dp)
        ) {
            AspectRatioIndicator(text = uiState.aspectRatioIndicatorText)
        }

        AnimatedVisibility(
            visible = uiState.showStreamSourceIndicator,
            enter = fadeIn(animationSpec = tween(FetchMotion.tokens.durations.fast)),
            exit = fadeOut(animationSpec = tween(FetchMotion.tokens.durations.fast)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 128.dp)
        ) {
            StreamSourceIndicator(text = uiState.streamSourceIndicatorText)
        }

        AnimatedVisibility(
            visible = uiState.showPlayerEngineSwitchInfo && uiState.error == null,
            enter = fadeIn(animationSpec = tween(FetchMotion.tokens.durations.fast)),
            exit = fadeOut(animationSpec = tween(FetchMotion.tokens.durations.fast)),
            modifier = Modifier
                .align(Alignment.Center)
                .zIndex(2.35f)
        ) {
            PlayerEngineSwitchIndicator(
                // A recovery note says what was fixed; no engine was switched, so no headline.
                title = if (uiState.playerEngineSwitchInfoIsNote) null else stringResource(R.string.player_engine_switching_title),
                message = uiState.playerEngineSwitchInfoText
            )
        }

        // Subtitle delay overlay (slider, Reset, Sync by line), shown on its own while the
        // controls are hidden.
        AnimatedVisibility(
            visible = uiState.showSubtitleDelayOverlay &&
                !uiState.showControls &&
                uiState.error == null &&
                !uiState.showLoadingOverlay &&
                !uiState.showPauseOverlay,
            enter = fadeIn(animationSpec = tween(FetchMotion.tokens.durations.quick)),
            exit = fadeOut(animationSpec = tween(FetchMotion.tokens.durations.quick)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 44.dp)
                .zIndex(2.3f)
        ) {
            SubtitleDelayOverlay(
                subtitleDelayMs = uiState.subtitleDelayMs,
                isResetButtonFocused = subtitleDelayFocusTarget == SubtitleDelayFocusTarget.RESET,
                isSyncLineButtonFocused = subtitleDelayFocusTarget == SubtitleDelayFocusTarget.SYNC_LINE,
                isSliderFocused = subtitleDelayFocusTarget == SubtitleDelayFocusTarget.SLIDER,
                resetFocusRequester = subtitleDelayResetFocusRequester,
                syncLineFocusRequester = subtitleDelaySyncLineFocusRequester,
                onResetFocused = { subtitleDelayFocusTarget = SubtitleDelayFocusTarget.RESET },
                onSyncLineFocused = { subtitleDelayFocusTarget = SubtitleDelayFocusTarget.SYNC_LINE },
                onResetDelay = {
                    viewModel.onEvent(PlayerEvent.OnResetSubtitleDelay())
                    subtitleDelayFocusTarget = SubtitleDelayFocusTarget.SLIDER
                },
                onOpenSyncByLine = {
                    subtitleDelayFocusTarget = SubtitleDelayFocusTarget.SLIDER
                    // Card onClick already runs on confirm KEY_UP — no trailing release
                    // to swallow. KEY_DOWN open (SYNC_LINE branch above) sets the flag.
                    viewModel.onEvent(PlayerEvent.OnShowSubtitleTimingDialog)
                }
            )
        }

        AnimatedVisibility(
            visible = seekOverlayVisible,
            enter = fadeIn(animationSpec = tween(FetchMotion.tokens.durations.quick)),
            exit = fadeOut(animationSpec = tween(FetchMotion.tokens.durations.quick)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .reportSubtitleClearance(subtitleClearanceGapPx) { seekClearancePx = it }
        ) {
            SeekOverlayHost(
                viewModel = viewModel,
                skipSegments = uiState.skipSegments,
                chapters = uiState.chapters
            )
        }

        // Episodes/streams side panel
        PlayerSidePanel(visible = uiState.showEpisodesPanel && uiState.error == null, width = PlayerPanelWidth.List) {
                EpisodesSidePanel(
                    uiState = uiState,
                    episodesFocusRequester = episodesFocusRequester,
                    onClose = { viewModel.onEvent(PlayerEvent.OnDismissEpisodesPanel) },
                    onBackToEpisodes = { viewModel.onEvent(PlayerEvent.OnBackFromEpisodeStreams) },
                    onReloadEpisodeStreams = { viewModel.onEvent(PlayerEvent.OnReloadEpisodeStreams) },
                    onSeasonSelected = { viewModel.onEvent(PlayerEvent.OnEpisodeSeasonSelected(it)) },
                    onAddonFilterSelected = { viewModel.onEvent(PlayerEvent.OnEpisodeAddonFilterSelected(it)) },
                    onEpisodeSelected = { viewModel.onEvent(PlayerEvent.OnEpisodeSelected(it)) },
                    onStreamSelected = { viewModel.onEvent(PlayerEvent.OnEpisodeStreamSelected(it)) }
                )
        }

        // Sources panel
        PlayerSidePanel(visible = uiState.showSourcesPanel && uiState.error == null, width = PlayerPanelWidth.List) {
                StreamSourcesSidePanel(
                    uiState = uiState,
                    onClose = {
                        if (uiState.currentStreamUrl.isNullOrBlank()) {
                            exitPlayer()
                        } else {
                            viewModel.onEvent(PlayerEvent.OnDismissSourcesPanel)
                        }
                    },
                    onReload = { viewModel.onEvent(PlayerEvent.OnReloadSourceStreams) },
                    onAddonFilterSelected = { viewModel.onEvent(PlayerEvent.OnSourceAddonFilterSelected(it)) },
                    onStreamSelected = { viewModel.onEvent(PlayerEvent.OnSourceStreamSelected(it)) },
                    onExpandStreams = { viewModel.controller.expandSourceFilteredStreamsIfNeeded() }
                )
        }

        // Channels panel (#1684)
        PlayerSidePanel(
            visible = zapLineup != null && uiState.showChannelsPanel && uiState.error == null,
            width = PlayerPanelWidth.List
        ) {
            zapLineup?.let { lineup ->
                val panel by liveTvViewModel.panel.collectAsStateWithLifecycle()
                val favourites by liveTvViewModel.favourites.collectAsStateWithLifecycle()
                LaunchedEffect(Unit) { lineup.current?.let(liveTvViewModel::onPanelOpened) }
                LiveChannelsSidePanel(
                    lineup = lineup,
                    panel = panel,
                    favourites = favourites,
                    actions = LiveChannelsPanelActions(
                        onTune = { channel ->
                            viewModel.onEvent(PlayerEvent.OnDismissChannelsPanel)
                            if (channel.key != lineup.currentKey) {
                                liveTvViewModel.onTuneFromPanel(channel)
                                zapTo(channel)
                            }
                        },
                        onToggleFavourite = liveTvViewModel::toggleFavourite,
                        onFavouritesOnly = { liveTvViewModel.setFavouritesOnly(it) },
                        onSelectGroup = liveTvViewModel::selectGroup,
                        onToggleRecording = liveTvViewModel::toggleRecording,
                        onShown = liveTvViewModel::onShown,
                        onClose = { viewModel.onEvent(PlayerEvent.OnDismissChannelsPanel) }
                    )
                )
            }
        }

        // Queue panel
        PlayerSidePanel(visible = uiState.showQueuePanel && uiState.error == null, width = PlayerPanelWidth.List) {
            QueueSidePanel(
                items = uiState.queueItems,
                currentVideoId = uiState.currentVideoId,
                onPlay = { viewModel.onEvent(PlayerEvent.OnPlayQueueItem(it)) },
                onMove = { item, up -> viewModel.onEvent(PlayerEvent.OnMoveQueueItem(item.videoId, up)) },
                onRemove = { viewModel.onEvent(PlayerEvent.OnRemoveQueueItem(it.videoId)) },
                onRestore = { item, index -> viewModel.onEvent(PlayerEvent.OnRestoreQueueItem(item, index)) },
                onClose = { viewModel.onEvent(PlayerEvent.OnDismissQueuePanel) }
            )
        }

        QuickTracksSheet(
            visible = uiState.showQuickTracks,
            audioTracks = uiState.serverAudioTracks.ifEmpty { uiState.audioTracks },
            selectedAudioIndex = uiState.serverAudioTracks.firstOrNull { it.isSelected }?.index ?: uiState.selectedAudioTrackIndex,
            subtitleTracks = uiState.serverSubtitleTracks.ifEmpty { uiState.subtitleTracks },
            selectedSubtitleIndex = uiState.serverSubtitleTracks.firstOrNull { it.isSelected }?.index
                ?: uiState.selectedSubtitleTrackIndex,
            selectedAddonSubtitle = uiState.selectedAddonSubtitle,
            onAudioSelected = { viewModel.onEvent(PlayerEvent.OnSelectAudioTrack(it)) },
            onSubtitleSelected = { viewModel.onEvent(PlayerEvent.OnSelectSubtitleTrack(it)) },
            onSubtitlesOff = { viewModel.onEvent(PlayerEvent.OnDisableSubtitles) },
            onMoreSubtitles = { viewModel.onEvent(PlayerEvent.OnShowSubtitleOverlay) },
            onDismiss = { viewModel.onEvent(PlayerEvent.OnDismissTransientOverlay) },
            modifier = Modifier
                .fillMaxSize()
                .zIndex(2.6f)
        )

        // Audio track dialog
        AudioSelectionOverlay(
            visible = uiState.showAudioOverlay,
            tracks = uiState.serverAudioTracks.ifEmpty { uiState.audioTracks },
            selectedIndex = uiState.serverAudioTracks.firstOrNull { it.isSelected }?.index ?: uiState.selectedAudioTrackIndex,
            audioDelayMs = uiState.audioDelayMs,
            audioAmplificationDb = uiState.audioAmplificationDb,
            isAmplificationAvailable = uiState.isAudioAmplificationAvailable,
            persistAmplification = uiState.persistAudioAmplification,
            centerMixLevelDb = uiState.centerMixLevelDb,
            isCenterMixAvailable = uiState.isCenterMixAvailable,
            onTrackSelected = { viewModel.onEvent(PlayerEvent.OnSelectAudioTrack(it)) },
            onAudioDelayChange = { viewModel.onEvent(PlayerEvent.OnSetAudioDelayMs(it)) },
            onAmplificationChange = { viewModel.onEvent(PlayerEvent.OnSetAudioAmplificationDb(it)) },
            onPersistAmplificationChange = {
                viewModel.onEvent(PlayerEvent.OnSetPersistAudioAmplification(it))
            },
            onCenterMixLevelChange = {
                viewModel.onEvent(PlayerEvent.OnSetCenterMixLevelDb(it))
            },
            nightModeEnabled = uiState.nightModeEnabled,
            onNightModeChange = { viewModel.onEvent(PlayerEvent.OnSetNightMode(it)) },
            onDismiss = { viewModel.onEvent(PlayerEvent.OnDismissTransientOverlay) },
            modifier = Modifier
                .fillMaxSize()
                .zIndex(2.6f)
        )

        SubtitleSelectionOverlay(
            visible = uiState.showSubtitleOverlay,
            internalTracks = uiState.serverSubtitleTracks.ifEmpty { uiState.subtitleTracks },
            selectedInternalIndex = if (uiState.serverSubtitleTracks.isEmpty()) {
                uiState.selectedSubtitleTrackIndex
            } else {
                uiState.serverSubtitleTracks.firstOrNull { it.isSelected }?.index ?: -1
            },
            addonSubtitles = uiState.addonSubtitles,
            selectedAddonSubtitle = uiState.selectedAddonSubtitle,
            subtitleStyle = uiState.editableSubtitleStyle,
            isEditingHdrStyle = uiState.isEditingHdrSubtitleStyle,
            subtitleDelayMs = uiState.subtitleDelayMs,
            installedSubtitleAddonOrder = uiState.installedSubtitleAddonOrder,
            isLoadingAddons = uiState.isLoadingAddonSubtitles,
            addonSubtitlesFailed = uiState.addonSubtitlesFailed,
            onRetryAddonSubtitles = { viewModel.onEvent(PlayerEvent.OnRetryAddonSubtitles) },
            loadingAddonSubtitleUrl = uiState.loadingAddonSubtitleUrl,
            useLibass = uiState.useLibass,
            isUsingMpv = uiState.internalPlayerEngine == InternalPlayerEngine.MPV_PLAYER,
            assAddonSubtitleUrls = uiState.assAddonSubtitleUrls,
            onInternalTrackSelected = { viewModel.onEvent(PlayerEvent.OnSelectSubtitleTrack(it)) },
            onAddonSubtitleSelected = { viewModel.onEvent(PlayerEvent.OnSelectAddonSubtitle(it)) },
            onDisableSubtitles = { viewModel.onEvent(PlayerEvent.OnDisableSubtitles) },
            onEvent = { viewModel.onEvent(it) },
            onDismiss = { viewModel.onEvent(PlayerEvent.OnDismissTransientOverlay) },
            modifier = Modifier
                .fillMaxSize()
                .zIndex(2.6f)
        )

        PlayerOverlayScaffold(
            visible = uiState.showSubtitleTimingDialog &&
                uiState.error == null &&
                !uiState.showLoadingOverlay &&
                !uiState.showPauseOverlay,
            onDismiss = { viewModel.onEvent(PlayerEvent.OnDismissSubtitleTimingDialog) },
            modifier = Modifier
                .fillMaxSize()
                .zIndex(2.35f),
            captureKeys = false,
            contentPadding = PaddingValues(top = 44.dp)
        ) {
            SubtitleTimingDialogHost(
                viewModel = viewModel,
                modifier = Modifier.align(Alignment.TopCenter),
                subtitleDelayMs = uiState.subtitleDelayMs,
                selectedAddonSubtitle = uiState.selectedAddonSubtitle,
                cues = uiState.subtitleAutoSyncCues,
                capturedVideoMs = uiState.subtitleAutoSyncCapturedVideoMs,
                statusMessage = uiState.subtitleAutoSyncStatus,
                errorMessage = uiState.subtitleAutoSyncError,
                isLoadingCues = uiState.subtitleAutoSyncLoading,
                onCaptureNow = { viewModel.onEvent(PlayerEvent.OnCaptureSubtitleAutoSyncTime) },
                onCueSelected = { cue ->
                    viewModel.onEvent(PlayerEvent.OnApplySubtitleAutoSyncCue(cue.startTimeMs))
                },
                onClose = { viewModel.onEvent(PlayerEvent.OnDismissSubtitleTimingDialog) }
            )
        }

        if (uiState.showSpeedDialog) {
            SpeedSelectionDialog(
                currentSpeed = uiState.playbackSpeed,
                onSpeedSelected = { viewModel.onEvent(PlayerEvent.OnSetPlaybackSpeed(it)) },
                onDismiss = { viewModel.onEvent(PlayerEvent.OnDismissTransientOverlay) }
            )
        }

        when (uiState.choiceDialog) {
            PlayerChoiceDialog.SLEEP_TIMER -> SleepTimerChoiceDialog(
                isMovie = uiState.contentType == "movie",
                running = uiState.sleepTimer,
                viewModel = viewModel
            )
            PlayerChoiceDialog.ASPECT -> AspectChoiceDialog(
                current = uiState.aspectMode,
                onSelected = { viewModel.onEvent(PlayerEvent.OnSelectAspectMode(it)) },
                onDismiss = { viewModel.onEvent(PlayerEvent.OnDismissChoiceDialog) }
            )
            PlayerChoiceDialog.VIDEO_QUALITY -> VideoQualityChoiceDialog(
                options = uiState.videoQualityOptions,
                current = uiState.videoQualityChoice,
                onSelected = { viewModel.onEvent(PlayerEvent.OnSelectVideoQuality(it)) },
                onDismiss = { viewModel.onEvent(PlayerEvent.OnDismissChoiceDialog) }
            )
            null -> Unit
        }
    }
}

@Composable
private fun MpvPlayerSurface(
    viewModel: PlayerViewModel,
    isPlaying: Boolean,
    isBuffering: Boolean,
    aspectMode: AspectMode,
    subtitleStyle: SubtitleStyleSettings,
    subtitleLiftPx: Float,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val latestAspectMode by rememberUpdatedState(aspectMode)
    val mpvView = remember(context) {
        FetchMpvSurfaceView(context).apply {
            isFocusable = false
            isFocusableInTouchMode = false
        }
    }

    AndroidView(
        factory = { mpvView },
        modifier = modifier.focusProperties { canFocus = false }
    )

    DisposableEffect(viewModel, mpvView) {
        viewModel.attachMpvView(mpvView)
        onDispose {
            viewModel.attachMpvView(null)
        }
    }

    DisposableEffect(mpvView) {
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            mpvView.applyAspectMode(latestAspectMode)
        }
        mpvView.addOnLayoutChangeListener(listener)
        onDispose {
            mpvView.removeOnLayoutChangeListener(listener)
        }
    }

    LaunchedEffect(mpvView, isPlaying, isBuffering) {
        val shouldKeepScreenOn = isPlaying || isBuffering
        if (mpvView.keepScreenOn != shouldKeepScreenOn) {
            mpvView.keepScreenOn = shouldKeepScreenOn
        }
    }

    LaunchedEffect(mpvView, aspectMode) {
        mpvView.applyAspectMode(aspectMode)
    }

    LaunchedEffect(mpvView, subtitleStyle, subtitleLiftPx) {
        val height = mpvView.height
        mpvView.subtitleLiftFraction = if (subtitleLiftPx > 0f && height > 0) {
            (subtitleLiftPx / height).toDouble()
        } else {
            0.0
        }
        mpvView.applySubtitleStyle(subtitleStyle)
    }

    // mpv maps the system caption style itself (#936), so it re-reads it on the same changes.
    val latestMpvSubtitleStyle by rememberUpdatedState(subtitleStyle)
    SystemCaptionStyleWatcher {
        mpvView.post { mpvView.applySubtitleStyle(latestMpvSubtitleStyle) }
    }
}

@Composable
private fun ExoPlayerSurface(
    player: ExoPlayer,
    controller: PlayerRuntimeController,
    isPlaying: Boolean,
    isBuffering: Boolean,
    aspectMode: AspectMode,
    tunnelingEnabled: Boolean,
    tunneledSurfaceFill: Boolean,
    useLibass: Boolean,
    libassRenderType: LibassRenderType,
    subtitleStyle: SubtitleStyleSettings,
    subtitleLiftPx: Float,
    modifier: Modifier = Modifier,
    onBindSubtitleView: (androidx.media3.ui.SubtitleView?) -> Unit = {},
) {
    val context = LocalContext.current
    val latestAspectMode by rememberUpdatedState(aspectMode)
    val latestTunnelingEnabled by rememberUpdatedState(tunnelingEnabled)
    val latestTunneledSurfaceFill by rememberUpdatedState(tunneledSurfaceFill)
    val latestBindSubtitleView by rememberUpdatedState(onBindSubtitleView)
    val latestSubtitleStyle by rememberUpdatedState(subtitleStyle)
    val latestSubtitleLiftPx by rememberUpdatedState(subtitleLiftPx)
    val playerView = remember(context, player) {
        PlayerView(context).apply {
            useController = false
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            keepScreenOn = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
            setEnableComposeSurfaceSyncWorkaround(false)
            this.player = player
        }
    }

    AndroidView(
        factory = { playerView },
        modifier = modifier.focusProperties { canFocus = false },
        update = {
            it.syncLibassOverlay(
                player = player,
                enabled = useLibass,
                renderType = libassRenderType
            )
            latestBindSubtitleView(it.subtitleView)
        }
    )

    DisposableEffect(playerView, player) {
        if (playerView.player !== player) {
            playerView.player = player
        }
        latestBindSubtitleView(playerView.subtitleView)
        onDispose {
            latestBindSubtitleView(null)
            if (playerView.player === player) {
                playerView.player = null
            }
        }
    }

    DisposableEffect(playerView) {
        controller.exoPlayerView = playerView
        onDispose {
            if (controller.exoPlayerView === playerView) {
                controller.exoPlayerView = null
            }
        }
    }

    DisposableEffect(player, playerView) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                controller.videoAspectRatio = if (videoSize.width > 0 && videoSize.height > 0) {
                    videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio / videoSize.height.toFloat()
                } else {
                    0f
                }
                playerView.post {
                    playerView.syncExoSurfaceLayout(
                        tunnelingEnabled = latestTunnelingEnabled,
                        tunneledSurfaceFill = latestTunneledSurfaceFill,
                        aspectMode = latestAspectMode
                    )
                }
            }

            override fun onRenderedFirstFrame() {
                playerView.post {
                    playerView.syncExoSurfaceLayout(
                        tunnelingEnabled = latestTunnelingEnabled,
                        tunneledSurfaceFill = latestTunneledSurfaceFill,
                        aspectMode = latestAspectMode
                    )
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                // Re-apply subtitle style when tracks change so style is applied
                // even when subtitles are enabled after initial player setup.
                playerView.post {
                    playerView.applySubtitleStyleIfNeeded(latestSubtitleStyle, latestSubtitleLiftPx, controller.assSubtitleUrlsByContent, force = true)
                }
            }
        }
        player.addListener(listener)
        playerView.post {
            playerView.syncExoSurfaceLayout(
                tunnelingEnabled = latestTunnelingEnabled,
                tunneledSurfaceFill = latestTunneledSurfaceFill,
                aspectMode = latestAspectMode
            )
        }
        onDispose {
            player.removeListener(listener)
        }
    }

    DisposableEffect(playerView) {
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            playerView.post {
                playerView.syncExoSurfaceLayout(
                    tunnelingEnabled = latestTunnelingEnabled,
                    tunneledSurfaceFill = latestTunneledSurfaceFill,
                    aspectMode = latestAspectMode
                )
            }
        }
        val removeListener = addExoAspectLayoutChangeListener(playerView, listener)
        onDispose {
            removeListener()
        }
    }

    LaunchedEffect(playerView, isPlaying, isBuffering) {
        val shouldKeepScreenOn = isPlaying || isBuffering
        if (playerView.keepScreenOn != shouldKeepScreenOn) {
            playerView.keepScreenOn = shouldKeepScreenOn
        }
    }

    LaunchedEffect(playerView, aspectMode, tunnelingEnabled, tunneledSurfaceFill) {
        playerView.syncExoSurfaceLayout(
            tunnelingEnabled = tunnelingEnabled,
            tunneledSurfaceFill = tunneledSurfaceFill,
            aspectMode = aspectMode
        )
    }

    LaunchedEffect(playerView, player, useLibass, libassRenderType) {
        playerView.syncLibassOverlay(
            player = player,
            enabled = useLibass,
            renderType = libassRenderType
        )
    }

    LaunchedEffect(playerView, subtitleStyle, subtitleLiftPx) {
        playerView.applySubtitleStyleIfNeeded(subtitleStyle, subtitleLiftPx, controller.assSubtitleUrlsByContent)
    }

    // A change in the system caption settings (on/off, style, size), live or while the app was in
    // the background, re-applies the style, which otherwise only follows the app's own settings.
    SystemCaptionStyleWatcher {
        playerView.post {
            playerView.applySubtitleStyleIfNeeded(latestSubtitleStyle, latestSubtitleLiftPx, controller.assSubtitleUrlsByContent, force = true)
        }
    }
}

private fun PlayerView.applyExoAspectMode(mode: AspectMode) {
    setTag(R.id.player_view_aspect_mode_tag, mode)
    applyExoAspectMode(this, mode)
}

private fun PlayerView.syncExoSurfaceLayout(
    tunnelingEnabled: Boolean,
    tunneledSurfaceFill: Boolean,
    aspectMode: AspectMode
) {
    val targetResizeMode = PlayerDisplayModeUtils.exoSurfaceResizeMode(
        tunnelingEnabled = tunnelingEnabled,
        tunneledSurfaceFill = tunneledSurfaceFill
    )
    if (resizeMode != targetResizeMode) {
        resizeMode = targetResizeMode
    }
    applyExoAspectMode(aspectModeAppliedToExoSurface(tunnelingEnabled, aspectMode))
}

private data class SubtitleAppliedConfig(
    val style: SubtitleStyleSettings,
    val isAss: Boolean,
    val liftPx: Float
)

private val SUBTITLE_CONTROLS_LIFT = 130.dp
/** Where the Skip Intro button rests while the controls are hidden. */
private val SKIP_BUTTON_BOTTOM_PADDING = 30.dp
/** Extra lift while controls are visible: 174.dp in total clears the scrubber, transport and panel rows. */
private val SKIP_BUTTON_CONTROLS_LIFT = 144.dp

/** The clear-logo in the controls' top bar: about two lines of the title text it replaces. */
private val TOP_BAR_LOGO_HEIGHT = 56.dp
private val TOP_BAR_LOGO_MAX_WIDTH = 360.dp

/** Width of the docked player while the post-play recommendation shows. */
private const val POST_PLAY_PLAYER_WIDTH_FRACTION = 0.32f
private val POST_PLAY_PLAYER_CORNER_RADIUS = 12.dp
private val POST_PLAY_PLAYER_BORDER_WIDTH = 1.dp
private const val POST_PLAY_PLAYER_BORDER_ALPHA = 0.2f
private val SUBTITLE_CONTROLS_GAP = 8.dp

/** Frames to keep retrying focus while freshly shown controls attach (about 67 ms at 60 Hz). */
private const val CONTROLS_FOCUS_MAX_FRAMES = 4

/**
 * Runs [request] on each of the next [CONTROLS_FOCUS_MAX_FRAMES] frames until it returns true.
 * The controls' content is composed in the same pass that shows it, so the target is normally
 * ready after one frame, while the fade-in is still running.
 */
private suspend fun requestFocusWithinFrames(request: () -> Boolean): Boolean {
    repeat(CONTROLS_FOCUS_MAX_FRAMES) {
        withFrameNanos { }
        if (runSuspendCatching(request).getOrDefault(false)) return true
    }
    return false
}

private fun Modifier.reportSubtitleClearance(gapPx: Float, onClearance: (Float) -> Unit): Modifier =
    onGloballyPositioned { coordinates ->
        val rootHeight = coordinates.findRootCoordinates().size.height
        if (rootHeight > 0 && coordinates.size.height > 0) {
            onClearance((rootHeight - coordinates.boundsInRoot().top + gapPx).coerceAtLeast(0f))
        }
    }

private fun PlayerView.isAssOrSsaSubtitleSelected(assUrlsByContent: Set<String>): Boolean {
    val selectedCodecs = mutableListOf<String?>()
    player?.currentTracks?.groups?.forEach { group ->
        if (group.type != androidx.media3.common.C.TRACK_TYPE_TEXT) return@forEach
        for (index in 0 until group.length) {
            if (!group.isTrackSelected(index)) continue
            val format = group.getTrackFormat(index)
            selectedCodecs += format.sampleMimeType
            selectedCodecs += format.codecs
        }
    }
    // A sidecar addon subtitle is drawn outside the player's tracks; its key is its URL.
    val sidecarKey = subtitleView?.getTag(R.id.player_view_sidecar_generation_tag) as? String
    return PlayerSubtitleUtils.isSelectedSubtitleAss(selectedCodecs, sidecarKey, assUrlsByContent)
}

/**
 * Whether subtitles take the system caption style (#453): the user chose it, captions are on in
 * the system settings and no HDR override applies. Otherwise the app's own style applies.
 */
internal fun systemCaptionStyleApplies(context: android.content.Context, style: SubtitleStyleSettings): Boolean {
    // On HDR video the HDR override's dimmed colours win: the system style would be full brightness.
    if (!style.useSystemCaptionStyle || style.hdrOverrideApplied) return false
    val captioning = context.getSystemService(android.content.Context.CAPTIONING_SERVICE)
        as? android.view.accessibility.CaptioningManager
    return captioning?.isEnabled == true
}

private fun PlayerView.applySubtitleStyleIfNeeded(
    subtitleStyle: SubtitleStyleSettings,
    liftPx: Float,
    assUrlsByContent: Set<String>,
    force: Boolean = false
) {
    val isAss = isAssOrSsaSubtitleSelected(assUrlsByContent)
    val config = SubtitleAppliedConfig(subtitleStyle, isAss, liftPx)
    if (!force && getTag(R.id.player_view_subtitle_style_tag) == config) {
        return
    }
    val subView = subtitleView
    if (subView == null) {
        // SubtitleView not yet available (no track selected yet). Don't set the
        // tag so that when subtitles become active the style is re-applied.
        return
    }
    setTag(R.id.player_view_subtitle_style_tag, config)
    // The system caption style (Accessibility › Captions) when the user chose to follow it and
    // captions are on there (#453). Position below stays the app's.
    val useSystemStyle = systemCaptionStyleApplies(context, subtitleStyle)
    subView.applyFetchSubtitleStyle(subtitleStyle, useSystemStyle, isAss, liftPx)
}

private fun PlayerView.syncLibassOverlay(
    player: ExoPlayer,
    enabled: Boolean,
    renderType: LibassRenderType
) {
    val containerId = if (renderType == LibassRenderType.OVERLAY_OPEN_GL) {
        R.id.libass_overlay_container_gl
    } else {
        R.id.libass_overlay_container
    }
    val overlayContainer = findViewById<android.widget.FrameLayout>(containerId) ?: return
    val needsOverlay = enabled && renderType.usesOverlaySubtitleView()
    val boundPlayer = getTag(R.id.libass_overlay_bound_player) as? ExoPlayer
    val hasOverlayChild = overlayContainer.hasAssOverlayChild()

    if (!needsOverlay) {
        if (hasOverlayChild) {
            overlayContainer.removeAssOverlayChildren()
        }
        if (boundPlayer != null) {
            setTag(R.id.libass_overlay_bound_player, null)
        }
        return
    }

    val assHandler = player.getAssHandlerCompat() ?: return
    if (renderType == LibassRenderType.OVERLAY_OPEN_GL) {
        matchOverlayToVideoFrame(overlayContainer)
    }
    if (boundPlayer === player && hasOverlayChild) {
        return
    }

    overlayContainer.removeAssOverlayChildren()
    val assSubtitleView = AssSubtitleView(overlayContainer.context, assHandler)
    overlayContainer.addView(
        assSubtitleView,
        android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    )
    setTag(R.id.libass_overlay_bound_player, player)
}

/**
 * Keeps the OpenGL overlay on the video frame. libass lays the script out in the video surface's
 * size but the GL view draws from its own top-left corner, so a full-screen overlay put 4:3
 * subtitles left of center and letterboxed ones too high (NuvioTV#3933).
 */
private fun PlayerView.matchOverlayToVideoFrame(overlayContainer: android.widget.FrameLayout) {
    if (overlayContainer.getTag(R.id.libass_overlay_frame_listener) != null) return
    val contentFrame = findViewById<View>(androidx.media3.ui.R.id.exo_content_frame) ?: return
    val mirrorFrame = {
        val params = overlayContainer.layoutParams as? android.widget.FrameLayout.LayoutParams
        val width = contentFrame.width
        val height = contentFrame.height
        if (params != null && width > 0 && height > 0 &&
            (params.width != width || params.height != height || params.gravity != android.view.Gravity.CENTER)
        ) {
            params.width = width
            params.height = height
            params.gravity = android.view.Gravity.CENTER
            overlayContainer.layoutParams = params
        }
    }
    val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        // Re-laying out the overlay from inside this pass would be ignored until the next one.
        overlayContainer.post(mirrorFrame)
    }
    contentFrame.addOnLayoutChangeListener(listener)
    overlayContainer.setTag(R.id.libass_overlay_frame_listener, listener)
    mirrorFrame()
}

private fun LibassRenderType.usesOverlaySubtitleView(): Boolean {
    return this == LibassRenderType.OVERLAY_CANVAS || this == LibassRenderType.OVERLAY_OPEN_GL
}

private fun android.widget.FrameLayout.hasAssOverlayChild(): Boolean {
    for (index in 0 until childCount) {
        if (getChildAt(index) is AssSubtitleView) {
            return true
        }
    }
    return false
}

private fun android.widget.FrameLayout.removeAssOverlayChildren() {
    for (index in childCount - 1 downTo 0) {
        if (getChildAt(index) is AssSubtitleView) {
            removeViewAt(index)
        }
    }
}

/**
 * Remove ASS overlay views when hiding so the libass render thread stops.
 * [syncLibassOverlay] re-creates them on the next Compose update cycle.
 */
private fun PlayerView.setAssOverlayVisibility(visibility: Int) {
    if (visibility == View.GONE) {
        for (containerId in intArrayOf(R.id.libass_overlay_container, R.id.libass_overlay_container_gl)) {
            val container = findViewById<android.widget.FrameLayout>(containerId) ?: continue
            container.removeAssOverlayChildren()
        }
        setTag(R.id.libass_overlay_bound_player, null)
    }
}

@Composable
internal fun PlayerControlsOverlay(
    uiState: PlayerUiState,
    viewModel: PlayerViewModel,
    playPauseFocusRequester: FocusRequester,
    progressBarFocusRequester: FocusRequester,
    streamInfoFocusRequester: FocusRequester,
    panelButtonFocus: PlayerPanelButtonFocus,
    upNextFocusRequester: FocusRequester,
    progressBarUpFocusRequester: FocusRequester? = null,
    onPlayPause: () -> Unit,
    onPlayNextEpisode: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onGoLive: () -> Unit = {},
    onShowEpisodesPanel: () -> Unit,
    onShowSourcesPanel: () -> Unit,
    /** Opens the guide's channels while one of them plays (#1684); null otherwise. */
    onShowChannelsPanel: (() -> Unit)? = null,
    onShowQueuePanel: () -> Unit,
    onPlayQueueItem: (com.fetch.tv.data.local.QueueItem) -> Unit,
    onShowAudioDialog: () -> Unit,
    onShowSubtitleDialog: () -> Unit,
    onShowSpeedDialog: () -> Unit,
    onOpenAspectList: () -> Unit,
    onSwitchPlayerEngine: () -> Unit,
    onToggleMoreActions: () -> Unit,
    onMarkSkipSegment: () -> Unit,
    onOpenSleepTimerList: () -> Unit,
    onOpenInExternalPlayer: (() -> Unit)?,
    onShowStreamInfo: () -> Unit,
    onResetHideTimer: () -> Unit,
    onHideControls: () -> Unit,
    onSubtitleClearanceChanged: (Float) -> Unit = {}
) {
    val density = LocalDensity.current
    val clearanceOffsetPx = with(density) { (FetchTheme.spacing.xl - SUBTITLE_CONTROLS_GAP).toPx() }
    val latestClearanceCallback by rememberUpdatedState(onSubtitleClearanceChanged)
    val customPlayPainter = rememberRawSvgPainter(R.raw.ic_player_play)
    val customPausePainter = rememberRawSvgPainter(R.raw.ic_player_pause)
    val customSubtitlePainter = rememberRawSvgPainter(R.raw.ic_player_subtitles)
    val customAudioPainter = rememberRawSvgPainter(R.raw.ic_player_audio_filled)
    val customSourcePainter = rememberRawSvgPainter(R.raw.ic_player_source)
    val customAspectPainter = rememberRawSvgPainter(R.raw.ic_player_aspect_ratio)
    val customEpisodesPainter = rememberRawSvgPainter(R.raw.ic_player_episodes)
    // Only isLive is read here. The timeline ticks every 500 ms, so reading all of it
    // recomposed the whole overlay twice a second (#454, audit L3). The timeline State is read
    // only inside derivedStateOf, so the overlay recomposes when isLive changes, not per tick.
    val playbackTimelineState = viewModel.playbackTimeline.collectAsStateWithLifecycle()
    val isLivePlayback by remember(playbackTimelineState) {
        derivedStateOf { playbackTimelineState.value.isLive }
    }
    // A live stream with a DVR window keeps the scrubber and step buttons, measured from the
    // live edge (#714); Go live shows only when playback is behind that edge.
    val showScrubber by remember(playbackTimelineState) {
        derivedStateOf { !playbackTimelineState.value.isLive || playbackTimelineState.value.isLiveSeekable }
    }
    val showGoLive by remember(playbackTimelineState) {
        derivedStateOf {
            val timeline = playbackTimelineState.value
            LivePlaybackUiPolicy.showsGoLive(timeline.isLive, timeline.isLiveSeekable, timeline.behindLiveMs)
        }
    }
    val progressUpTarget = if (!showScrubber) {
        progressBarUpFocusRequester ?: playPauseFocusRequester
    } else {
        progressBarFocusRequester
    }
    // The next-episode card takes this spot near the end, so the queue card steps aside for it.
    val upNextItem = remember(uiState.queueItems, uiState.currentVideoId, uiState.postPlayMode) {
        if (uiState.postPlayMode != null) null
        else upcomingQueueItems(uiState.queueItems, uiState.currentVideoId).firstOrNull()
    }
    val cachedLabel = stringResource(R.string.best_match_cached)
    val sourceSpecLine = remember(uiState.currentSourceSpecLabels, uiState.currentSourceIsCached, cachedLabel) {
        playerSourceSpecLine(uiState.currentSourceSpecLabels, uiState.currentSourceIsCached, cachedLabel)
    }
    val moreFocusRequester = remember { FocusRequester() }
    val moreExtrasFocusRequester = remember { FocusRequester() }

    Box(modifier = Modifier.fillMaxSize()) {
        // Top gradient
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            FetchTheme.colors.Player.Scrim,
                            Color.Transparent
                        )
                    )
                )
        )

        // Bottom gradient
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            FetchTheme.colors.Player.ScrimStrong
                        )
                    )
                )
        )

        // Top bar: title and episode on the left. The clock and "Ends at" sit on the right
        // (PlayerClockOverlay), so the column stops short of them.
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .padding(start = FetchTheme.spacing.xxl, end = 180.dp, top = FetchTheme.spacing.xl)
        ) {
            val displayName = if (uiState.currentSeason != null && uiState.currentEpisode != null) {
                uiState.contentName ?: uiState.title
            } else {
                uiState.title
            }

            // The title's clear-logo when it has one, as on the pause and loading screens (#776);
            // the name as text when there is none or it fails to load.
            val topBarLogo = uiState.logo?.takeIf { it.isNotBlank() }
            var topBarLogoFailed by remember(topBarLogo) { mutableStateOf(false) }
            if (topBarLogo != null && !topBarLogoFailed) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(topBarLogo)
                        .memoryCacheKey(topBarLogo)
                        .crossfade(true)
                        .build(),
                    contentDescription = displayName,
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart,
                    modifier = Modifier
                        .height(TOP_BAR_LOGO_HEIGHT)
                        .widthIn(max = TOP_BAR_LOGO_MAX_WIDTH)
                        .padding(bottom = FetchTheme.spacing.xs),
                    onError = { topBarLogoFailed = true }
                )
            } else {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.headlineMedium,
                    color = FetchTheme.colors.Player.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (uiState.currentSeason != null && uiState.currentEpisode != null) {
                val seasonEpisodeCode = stringResource(
                    R.string.season_episode_format,
                    uiState.currentSeason,
                    uiState.currentEpisode
                )
                val appContext = LocalContext.current
                val localizedEpisodeTitle = uiState.currentEpisodeTitle
                    ?.takeIf { it.isNotBlank() }
                    ?.localizeEpisodeTitle(appContext)
                val episodeInfo = joinPlayerMeta(seasonEpisodeCode, localizedEpisodeTitle)
                Text(
                    text = episodeInfo,
                    style = MaterialTheme.typography.titleMedium,
                    color = FetchTheme.colors.Player.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (!uiState.releaseYear.isNullOrBlank()) {
                Text(
                    text = uiState.releaseYear,
                    style = MaterialTheme.typography.bodyMedium,
                    color = FetchTheme.colors.Player.TextTertiary
                )
            }

            // What's playing: "4K · DV · Atmos · Cached", under the title like a film's credits.
            sourceSpecLine?.let { line ->
                SpecStrip(
                    line = line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = FetchTheme.colors.Player.TextSecondary,
                    modifier = Modifier.padding(top = FetchTheme.spacing.xs)
                )
            }

            AnimatedVisibility(
                visible = !uiState.isPlaying && !uiState.currentStreamName.isNullOrBlank(),
                enter = fadeIn(animationSpec = tween(durationMillis = FetchMotion.tokens.durations.fast)),
                exit = fadeOut(animationSpec = tween(durationMillis = FetchMotion.tokens.durations.fast))
            ) {
                Text(
                    text = stringResource(R.string.player_via, (uiState.currentStreamName ?: "").replace("\n", " · ")),
                    style = MaterialTheme.typography.bodyMedium,
                    color = FetchTheme.colors.Player.TextTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .onGloballyPositioned { coordinates ->
                    val rootHeight = coordinates.findRootCoordinates().size.height
                    val top = coordinates.boundsInRoot().top
                    if (rootHeight > 0) {
                        latestClearanceCallback((rootHeight - top - clearanceOffsetPx).coerceAtLeast(0f))
                    }
                }
                .padding(horizontal = FetchTheme.spacing.xxl, vertical = FetchTheme.spacing.xl)
        ) {
            // "Up next in queue" sits on the right; the Skip intro pill keeps the bottom left.
            if (upNextItem != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    UpNextQueueCard(
                        item = upNextItem,
                        focusRequester = upNextFocusRequester,
                        downFocusRequester = if (!showScrubber) playPauseFocusRequester else progressBarFocusRequester,
                        onFocused = onResetHideTimer,
                        onClick = { onPlayQueueItem(upNextItem) }
                    )
                }
                Spacer(modifier = Modifier.height(FetchTheme.spacing.md))
            }

            if (showScrubber) {
                // Elapsed time, the scrubber, then the full length. Always LTR regardless of locale.
                // A DVR live window shows how far behind live instead, and no length (#714).
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg)
                    ) {
                        if (isLivePlayback) {
                            PlayerLiveEdgeTextHost(viewModel = viewModel)
                        } else {
                            PlayerTimeTextHost(viewModel = viewModel, side = PlayerTimeSide.ELAPSED)
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            PlayerControlsProgressBarHost(
                                viewModel = viewModel,
                                seekSteps = uiState.seekSteps,
                                skipSegments = uiState.skipSegments,
                                chapters = uiState.chapters,
                                focusRequester = progressBarFocusRequester,
                                upFocusRequester = progressBarUpFocusRequester,
                                downFocusRequester = playPauseFocusRequester,
                                onUpKey = onHideControls,
                                onFocused = onResetHideTimer,
                                onClick = onPlayPause
                            )
                        }
                        if (!isLivePlayback) {
                            PlayerTimeTextHost(
                                viewModel = viewModel,
                                side = PlayerTimeSide.TOTAL,
                                showTimeRemaining = uiState.showTimeRemaining
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(FetchTheme.spacing.lg))
            } else {
                PlayerControlsTimeTextHost(viewModel = viewModel)
                Spacer(modifier = Modifier.height(FetchTheme.spacing.lg))
            }

            val showNextEpisodeButton = uiState.nextEpisode?.hasAired == true &&
                (uiState.postPlayMode as? PostPlayMode.AutoPlay)?.let {
                    !it.searching && it.countdownSec == null
                } != false
            val hasEpisodeContext = uiState.currentSeason != null && uiState.currentEpisode != null
            val hasSubtitleControl = uiState.subtitleTracks.isNotEmpty() || uiState.addonSubtitles.isNotEmpty()
            val hasAudioControl = uiState.audioTracks.isNotEmpty()
            val backToMore: () -> Unit = { runCatching { moreFocusRequester.requestFocus() } }

            // More's extras open as their own row above the right-hand controls, so the centred
            // transport never moves. Up from More enters it; Down from it comes back to More.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                AnimatedVisibility(
                    visible = uiState.showMoreDialog,
                    enter = fadeIn(animationSpec = tween(FetchMotion.tokens.durations.fast)),
                    exit = fadeOut(animationSpec = tween(FetchMotion.tokens.durations.fast))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = FetchTheme.spacing.md),
                        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ControlButton(
                            icon = Icons.Default.AspectRatio,
                            iconPainter = customAspectPainter,
                            focusRequester = moreExtrasFocusRequester,
                            contentDescription = stringResource(R.string.cd_aspect_ratio),
                            onClick = onOpenAspectList,
                            upFocusRequester = progressUpTarget,
                            onDownKey = backToMore,
                            onFocused = onResetHideTimer
                        )
                        if (uiState.videoQualityOptions.isNotEmpty()) {
                            ControlButton(
                                icon = Icons.Default.HighQuality,
                                contentDescription = stringResource(R.string.player_video_quality),
                                onClick = { viewModel.onEvent(PlayerEvent.OnShowVideoQualityDialog) },
                                upFocusRequester = progressUpTarget,
                                onDownKey = backToMore,
                                onFocused = onResetHideTimer
                            )
                        }
                        onOpenInExternalPlayer?.let { openInExternalPlayer ->
                            ControlButton(
                                icon = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = stringResource(R.string.cd_open_external_player),
                                onClick = openInExternalPlayer,
                                upFocusRequester = progressUpTarget,
                                onDownKey = backToMore,
                                onFocused = onResetHideTimer
                            )
                        }
                        if (uiState.chapters.size > 1) {
                            ControlButton(
                                icon = Icons.Default.SkipPrevious,
                                contentDescription = stringResource(R.string.cd_previous_chapter),
                                onClick = { viewModel.onEvent(PlayerEvent.OnPreviousChapter()) },
                                upFocusRequester = progressUpTarget,
                                onDownKey = backToMore,
                                onFocused = onResetHideTimer
                            )
                            ControlButton(
                                icon = Icons.Default.SkipNext,
                                contentDescription = stringResource(R.string.cd_next_chapter),
                                onClick = { viewModel.onEvent(PlayerEvent.OnNextChapter()) },
                                upFocusRequester = progressUpTarget,
                                onDownKey = backToMore,
                                onFocused = onResetHideTimer
                            )
                        }
                        if (!isLivePlayback) {
                            ControlButton(
                                icon = Icons.Default.Timelapse,
                                contentDescription = stringResource(
                                    if (uiState.showTimeRemaining) R.string.player_show_total_time
                                    else R.string.player_show_time_remaining
                                ),
                                onClick = { viewModel.onEvent(PlayerEvent.OnToggleTimeRemaining) },
                                upFocusRequester = progressUpTarget,
                                onDownKey = backToMore,
                                onFocused = onResetHideTimer
                            )
                            if (uiState.resumedFromPosition) {
                                ControlButton(
                                    icon = Icons.Default.Replay,
                                    contentDescription = stringResource(R.string.cw_action_start_from_beginning),
                                    onClick = { viewModel.onEvent(PlayerEvent.OnStartFromBeginning) },
                                    upFocusRequester = progressUpTarget,
                                    onDownKey = backToMore,
                                    onFocused = onResetHideTimer
                                )
                            }
                        }
                        ControlButton(
                            icon = Icons.Default.Info,
                            contentDescription = stringResource(R.string.cd_stream_info),
                            onClick = {
                                onShowStreamInfo()
                            },
                            focusRequester = streamInfoFocusRequester,
                            upFocusRequester = progressUpTarget,
                            onDownKey = backToMore,
                            onFocused = onResetHideTimer
                        )
                        if (uiState.markerSubmissionAvailable) {
                            val marking = uiState.markerStartSec != null
                            val isCredits = uiState.markerSegmentType == "outro"
                            ControlButton(
                                icon = Icons.Default.Flag,
                                contentDescription = stringResource(
                                    when {
                                        isCredits && marking -> R.string.cd_mark_credits_end
                                        isCredits -> R.string.cd_mark_credits_start
                                        marking -> R.string.cd_mark_intro_end
                                        else -> R.string.cd_mark_intro_start
                                    }
                                ),
                                onClick = onMarkSkipSegment,
                                upFocusRequester = progressUpTarget,
                                onDownKey = backToMore,
                                onFocused = onResetHideTimer,
                                contentColor = if (marking) FetchTheme.colors.Secondary else FetchTheme.colors.Player.TextPrimary
                            )
                        }
                        // Opens a short list with Off first; the label says what the timer is now.
                        ControlButton(
                            icon = Icons.Default.Bedtime,
                            contentDescription = sleepTimerButtonLabel(uiState.sleepTimer, isMovie = uiState.contentType == "movie"),
                            onClick = onOpenSleepTimerList,
                            upFocusRequester = progressUpTarget,
                            onDownKey = backToMore,
                            onFocused = onResetHideTimer,
                            contentColor = if (uiState.sleepTimer != null) FetchTheme.colors.Secondary else FetchTheme.colors.Player.TextPrimary
                        )
                        ControlButton(
                            icon = Icons.Default.SwapHoriz,
                            contentDescription = stringResource(R.string.cd_switch_player_engine),
                            onClick = onSwitchPlayerEngine,
                            upFocusRequester = progressUpTarget,
                            onDownKey = backToMore,
                            onFocused = onResetHideTimer
                        )
                    }
                }
            }

            // One row: lists on the left, the transport in the centre, what you tune on the right.
            // Up goes to the scrubber, Down hides the controls. Always LTR regardless of locale.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.align(Alignment.CenterStart),
                    horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (hasEpisodeContext) {
                        ControlButton(
                            icon = Icons.AutoMirrored.Filled.QueueMusic,
                            iconPainter = customEpisodesPainter,
                            contentDescription = stringResource(R.string.episodes_panel_title),
                            onClick = onShowEpisodesPanel,
                            focusRequester = panelButtonFocus.episodes,
                            upFocusRequester = progressUpTarget,
                            onDownKey = onHideControls,
                            onFocused = onResetHideTimer
                        )
                    }
                    ControlButton(
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        contentDescription = stringResource(R.string.player_queue),
                        onClick = onShowQueuePanel,
                        focusRequester = panelButtonFocus.queue,
                        upFocusRequester = progressUpTarget,
                        onDownKey = onHideControls,
                        onFocused = onResetHideTimer
                    )
                    if (showNextEpisodeButton) {
                        ControlButton(
                            icon = Icons.Default.SkipNext,
                            contentDescription = stringResource(R.string.next_episode_label),
                            onClick = onPlayNextEpisode,
                            upFocusRequester = progressUpTarget,
                            onDownKey = onHideControls,
                            onFocused = onResetHideTimer
                        )
                    }
                }

                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (showScrubber) {
                        val backSeconds = uiState.seekSteps.backSeconds
                        val backIcon = seekBackIcon(backSeconds)
                        ControlButton(
                            icon = backIcon ?: Icons.Default.FastRewind,
                            contentDescription = stringResource(R.string.player_seek_back_seconds, backSeconds),
                            onClick = { onSeekBy(uiState.seekSteps.deltaMs(forward = false)) },
                            upFocusRequester = progressUpTarget,
                            onDownKey = onHideControls,
                            onFocused = onResetHideTimer,
                            // A step without its own numbered icon names its length on focus.
                            focusLabel = if (backIcon == null) {
                                "\u2212" + stringResource(R.string.playback_seek_step_value, backSeconds)
                            } else {
                                null
                            },
                            size = TRANSPORT_SKIP_SIZE,
                            iconSize = 32.dp
                        )
                    }
                    ControlButton(
                        icon = if (uiState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        iconPainter = if (uiState.isPlaying) customPausePainter else customPlayPainter,
                        contentDescription = if (uiState.isPlaying) stringResource(R.string.cd_pause) else stringResource(R.string.cd_play),
                        onClick = onPlayPause,
                        focusRequester = playPauseFocusRequester,
                        upFocusRequester = progressUpTarget,
                        onDownKey = onHideControls,
                        onFocused = onResetHideTimer,
                        focusLabel = null,
                        size = TRANSPORT_PLAY_SIZE,
                        iconSize = 36.dp
                    )
                    if (showGoLive) {
                        // Back to now after pausing or rewinding a live channel (#660). Shown only
                        // behind the edge of a seekable window, where it does something (#714); it
                        // goes once playback is live, so focus moves to Play/Pause first.
                        ControlButton(
                            icon = Icons.Default.LiveTv,
                            contentDescription = stringResource(R.string.player_go_live),
                            onClick = {
                                runCatching { playPauseFocusRequester.requestFocus() }
                                onGoLive()
                            },
                            upFocusRequester = progressUpTarget,
                            onDownKey = onHideControls,
                            onFocused = onResetHideTimer,
                            focusLabel = stringResource(R.string.player_go_live),
                            size = TRANSPORT_SKIP_SIZE,
                            iconSize = TRANSPORT_SKIP_ICON_SIZE
                        )
                    }
                    if (showScrubber) {
                        val forwardSeconds = uiState.seekSteps.forwardSeconds
                        val forwardIcon = seekForwardIcon(forwardSeconds)
                        ControlButton(
                            icon = forwardIcon ?: Icons.Default.FastForward,
                            contentDescription = stringResource(R.string.player_seek_forward_seconds, forwardSeconds),
                            onClick = { onSeekBy(uiState.seekSteps.deltaMs(forward = true)) },
                            upFocusRequester = progressUpTarget,
                            onDownKey = onHideControls,
                            onFocused = onResetHideTimer,
                            focusLabel = if (forwardIcon == null) {
                                "+" + stringResource(R.string.playback_seek_step_value, forwardSeconds)
                            } else {
                                null
                            },
                            size = TRANSPORT_SKIP_SIZE,
                            iconSize = 32.dp
                        )
                    }
                }

                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onShowChannelsPanel != null) {
                        ControlButton(
                            icon = Icons.AutoMirrored.Filled.FormatListBulleted,
                            contentDescription = stringResource(R.string.live_tv_channels),
                            onClick = onShowChannelsPanel,
                            focusRequester = panelButtonFocus.channels,
                            upFocusRequester = progressUpTarget,
                            onDownKey = onHideControls,
                            onFocused = onResetHideTimer
                        )
                    }
                    if (hasSubtitleControl) {
                        ControlButton(
                            icon = Icons.Default.Info,
                            iconPainter = customSubtitlePainter,
                            contentDescription = stringResource(R.string.subtitle_dialog_title),
                            onClick = onShowSubtitleDialog,
                            focusRequester = panelButtonFocus.subtitles,
                            upFocusRequester = progressUpTarget,
                            onDownKey = onHideControls,
                            onFocused = onResetHideTimer
                        )
                    }
                    if (hasAudioControl) {
                        ControlButton(
                            icon = Icons.Default.Info,
                            iconPainter = customAudioPainter,
                            contentDescription = stringResource(R.string.audio_dialog_title),
                            onClick = onShowAudioDialog,
                            focusRequester = panelButtonFocus.audio,
                            upFocusRequester = progressUpTarget,
                            onDownKey = onHideControls,
                            onFocused = onResetHideTimer
                        )
                    }
                    ControlButton(
                        icon = Icons.Default.Info,
                        iconPainter = customSourcePainter,
                        contentDescription = stringResource(R.string.sources_title),
                        onClick = onShowSourcesPanel,
                        focusRequester = panelButtonFocus.sources,
                        upFocusRequester = progressUpTarget,
                        onDownKey = onHideControls,
                        onFocused = onResetHideTimer
                    )
                    // Tunneled playback can't change speed, so the button is not offered (#776).
                    if (!uiState.tunnelingEnabled) {
                        ControlButton(
                            icon = Icons.Default.Speed,
                            contentDescription = stringResource(R.string.cd_playback_speed),
                            onClick = onShowSpeedDialog,
                            upFocusRequester = progressUpTarget,
                            onDownKey = onHideControls,
                            onFocused = onResetHideTimer
                        )
                    }
                    ControlButton(
                        icon = Icons.Default.MoreHoriz,
                        contentDescription = if (uiState.showMoreDialog) stringResource(R.string.cd_close_more_actions) else stringResource(R.string.cd_more_actions),
                        onClick = onToggleMoreActions,
                        focusRequester = moreFocusRequester,
                        upFocusRequester = if (uiState.showMoreDialog) moreExtrasFocusRequester else progressUpTarget,
                        onDownKey = onHideControls,
                        onFocused = onResetHideTimer
                    )
                }
            }
            }
        }
    }
}

/** The transport is the biggest target on screen: play/pause first, the skips beside it. */
private val TRANSPORT_PLAY_SIZE = 72.dp
private val TRANSPORT_SKIP_SIZE = 56.dp
private val TRANSPORT_SKIP_ICON_SIZE = TRANSPORT_SKIP_SIZE * 4 / 7

/** The numbered icon for a back step, when there is one for that length. */
private fun seekBackIcon(seconds: Int): ImageVector? = when (seconds) {
    5 -> Icons.Default.Replay5
    10 -> Icons.Default.Replay10
    30 -> Icons.Default.Replay30
    else -> null
}

/** The numbered icon for a forward step, when there is one for that length. */
private fun seekForwardIcon(seconds: Int): ImageVector? = when (seconds) {
    5 -> Icons.Default.Forward5
    10 -> Icons.Default.Forward10
    30 -> Icons.Default.Forward30
    else -> null
}

/** "4K · DV · Atmos · Cached" for the playing stream, or null when nothing is known about it. */
internal fun playerSourceSpecLine(labels: List<String>, isCached: Boolean, cachedLabel: String): SpecLine? =
    SpecLine.of(labels, isCached, cachedLabel)

/** Focus targets of the buttons that open a side panel, so closing one returns focus there. */
@Stable
internal class PlayerPanelButtonFocus {
    val audio = FocusRequester()
    val subtitles = FocusRequester()
    val sources = FocusRequester()
    val queue = FocusRequester()
    val channels = FocusRequester()
    val episodes = FocusRequester()
}

@Composable
private fun PlayerControlsProgressBarHost(
    viewModel: PlayerViewModel,
    seekSteps: SeekSteps,
    skipSegments: List<SkipInterval>,
    chapters: List<com.fetch.tv.core.player.Chapter>,
    focusRequester: FocusRequester,
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    onUpKey: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val playbackTimeline by viewModel.playbackTimeline.collectAsStateWithLifecycle()
    val seekFeedback = viewModel.seekPreview.collectAsStateWithLifecycle().value.seekFeedback
    val seekThumbnail by viewModel.seekThumbnail.collectAsStateWithLifecycle()

    if (seekFeedback != null) {
        SeekFeedbackBubble(
            feedback = seekFeedback,
            durationMs = playbackTimeline.duration,
            skipSegments = skipSegments,
            liveEdgeMs = playbackTimeline.liveEdgeMs.takeIf { playbackTimeline.isLive },
            thumbnail = SeekThumbnailPolicy.frameFor(seekThumbnail, seekFeedback.targetMs)?.image
        )
    }
    ProgressBar(
        currentPosition = playbackTimeline.currentPosition,
        duration = playbackTimeline.duration,
        onSeekPreview = { delta ->
            viewModel.onEvent(PlayerEvent.OnPreviewSeekBy(delta))
        },
        onSeekCommit = {
            viewModel.onEvent(PlayerEvent.OnCommitPreviewSeek)
        },
        focusRequester = focusRequester,
        upFocusRequester = upFocusRequester,
        downFocusRequester = downFocusRequester,
        onUpKey = onUpKey,
        onFocused = onFocused,
        onClick = onClick,
        bufferedPosition = playbackTimeline.bufferedPosition,
        seekSteps = seekSteps,
        skipSegments = skipSegments,
        chapters = chapters,
        // The bubble floats where the band labels sit, so they give way while it shows.
        showSegmentLabels = seekFeedback == null
    )
}

internal enum class PlayerTimeSide { ELAPSED, TOTAL }

/** One end of the scrubber: where playback is, or how long the title runs. */
@Composable
private fun PlayerTimeTextHost(viewModel: PlayerViewModel, side: PlayerTimeSide, showTimeRemaining: Boolean = false) {
    val playbackTimeline by viewModel.playbackTimeline.collectAsStateWithLifecycle()
    Text(
        text = when {
            side == PlayerTimeSide.ELAPSED -> formatTime(playbackTimeline.currentPosition)
            // Time left, as "-12:34", when the viewer asked for it (#776).
            showTimeRemaining && playbackTimeline.duration > 0L ->
                "-" + formatTime((playbackTimeline.duration - playbackTimeline.currentPosition).coerceAtLeast(0L))
            else -> formatTime(playbackTimeline.duration)
        },
        style = MaterialTheme.typography.titleMedium,
        color = if (side == PlayerTimeSide.ELAPSED) FetchTheme.colors.Player.TextPrimary else FetchTheme.colors.Player.TextSecondary,
        maxLines = 1
    )
}

/** "-1:23 behind live", or "Live" at the edge: a DVR live window's place for elapsed time (#714). */
@Composable
private fun liveEdgeLabel(behindLiveMs: Long): String =
    if (behindLiveMs > LivePlaybackUiPolicy.LIVE_EDGE_TOLERANCE_MS) {
        stringResource(R.string.player_live_behind, "−" + formatTime(behindLiveMs))
    } else {
        stringResource(R.string.player_live_at_edge)
    }

@Composable
private fun PlayerLiveEdgeTextHost(viewModel: PlayerViewModel) {
    val playbackTimeline by viewModel.playbackTimeline.collectAsStateWithLifecycle()
    Text(
        text = liveEdgeLabel(playbackTimeline.behindLiveMs),
        style = MaterialTheme.typography.titleMedium,
        color = FetchTheme.colors.Player.TextPrimary,
        maxLines = 1
    )
}

@Composable
private fun PlayerControlsTimeTextHost(viewModel: PlayerViewModel) {
    val playbackTimeline by viewModel.playbackTimeline.collectAsStateWithLifecycle()
    val timeText = if (playbackTimeline.isLive) {
        stringResource(R.string.player_live_watched, formatTime(playbackTimeline.watchedDurationMs))
    } else {
        "${formatTime(playbackTimeline.currentPosition)} / ${formatTime(playbackTimeline.duration)}"
    }

    Text(
        text = timeText,
        style = MaterialTheme.typography.bodyMedium,
        color = FetchTheme.colors.Player.TextSecondary
    )
}

@Composable
private fun ControlButton(
    icon: ImageVector,
    iconPainter: Painter? = null,
    contentDescription: String,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
    upFocusRequester: FocusRequester? = null,
    onDownKey: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    contentColor: Color = FetchTheme.colors.Player.TextPrimary,
    /**
     * Floated above the focused button, so it takes no room and nothing in the row moves while
     * focus walks along it; null keeps the button bare.
     */
    focusLabel: String? = contentDescription,
    size: Dp = FetchTheme.spacing.xxxl,
    iconSize: Dp? = null
) {
    var isFocused by remember { mutableStateOf(false) }
    // In the scrolling bottom row, keep the focused button on screen.
    val labelBringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(isFocused) {
        if (isFocused && focusLabel != null) labelBringIntoView.bringIntoView()
    }

    // Icon-only buttons (engine, aspect, flag, report) were hard to tell apart from the
    // couch, so the focused one names itself; only the label's fade animates.
    Box(
        modifier = Modifier.bringIntoViewRequester(labelBringIntoView),
        contentAlignment = Alignment.Center
    ) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(size)
            .then(
                if (focusRequester != null) Modifier.focusRequester(focusRequester)
                else Modifier
            )
            .then(
                if (upFocusRequester != null) {
                    Modifier.focusProperties { up = upFocusRequester }
                } else {
                    Modifier
                }
            )
            .onPreviewKeyEvent { keyEvent ->
                if (
                    upFocusRequester != null &&
                    keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                    keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP
                ) {
                    try {
                        upFocusRequester.requestFocus()
                    } catch (_: Exception) {}
                    true
                } else if (
                    onDownKey != null &&
                    keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                    keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                ) {
                    onDownKey.invoke()
                    true
                } else {
                    false
                }
            }
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) onFocused?.invoke()
            },
        colors = IconButtonDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = FetchTheme.colors.Player.Focus,
            contentColor = contentColor,
            focusedContentColor = FetchTheme.colors.Player.OnFocus
        ),
        shape = IconButtonDefaults.shape(shape = CircleShape)
    ) {
        if (iconPainter != null) {
            Icon(
                painter = iconPainter,
                contentDescription = contentDescription,
                modifier = Modifier.size(iconSize ?: FetchTheme.spacing.xl)
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(iconSize ?: 28.dp)
            )
        }
    }
    if (isFocused && focusLabel != null) {
        val gapPx = with(LocalDensity.current) { FetchTheme.spacing.sm.roundToPx() }
        Text(
            text = focusLabel,
            color = FetchTheme.colors.TextPrimary,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.TopCenter)
                // Zero size in layout, drawn centred above the button.
                .layout { measurable, _ ->
                    val placeable = measurable.measure(Constraints())
                    layout(0, 0) {
                        placeable.place(-placeable.width / 2, -placeable.height - gapPx)
                    }
                }
                .focusLabelEntrance()
                .clearAndSetSemantics { }
                .background(FetchTheme.colors.BackgroundCard, FetchTheme.shapes.navItem)
                .padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.xs)
        )
    }
    }
}

/** The head of the episode queue, above the scrubber; OK plays it. */
@Composable
private fun UpNextQueueCard(
    item: com.fetch.tv.data.local.QueueItem,
    focusRequester: FocusRequester,
    downFocusRequester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .width(340.dp)
            .focusRequester(focusRequester)
            .focusProperties { down = downFocusRequester }
            .onFocusChanged { if (it.isFocused) onFocused() },
        colors = CardDefaults.colors(
            containerColor = FetchTheme.colors.Player.Scrim,
            focusedContainerColor = FetchTheme.colors.Player.ControlSelected
        ),
        border = CardDefaults.border(
            focusedBorder = Border(
                border = FetchTheme.focusRing.border(),
                shape = RoundedCornerShape(FetchTheme.radii.md)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1f),
        shape = CardDefaults.shape(shape = RoundedCornerShape(FetchTheme.radii.md))
    ) {
        Row(
            modifier = Modifier.padding(FetchTheme.spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(96.dp)
                    .height(54.dp)
                    .clip(RoundedCornerShape(FetchTheme.radii.md))
                    .background(FetchTheme.colors.Player.Control)
            ) {
                coil3.compose.AsyncImage(
                    model = item.backdrop ?: item.poster,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.player_up_next_in_queue),
                    style = MaterialTheme.typography.labelMedium,
                    color = FetchTheme.colors.Player.TextTertiary,
                    maxLines = 1
                )
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = FetchTheme.colors.Player.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                queueItemSubtitle(item)?.let { subtitle ->
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = FetchTheme.colors.Player.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun ProgressBar(
    currentPosition: Long,
    duration: Long,
    onSeekPreview: (Long) -> Unit,
    onSeekCommit: () -> Unit,
    focusRequester: FocusRequester? = null,
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    onUpKey: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    /** Position (ms) up to which content is buffered. Pass 0 to skip the overlay. */
    bufferedPosition: Long = 0L,
    /** The steps a press of Left / Right moves; the same pair the transport buttons use. */
    seekSteps: SeekSteps = SeekSteps(),
    /** Intro, recap and credits segments to mark on the bar. */
    skipSegments: List<SkipInterval> = emptyList(),
    /** Chapter starts, drawn as ticks on the bar. */
    chapters: List<com.fetch.tv.core.player.Chapter> = emptyList(),
    /** False for a display-only bar (the seek overlay): it takes no focus and handles no keys. */
    interactive: Boolean = true,
    /** Name the marked bands above the bar while it has focus (#946). */
    showSegmentLabels: Boolean = true
) {
    val segments = remember(skipSegments, duration) { scrubberSegments(skipSegments, duration) }
    val chapterTicks = remember(chapters, duration) {
        com.fetch.tv.core.player.ChapterRules.tickFractions(chapters, duration)
    }
    val accentBrush = FetchTheme.palette.accentBrush()
    val progress = if (duration > 0) {
        (currentPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    } else 0f

    val bufferedProgress = if (duration > 0 && bufferedPosition > currentPosition) {
        (bufferedPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    } else 0f

    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(FetchMotion.tokens.durations.quick),
        label = "progress"
    )
    val animatedBufferedProgress by animateFloatAsState(
        targetValue = bufferedProgress,
        animationSpec = tween(FetchMotion.tokens.durations.fast),
        label = "bufferedProgress"
    )
    var isFocused by remember { mutableStateOf(false) }
    val seekBarDescription = stringResource(R.string.cd_seek_bar)
    // Throttled for TalkBack: exact while Left/Right scrub, then once a minute of playback,
    // instead of a new state (re-read while focused) on every position tick (#739).
    var scrubbing by remember { mutableStateOf(false) }
    var announceAnchorMs by remember { mutableLongStateOf(0L) }
    val announcedPosition = seekBarAnnouncedPositionMs(currentPosition, announceAnchorMs, scrubbing)
    val announcedProgress = if (duration > 0) {
        (announcedPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val seekBarState = "${formatTime(announcedPosition)} / ${formatTime(duration)}"

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(FetchTheme.spacing.md)
            .then(
                if (focusRequester != null) Modifier.focusRequester(focusRequester)
                else Modifier
            )
            .then(
                if (upFocusRequester != null || downFocusRequester != null) {
                    Modifier.focusProperties {
                        upFocusRequester?.let { up = it }
                        downFocusRequester?.let { down = it }
                    }
                } else {
                    Modifier
                }
            )
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) onFocused?.invoke()
            }
            .semantics {
                contentDescription = seekBarDescription
                stateDescription = seekBarState
                progressBarRangeInfo = ProgressBarRangeInfo(announcedProgress, 0f..1f)
            }
            .focusable(enabled = interactive)
            .playerPlayhead(
                progress = { animatedProgress },
                // Focus is white in the player: the playhead grows and turns white on focus,
                // so the seek bar's focus reads over a bright frame, not just a deeper track.
                dotColor = if (isFocused) FetchTheme.colors.Player.Focus else FetchTheme.colors.Secondary,
                ringColor = FetchTheme.colors.Background.copy(alpha = 0.6f),
                radius = if (isFocused) SEEK_BAR_FOCUSED_PLAYHEAD_RADIUS else SEEK_BAR_PLAYHEAD_RADIUS
            )
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_UP) {
                    when (keyEvent.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT,
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            onSeekCommit()
                            announceAnchorMs = currentPosition
                            scrubbing = false
                            return@onPreviewKeyEvent true
                        }
                        KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            if (onClick != null) return@onPreviewKeyEvent true
                        }
                    }
                    return@onPreviewKeyEvent false
                }

                // Key-down: OK clicks (first press only), Up/Down move focus (Up may run
                // onUpKey), and Left/Right preview a seek; the seek commits on key-up above.
                if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                    when (keyEvent.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            if (onClick != null) {
                                // Ignore key-repeat so holding OK doesn't toggle repeatedly.
                                if (keyEvent.nativeKeyEvent.repeatCount == 0) onClick()
                                true
                            } else {
                                false
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            if (downFocusRequester != null) {
                                try {
                                    downFocusRequester.requestFocus()
                                } catch (_: Exception) {
                                }
                                true
                            } else {
                                false
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            if (upFocusRequester != null) {
                                try {
                                    upFocusRequester.requestFocus()
                                } catch (_: Exception) {
                                }
                                true
                            } else if (onUpKey != null) {
                                onUpKey.invoke()
                                true
                            } else {
                                false
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            scrubbing = true
                            onSeekPreview(
                                PlayerScrubRates.deltaMsForKeyRepeat(
                                    repeatCount = keyEvent.nativeKeyEvent.repeatCount,
                                    forward = false,
                                    steps = seekSteps
                                )
                            )
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            scrubbing = true
                            onSeekPreview(
                                PlayerScrubRates.deltaMsForKeyRepeat(
                                    repeatCount = keyEvent.nativeKeyEvent.repeatCount,
                                    forward = true,
                                    steps = seekSteps
                                )
                            )
                            true
                        }
                        else -> false
                    }
                } else {
                    false
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isFocused) FetchTheme.spacing.md else FetchTheme.spacing.sm)
                .clip(RoundedCornerShape(FetchTheme.radii.xs))
                .background(
                    if (isFocused) FetchTheme.colors.Player.TrackFocused
                    else FetchTheme.colors.Player.Track
                )
                .playerProgressFill(
                    progress = { animatedProgress },
                    bufferedProgress = { animatedBufferedProgress },
                    // Neutral, so the buffered run never reads as part of the themed played
                    // line (a gradient theme's accent differs from its last stop).
                    bufferedColor = FetchPrimitives.white,
                    playedBrush = accentBrush
                )
                .playerSegmentMarks(
                    segments = segments,
                    color = FetchPrimitives.white.copy(alpha = 0.28f),
                    edgeColor = FetchTheme.colors.Background.copy(alpha = 0.7f)
                )
                .playerChapterTicks(
                    ticks = chapterTicks,
                    color = FetchTheme.colors.Player.ScrimStrong
                )
        )
        // Hidden while Left/Right scrub, when the seek bubble floats in the same place.
        val labelsVisible = showSegmentLabels && isFocused && !scrubbing && segments.isNotEmpty()
        if (labelsVisible) {
            ScrubberSegmentLabels(
                segments = segments,
                liftAboveCenter = SEEK_BAR_FOCUSED_PLAYHEAD_RADIUS + FetchTheme.spacing.xs
            )
        }
    }
}

@Composable
private fun SeekOverlay(
    currentPosition: Long,
    duration: Long,
    bufferedPosition: Long = 0L,
    seekFeedback: SeekFeedback? = null,
    skipSegments: List<SkipInterval> = emptyList(),
    chapters: List<com.fetch.tv.core.player.Chapter> = emptyList(),
    /** Seeking a DVR live window: times read as distance behind live (#714). */
    isLive: Boolean = false,
    liveEdgeMs: Long = 0L,
    seekThumbnail: SeekThumbnailFrame? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FetchTheme.spacing.xxl, vertical = FetchTheme.spacing.xl)
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            if (seekFeedback != null) {
                val thumbnail = SeekThumbnailPolicy.frameFor(seekThumbnail, seekFeedback.targetMs)?.image
                // Room for the bubble, which floats above the playhead, and its frame when it has
                // one: the overlay's top is what lifts subtitles clear of it.
                val bubbleRoom = thumbnail?.let {
                    SEEK_FEEDBACK_BUBBLE_ROOM + FetchTheme.spacing.xs * 2 +
                        FetchTheme.sizes.player.seekThumbnailWidth * (it.height.toFloat() / it.width.coerceAtLeast(1))
                } ?: SEEK_FEEDBACK_BUBBLE_ROOM
                Spacer(modifier = Modifier.height(bubbleRoom))
                SeekFeedbackBubble(
                    feedback = seekFeedback,
                    durationMs = duration,
                    skipSegments = skipSegments,
                    liveEdgeMs = if (isLive) liveEdgeMs else null,
                    announce = true,
                    thumbnail = thumbnail
                )
            }
            ProgressBar(
                currentPosition = currentPosition,
                duration = duration,
                onSeekPreview = {},
                onSeekCommit = {},
                bufferedPosition = bufferedPosition,
                skipSegments = skipSegments,
                chapters = chapters,
                interactive = false
            )

            Spacer(modifier = Modifier.height(FetchTheme.spacing.md))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isLive) {
                        liveEdgeLabel(LivePlaybackUiPolicy.behindLiveMs(currentPosition, liveEdgeMs))
                    } else {
                        "${formatTime(currentPosition)} / ${formatTime(duration)}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = FetchTheme.colors.Player.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun SeekOverlayHost(
    viewModel: PlayerViewModel,
    skipSegments: List<SkipInterval> = emptyList(),
    chapters: List<com.fetch.tv.core.player.Chapter> = emptyList()
) {
    val playbackTimeline by viewModel.playbackTimeline.collectAsStateWithLifecycle()
    val seekFeedback = viewModel.seekPreview.collectAsStateWithLifecycle().value.seekFeedback
    val seekThumbnail by viewModel.seekThumbnail.collectAsStateWithLifecycle()

    SeekOverlay(
        currentPosition = playbackTimeline.currentPosition,
        duration = playbackTimeline.duration,
        bufferedPosition = playbackTimeline.bufferedPosition,
        seekFeedback = seekFeedback,
        skipSegments = skipSegments,
        chapters = chapters,
        isLive = playbackTimeline.isLive,
        liveEdgeMs = playbackTimeline.liveEdgeMs,
        seekThumbnail = seekThumbnail
    )
}

private val SEEK_FEEDBACK_BUBBLE_ROOM = 56.dp

/**
 * Where a seek will land and how far that is ("12:34", "+0:30"), floated above the playhead
 * at the target (#407). Takes no height: it is drawn above whatever follows it, the seek bar.
 */
@Composable
private fun SeekFeedbackBubble(
    feedback: SeekFeedback,
    durationMs: Long,
    skipSegments: List<SkipInterval> = emptyList(),
    /** Set on a DVR live window: the target reads as distance behind live (#714). */
    liveEdgeMs: Long? = null,
    /**
     * Read the target out as it changes (#739). For the seek overlay, where nothing has focus;
     * a focused seek bar already speaks its own position.
     */
    announce: Boolean = false,
    /** A frame near the target, drawn above the time when there is one (#769). */
    thumbnail: ImageBitmap? = null
) {
    // The segment the target lands in ("Intro / Opening"), so a seek into a marked band says what it is (#776).
    val segmentLabel = segmentLabelRes(skipSegments, feedback.targetMs)?.let { stringResource(it) }
    // While a held seek ramps up, how far each repeat now moves ("30 s steps").
    val stepLabel = feedback.stepMs?.let { stringResource(R.string.player_scrub_step, (it / 1_000L).toInt()) }
    val fraction = if (durationMs > 0L) {
        (feedback.targetMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val gapPx = with(LocalDensity.current) { FetchTheme.spacing.sm.roundToPx() }
    Layout(
        content = {
            Column(
                modifier = Modifier
                    .then(
                        if (announce) {
                            Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                        } else {
                            Modifier
                        }
                    )
                    .clip(RoundedCornerShape(FetchTheme.radii.sm))
                    .background(FetchTheme.colors.Player.ScrimStrong)
                    .padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.xs),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (thumbnail != null) {
                    Image(
                        bitmap = thumbnail,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .padding(top = FetchTheme.spacing.xs, bottom = FetchTheme.spacing.xs)
                            .width(FetchTheme.sizes.player.seekThumbnailWidth)
                            .aspectRatio(thumbnail.width.toFloat() / thumbnail.height.coerceAtLeast(1))
                            .clip(RoundedCornerShape(FetchTheme.radii.sm))
                    )
                }
                Text(
                    text = if (liveEdgeMs != null) {
                        liveEdgeLabel(LivePlaybackUiPolicy.behindLiveMs(feedback.targetMs, liveEdgeMs))
                    } else {
                        formatTime(feedback.targetMs)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = FetchTheme.colors.Player.TextPrimary,
                    maxLines = 1
                )
                Text(
                    text = listOfNotNull(formatSeekDelta(feedback.deltaMs), stepLabel).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = FetchTheme.colors.Player.TextSecondary,
                    maxLines = 1
                )
                if (segmentLabel != null) {
                    Text(
                        text = segmentLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = FetchTheme.colors.Secondary,
                        maxLines = 1
                    )
                }
            }
        },
        modifier = Modifier.fillMaxWidth()
    ) { measurables, constraints ->
        val placeable = measurables.single().measure(constraints.copy(minWidth = 0, minHeight = 0))
        val width = constraints.maxWidth
        layout(width, 0) {
            val x = (fraction * width - placeable.width / 2f).roundToInt()
                .coerceIn(0, (width - placeable.width).coerceAtLeast(0))
            placeable.place(x, -placeable.height - gapPx)
        }
    }
}

/** The name of the marked segment at [positionMs], or null outside every one. */
private fun segmentLabelRes(segments: List<SkipInterval>, positionMs: Long): Int? {
    val sec = positionMs / 1_000.0
    val segment = segments.firstOrNull { sec >= it.startTime && sec < it.endTime } ?: return null
    return ScrubberSegmentKind.of(segment.type)?.labelRes
}

/**
 * Names each marked band ("Intro / Opening", "Recap"…) just above it while the seek bar has focus
 * (#946). A label is drawn only over a band wide enough to hold it, so short bands stay plain.
 * Takes no height: like the seek bubble, it is drawn above the bar it sits on.
 */
@Composable
private fun ScrubberSegmentLabels(segments: List<ScrubberSegment>, liftAboveCenter: Dp) {
    val labels = segments.map { stringResource(it.kind.labelRes) }
    val liftPx = with(LocalDensity.current) { liftAboveCenter.roundToPx() }
    Layout(
        content = {
            labels.forEach { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = FetchTheme.colors.Player.TextSecondary,
                    maxLines = 1,
                    // The bar already speaks its position; the bubble names the band a seek lands in.
                    modifier = Modifier.clearAndSetSemantics { }
                )
            }
        },
        modifier = Modifier.fillMaxWidth()
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        layout(width, 0) {
            var nextFreeX = 0
            placeables.forEachIndexed { index, placeable ->
                val segment = segments[index]
                val left = (segment.start * width).roundToInt()
                val bandWidth = ((segment.end - segment.start) * width).roundToInt()
                if (placeable.width > bandWidth) return@forEachIndexed
                val x = left + (bandWidth - placeable.width) / 2
                // Overlapping bands (an outro inside the credits) keep only the first label.
                if (x < nextFreeX) return@forEachIndexed
                placeable.place(x, -liftPx - placeable.height)
                nextFreeX = x + placeable.width
            }
        }
    }
}

@Composable
private fun PlayerClockOverlay(
    currentPosition: Long,
    duration: Long,
    playbackSpeed: Float,
    isLive: Boolean = false
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val context = LocalContext.current
    val timeFormatter = remember(context) { DateFormat.getTimeFormat(context) }

    LaunchedEffect(Unit) {
        while (true) {
            val current = System.currentTimeMillis()
            nowMs = current
            val delayMs = (1_000L - (current % 1_000L)).coerceAtLeast(250L)
            delay(delayMs)
        }
    }

    val effectiveSpeed = playbackSpeed.takeIf { it > 0f } ?: 1f
    val remainingMediaMs = (duration - currentPosition).coerceAtLeast(0L)
    val remainingMs = kotlin.math.ceil(remainingMediaMs.toDouble() / effectiveSpeed.toDouble()).toLong()
    val endTimeText = if (duration > 0L) {
        timeFormatter.format(Date(nowMs + remainingMs))
    } else {
        "--:--"
    }

    Column(
        modifier = Modifier
            .padding(horizontal = FetchTheme.spacing.xxs, vertical = FetchTheme.spacing.xxs),
        horizontalAlignment = Alignment.End
    ) {
        Text(
            text = timeFormatter.format(Date(nowMs)),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = FetchTheme.colors.Player.TextPrimary
        )
        if (!isLive) {
            Text(
                text = stringResource(R.string.player_ends_at, endTimeText),
                style = MaterialTheme.typography.labelMedium,
                color = FetchTheme.colors.Player.TextSecondary
            )
        }
    }
}

@Composable
private fun PlayerClockOverlayHost(viewModel: PlayerViewModel, playbackSpeed: Float) {
    val playbackTimeline by viewModel.playbackTimeline.collectAsStateWithLifecycle()

    PlayerClockOverlay(
        currentPosition = playbackTimeline.currentPosition,
        duration = playbackTimeline.duration,
        playbackSpeed = playbackSpeed,
        isLive = playbackTimeline.isLive
    )
}

@Composable
private fun SubtitleTimingDialogHost(
    viewModel: PlayerViewModel,
    modifier: Modifier = Modifier,
    subtitleDelayMs: Int,
    selectedAddonSubtitle: Subtitle?,
    cues: List<SubtitleSyncCue>,
    capturedVideoMs: Long?,
    statusMessage: String?,
    errorMessage: String?,
    isLoadingCues: Boolean,
    onCaptureNow: () -> Unit,
    onCueSelected: (SubtitleSyncCue) -> Unit,
    onClose: () -> Unit
) {
    val playbackTimeline by viewModel.playbackTimeline.collectAsStateWithLifecycle()

    SubtitleTimingDialog(
        modifier = modifier,
        currentPositionMs = playbackTimeline.currentPosition,
        subtitleDelayMs = subtitleDelayMs,
        selectedAddonSubtitle = selectedAddonSubtitle,
        cues = cues,
        capturedVideoMs = capturedVideoMs,
        statusMessage = statusMessage,
        errorMessage = errorMessage,
        isLoadingCues = isLoadingCues,
        onCaptureNow = onCaptureNow,
        onCueSelected = onCueSelected,
        onClose = onClose
    )
}

@Composable
private fun AspectRatioIndicator(text: String) {
    val customAspectPainter = rememberRawSvgPainter(R.raw.ic_player_aspect_ratio)

    // Floating pill indicator for aspect ratio changes, announced so TalkBack hears the new mode.
    Row(
        modifier = Modifier
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .background(
                color = FetchTheme.colors.Player.ScrimStrong,
                shape = RoundedCornerShape(FetchTheme.spacing.xl)
            )
            .padding(horizontal = FetchTheme.spacing.lg, vertical = FetchTheme.spacing.md),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Icon background circle
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(
                    color = FetchPrimitives.neutral750,
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = customAspectPainter,
                contentDescription = null,
                tint = FetchTheme.colors.Player.TextPrimary,
                modifier = Modifier.size(20.dp)
            )
        }

        Spacer(modifier = Modifier.width(FetchTheme.spacing.md))

        Text(
            text = text,
            style = FetchTheme.textStyles.titleStrong,
            color = FetchTheme.colors.Player.TextPrimary
        )
    }
}

@Composable
private fun StreamSourceIndicator(text: String) {
    Row(
        modifier = Modifier
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .background(
                color = FetchTheme.colors.Player.ScrimStrong,
                shape = RoundedCornerShape(FetchTheme.radii.xl)
            )
            .padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = FetchTheme.colors.Player.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PlayerEngineSwitchIndicator(
    title: String?,
    message: String
) {
    Column(
        modifier = Modifier
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .clip(RoundedCornerShape(FetchTheme.radii.xl))
            .background(FetchTheme.colors.Player.ScrimStrong)
            .padding(horizontal = FetchTheme.spacing.xl, vertical = FetchTheme.spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (title != null) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.SwapHoriz,
                    contentDescription = null,
                    tint = FetchTheme.colors.Player.TextPrimary,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = title,
                    style = FetchTheme.textStyles.titleStrong,
                    color = FetchTheme.colors.Player.TextPrimary
                )
            }

            Spacer(modifier = Modifier.height(FetchTheme.spacing.sm))
        }

        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = FetchTheme.colors.Player.TextSecondary,
            textAlign = TextAlign.Center
        )
    }
}

private enum class SubtitleDelayFocusTarget {
    SLIDER,
    RESET,
    SYNC_LINE
}

@Composable
private fun SubtitleDelayOverlay(
    subtitleDelayMs: Int,
    isResetButtonFocused: Boolean,
    isSyncLineButtonFocused: Boolean,
    isSliderFocused: Boolean,
    onResetDelay: () -> Unit,
    onOpenSyncByLine: () -> Unit,
    resetFocusRequester: FocusRequester,
    syncLineFocusRequester: FocusRequester,
    onResetFocused: () -> Unit = {},
    onSyncLineFocused: () -> Unit = {}
) {
    val fraction = ((subtitleDelayMs - SUBTITLE_DELAY_MIN_MS).toFloat() /
        (SUBTITLE_DELAY_MAX_MS - SUBTITLE_DELAY_MIN_MS).toFloat()).coerceIn(0f, 1f)
    val sliderAccent = if (isSliderFocused) FetchTheme.colors.Secondary else FetchTheme.colors.Player.TextSecondary

    Column(
        modifier = Modifier
            .fillMaxWidth(0.6f)
            .clip(RoundedCornerShape(FetchTheme.radii.xl))
            .background(FetchTheme.colors.PlayerOverlay)
            .padding(horizontal = FetchTheme.spacing.xl, vertical = FetchTheme.spacing.lg)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.player_subtitle_delay),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = FetchTheme.colors.Player.TextPrimary
            )
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = formatSubtitleDelay(subtitleDelayMs),
                    style = MaterialTheme.typography.titleLarge,
                    color = FetchTheme.colors.Player.TextPrimary
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(FetchTheme.spacing.xl)
        ) {
            val thumbWidth = 22.dp
            val thumbOffset = (maxWidth - thumbWidth) * fraction

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(FetchTheme.spacing.xs)
                    .clip(RoundedCornerShape(FetchTheme.radii.xxs))
                    .align(AbsoluteAlignment.CenterLeft)
                    .background(FetchTheme.colors.Player.Track)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(5) { index ->
                    val tickHeight = if (index == 2) 13.dp else 9.dp
                    Box(
                        modifier = Modifier
                            .width(FetchTheme.spacing.hairline)
                            .height(tickHeight)
                            .background(sliderAccent.copy(alpha = if (isSliderFocused) 0.52f else 0.22f))
                    )
                }
            }

            Box(
                modifier = Modifier
                    .absoluteOffset(x = thumbOffset)
                    .align(AbsoluteAlignment.CenterLeft)
                    .width(thumbWidth)
                    .height(FetchTheme.spacing.sm)
                    .clip(RoundedCornerShape(FetchTheme.radii.sm))
                    .background(sliderAccent.copy(alpha = 0.95f))
            )
        }

        Spacer(modifier = Modifier.height(FetchTheme.spacing.lg))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Card(
                onClick = onResetDelay,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(resetFocusRequester)
                    .onFocusChanged { focusState ->
                        if (focusState.isFocused) {
                            onResetFocused()
                        }
                    },
                colors = CardDefaults.colors(
                    containerColor = if (isResetButtonFocused) {
                        FetchTheme.colors.Player.Focus
                    } else {
                        FetchTheme.colors.Player.Control
                    },
                    focusedContainerColor = FetchTheme.colors.Player.Focus
                ),
                shape = CardDefaults.shape(RoundedCornerShape(FetchTheme.radii.md))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.sm),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.subtitle_delay_reset),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = if (isResetButtonFocused) FetchTheme.colors.Player.OnFocus else FetchTheme.colors.Player.TextPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
            }

            Card(
                onClick = onOpenSyncByLine,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(syncLineFocusRequester)
                    .onFocusChanged { focusState ->
                        if (focusState.isFocused) {
                            onSyncLineFocused()
                        }
                    },
                colors = CardDefaults.colors(
                    containerColor = if (isSyncLineButtonFocused) {
                        FetchTheme.colors.Player.Focus
                    } else {
                        FetchTheme.colors.Player.Control
                    },
                    focusedContainerColor = FetchTheme.colors.Player.Focus
                ),
                shape = CardDefaults.shape(RoundedCornerShape(FetchTheme.radii.md))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.sm),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.player_sync_line),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = if (isSyncLineButtonFocused) FetchTheme.colors.Player.OnFocus else FetchTheme.colors.Player.TextPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun ErrorOverlay(
    display: PlayerErrorDisplay,
    showSwitchToMpvAction: Boolean = false,
    /** The other engine's button: "Switch to mpv player", or "Switch to ExoPlayer" from mpv. */
    switchEngineLabel: String? = null,
    onSwitchToMpv: (() -> Unit)? = null,
    onBack: () -> Unit,
    showRecoveryActions: Boolean = false,
    onRetry: () -> Unit = {},
    onTryNextSource: () -> Unit = {},
    onAllSources: () -> Unit = {}
) {
    val exitFocusRequester = remember { FocusRequester() }
    val mpvFocusRequester = remember { FocusRequester() }
    val retryFocusRequester = remember { FocusRequester() }
    // A stream that failed mid-playback offers Retry, Try next source and All sources instead.
    val onSwitchMpvAction = onSwitchToMpv.takeIf { showSwitchToMpvAction && !showRecoveryActions }
    // The other engine stays on offer beside the recovery actions: a stream mpv fails on
    // mid-playback may play on ExoPlayer, and the reverse (#767).
    val onSwitchEngineInRecovery = onSwitchToMpv.takeIf { showSwitchToMpvAction && showRecoveryActions }
    val targetFocusRequester = when {
        showRecoveryActions -> retryFocusRequester
        onSwitchMpvAction != null -> mpvFocusRequester
        else -> exitFocusRequester
    }
    val focusKey = Pair(onSwitchMpvAction != null, showRecoveryActions)

    var targetButtonPlaced by remember(focusKey) { mutableStateOf(false) }
    var mpvFocused by remember(focusKey) { mutableStateOf(false) }
    var exitFocused by remember(focusKey) { mutableStateOf(false) }
    var recoveryFocused by remember(focusKey) { mutableStateOf(false) }
    val hasOverlayFocus = mpvFocused || exitFocused || recoveryFocused

    LaunchedEffect(targetButtonPlaced, focusKey) {
        if (!targetButtonPlaced) return@LaunchedEffect
        val focused = targetFocusRequester.requestFocusAfterFrames(frames = 0)
        if (!focused) {
            targetFocusRequester.requestFocusAfterFrames(frames = 2)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FetchTheme.colors.Player.ScrimStrong)
            .zIndex(3f)
            .onPreviewKeyEvent { event ->
                if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                val isDirection = when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN,
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT -> true
                    else -> false
                }
                if (!isDirection || hasOverlayFocus) return@onPreviewKeyEvent false
                runCatching { targetFocusRequester.requestFocus() }.isSuccess
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.focusGroup(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg)
        ) {
            // Plain words first (#406): what happened, then what to do. The code, HTTP status
            // or decoder name only follows in a small detail line, for reports.
            val headline = display.kind?.let { stringResource(it.headline) }
                ?: display.plainHeadline.orEmpty()
            // A message already in plain words still gets a next step, unless it carries one.
            val advice = stringResource((display.kind ?: PlayerErrorKind.GENERIC).advice)
                .takeUnless { display.kind == null && headline.contains(it) }
            Text(
                text = headline,
                style = MaterialTheme.typography.headlineMedium,
                color = FetchTheme.colors.Player.TextPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .testTag(PLAYER_ERROR_HEADLINE_TAG)
                    // Focus goes to a button, so the headline says what went wrong (#739).
                    .semantics { liveRegion = LiveRegionMode.Assertive }
                    .padding(horizontal = FetchTheme.spacing.xxl)
            )

            if (advice != null) {
                Text(
                    text = advice,
                    style = MaterialTheme.typography.bodyLarge,
                    color = FetchTheme.colors.Player.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = FetchTheme.spacing.xxl)
                )
            }

            display.detail?.let { detail ->
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = FetchTheme.colors.Player.TextTertiary,
                    textAlign = TextAlign.Center,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .testTag(PLAYER_ERROR_DETAIL_TAG)
                        .padding(horizontal = FetchTheme.spacing.xxl)
                )
            }

            Spacer(modifier = Modifier.height(FetchTheme.spacing.lg))

            if (showRecoveryActions) {
                Row(
                    modifier = Modifier.onFocusChanged { recoveryFocused = it.hasFocus },
                    horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PlayerOverlayButton(
                        text = stringResource(R.string.action_retry),
                        onClick = onRetry,
                        primary = true,
                        modifier = Modifier
                            .focusRequester(retryFocusRequester)
                            .onPlaced { targetButtonPlaced = true }
                    )
                    PlayerOverlayButton(
                        text = stringResource(R.string.player_error_try_next_source),
                        onClick = onTryNextSource,
                        primary = false
                    )
                    PlayerOverlayButton(
                        text = stringResource(R.string.player_error_all_sources),
                        onClick = onAllSources,
                        primary = false
                    )
                    if (onSwitchEngineInRecovery != null) {
                        PlayerOverlayButton(
                            text = switchEngineLabel ?: stringResource(R.string.player_switch_to_mpv),
                            onClick = onSwitchEngineInRecovery,
                            primary = false
                        )
                    }
                }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // A stream that failed before its first frame can still be tried again: a
                    // timeout or a busy debrid link often plays on the second attempt (#776).
                    PlayerOverlayButton(
                        text = stringResource(R.string.action_retry),
                        onClick = onRetry,
                        primary = false,
                        modifier = Modifier.onFocusChanged { recoveryFocused = it.isFocused }
                    )
                    if (onSwitchMpvAction != null) {
                        PlayerOverlayButton(
                            text = switchEngineLabel ?: stringResource(R.string.player_switch_to_mpv),
                            onClick = onSwitchMpvAction,
                            primary = true,
                            modifier = Modifier
                                .focusRequester(mpvFocusRequester)
                                .onPlaced { targetButtonPlaced = true }
                                .onFocusChanged { mpvFocused = it.isFocused }
                                .focusProperties {
                                    right = exitFocusRequester
                                }
                        )
                    }
                    PlayerOverlayButton(
                        text = stringResource(R.string.player_error_choose_source),
                        onClick = onBack,
                        primary = onSwitchMpvAction == null,
                        modifier = Modifier
                            .focusRequester(exitFocusRequester)
                            .onPlaced {
                                if (onSwitchMpvAction == null) targetButtonPlaced = true
                            }
                            .onFocusChanged { exitFocused = it.isFocused }
                            .focusProperties {
                                left = if (onSwitchMpvAction != null) {
                                    mpvFocusRequester
                                } else {
                                    FocusRequester.Default
                                }
                            }
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlayerOverlayButton(
    text: String,
    onClick: () -> Unit,
    primary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val shape = RoundedCornerShape(FetchTheme.spacing.xxl)
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        colors = ButtonDefaults.colors(
            // The primary action carries the accent at rest and keeps it on focus, where the
            // white ring marks it; any other button turns white on focus, never accent.
            containerColor = if (primary) FetchTheme.colors.Secondary else FetchTheme.colors.BackgroundCard,
            focusedContainerColor = if (primary) FetchTheme.colors.Secondary else FetchTheme.colors.Player.Focus,
            contentColor = if (primary) FetchTheme.colors.OnSecondary else FetchTheme.colors.TextPrimary,
            focusedContentColor = if (primary) FetchTheme.colors.OnSecondary else FetchTheme.colors.Player.OnFocus
        ),
        shape = ButtonDefaults.shape(shape = shape),
        border = ButtonDefaults.border(
            focusedBorder = Border(
                border = FetchTheme.focusRing.border(),
                shape = shape
            )
        ),
        contentPadding = PaddingValues(
            horizontal = FetchTheme.spacing.lg,
            vertical = 14.dp
        ),
        scale = ButtonDefaults.scale()
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** The speed list, a [PlayerChoiceListDialog]. Focus starts on the step nearest the current speed. */
@Composable
private fun SpeedSelectionDialog(
    currentSpeed: Float,
    onSpeedSelected: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    val nearestIndex = remember(currentSpeed) {
        PLAYBACK_SPEEDS.indices.minByOrNull { index ->
            abs(PLAYBACK_SPEEDS[index] - currentSpeed)
        } ?: 0
    }
    PlayerChoiceListDialog(
        title = stringResource(R.string.player_speed_title),
        labels = PLAYBACK_SPEEDS.map { speed ->
            if (speed == 1f) stringResource(R.string.player_speed_normal) else formatSpeedLabel(speed)
        },
        selectedIndex = PLAYBACK_SPEEDS.indexOfFirst { isPlaybackSpeedSelected(it, currentSpeed) },
        initialFocusIndex = nearestIndex,
        onSelected = { index -> onSpeedSelected(PLAYBACK_SPEEDS[index]) },
        onDismiss = onDismiss
    )
}

/**
 * A row in a choice dialog, in the side panels' selected-row style: the row in use keeps the
 * selected fill and a check, and focus is the ring (#938).
 */
@Composable
private fun ChoiceItem(
    modifier: Modifier = Modifier,
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    PlayerChoiceRow(label = label, selected = isSelected, onClick = onClick, modifier = modifier)
}

/**
 * The sleep timer list: Off, then each duration, then the end of this title. Focus starts on Off
 * while a timer runs, so cancelling it is the button then OK; with no timer it starts on the first
 * duration.
 */
@Composable
private fun SleepTimerChoiceDialog(isMovie: Boolean, running: SleepTimerLabel?, viewModel: PlayerViewModel) {
    val choices = SleepTimer.LIST_CHOICES
    val current = remember { viewModel.currentSleepTimerChoice() }
    var pickingCustom by remember { mutableStateOf(false) }
    // The title says what is left on a running timer ("Sleep timer · 23 min left"), #776.
    val title = listOfNotNull(
        stringResource(R.string.player_sleep_timer),
        running?.let { sleepTimerButtonLabel(it, isMovie) }
    ).distinct().joinToString(" · ")
    if (pickingCustom) {
        val minutes = SLEEP_TIMER_CUSTOM_MINUTES
        val currentMinutes = (current as? SleepTimerChoice.Minutes)?.minutes
        PlayerChoiceListDialog(
            title = stringResource(R.string.player_sleep_timer_custom),
            labels = minutes.map { pluralStringResource(R.plurals.player_sleep_timer_choice_minutes, it, it) },
            selectedIndex = minutes.indexOf(currentMinutes),
            initialFocusIndex = minutes.indexOf(currentMinutes).takeIf { it >= 0 } ?: minutes.indexOf(SLEEP_TIMER_CUSTOM_START_MINUTES),
            onSelected = { index -> viewModel.onEvent(PlayerEvent.OnSelectSleepTimer(SleepTimerChoice.Minutes(minutes[index]))) },
            onDismiss = { pickingCustom = false }
        )
        return
    }
    val labels = choices.map { choice ->
        when (choice) {
            null -> stringResource(R.string.player_sleep_timer_off)
            is SleepTimerChoice.Minutes -> pluralStringResource(
                R.plurals.player_sleep_timer_choice_minutes, choice.minutes, choice.minutes
            )
            SleepTimerChoice.EndOfTitle -> stringResource(
                if (isMovie) R.string.player_sleep_timer_choice_end_of_movie
                else R.string.player_sleep_timer_choice_end_of_episode
            )
        }
    }
    // A duration not on the list was picked from Custom, so Custom is the selected row.
    val customIndex = choices.size
    val selectedIndex = when {
        current is SleepTimerChoice.Minutes && current !in choices -> customIndex
        else -> choices.indexOf(current).coerceAtLeast(0)
    }
    PlayerChoiceListDialog(
        title = title,
        labels = labels + stringResource(R.string.player_sleep_timer_custom),
        selectedIndex = selectedIndex,
        initialFocusIndex = if (current == null) 1 else 0,
        onSelected = { index ->
            if (index == customIndex) pickingCustom = true
            else viewModel.onEvent(PlayerEvent.OnSelectSleepTimer(choices[index]))
        },
        onDismiss = { viewModel.onEvent(PlayerEvent.OnDismissChoiceDialog) }
    )
}

/** Custom sleep timer lengths: every 5 minutes up to four hours. */
private val SLEEP_TIMER_CUSTOM_MINUTES: List<Int> = (5..240 step 5).toList()
private const val SLEEP_TIMER_CUSTOM_START_MINUTES = 30

/** The aspect list: Fit first, then the other modes. Focus starts on the mode in use. */
@Composable
private fun AspectChoiceDialog(
    current: AspectMode,
    onSelected: (AspectMode) -> Unit,
    onDismiss: () -> Unit
) {
    val modes = AspectMode.entries
    val selected = modes.indexOf(current).coerceAtLeast(0)
    PlayerChoiceListDialog(
        title = stringResource(R.string.cd_aspect_ratio),
        labels = modes.map { stringResource(it.labelResId) },
        selectedIndex = selected,
        initialFocusIndex = selected,
        onSelected = { index -> onSelected(modes[index]) },
        onDismiss = onDismiss
    )
}

/** Auto, then the stream's heights, highest first (#775). Focus starts on the choice in use. */
@Composable
private fun VideoQualityChoiceDialog(
    options: List<Int>,
    current: Int,
    onSelected: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val choices = listOf(VideoQualityPolicy.AUTO) + options
    val autoLabel = stringResource(R.string.player_video_quality_auto)
    val selected = choices.indexOf(current).coerceAtLeast(0)
    PlayerChoiceListDialog(
        title = stringResource(R.string.player_video_quality),
        labels = choices.map { if (it == VideoQualityPolicy.AUTO) autoLabel else VideoQualityPolicy.heightLabel(it) },
        selectedIndex = selected,
        initialFocusIndex = selected,
        onSelected = { index -> onSelected(choices[index]) },
        onDismiss = onDismiss
    )
}

/**
 * A short single-choice list (speed, sleep timer, aspect) in a small centred dialog. These stay
 * dialogs rather than side panels: they are a few quick picks opened from the More menu, and the
 * dialog window already traps focus, closes on Back and hands focus back when it goes. Their
 * title and rows use the side panels' styles (#938).
 */
@Composable
private fun PlayerChoiceListDialog(
    title: String,
    labels: List<String>,
    selectedIndex: Int,
    initialFocusIndex: Int,
    onSelected: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val focusIndex = initialFocusIndex.coerceIn(0, (labels.size - 1).coerceAtLeast(0))
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = focusIndex)
    val focusRequesters = remember(labels.size) { List(labels.size) { FocusRequester() } }

    Dialog(onDismissRequest = onDismiss) {
        // Inside the dialog's own window, retried over a few frames: the list items are not
        // attached yet on the first frame, and a single request outside the Dialog could miss.
        LaunchedEffect(Unit) {
            focusRequesters.getOrNull(focusIndex)?.requestFocusAfterFrames(frames = 1)
        }
        Box(
            modifier = Modifier
                .width(300.dp)
                .clip(RoundedCornerShape(FetchTheme.radii.xl))
                .background(FetchTheme.colors.BackgroundElevated)
        ) {
            Column(modifier = Modifier.padding(FetchTheme.spacing.xl)) {
                PlayerPanelTitle(
                    text = title,
                    modifier = Modifier.padding(bottom = FetchTheme.spacing.lg)
                )
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
                    contentPadding = PaddingValues(top = FetchTheme.spacing.xs)
                ) {
                    itemsIndexed(labels) { index, label ->
                        ChoiceItem(
                            modifier = Modifier.focusRequester(focusRequesters[index]),
                            label = label,
                            isSelected = index == selectedIndex,
                            onClick = { onSelected(index) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DialogButton(
    text: String,
    onClick: () -> Unit,
    isPrimary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        colors = ButtonDefaults.colors(
            containerColor = if (isPrimary) FetchTheme.colors.Secondary else FetchTheme.colors.BackgroundCard,
            contentColor = if (isPrimary) FetchTheme.colors.OnSecondary else FetchTheme.colors.TextSecondary,
            focusedContainerColor = if (isPrimary) FetchTheme.colors.SecondaryVariant else FetchTheme.colors.FocusBackground,
            focusedContentColor = if (isPrimary) FetchTheme.colors.OnSecondaryVariant else FetchTheme.colors.Primary
        ),
        border = ButtonDefaults.border(
            focusedBorder = Border(
                border = if (isPrimary) {
                    BorderStroke(FetchTheme.spacing.xxs, FetchTheme.colors.SecondaryVariant)
                } else {
                    FetchTheme.focusRing.border()
                },
                shape = RoundedCornerShape(FetchTheme.radii.md)
            )
        ),
        shape = ButtonDefaults.shape(RoundedCornerShape(FetchTheme.radii.md)),
        scale = ButtonDefaults.scale(focusedScale = 1f)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun formatSpeedLabel(rate: Float): String = stringResource(
    R.string.playback_speed_value,
    if (rate % 1f == 0f) rate.toInt().toString() else rate.toString()
)

internal fun formatTime(millis: Long): String {
    if (millis <= 0) return "0:00"

    val hours = TimeUnit.MILLISECONDS.toHours(millis)
    val minutes = TimeUnit.MILLISECONDS.toMinutes(millis) % 60
    val seconds = TimeUnit.MILLISECONDS.toSeconds(millis) % 60

    return if (hours > 0) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.getDefault(), "%d:%02d", minutes, seconds)
    }
}

/** The subtitle delay in seconds, signed, as "+1.500s"; the delay overlay and the subtitle panel share it. */
internal fun formatSubtitleDelay(delayMs: Int): String {
    return String.format(Locale.US, "%+.3fs", delayMs / 1000f)
}

/**
 * Buffering indicator extracted into its own composable to isolate
 * recomposition scope. When [isBuffering] toggles, only this subtree
 * is recomposed — the rest of [PlayerScreen] is skipped by Compose.
 */
@Composable
private fun PlayerBufferingIndicator(
    isBuffering: Boolean,
    showLoadingOverlay: Boolean,
    /** Says why it is waiting, when the network dropped (#934). */
    waitingForNetwork: Boolean = false
) {
    if (waitingForNetwork) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                // The loading overlay draws its own spinner; only the reason is added over it.
                if (!showLoadingOverlay) LoadingIndicator()
                Text(
                    text = stringResource(R.string.player_waiting_for_network),
                    style = MaterialTheme.typography.titleSmall,
                    color = FetchTheme.colors.Player.TextPrimary,
                    modifier = Modifier
                        .padding(top = FetchTheme.spacing.md)
                        .clip(RoundedCornerShape(FetchTheme.radii.sm))
                        .background(FetchTheme.colors.Player.ScrimStrong)
                        .padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.xs)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }
        return
    }
    if (!isBuffering || showLoadingOverlay) return

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        LoadingIndicator()
    }
}

private val SEEK_BAR_PLAYHEAD_RADIUS = 6.dp
private val SEEK_BAR_FOCUSED_PLAYHEAD_RADIUS = 10.dp
/**
 * How long the Skip pill or next-episode card keeps the focus it takes on its own before
 * handing it back to the container, so OK pauses again instead of skipping (#785).
 */
private const val TRANSPORT_OVERLAY_FOCUS_HOLD_MS = 8_000L
private const val PREFER_NEXT_TIME_DELAY_MS = 4_000L
private const val PREFER_NEXT_TIME_VISIBLE_MS = 12_000L
/** How long the resume prompt stays up unanswered; playback carries on at the synced position. */
private const val RESUME_CHOICE_VISIBLE_MS = 20_000L
private const val PREFER_NEXT_TIME_MAX_AGE_MS = 3 * 60_000L

private fun isConfirmKey(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
    keyCode == KeyEvent.KEYCODE_ENTER ||
    keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

private fun isSystemVolumeKey(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_VOLUME_UP,
    KeyEvent.KEYCODE_VOLUME_DOWN,
    KeyEvent.KEYCODE_VOLUME_MUTE,
    KeyEvent.KEYCODE_MUTE -> true
    else -> false
}

/**
 * The remote's media keys, the same from the main handler and over the pause and subtitle-delay
 * overlays (#713). Toggles ignore key repeat, and a held FF/Rewind previews like the D-pad and
 * seeks once on release instead of seeking on every repeat (#711).
 */
private fun handleTransportKey(event: KeyEvent, uiState: PlayerUiState, viewModel: PlayerViewModel): Boolean {
    val firstPress = event.repeatCount == 0
    if (event.action == KeyEvent.ACTION_UP) {
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND -> viewModel.onEvent(PlayerEvent.OnCommitKeySeek)
        }
        return true
    }
    if (event.action != KeyEvent.ACTION_DOWN) return true
    when (event.keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (firstPress) viewModel.onEvent(PlayerEvent.OnPlayPause)
        // Guard on play intent, not uiState.isPlaying: ExoPlayer reports
        // isPlaying=false while buffering even though it will resume.
        KeyEvent.KEYCODE_MEDIA_PLAY -> viewModel.onEvent(PlayerEvent.OnPlay)
        // Stop only ever pauses; it must never resume a paused player.
        KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_STOP -> viewModel.onEvent(PlayerEvent.OnPause)
        // With chapters, Next / Previous step through them; past the last chapter Next
        // still plays the next episode, and without chapters Previous restarts.
        KeyEvent.KEYCODE_MEDIA_NEXT -> if (firstPress) viewModel.onEvent(PlayerEvent.OnNextChapter(orNextEpisode = true))
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (firstPress) viewModel.onEvent(PlayerEvent.OnPreviousChapter(orRestart = true))
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
        KeyEvent.KEYCODE_MEDIA_REWIND -> viewModel.onEvent(
            PlayerEvent.OnPreviewSeekBy(
                PlayerScrubRates.deltaMsForKeyRepeat(
                    repeatCount = event.repeatCount,
                    forward = event.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                    steps = uiState.seekSteps
                )
            )
        )
        // Skip keys move one step, the same as the transport's skip buttons.
        KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> viewModel.onEvent(PlayerEvent.OnSeekForward)
        KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> viewModel.onEvent(PlayerEvent.OnSeekBackward)
    }
    return true
}

/**
 * Whether the speed list's [speed] is the one playing. A tolerance, not float equality: the
 * engine can hand back 1.2499999 for 1.25, which left the list with no check mark.
 */
internal fun isPlaybackSpeedSelected(speed: Float, currentSpeed: Float): Boolean =
    abs(speed - currentSpeed) < PLAYBACK_SPEED_MATCH_TOLERANCE

private const val PLAYBACK_SPEED_MATCH_TOLERANCE = 0.01f

/** Keys that toggle or seek playback, held back while the loading overlay is up (#785). */
private fun isLoadingGatedTransportKey(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_CENTER,
    KeyEvent.KEYCODE_ENTER,
    KeyEvent.KEYCODE_NUMPAD_ENTER,
    KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_RIGHT,
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    KeyEvent.KEYCODE_MEDIA_PLAY,
    KeyEvent.KEYCODE_MEDIA_PAUSE,
    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
    KeyEvent.KEYCODE_MEDIA_REWIND,
    KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
    KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> true
    else -> false
}

private fun isTransportMediaKey(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    KeyEvent.KEYCODE_MEDIA_PLAY,
    KeyEvent.KEYCODE_MEDIA_PAUSE,
    KeyEvent.KEYCODE_MEDIA_STOP,
    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
    KeyEvent.KEYCODE_MEDIA_REWIND,
    KeyEvent.KEYCODE_MEDIA_NEXT,
    KeyEvent.KEYCODE_MEDIA_PREVIOUS,
    KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
    KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> true
    else -> false
}
