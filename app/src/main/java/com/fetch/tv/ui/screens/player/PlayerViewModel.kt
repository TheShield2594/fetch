@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.exoplayer.ExoPlayer
import com.fetch.tv.core.player.StreamAutoPlayPolicy
import com.fetch.tv.core.tracking.TrackingScrobbleCoordinator
import com.fetch.tv.data.local.AudioDelayRouteDataStore
import com.fetch.tv.data.local.PlayerSettingsDataStore
import com.fetch.tv.data.local.DeviceLocalPlayerPreferences
import com.fetch.tv.data.local.MDBListSettingsDataStore
import com.fetch.tv.data.local.StreamLinkCacheDataStore
import com.fetch.tv.data.local.StreamBadgeSettingsDataStore
import com.fetch.tv.data.repository.ParentalGuideRepository
import com.fetch.tv.data.repository.MDBListRepository
import com.fetch.tv.data.repository.SkipIntroRepository
import com.fetch.tv.data.repository.TraktEpisodeMappingService
import com.fetch.tv.domain.repository.AddonRepository
import com.fetch.tv.domain.repository.MetaRepository
import com.fetch.tv.domain.repository.StreamRepository
import com.fetch.tv.domain.repository.WatchProgressRepository
import com.fetch.tv.core.tmdb.TmdbService
import com.fetch.tv.core.tmdb.TmdbMetadataService
import com.fetch.tv.data.local.TmdbSettingsDataStore
import com.fetch.tv.data.local.TraktAuthDataStore
import com.fetch.tv.data.local.TraktSettingsDataStore
import com.fetch.tv.data.local.TrailerSettingsDataStore
import com.fetch.tv.data.local.WatchedSeriesStateHolder
import com.fetch.tv.data.repository.TraktRelatedService
import com.fetch.tv.data.trailer.TrailerService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.fetch.tv.R
import javax.inject.Inject

@HiltViewModel
class PlayerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val watchProgressRepository: WatchProgressRepository,
    private val metaRepository: MetaRepository,
    private val streamRepository: StreamRepository,
    private val addonRepository: AddonRepository,
    private val subtitleRepository: com.fetch.tv.domain.repository.SubtitleRepository,
    private val parentalGuideRepository: ParentalGuideRepository,
    private val trackingScrobbleCoordinator: TrackingScrobbleCoordinator,
    private val traktEpisodeMappingService: TraktEpisodeMappingService,
    private val skipIntroRepository: SkipIntroRepository,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val deviceLocalPlayerPreferences: DeviceLocalPlayerPreferences,
    private val streamLinkCacheDataStore: StreamLinkCacheDataStore,
    private val bestMatchCacheDataStore: com.fetch.tv.data.local.BestMatchCacheDataStore,
    private val episodeQueueStore: com.fetch.tv.data.local.EpisodeQueueStore,
    private val streamBadgeSettingsDataStore: StreamBadgeSettingsDataStore,
    private val bingeGroupCacheDataStore: com.fetch.tv.data.local.BingeGroupCacheDataStore,
    private val layoutPreferenceDataStore: com.fetch.tv.data.local.LayoutPreferenceDataStore,
    private val episodeShufflePlayback: com.fetch.tv.core.player.EpisodeShufflePlayback,
    private val watchedItemsPreferences: com.fetch.tv.data.local.WatchedItemsPreferences,
    private val watchedSeriesStateHolder: WatchedSeriesStateHolder,
    private val trackPreferenceDataStore: com.fetch.tv.data.local.TrackPreferenceDataStore,
    private val audioDelayRouteDataStore: AudioDelayRouteDataStore,
    private val tmdbService: TmdbService,
    private val tmdbMetadataService: TmdbMetadataService,
    private val tmdbSettingsDataStore: TmdbSettingsDataStore,
    private val mdbListRepository: MDBListRepository,
    private val mdbListSettingsDataStore: MDBListSettingsDataStore,
    private val trailerPlayerPool: com.fetch.tv.core.player.TrailerPlayerPool,
    private val trailerService: TrailerService,
    private val trailerSettingsDataStore: TrailerSettingsDataStore,
    private val themeDataStore: com.fetch.tv.data.local.ThemeDataStore,
    private val traktRelatedService: TraktRelatedService,
    private val traktAuthDataStore: TraktAuthDataStore,
    private val traktSettingsDataStore: TraktSettingsDataStore,
    private val simklRelatedService: com.fetch.tv.data.simkl.SimklRelatedService,
    private val simklAuthRepository: com.fetch.tv.data.simkl.SimklAuthRepository,
    private val youTubeStreamResolver: com.fetch.tv.core.streams.YouTubeStreamResolver,
    private val streamBadgePresentation: com.fetch.tv.core.streams.StreamBadgePresentation,
    private val externalPlaybackTracker: com.fetch.tv.core.player.ExternalPlaybackTracker,
    private val subtitleFileCache: com.fetch.tv.core.player.SubtitleFileCache,
    private val tvRecommendationManager: com.fetch.tv.core.recommendations.TvRecommendationManager,
    private val serverPlayback: com.fetch.tv.data.mediaserver.ServerPlayback,
    private val serverStreams: com.fetch.tv.data.mediaserver.ServerStreams,
    parentalControls: com.fetch.tv.core.parental.ParentalControls,
    screenTime: com.fetch.tv.core.parental.ScreenTimeManager,
    sleepTimer: com.fetch.tv.core.player.SleepTimer,
    profileManager: com.fetch.tv.core.profile.ProfileManager,
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {

    init {
        // Release trailer player codec resources so the full-screen player can
        // claim hardware decoders without contention (prevents black screen).
        trailerPlayerPool.yield()
        // Home's posters make room for the video buffer until this player closes.
        com.fetch.tv.core.memory.PlaybackImageCacheCap.get(context).acquire(this)
    }

    internal val controller = PlayerRuntimeController(
        context = context,
        watchProgressRepository = watchProgressRepository,
        metaRepository = metaRepository,
        streamRepository = streamRepository,
        addonRepository = addonRepository,
        subtitleRepository = subtitleRepository,
        parentalGuideRepository = parentalGuideRepository,
        trackingScrobbleCoordinator = trackingScrobbleCoordinator,
        traktEpisodeMappingService = traktEpisodeMappingService,
        skipIntroRepository = skipIntroRepository,
        playerSettingsDataStore = playerSettingsDataStore,
        deviceLocalPlayerPreferences = deviceLocalPlayerPreferences,
        streamLinkCacheDataStore = streamLinkCacheDataStore,
        bestMatchCacheDataStore = bestMatchCacheDataStore,
        episodeQueueStore = episodeQueueStore,
        streamBadgeSettingsDataStore = streamBadgeSettingsDataStore,
        bingeGroupCacheDataStore = bingeGroupCacheDataStore,
        layoutPreferenceDataStore = layoutPreferenceDataStore,
        watchedItemsPreferences = watchedItemsPreferences,
        episodeShufflePlayback = episodeShufflePlayback,
        trackPreferenceDataStore = trackPreferenceDataStore,
        audioDelayRouteDataStore = audioDelayRouteDataStore,
        tmdbService = tmdbService,
        tmdbMetadataService = tmdbMetadataService,
        tmdbSettingsDataStore = tmdbSettingsDataStore,
        youTubeStreamResolver = youTubeStreamResolver,
        streamBadgePresentation = streamBadgePresentation,
        tvRecommendationManager = tvRecommendationManager,
        serverPlayback = serverPlayback,
        serverStreams = serverStreams,
        parentalControls = parentalControls,
        screenTime = screenTime,
        sleepTimer = sleepTimer,
        profileId = savedStateHandle.get<String>("profileId")?.toIntOrNull()
            ?: profileManager.activeProfileId.value,
        savedStateHandle = savedStateHandle,
        scope = viewModelScope
    )

    private val postPlayRecommendationController = PostPlayRecommendationController(
        playbackController = controller,
        playerSettingsDataStore = playerSettingsDataStore,
        metaRepository = metaRepository,
        tmdbService = tmdbService,
        tmdbMetadataService = tmdbMetadataService,
        tmdbSettingsDataStore = tmdbSettingsDataStore,
        mdbListRepository = mdbListRepository,
        mdbListSettingsDataStore = mdbListSettingsDataStore,
        traktRelatedService = traktRelatedService,
        traktAuthDataStore = traktAuthDataStore,
        traktSettingsDataStore = traktSettingsDataStore,
        simklRelatedService = simklRelatedService,
        simklAuthRepository = simklAuthRepository,
        layoutPreferenceDataStore = layoutPreferenceDataStore,
        watchProgressRepository = watchProgressRepository,
        watchedSeriesStateHolder = watchedSeriesStateHolder,
        trailerService = trailerService,
        trailerSettingsDataStore = trailerSettingsDataStore,
        trailerPlayerPool = trailerPlayerPool,
        fullMotionAllowed = { com.fetch.tv.ui.theme.isFullMotionAllowed(context, themeDataStore.reduceMotion.first()) },
        scope = viewModelScope
    )

    val uiState: StateFlow<PlayerUiState>
        get() = controller.uiState

    val playbackTimeline: StateFlow<PlaybackTimelineState>
        get() = controller.playbackTimeline

    val seekPreview: StateFlow<SeekPreviewState>
        get() = controller.seekPreview

    val seekThumbnail: StateFlow<SeekThumbnailFrame?>
        get() = controller.seekThumbnail

    val postPlayRecommendationUiState: StateFlow<PostPlayRecommendationUiState>
        get() = postPlayRecommendationController.uiState

    val effectiveAutoplayEnabled = playerSettingsDataStore.playerSettings
        .map(StreamAutoPlayPolicy::isEffectivelyEnabled)
        .distinctUntilChanged()

    val exoPlayer: ExoPlayer?
        get() = controller.exoPlayer

    fun getCurrentStreamUrl(): String = controller.getCurrentStreamUrl()

    /** The sleep timer list's current row; null when the timer is off. */
    fun currentSleepTimerChoice(): com.fetch.tv.core.player.SleepTimerChoice? = controller.sleepTimer.currentChoice()

    /** Whether stopping at [positionMs] of [durationMs] counts as finishing the title (credits or near the end). */
    fun isPlaybackFinishedAt(positionMs: Long, durationMs: Long): Boolean =
        controller.isPlaybackFinishedAt(positionMs, durationMs)

    fun getCurrentHeaders(): Map<String, String> = controller.getCurrentHeaders()

    fun getCurrentFileSizeBytes(): Long? = controller.currentVideoSize

    /** mpv's video info while mpv plays (#767), for the debug overlay; null on ExoPlayer. */
    internal fun mpvVideoInfo(): MpvVideoInfo? = controller.mpvVideoInfoOrNull()

    internal fun playbackDetailsSnapshot(): PlaybackDetailsSnapshot = controller.playbackDetailsSnapshot()

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun getPlayerNativeMemoryBytes(): Long? {
        val allocator = controller._loadControl?.allocator as? androidx.media3.exoplayer.upstream.DefaultAllocator ?: return null
        return allocator.totalBytesAllocated.toLong().coerceAtLeast(0L)
    }

    fun stopAndRelease() {
        postPlayRecommendationController.stop()
        controller.stopAndRelease()
    }

    fun playPostPlayTrailer() {
        postPlayRecommendationController.playTrailer()
    }

    fun onPostPlayTrailerEnded() {
        postPlayRecommendationController.onTrailerEnded()
    }

    fun showPreviousPostPlayRecommendation() {
        postPlayRecommendationController.showPreviousRecommendation()
    }

    fun showNextPostPlayRecommendation() {
        postPlayRecommendationController.showNextRecommendation()
    }

    fun returnToPlayerFromPostPlay() {
        postPlayRecommendationController.returnToPlayer()
    }

    /** Saves a "Prefer this next time" choice into the profile's stream rules. */
    fun preferNextTime(suggestion: com.fetch.tv.core.streams.ranking.PreferenceSuggestion) {
        viewModelScope.launch {
            val rules = playerSettingsDataStore.playerSettings.first().streamRankingRules
            playerSettingsDataStore.setStreamRankingRules(suggestion.applyTo(rules))
            android.widget.Toast.makeText(
                context,
                context.getString(R.string.prefer_next_time_saved, suggestion.label(context)),
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun scheduleHideControls() {
        controller.scheduleHideControls()
    }

    fun onUserInteraction() {
        controller.onUserInteraction()
    }

    fun hideControls() {
        controller.hideControls()
    }

    fun attachHostActivity(activity: android.app.Activity?) {
        controller.attachHostActivity(activity)
    }

    fun attachMpvView(view: FetchMpvSurfaceView?) {
        controller.attachMpvView(view)
    }

    fun pauseForLifecycle() {
        controller.pauseForLifecycle()
    }

    fun resumeForLifecycle() {
        controller.resumeForLifecycle()
    }

    fun stopForLifecycle() {
        controller.stopForLifecycle()
    }

    /**
     * The route carried a request id this process doesn't hold: the system killed the app and
     * restored the player. There is no stream to play; the screen hands [restoreStreamRoute] to
     * navigation, which resolves the stream again from the Stream screen.
     */
    val isStreamMissing: Boolean = controller.navigationArgs.streamUrl.isBlank()

    /** The Stream screen route for the episode the player was last on; see [playerRestoreStreamRoute]. */
    val restoreStreamRoute: String? =
        if (isStreamMissing) playerRestoreStreamRoute(savedStateHandle) else null

    /** The Stream screen route that looks for this live channel's stream again (#1686). */
    fun findLiveStreamAgainRoute(): String? = playerRestoreStreamRoute(savedStateHandle, refreshSources = true)

    fun startForLifecycle() {
        if (isStreamMissing) return
        controller.startForLifecycle()
    }

    fun startInitialPlaybackIfNeeded() {
        if (isStreamMissing) return
        controller.startInitialPlaybackIfNeeded()
    }

    fun onEvent(event: PlayerEvent) {
        controller.onEvent(event)
    }

    fun bindExoSubtitleView(subtitleView: androidx.media3.ui.SubtitleView?) {
        controller.bindExoSubtitleView(subtitleView)
    }

    fun onScreenTimeExit() = controller.onScreenTimeExit()

    fun onScreenTimeGranted() = controller.onScreenTimeGranted()

    fun consumePendingExitReason() {
        controller.consumePendingExitReason()
    }

    override fun onCleared() {
        postPlayRecommendationController.stop()
        controller.onCleared()
        // The screen is gone for good (not a configuration change): drop its stream.
        PlaybackRequests.remove(controller.navigationArgs.requestId)
        // Allow the trailer player to be re-created when returning to home screen.
        trailerPlayerPool.reclaim()
        com.fetch.tv.core.memory.PlaybackImageCacheCap.get(context).release(this)
        super.onCleared()
    }

    /**
     * Launch the current stream in an external player via the centralized tracker.
     *
     * Keep the ViewModel alive until the external intent has been handed to the launcher.
     * This lets the caller navigate away only after a successful handoff, while failures
     * remain visible on the current player screen (#2560).
     */
    fun launchInExternalPlayer(
        activityContext: Context,
        resumePositionMs: Long,
        onResult: (Boolean) -> Unit
    ) {
        val url = controller.getCurrentStreamUrl()
        if (url.isBlank()) {
            onResult(false)
            return
        }
        val contentId = controller.contentId ?: run {
            onResult(false)
            return
        }
        val videoId = controller.currentVideoId ?: contentId
        val metadata = com.fetch.tv.core.player.ExternalPlaybackMetadata(
            contentId = contentId,
            contentType = controller.contentType ?: "movie",
            contentName = controller.contentName ?: controller.title,
            poster = controller.poster,
            backdrop = controller.backdrop,
            logo = controller.logo,
            videoId = videoId,
            season = controller.currentSeason,
            episode = controller.currentEpisode,
            episodeTitle = controller.currentEpisodeTitle,
            year = controller.year,
            profileId = controller.profileId
        )
        val headers = controller.getCurrentHeaders()
        // Capture already-loaded addon subtitles before handing off. Preparation stays in the
        // ViewModel scope because the player screen remains alive until the intent is sent.
        val subtitleStyle = controller.uiState.value.subtitleStyle
        val preferredSubtitleLanguages = listOfNotNull(
            subtitleStyle.preferredLanguage,
            subtitleStyle.secondaryPreferredLanguage
        )
        val subtitleInputs = if (subtitleStyle.preferredLanguage.trim().lowercase() != "none") {
            val addonSubtitles = controller.uiState.value.addonSubtitles
            if (addonSubtitles.isNotEmpty()) {
                addonSubtitles.map {
                    com.fetch.tv.core.player.SubtitleInput(
                        url = it.url,
                        name = "${it.getDisplayLanguage()} - ${it.addonName}",
                        lang = it.lang
                    )
                }
            } else null
        } else null

        viewModelScope.launch {
            val cachedSubtitles = subtitleInputs?.let { inputs ->
                try {
                    // Bounded internally (parallel downloads, per-file and overall timeouts) and
                    // keeps partial results, so no outer timeout that would discard them all.
                    subtitleFileCache.cacheSubtitles(inputs, preferredSubtitleLanguages)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Subtitle forwarding is best-effort; the external launch must still proceed.
                    null
                }
            }

            // Free the internal player's codecs only after preparation has completed and
            // immediately before sending the external intent. Use the lifecycle stop (keeps the
            // media item and position) rather than a full release, so a failed launch can put the
            // user back on a working, paused player instead of a dead black screen.
            val nextEpisodeSnapshot = controller.metaVideos.takeIf { it.isNotEmpty() }?.let {
                externalPlaybackTracker.resolveNextEpisodeSnapshot(metadata, it)
            }
            controller.pauseForLifecycle()
            controller.stopForLifecycle()
            val launched = try {
                externalPlaybackTracker.launchPlayer(
                    metadata = metadata,
                    url = url,
                    title = metadata.buildPlayerTitle(),
                    headers = headers,
                    resumePositionMs = resumePositionMs,
                    subtitles = cachedSubtitles,
                    nextEpisodeSnapshot = nextEpisodeSnapshot,
                    context = activityContext
                )
            } catch (_: Exception) {
                false
            }
            if (launched) {
                controller.stopAndRelease()
            } else {
                // The launcher has already told the user why; bring the internal player back,
                // paused at the same position.
                controller.startForLifecycle()
                controller.resumeForLifecycle()
            }
            onResult(launched)
        }
    }
}
