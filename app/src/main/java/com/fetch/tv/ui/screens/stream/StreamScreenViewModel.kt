package com.fetch.tv.ui.screens.stream

import kotlinx.coroutines.withTimeoutOrNull
import com.fetch.tv.core.livetv.LiveChannelStreams
import com.fetch.tv.core.streams.ranking.DeviceDecodeCapabilities
import com.fetch.tv.core.streams.ranking.StreamRanker
import com.fetch.tv.core.streams.ranking.PreferNextTime
import com.fetch.tv.core.streams.ranking.RankedStreamList
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.core.streams.ranking.StreamTitleParser
import com.fetch.tv.core.streams.playButtonLabels
import com.fetch.tv.core.streams.supportsStreamResource
import android.content.Context
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.R
import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.player.StreamAutoPlayPolicy
import com.fetch.tv.core.player.StreamAutoPlaySelector
import com.fetch.tv.core.util.parseRuntimeMinutes
import com.fetch.tv.core.streams.StreamBadgePresentation
import com.fetch.tv.core.streams.YouTubeStreamResolver
import com.fetch.tv.data.local.PlayerPreference
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.PlayerSettingsDataStore
import com.fetch.tv.data.local.StreamAutoPlayMode
import com.fetch.tv.data.local.StreamBadgeSettingsDataStore
import com.fetch.tv.data.local.StreamLinkCacheDataStore
import com.fetch.tv.data.local.BingeGroupCacheDataStore
import com.fetch.tv.data.mediaserver.ServerPlayback
import com.fetch.tv.data.mediaserver.ServerPlaybackTarget
import com.fetch.tv.data.mediaserver.ServerStreams
import com.fetch.tv.data.mediaserver.serverPlaybackMessageRes
import com.fetch.tv.domain.model.AddonStreams
import com.fetch.tv.core.streams.hiddenUnplayableCounts
import com.fetch.tv.core.streams.unplayableOnlyAddonNames
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.model.enabledAddons
import com.fetch.tv.domain.repository.AddonRepository
import com.fetch.tv.domain.repository.MetaRepository
import com.fetch.tv.domain.repository.StreamRepository
import com.fetch.tv.ui.components.SourceChipItem
import com.fetch.tv.ui.components.SourceChipStatus
import com.fetch.tv.ui.components.timeOutPendingSourceChips
import com.fetch.tv.ui.screens.player.StreamSidecarSubtitles
import com.fetch.tv.ui.util.localizedGenreLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.fetch.tv.core.streams.ranking.sourceRulesFor
import com.fetch.tv.core.streams.ranking.SourceRule

private const val TAG = "StreamScreenViewModel"
private const val DIRECT_AUTOPLAY_HARD_TIMEOUT_MS = 60_000L
private const val STREAM_FILTER_PAGE_SIZE = 100

@HiltViewModel
class StreamScreenViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val streamRepository: StreamRepository,
    private val addonRepository: AddonRepository,
    private val metaRepository: MetaRepository,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val streamLinkCacheDataStore: StreamLinkCacheDataStore,
    private val streamBadgePresentation: StreamBadgePresentation,
    streamBadgeSettingsDataStore: StreamBadgeSettingsDataStore,
    private val bingeGroupCacheDataStore: BingeGroupCacheDataStore,
    private val youTubeStreamResolver: YouTubeStreamResolver,
    private val externalPlaybackTracker: com.fetch.tv.core.player.ExternalPlaybackTracker,
    private val subtitleRepository: com.fetch.tv.domain.repository.SubtitleRepository,
    private val subtitleFileCache: com.fetch.tv.core.player.SubtitleFileCache,
    private val serverStreams: ServerStreams,
    private val serverPlayback: ServerPlayback,
    profileManager: com.fetch.tv.core.profile.ProfileManager,
    private val parentalControls: com.fetch.tv.core.parental.ParentalControls,
    private val screenTime: com.fetch.tv.core.parental.ScreenTimeManager,
    private val addonHealthTracker: com.fetch.tv.core.streams.AddonHealthTracker,
    savedStateHandle: SavedStateHandle
) : ViewModel() {
    // A profile that uses the main profile's addons can't turn one off.
    private val canTurnOffAddons: Boolean =
        !com.fetch.tv.ui.screens.addon.AddonManagementAccess.isReadOnly(profileManager.activeProfile)
    private var autoPlayHandledForSession = false
    private var directAutoPlayModeInitializedForSession = false
    private var directAutoPlayFlowEnabledForSession = false
    private var streamLoadJob: Job? = null
    private var streamLoadScope: kotlinx.coroutines.CoroutineScope? = null
    private var streamLoadCompleted = false
    private var pendingCacheSaveJob: Job? = null
    private var streamBadgePresentationJob: Job? = null
    private var streamFilterExpandJob: Job? = null
    private var streamFilterFullList: List<Stream> = emptyList()
    private var streamBadgePresentationRequestId = 0L
    private var badgedAddonNames: Set<String> = emptySet()
    private var playbackMetaVideos: List<Video>? = null

    private val embeddedStreamGroupName: String by lazy {
        context.getString(R.string.stream_embedded_group)
    }
    private val embeddedStreamFallbackName: String by lazy {
        context.getString(R.string.stream_embedded_fallback_name)
    }

    private val videoId: String = savedStateHandle["videoId"] ?: ""
    private val contentType: String = savedStateHandle["contentType"] ?: ""
    private val title: String = savedStateHandle["title"] ?: ""
    private val poster: String? = savedStateHandle.getOptionalString("poster")
    private val backdrop: String? = savedStateHandle.getOptionalString("backdrop")
    private val logo: String? = savedStateHandle.getOptionalString("logo")
    private val season: Int? = savedStateHandle.get<String>("season")?.toIntOrNull()
    private val episode: Int? = savedStateHandle.get<String>("episode")?.toIntOrNull()
    private val episodeName: String? = savedStateHandle.getOptionalString("episodeName")
    private val runtime: Int? = savedStateHandle.get<String>("runtime")?.toIntOrNull()
    private val genres: String? = savedStateHandle.getOptionalString("genres")
    private val year: String? = savedStateHandle.getOptionalString("year")
    private val contentId: String? = savedStateHandle.getOptionalString("contentId")
    private val contentName: String? = savedStateHandle.getOptionalString("contentName")
    private val contentLanguage: String? = savedStateHandle.getOptionalString("contentLanguage")
    private val playbackProfileId: Int = savedStateHandle.get<String>("profileId")?.toIntOrNull()
        ?: profileManager.activeProfileId.value
    /** The player came back from a channel's kept stream that didn't start (#1686). */
    private val refreshSources: Boolean = savedStateHandle.get<String>("refreshSources")?.toBooleanStrictOrNull() == true
    private val manualSelection: Boolean = savedStateHandle.get<String>("manualSelection")
        ?.toBooleanStrictOrNull()
        ?: false
    private val streamCacheKey: String = "${contentType.lowercase()}|$videoId"
    /** A live channel picks its stream by its own rules (#1686); see [LiveChannelStreams]. */
    private val isLiveChannel: Boolean = LiveChannelStreams.isChannel(contentType, videoId, season, episode)
    private val _uiState = MutableStateFlow(
        StreamScreenUiState(
            videoId = videoId,
            contentType = contentType,
            title = title,
            poster = poster,
            backdrop = backdrop,
            logo = logo,
            season = season,
            episode = episode,
            episodeName = episodeName,
            runtime = runtime,
            genres = genres,
            year = year
        )
    )
    val uiState: StateFlow<StreamScreenUiState> = _uiState.asStateFlow()
    val streamBadgeSettings = streamBadgeSettingsDataStore.settings

    val playerPreference = playerSettingsDataStore.playerSettings
        .map { it.playerPreference }
        .distinctUntilChanged()

    private inline fun updateUiStateIfChanged(
        transform: (StreamScreenUiState) -> StreamScreenUiState
    ) {
        _uiState.update { state ->
            val next = transform(state)
            if (next == state) state else next
        }
    }

    private fun scheduleStreamBadgePresentation(groups: List<AddonStreams>) {
        // Only process addon groups that haven't been badged yet
        val newGroups = groups.filter { it.addonName !in badgedAddonNames }
        if (newGroups.isEmpty()) return

        // Don't cancel a running job — let it finish its current addons.
        // After it completes, it will check for any new addons that arrived.
        if (streamBadgePresentationJob?.isActive == true) return

        streamBadgePresentationJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            var pending = newGroups
            while (pending.isNotEmpty()) {
                val allNewStreams = pending.flatMap { it.streams }
                val chunks = allNewStreams.chunked(5)
                for (chunk in chunks) {
                    ensureActive()
                    val chunkGroup = AddonStreams(addonName = "", addonLogo = null, streams = chunk)
                    val badgedChunk = streamBadgePresentation.apply(listOf(chunkGroup))
                        .firstOrNull()?.streams ?: chunk
                    ensureActive()
                    val badgedByKey = badgedChunk.associateBy { it.badgeMergeKey() }
                    updateUiStateIfChanged { state ->
                        val updatedAddonStreams = state.addonStreams.map { group ->
                            group.copy(
                                streams = group.streams.map { stream ->
                                    badgedByKey[stream.badgeMergeKey()] ?: stream
                                }
                            )
                        }
                        val updatedAllStreams = updatedAddonStreams.flatMap { it.streams }
                        val tab = streamTab(updatedAllStreams, state.selectedAddonFilter)
                        val fullFiltered = tab.streams
                        streamFilterFullList = fullFiltered
                        val pageEnd = state.filteredStreams.size
                            .coerceAtLeast(STREAM_FILTER_PAGE_SIZE.coerceAtMost(fullFiltered.size))
                            .coerceAtMost(fullFiltered.size)
                        state.copy(
                            addonStreams = updatedAddonStreams,
                            allStreams = updatedAllStreams,
                            filteredStreams = if (pageEnd >= fullFiltered.size) fullFiltered
                                else fullFiltered.subList(0, pageEnd),
                            streamExclusions = tab.exclusions,
                            rankedStreams = tab.ranked
                        )
                    }
                }
                badgedAddonNames = badgedAddonNames + pending.map { it.addonName }.toSet()
                val currentAddons = _uiState.value.addonStreams
                pending = currentAddons.filter { it.addonName !in badgedAddonNames }
            }
        }
    }

    init {
        viewModelScope.launch {
            _uiState
                .map { state -> state.directAutoPlayMessage to state.directAutoPlayProgress }
                .distinctUntilChanged()
                .collectLatest { (message, progress) ->
                    externalPlaybackTracker.updateAutoNextOverlayStatus(message, progress)
                }
        }
        if (manualSelection) {
            // Returning from a playback error: keep the user on stream selection.
            autoPlayHandledForSession = true
            directAutoPlayModeInitializedForSession = true
            directAutoPlayFlowEnabledForSession = false
            _uiState.update {
                it.copy(
                    isDirectAutoPlayFlow = false,
                    showDirectAutoPlayOverlay = false,
                    autoPlayDecided = true,
                    autoPlayStream = null,
                    autoPlayPlaybackInfo = null,
                    directAutoPlayMessage = null
                )
            }
        }
        loadMissingMetaDetailsIfNeeded()
        loadStreams(forceRefresh = refreshSources)
    }

    private fun SavedStateHandle.getOptionalString(key: String): String? {
        return get<String>(key)?.takeIf { it.isNotBlank() }
    }

    private fun playBestSoFar() {
        val stream = _uiState.value.bestSoFarStream ?: return
        if (autoPlayHandledForSession || _uiState.value.autoPlayStream != null) return
        // Hand the pick over the same way the auto-select does. Marking the session handled stops
        // a later addon answer from re-running the selector over it.
        autoPlayHandledForSession = true
        updateUiStateIfChanged {
            it.copy(autoPlayStream = stream, autoPlayDeadlineElapsedMs = null)
        }
    }

    private fun showAllSources() {
        if (_uiState.value.autoPlayStream != null || _uiState.value.autoPlayPlaybackInfo != null) return
        autoPlayHandledForSession = true
        directAutoPlayFlowEnabledForSession = false
        updateUiStateIfChanged {
            it.copy(
                isDirectAutoPlayFlow = false,
                showDirectAutoPlayOverlay = false,
                directAutoPlayMessage = null,
                autoPlayDeadlineElapsedMs = null,
                bestSoFarStream = null,
                bestSoFar = null
            )
        }
    }

    /** A parent added screen time: load the sources as if the screen had just opened. */
    fun onScreenTimeGranted() {
        _uiState.update { it.copy(screenTimeBlock = null) }
        autoPlayHandledForSession = false
        loadStreams(forceRefresh = refreshSources)
    }

    fun onEvent(event: StreamScreenEvent) {
        when (event) {
            is StreamScreenEvent.OnAddonFilterSelected -> filterByAddon(event.addonName)
            StreamScreenEvent.OnPlayBestSoFar -> playBestSoFar()
            StreamScreenEvent.OnShowAllSources -> showAllSources()
            is StreamScreenEvent.OnStreamSelected -> {
                cancelStreamsLoad()
            }
            StreamScreenEvent.OnAutoPlayConsumed -> {
                if (autoPlayHandledForSession &&
                    _uiState.value.autoPlayStream == null &&
                    _uiState.value.autoPlayPlaybackInfo == null
                ) {
                    return
                }
                autoPlayHandledForSession = true
                directAutoPlayFlowEnabledForSession = false
                // Don't dismiss overlay if external player is active - it should
                // stay visible until user returns from external player.
                val keepOverlay = externalPlaybackTracker.isTracking
                updateUiStateIfChanged {
                    it.copy(
                        autoPlayStream = null,
                        autoPlayPlaybackInfo = null,
                        isDirectAutoPlayFlow = false,
                        showDirectAutoPlayOverlay = if (keepOverlay) true else false,
                        directAutoPlayMessage = null
                    )
                }
            }
            StreamScreenEvent.OnRefresh -> {
                updateUiStateIfChanged {
                    it.copy(
                        isLoading = true,
                        error = null,
                        searchProblem = null,
                        selectedAddonFilter = null,
                        filteredStreams = emptyList()
                    )
                }
                loadStreams(forceRefresh = true)
            }
            StreamScreenEvent.OnRetry -> loadStreams()
            StreamScreenEvent.OnBackPress -> { /* Handle in screen */ }
            StreamScreenEvent.OnResume -> {
                hostInForeground.value = true
                // Reattach to the repository-owned session if playback stopped
                // this screen's collector before every source finished.
                if (!streamLoadCompleted && streamLoadJob == null) {
                    loadStreams()
                }
            }
        }
    }

    fun cancelStreamsLoad() {
        streamLoadScope?.cancel()
        streamLoadScope = null
        streamLoadJob = null
        streamBadgePresentationJob?.cancel()
        streamBadgePresentationRequestId += 1
        updateUiStateIfChanged { it.copy(isLoading = false) }
    }

    private fun shouldUseDirectAutoPlayFlow(
        streamAutoPlayMode: StreamAutoPlayMode
    ): Boolean {
        return streamAutoPlayMode != StreamAutoPlayMode.MANUAL
    }

    /**
     * Hands the player the stream that last played on this channel, without asking any addon
     * (#1686). The player gives it a few seconds and comes back here if it doesn't start. False
     * when there is none, or when another app plays the stream and couldn't come back.
     */
    private suspend fun playRememberedLiveStream(settings: PlayerSettings): Boolean {
        if (manualSelection || settings.playerPreference != PlayerPreference.INTERNAL) return false
        val remembered = streamLinkCacheDataStore.getValid(
            contentKey = LiveChannelStreams.cacheKey(contentType, videoId),
            maxAgeMs = LiveChannelStreams.MAX_AGE_MS
        )?.takeIf { LiveChannelStreams.worthTrying(it.url) } ?: return false
        // An addon that was turned off or taken out has no say in what plays.
        if (remembered.addonName != embeddedStreamGroupName &&
            addonRepository.getInstalledAddons().first().enabledAddons().none { it.displayName == remembered.addonName }
        ) return false
        autoPlayHandledForSession = true
        updateUiStateIfChanged {
            it.copy(
                autoPlayPlaybackInfo = cachedPlaybackInfo(remembered).copy(rememberedLive = true),
                autoPlayDecided = true,
                showDirectAutoPlayOverlay = true,
                isDirectAutoPlayFlow = true,
                error = null,
                searchProblem = null
            )
        }
        return true
    }

    /** What the player needs to open [cached], a stream saved for this title. */
    private fun cachedPlaybackInfo(cached: com.fetch.tv.data.local.CachedStreamLink) = StreamPlaybackInfo(
        url = cached.url.takeIf { u -> u.isNotBlank() },
        title = title,
        streamName = cached.streamName,
        year = cached.year ?: year,
        isExternal = false,
        infoHash = cached.infoHash,
        ytId = null,
        headers = cached.headers,
        contentId = contentId ?: videoId.substringBefore(":"),
        contentType = contentType,
        contentName = contentName ?: title,
        poster = poster,
        backdrop = backdrop,
        logo = logo,
        videoId = videoId,
        season = season,
        episode = episode,
        episodeTitle = episodeName,
        bingeGroup = cached.bingeGroup,
        profileId = playbackProfileId,
        filename = cached.filename,
        videoHash = cached.videoHash,
        videoSize = cached.videoSize,
        fileIdx = cached.fileIdx,
        sources = cached.sources,
        contentLanguage = cached.contentLanguage ?: contentLanguage,
        audioDelayMs = cached.audioDelayMs,
        addonName = cached.addonName
    )

    private suspend fun isAllowedForProfile(): Boolean {
        if (!parentalControls.filtersContent()) return true
        val baseId = (contentId ?: videoId.substringBefore(":")).takeIf { it.isNotBlank() } ?: return false
        return parentalControls.isAllowedResolved(
            com.fetch.tv.core.parental.CertificationQuery(
                contentId = baseId,
                type = com.fetch.tv.domain.model.ContentType.fromString(contentType),
                imdbId = baseId.takeIf { it.startsWith("tt") }
            )
        )
    }

    private fun loadStreams(forceRefresh: Boolean = false) {
        streamLoadScope?.cancel()
        streamLoadScope = null
        streamLoadJob = null
        streamBadgePresentationJob?.cancel()
        streamBadgePresentationRequestId += 1
        if (forceRefresh || _uiState.value.addonStreams.isEmpty()) {
            badgedAddonNames = emptySet()
        }
        val newScope = kotlinx.coroutines.CoroutineScope(viewModelScope.coroutineContext + kotlinx.coroutines.SupervisorJob())
        streamLoadScope = newScope
        streamLoadJob = newScope.launch {
            streamLoadCompleted = false
            if (!isAllowedForProfile()) {
                // Above the profile's certification limit: no streams, so nothing can auto-play.
                autoPlayHandledForSession = true
                updateUiStateIfChanged {
                    it.copy(
                        isLoading = false,
                        error = context.getString(R.string.parental_title_blocked),
                        autoPlayStream = null,
                        isDirectAutoPlayFlow = false,
                        showDirectAutoPlayOverlay = false,
                        directAutoPlayMessage = null
                    )
                }
                streamLoadCompleted = true
                return@launch
            }
            val screenTimeStatus = screenTime.status()
            if (screenTimeStatus.isBlocked) {
                // A kids profile's screen time is used up, or it's bedtime: nothing auto-plays.
                autoPlayHandledForSession = true
                updateUiStateIfChanged {
                    it.copy(
                        isLoading = false,
                        screenTimeBlock = screenTimeStatus,
                        autoPlayStream = null,
                        isDirectAutoPlayFlow = false,
                        showDirectAutoPlayOverlay = false,
                        directAutoPlayMessage = null
                    )
                }
                streamLoadCompleted = true
                return@launch
            }
            val savedSettings = playerSettingsDataStore.playerSettings.first()
            val playerSettings = if (isLiveChannel && !manualSelection) {
                LiveChannelStreams.settingsFor(savedSettings)
            } else {
                savedSettings
            }
            if (isLiveChannel && !autoPlayHandledForSession && !forceRefresh && playRememberedLiveStream(savedSettings)) {
                streamLoadCompleted = true
                return@launch
            }
            if (manualSelection) {
                directAutoPlayModeInitializedForSession = true
                directAutoPlayFlowEnabledForSession = false
                autoPlayHandledForSession = true
            } else if (!directAutoPlayModeInitializedForSession) {
                directAutoPlayFlowEnabledForSession = shouldUseDirectAutoPlayFlow(
                    streamAutoPlayMode = playerSettings.streamAutoPlayMode
                )
                // In MANUAL mode, still enable direct auto-play if a persisted
                // binge group exists - same behavior as playNextEpisode in the player.
                if (!directAutoPlayFlowEnabledForSession &&
                    playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode &&
                    playerSettings.streamAutoPlayReuseBingeGroup
                ) {
                    val hasBingeGroup = contentId?.let { bingeGroupCacheDataStore.get(it) } != null
                    if (hasBingeGroup) {
                        directAutoPlayFlowEnabledForSession = true
                    }
                }
                directAutoPlayModeInitializedForSession = true
            }

            if (
                playerSettings.streamAutoPlayMode == StreamAutoPlayMode.REGEX_MATCH &&
                !StreamAutoPlayPolicy.isRegexSelectionConfigured(playerSettings.streamAutoPlayRegex)
            ) {
                directAutoPlayFlowEnabledForSession = false
                autoPlayHandledForSession = true
            }

            val directFlowActive = directAutoPlayFlowEnabledForSession
            var resolvedAutoPlayTarget = false

            if (directFlowActive) {
                updateUiStateIfChanged {
                    it.copy(
                        isDirectAutoPlayFlow = true,
                        showDirectAutoPlayOverlay = true,
                        autoPlayDecided = true,
                        directAutoPlayMessage = if (playerSettings.showPlayerLoadingStatus) {
                            context.getString(R.string.stream_finding_source)
                        } else {
                            null
                        }
                    )
                }
            } else {
                updateUiStateIfChanged {
                    it.copy(autoPlayDecided = true)
                }
            }

            if (!autoPlayHandledForSession && playerSettings.streamReuseLastLinkEnabled) {
                val cached = streamLinkCacheDataStore.getValid(
                    contentKey = streamCacheKey,
                    maxAgeMs = playerSettings.streamReuseLastLinkCacheHours * 60L * 60L * 1000L
                )
                if (cached != null) {
                    autoPlayHandledForSession = true
                    resolvedAutoPlayTarget = true
                    val showOverlay = playerSettings.playerPreference == PlayerPreference.EXTERNAL
                    updateUiStateIfChanged {
                        it.copy(
                            autoPlayPlaybackInfo = cachedPlaybackInfo(cached),
                            showDirectAutoPlayOverlay = showOverlay || it.showDirectAutoPlayOverlay,
                            isDirectAutoPlayFlow = showOverlay || it.isDirectAutoPlayFlow
                        )
                    }
                }
            }

            updateUiStateIfChanged {
                it.copy(
                    isLoading = forceRefresh || it.allStreams.isEmpty(),
                    error = null,
                    searchProblem = null,
                    failingAddon = null,
                    showDirectAutoPlayOverlay = if (directFlowActive) true else it.showDirectAutoPlayOverlay
                )
            }

            val isNativeServerRequest = serverStreams.isNativeRequest(videoId)
            val serverSourceNames = serverStreams.sources(contentType, videoId, season, episode).map { it.name }
            val preferredServerNames = serverStreams.preferredSourceNames(contentType, videoId)
            val installedAddons = if (isNativeServerRequest) {
                emptyList()
            } else {
                addonRepository.getInstalledAddons().first().enabledAddons()
            }
            val installedAddonOrder = installedAddons.map { it.displayName }
            val persistedBingeGroup = if (playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode &&
                playerSettings.streamAutoPlayReuseBingeGroup) {
                contentId?.let { bingeGroupCacheDataStore.get(it) }
            } else null
            val persistedFilename = if (persistedBingeGroup != null) {
                contentId?.let { bingeGroupCacheDataStore.getFilename(it) }
            } else null
            val persistedInfoHash = if (persistedBingeGroup != null) {
                contentId?.let { bingeGroupCacheDataStore.getInfoHash(it) }
            } else null
            // Filled once the source chips are known; see StreamAutoPlaySelector.sourcesNeededForPick.
            var sourcesNeededForPick: Set<String>? = null
            // Streams a meta lists on this video's own entry, found alongside the addon search
            // and shown as one more group.
            var embeddedGroup: AddonStreams? = null

            fun applySuccess(addonStreamGroups: List<AddonStreams>, isAllLoaded: Boolean) {
                val withEmbedded = embeddedGroup?.let { embedded ->
                    addonStreamGroups.filterNot { it.addonName == embedded.addonName } + embedded
                } ?: addonStreamGroups
                val orderedAddonStreams = StreamAutoPlaySelector.orderAddonStreams(
                    withEmbedded,
                    installedAddonOrder,
                    preferredServerNames
                )

                // Preserve badges already computed by prior badge jobs so they
                // don't vanish when repository emits fresh (badge-less) streams.
                val existingBadgedStreams = _uiState.value.allStreams
                    .filter { it.badges.isNotEmpty() }
                    .associateBy { it.badgeMergeKey() }

                val mergedAddonStreams = if (existingBadgedStreams.isEmpty()) {
                    orderedAddonStreams
                } else {
                    orderedAddonStreams.map { group ->
                        group.copy(
                            streams = group.streams.map { stream ->
                                val existing = existingBadgedStreams[stream.badgeMergeKey()]
                                if (existing != null && stream.badges.isEmpty()) {
                                    stream.copy(badges = existing.badges)
                                } else {
                                    stream
                                }
                            }
                        )
                    }
                }

                val allStreams = mergedAddonStreams.flatMap { it.streams }
                val availableAddons = mergedAddonStreams.map { it.addonName }
                // When auto-play is limited to certain addons, it can also pick as soon as all of
                // those have answered: the addons still loading cannot change the result.
                val answeredNames = mergedAddonStreams.mapTo(hashSetOf()) { it.addonName }
                val pickSourcesAnswered = sourcesNeededForPick?.all { it in answeredNames } == true
                val bestSoFarStream = if (
                    directFlowActive &&
                    !autoPlayHandledForSession &&
                    playerSettings.streamAutoPlayMode == StreamAutoPlayMode.BEST_MATCH
                ) {
                    StreamAutoPlaySelector.selectAutoPlayStream(
                        streams = allStreams,
                        mode = playerSettings.streamAutoPlayMode,
                        regexPattern = playerSettings.streamAutoPlayRegex,
                        installedAddonNames = installedAddonOrder.toSet(),
                        selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                        rankingRules = playerSettings.streamRankingRules
                    )
                } else {
                    null
                }
                // "Start without waiting": a best-so-far stream that already meets the user's
                // quality (and cached) rules is played without waiting for slower addons.
                val bestSoFarGoodEnough = playerSettings.streamAutoPlayStartEarly &&
                    bestSoFarStream != null &&
                    StreamAutoPlaySelector.isGoodEnoughToStartEarly(bestSoFarStream, playerSettings.streamRankingRules)
                val readyToPick = isAllLoaded || pickSourcesAnswered || bestSoFarGoodEnough
                val bestSoFar = bestSoFarStream?.let { stream ->
                    val descriptor = StreamTitleParser.parse(stream)
                    com.fetch.tv.core.streams.BestMatchPreview(
                        videoId = videoId,
                        labels = descriptor.playButtonLabels(),
                        isCached = descriptor.isDebridCached,
                        addonName = stream.addonName.takeIf { it.isNotBlank() },
                        sourceCount = allStreams.size,
                        isFinal = readyToPick
                    )
                }

                // Early binge group match: if we have a persisted binge group, try to
                // match it immediately on every emission without waiting for all addons.
                // When a persisted filename is available, prefer binge group + filename first.
                val earlyBingeGroupMatch = if (!autoPlayHandledForSession && !resolvedAutoPlayTarget && persistedBingeGroup != null) {
                    StreamAutoPlaySelector.bingeGroupMatch(
                        streams = allStreams,
                        bingeGroup = persistedBingeGroup,
                        // Read from the persisted name; a name with no episode in it (a movie) matches as it is.
                        nextFilename = com.fetch.tv.core.player.FilenameEpisodeMatcher.nextEpisodeFilename(
                            filename = persistedFilename,
                            current = null,
                            next = (episode ?: 0).let { season to it }
                        ),
                        infoHash = persistedInfoHash
                    )
                } else null

                // Auto-select only after all addons have responded or the
                // configured timeout has elapsed (or, with "Start without
                // waiting", once the best so far is good enough). This gives
                // slower addons a chance to return higher-quality streams
                // before the selector picks from whatever is available.
                val shouldAutoSelect = !autoPlayHandledForSession && !resolvedAutoPlayTarget && readyToPick
                val selectedAutoPlayStream = if (earlyBingeGroupMatch != null) {
                    earlyBingeGroupMatch
                } else if (!shouldAutoSelect) {
                    null
                } else {
                    StreamAutoPlaySelector.selectAutoPlayStream(
                        streams = allStreams,
                        mode = playerSettings.streamAutoPlayMode,
                        regexPattern = playerSettings.streamAutoPlayRegex,
                        installedAddonNames = installedAddonOrder.toSet(),
                        selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                        preferredBingeGroup = persistedBingeGroup,
                        preferBingeGroupInSelection = persistedBingeGroup != null,
                        rankingRules = playerSettings.streamRankingRules
                    )
                }
                if (selectedAutoPlayStream != null) {
                    resolvedAutoPlayTarget = true
                }

                // A rule saved from a long-press outlives the settings this load read when it began.
                rankingRules = sourceRuleRules ?: playerSettings.streamRankingRules
                rankBestFirst = playerSettings.streamAutoPlayMode == StreamAutoPlayMode.BEST_MATCH
                val tab = streamTab(allStreams, _uiState.value.selectedAddonFilter)
                val fullFiltered = tab.streams
                streamFilterFullList = fullFiltered
                val currentPageSize = _uiState.value.filteredStreams.size
                val isFirstLoad = currentPageSize == 0
                val paginatedStreams = if (isFirstLoad && fullFiltered.size > STREAM_FILTER_PAGE_SIZE) {
                    fullFiltered.subList(0, STREAM_FILTER_PAGE_SIZE)
                } else {
                    fullFiltered
                }

                updateUiStateIfChanged {
                    it.copy(
                        isLoading = false,
                        addonStreams = mergedAddonStreams,
                        allStreams = allStreams,
                        filteredStreams = paginatedStreams,
                        streamExclusions = tab.exclusions,
                        rankedStreams = tab.ranked,
                        bestMatchFirst = rankBestFirst && rankingRules != null,
                        availableAddons = availableAddons,
                        hiddenUnplayableCounts = mergedAddonStreams.hiddenUnplayableCounts(),
                        sourceChips = mergeSourceChipStatuses(
                            existing = _uiState.value.sourceChips,
                            succeededNames = mergedAddonStreams.map { it.addonName },
                            unplayableOnlyNames = mergedAddonStreams.unplayableOnlyAddonNames()
                        ),
                        // Preserve an already-resolved stream: the post-collect
                        // "isAllLoaded=true" pass re-runs the selector with
                        // shouldAutoSelect=false once a target is resolved, and
                        // would otherwise clobber the real pick with null before
                        // Compose observes it.
                        autoPlayStream = selectedAutoPlayStream ?: it.autoPlayStream,
                        bestSoFarStream = bestSoFarStream,
                        bestSoFar = bestSoFar,
                        error = null,
                        searchProblem = null,
                        showDirectAutoPlayOverlay = if (directAutoPlayFlowEnabledForSession || it.autoPlayPlaybackInfo != null) {
                            true
                        } else {
                            false
                        }
                    )
                }
                scheduleStreamBadgePresentation(mergedAddonStreams)
            }

            val alreadySucceededNames = if (forceRefresh) {
                emptySet()
            } else {
                _uiState.value.addonStreams.mapTo(linkedSetOf()) { it.addonName }
            }
            updateSourceChipsForFetchStart(
                installedAddons = installedAddons,
                serverSourceNames = serverSourceNames,
                alreadySucceededNames = alreadySucceededNames
            )
            if (playerSettings.streamAutoPlayMode != StreamAutoPlayMode.MANUAL) {
                val streamAddonNames = installedAddons
                    .filter { it.supportsStreamResource(contentType, videoId) }
                    .map { it.displayName }
                sourcesNeededForPick = StreamAutoPlaySelector.sourcesNeededForPick(
                    selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                    streamAddonNames = streamAddonNames,
                    serverSourceNames = serverSourceNames
                )
            }

            var lastSuccessData: List<AddonStreams>? = null
            // The meta lookup for embedded streams runs beside the addon search instead of ahead
            // of it, and its streams join the results instead of replacing them.
            val embeddedLookup = if (shouldAttemptEmbeddedMetaStreamLookup()) {
                launch {
                    val embedded = getEmbeddedStreamsFromMeta() ?: return@launch
                    Log.d(TAG, "Adding embedded video streams for videoId=$videoId count=${embedded.streams.size}")
                    embeddedGroup = embedded
                    applySuccess(lastSuccessData.orEmpty(), isAllLoaded = false)
                    updateSourceChipsForEmbedded(embedded.addonName)
                }
            } else {
                null
            }
            var autoSelectTriggered = false
            var timeoutElapsed = false
            val isUnlimitedTimeout = playerSettings.streamAutoPlayTimeoutSeconds == PlayerSettings.STREAM_AUTOPLAY_TIMEOUT_UNLIMITED

            // Addons and media servers asked: none means nothing installed handles this kind of title.
            val askedSourceCount = installedAddons.count { it.supportsStreamResource(contentType, videoId) } +
                serverSourceNames.size
            var latestOutcomes: Map<String, com.fetch.tv.domain.model.StreamSourceOutcome> = emptyMap()
            val streamLoadInner = launch {
                var previousResult: NetworkResult<List<AddonStreams>>? = null
                streamRepository.searchStreamsFromAllSources(
                    type = contentType,
                    videoId = videoId,
                    season = season,
                    episode = episode,
                    forceRefresh = forceRefresh
                ).onEach { update ->
                    // Parse release names off the main thread; ranking in applySuccess then reads
                    // the parser's cache instead of running its regexes on every emission.
                    val result = update.result
                    if (result is NetworkResult.Success && result !== previousResult) {
                        result.data.forEach { group -> group.streams.forEach(StreamTitleParser::parse) }
                    }
                }.flowOn(kotlinx.coroutines.Dispatchers.Default).collect { update ->
                    // Each source says how it finished (also when the search is replayed from the
                    // session cache), so its chip settles as soon as it is done.
                    settleSourceChips(update.sourceOutcomes)
                    latestOutcomes = latestOutcomes + update.sourceOutcomes
                    val result = update.result
                    // An update that only adds a source's outcome repeats the same result.
                    if (result === previousResult) return@collect
                    previousResult = result
                    when (result) {
                        is NetworkResult.Success -> {
                            lastSuccessData = result.data
                            applySuccess(result.data, isAllLoaded = false)

                            if (autoSelectTriggered || resolvedAutoPlayTarget || autoPlayHandledForSession) {
                                // Already resolved — nothing more to do.
                            } else if (timeoutElapsed) {
                                // Timeout elapsed: run full auto-select (binge
                                // group preferred, then fallback to mode).
                                applySuccess(result.data, isAllLoaded = true)
                                if (resolvedAutoPlayTarget) {
                                    autoSelectTriggered = true
                                } else if (directAutoPlayFlowEnabledForSession && !isUnlimitedTimeout) {
                                    // Bounded/instant timeout: no match found, show the picker.
                                    autoPlayHandledForSession = true
                                    directAutoPlayFlowEnabledForSession = false
                                    updateUiStateIfChanged {
                                        it.copy(
                                            isDirectAutoPlayFlow = false,
                                            showDirectAutoPlayOverlay = false,
                                            directAutoPlayMessage = null
                                        )
                                    }
                                }
                            } else if (directFlowActive && persistedBingeGroup != null) {
                                // Before timeout: eagerly check binge group only
                                // (no fallback to FIRST_STREAM/REGEX yet). If a
                                // match is found we can start playback immediately
                                // without waiting for the full timeout.
                                val orderedStreams = StreamAutoPlaySelector.orderAddonStreams(
                                    result.data, installedAddonOrder, preferredServerNames
                                )
                                val allStreams = orderedStreams.flatMap { it.streams }
                                val earlyMatch = StreamAutoPlaySelector.selectAutoPlayStream(
                                    streams = allStreams,
                                    mode = playerSettings.streamAutoPlayMode,
                                    regexPattern = playerSettings.streamAutoPlayRegex,
                                    installedAddonNames = installedAddonOrder.toSet(),
                                    selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                                    preferredBingeGroup = persistedBingeGroup,
                                    preferBingeGroupInSelection = true,
                                    bingeGroupOnly = true
                                )
                                if (earlyMatch != null) {
                                    resolvedAutoPlayTarget = true
                                    autoSelectTriggered = true
                                    updateUiStateIfChanged {
                                        it.copy(
                                            autoPlayStream = earlyMatch,
                                            showDirectAutoPlayOverlay = true
                                        )
                                    }
                                }
                            }
                        }
                        is NetworkResult.Error -> {
                            if (embeddedGroup != null) {
                                // The addons found nothing, but the meta's own streams are there.
                                applySuccess(emptyList(), isAllLoaded = false)
                                return@collect
                            }
                            if (directAutoPlayFlowEnabledForSession) {
                                directAutoPlayFlowEnabledForSession = false
                            }
                            // The addon-by-addon detail is for the log and the health panel; the
                            // screen says what happened in one sentence, with one next step.
                            Log.w(TAG, "No streams: ${result.message}")
                            updateUiStateIfChanged {
                                it.copy(
                                    isLoading = false,
                                    error = result.message,
                                    searchProblem = classifySourcesSearch(askedSourceCount, latestOutcomes.values),
                                    isDirectAutoPlayFlow = false,
                                    showDirectAutoPlayOverlay = false,
                                    directAutoPlayMessage = null
                                )
                            }
                        }
                        NetworkResult.Loading -> {
                            updateUiStateIfChanged {
                                it.copy(
                                    isLoading = forceRefresh || it.allStreams.isEmpty(),
                                    showDirectAutoPlayOverlay = if (directAutoPlayFlowEnabledForSession) {
                                        true
                                    } else {
                                        it.showDirectAutoPlayOverlay
                                    }
                                )
                            }
                        }
                    }
                }
                // Let the embedded lookup add its streams before the final pick.
                embeddedLookup?.join()
                // All addons finished — run auto-select if not yet triggered
                if (!autoSelectTriggered) {
                    autoSelectTriggered = true
                    (lastSuccessData ?: embeddedGroup?.let { emptyList() })?.let { applySuccess(it, isAllLoaded = true) }
                }
                markRemainingSourceChipsAsError()
                suggestTurningOffFailingAddon()
                if (directAutoPlayFlowEnabledForSession && !resolvedAutoPlayTarget) {
                    directAutoPlayFlowEnabledForSession = false
                    // All addons finished with no instant stream to auto-play: drop the loader and
                    // reveal the manual picker now instead of holding until the hard timeout. Clear
                    // isLoading too, so an empty result set doesn't leave the screen stuck loading.
                    updateUiStateIfChanged {
                        it.copy(
                            isLoading = false,
                            isDirectAutoPlayFlow = false,
                            showDirectAutoPlayOverlay = false,
                            directAutoPlayMessage = null
                        )
                    }
                    externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
                }
            }

            // Timeout semantics:
            // - 0 (instant): timeoutElapsed immediately, first addon response
            //   triggers auto-select; if no match -> dismiss overlay at once.
            // - 1-30s (bounded): wait the configured delay, then auto-select
            //   from whatever streams arrived; if no match -> dismiss overlay.
            // - unlimited: check each addon response as it arrives; if a match
            //   is found use it immediately; otherwise keep waiting until all
            //   addons finish or the hard timeout (60s) forces a fallback.
            val timeoutMs = playerSettings.streamAutoPlayTimeoutSeconds * 1_000L
            if (PlayerSettings.isBoundedTimeout(playerSettings.streamAutoPlayTimeoutSeconds)) {
                if (directFlowActive && timeoutMs > 0L) {
                    val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
                    updateUiStateIfChanged { it.copy(autoPlayDeadlineElapsedMs = deadline) }
                }
                delay(timeoutMs)
            }
            timeoutElapsed = true
            updateUiStateIfChanged { it.copy(autoPlayDeadlineElapsedMs = null) }
            if (!autoSelectTriggered && lastSuccessData != null) {
                applySuccess(lastSuccessData, isAllLoaded = true)
                if (resolvedAutoPlayTarget) {
                    autoSelectTriggered = true
                }
            }

            // For instant/bounded timeout: if streams arrived but no auto-play
            // target was resolved, tear down the overlay immediately so the
            // user sees the stream picker.
            // For unlimited: keep the overlay — we continue checking as more
            // addons respond until the hard timeout below.
            if (directFlowActive && !resolvedAutoPlayTarget && lastSuccessData != null && !isUnlimitedTimeout) {
                autoPlayHandledForSession = true
                directAutoPlayFlowEnabledForSession = false
                updateUiStateIfChanged {
                    it.copy(
                        isDirectAutoPlayFlow = false,
                        showDirectAutoPlayOverlay = false,
                        directAutoPlayMessage = null
                    )
                }
            }

            // Hard wall-clock fallback: if the upstream stream flow never terminates
            // (e.g. an addon request hangs), the direct
            // autoplay overlay would otherwise stay visible indefinitely. Force a
            // teardown so the user lands in the manual stream list with whatever
            // results have already arrived.
            if (directFlowActive) {
                delay(DIRECT_AUTOPLAY_HARD_TIMEOUT_MS)
                // A resolved target that never actually started playback (e.g. a dead
                // Reuse Last Link) leaves the loader up, since every earlier teardown is
                // gated on !resolvedAutoPlayTarget. Only stuck if still foregrounded: a
                // healthy external launch backgrounds us and keeps the VM alive behind
                // the player for the whole episode.
                val hasResolvedOverlay = resolvedAutoPlayTarget &&
                    (_uiState.value.showDirectAutoPlayOverlay || _uiState.value.externalPlayerOverlayVisible)
                if (hasResolvedOverlay) {
                    DirectAutoPlayWatchdogPolicy.awaitForeground(hostInForeground)
                }
                val phantomStuck = DirectAutoPlayWatchdogPolicy.shouldTearDownResolvedTarget(
                    resolvedAutoPlayTarget = resolvedAutoPlayTarget,
                    hostInForeground = hostInForeground.value,
                    showDirectAutoPlayOverlay = _uiState.value.showDirectAutoPlayOverlay,
                    externalPlayerOverlayVisible = _uiState.value.externalPlayerOverlayVisible
                )
                if ((directAutoPlayFlowEnabledForSession && !resolvedAutoPlayTarget) || phantomStuck) {
                    Log.w(TAG, "Direct autoplay hard timeout reached; falling back to manual selection")
                    lastSuccessData?.let {
                        if (!autoSelectTriggered) {
                            autoSelectTriggered = true
                            applySuccess(it, isAllLoaded = true)
                        }
                    }
                    if (!resolvedAutoPlayTarget || phantomStuck) {
                        directAutoPlayFlowEnabledForSession = false
                        updateUiStateIfChanged {
                            it.copy(
                                isLoading = false,
                                isDirectAutoPlayFlow = false,
                                showDirectAutoPlayOverlay = false,
                                externalPlayerOverlayVisible = false,
                                autoPlayPlaybackInfo = null,
                                directAutoPlayMessage = null
                            )
                        }
                        externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
                        streamLoadInner.cancel()
                        markRemainingSourceChipsAsError()
                    }
                }
            }
            // Wait for the inner collection to actually finish before
            // marking the load as completed.  Without this join the outer
            // coroutine races past the timeout/hard-timeout blocks and
            // sets streamLoadCompleted = true while addons are still
            // being fetched — which makes OnResume think there is nothing
            // left to do when the user returns from the player.
            streamLoadInner.join()
            // Only mark completed if the coroutine was NOT cancelled.
            // ensureActive() throws CancellationException if the scope
            // was cancelled (e.g. user selected a stream and navigated
            // to the player), preventing a false "completed" flag that
            // would block resumption on return.
            ensureActive()
            streamLoadCompleted = true
        }
    }

    private fun shouldAttemptEmbeddedMetaStreamLookup(): Boolean {
        if (serverStreams.isNativeRequest(videoId)) return false
        val metaId = contentId?.takeIf { it.isNotBlank() } ?: return false
        if (contentType.isBlank()) return false
        if (metaRepository.getCachedMeta(contentType, metaId)?.videos?.any {
                it.id == videoId && it.streams.isNotEmpty()
            } == true) return true
        if (contentType.equals("other", ignoreCase = true)) return true

        // "kitsu:123:5" belongs to "kitsu:123": only a video id that points at another meta
        // than the one being shown is worth the lookup.
        return !metaId.equals(com.fetch.tv.core.streams.metaIdForVideoId(videoId), ignoreCase = true)
    }

    private suspend fun updateSourceChipsForFetchStart(
        installedAddons: List<com.fetch.tv.domain.model.Addon>,
        serverSourceNames: List<String>,
        alreadySucceededNames: Set<String> = emptySet()
    ) {
        val addonNames = installedAddons
            // The same test the repository uses to decide which addons to ask, so a chip never
            // waits on an addon the search skipped.
            .filter { it.supportsStreamResource(contentType, videoId) }
            .map { it.displayName }

        val orderedNames = (serverSourceNames + addonNames).distinct()
        if (orderedNames.isEmpty()) {
            updateUiStateIfChanged { it.copy(sourceChips = emptyList()) }
            return
        }

        updateUiStateIfChanged { state ->
            state.copy(
                sourceChips = orderedNames.map { name ->
                    if (name in alreadySucceededNames) {
                        SourceChipItem(name = name, status = SourceChipStatus.SUCCESS)
                    } else {
                        SourceChipItem(name = name, status = SourceChipStatus.LOADING)
                    }
                }
            )
        }
    }

    private fun updateSourceChipsForEmbedded(name: String) {
        updateUiStateIfChanged { state ->
            val chips = if (state.sourceChips.any { it.name == name }) {
                state.sourceChips.map { chip ->
                    if (chip.name == name) chip.copy(status = SourceChipStatus.SUCCESS) else chip
                }
            } else {
                listOf(SourceChipItem(name = name, status = SourceChipStatus.SUCCESS))
            }
            state.copy(sourceChips = chips)
        }
    }

    private fun mergeSourceChipStatuses(
        existing: List<SourceChipItem>,
        succeededNames: List<String>,
        unplayableOnlyNames: Set<String> = emptySet()
    ): List<SourceChipItem> {
        if (succeededNames.isEmpty()) return existing
        // An addon whose every stream was hidden (torrents without a debrid key) answered, but
        // gave nothing playable: don't show it as a plain success.
        fun statusFor(name: String) =
            if (name in unplayableOnlyNames) SourceChipStatus.UNPLAYABLE_ONLY else SourceChipStatus.SUCCESS
        if (existing.isEmpty()) {
            return succeededNames.distinct().map { name ->
                SourceChipItem(name = name, status = statusFor(name))
            }
        }

        val successSet = succeededNames.toSet()
        val updated = existing.map { chip ->
            if (chip.name in successSet) chip.copy(status = statusFor(chip.name)) else chip
        }.toMutableList()

        val knownNames = updated.map { it.name }.toSet()
        succeededNames.forEach { name ->
            if (name !in knownNames) {
                updated += SourceChipItem(name = name, status = statusFor(name))
            }
        }
        return updated
    }

    /** Settles the chips of sources that have reported how they finished; see [settlePendingSourceChips]. */
    private fun settleSourceChips(outcomes: Map<String, com.fetch.tv.domain.model.StreamSourceOutcome>) {
        updateUiStateIfChanged { state ->
            val settled = settlePendingSourceChips(state.sourceChips, outcomes)
            if (settled === state.sourceChips) state else state.copy(sourceChips = settled)
        }
    }

    /** The addon the failing-addon note would turn off, picked when the note was offered. */
    private var failingAddonBaseUrl: String? = null

    /**
     * Once a search is over: offer to turn off an addon that failed it and has been silent for
     * days. Searches and addon health go by display name, which two addons can share, so the
     * offer is only made when exactly one enabled addon has that name: never a guess.
     */
    private fun suggestTurningOffFailingAddon() {
        if (!canTurnOffAddons) return
        val failed = _uiState.value.sourceChips.filter { it.status.isFailed }.map { it.name }
        val failing = failingAddonToTurnOff(failed, addonHealthTracker.health.value, System.currentTimeMillis())
        if (failing == null) {
            failingAddonBaseUrl = null
            updateUiStateIfChanged { it.copy(failingAddon = null) }
            return
        }
        viewModelScope.launch {
            val matches = addonRepository.getInstalledAddons().first()
                .filter { it.enabled && it.displayName == failing.name }
            val only = matches.singleOrNull()
            failingAddonBaseUrl = only?.baseUrl
            updateUiStateIfChanged { it.copy(failingAddon = failing.takeIf { only != null }) }
        }
    }

    /** "Turn it off" on the failing-addon note: disables that addon for this profile. */
    fun turnOffFailingAddon() {
        val failing = _uiState.value.failingAddon ?: return
        val baseUrl = failingAddonBaseUrl ?: return
        failingAddonBaseUrl = null
        viewModelScope.launch {
            addonRepository.setAddonEnabled(baseUrl, false)
            updateUiStateIfChanged { it.copy(failingAddon = null, turnedOffAddon = failing.name) }
        }
    }

    /**
     * Sources still loading when the fetch ends never answered: they show as timed out and stay
     * on the row with the failed ones, so the viewer can see which addon let them down.
     */
    private fun markRemainingSourceChipsAsError() {
        updateUiStateIfChanged { state ->
            val hasPending = state.sourceChips.any { it.status == SourceChipStatus.LOADING }
            if (!hasPending) return@updateUiStateIfChanged state
            state.copy(sourceChips = timeOutPendingSourceChips(state.sourceChips))
        }
    }

    private suspend fun getEmbeddedStreamsFromMeta(): AddonStreams? {
        val metaId = contentId?.takeIf { it.isNotBlank() } ?: return null
        val cached = metaRepository.getCachedMeta(contentType, metaId)
            ?.takeIf { meta -> meta.videos.any { it.id == videoId && it.streams.isNotEmpty() } }
        val meta = cached ?: run {
            val result = metaRepository.getMetaFromAllAddons(type = contentType, id = metaId)
                .first { it !is NetworkResult.Loading }
            (result as? NetworkResult.Success)?.data
        } ?: return null
        val video = meta.videos.firstOrNull { it.id == videoId } ?: return null
        if (video.streams.isEmpty()) return null

        val streams = video.streams.map { stream ->
            stream.copy(
                name = stream.name ?: stream.title ?: stream.description ?: embeddedStreamFallbackName,
                addonName = embeddedStreamGroupName,
                addonLogo = null
            )
        }

        return AddonStreams(
            addonName = embeddedStreamGroupName,
            addonLogo = null,
            streams = streams
        )
    }

    private fun loadMissingMetaDetailsIfNeeded() {
        val requiresMetadataLookup = genres.isNullOrBlank() || year.isNullOrBlank() || runtime == null
        val metaId = contentId ?: videoId.substringBefore(":")
        if (metaId.isBlank() || contentType.isBlank()) return

        viewModelScope.launch {
            val result = metaRepository.getMetaFromAllAddons(type = contentType, id = metaId)
                .first { it !is NetworkResult.Loading }

            if (result !is NetworkResult.Success) return@launch

            val meta = result.data
            playbackMetaVideos = meta.videos
            if (!requiresMetadataLookup) return@launch
            val metaGenres = meta.genres.takeIf { it.isNotEmpty() }
                ?.joinToString(" • ") { localizedGenreLabel(context, it) }
            val metaYear = meta.releaseInfo
                ?.substringBefore("-")
                ?.takeIf { it.isNotBlank() }
            val metaRuntime = extractRuntimeMinutes(meta)

            _uiState.update { state ->
                val posterValue = state.poster ?: meta.poster
                val backdropValue = state.backdrop ?: meta.backdropUrl
                val logoValue = state.logo ?: meta.logo
                val genresValue = state.genres?.takeIf { it.isNotBlank() } ?: metaGenres
                val yearValue = state.year?.takeIf { it.isNotBlank() } ?: metaYear
                val runtimeValue = state.runtime ?: metaRuntime
                if (state.poster == posterValue &&
                    state.backdrop == backdropValue &&
                    state.logo == logoValue &&
                    state.genres == genresValue &&
                    state.year == yearValue &&
                    state.runtime == runtimeValue
                ) {
                    state
                } else {
                    state.copy(
                        poster = posterValue,
                        backdrop = backdropValue,
                        logo = logoValue,
                        genres = genresValue,
                        year = yearValue,
                        runtime = runtimeValue
                    )
                }
            }
        }
    }

    private fun extractRuntimeMinutes(meta: Meta): Int? {
        if (season != null && episode != null) {
            return meta.videos.firstOrNull { it.season == season && it.episode == episode }?.runtime
        }
        return parseRuntimeMinutes(meta.runtime)
    }

    /** Remembers a stream the user chose over Best match's pick, for "Prefer this next time". */
    fun onManualPick(stream: Stream) {
        val rules = rankingRules ?: return
        if (!rankBestFirst) return
        PreferNextTime.recordManualPick(stream, _uiState.value.allStreams, rules, DeviceDecodeCapabilities.current)
    }

    /** The profile's stream rules; null until the first results arrive. */
    @Volatile
    private var rankingRules: StreamRankingRules? = null

    /**
     * The rules as last saved from a source's long-press menu. A load in flight read the settings
     * when it began, so later results would otherwise re-rank with the rules from before the save.
     */
    @Volatile
    private var sourceRuleRules: StreamRankingRules? = null

    /** True in Best match mode, where the All tab is ordered by score. */
    @Volatile
    private var rankBestFirst = false

    /** What a source's long-press menu can offer; empty outside Best match, which the rules order. */
    internal fun sourceRuleOptions(stream: Stream): List<SourceRule> {
        val rules = rankingRules ?: return emptyList()
        if (!rankBestFirst) return emptyList()
        return sourceRulesFor(stream, rules)
    }

    /** Saves a rule from a source's long-press menu and re-ranks the open list with it. */
    internal fun applySourceRule(rule: SourceRule) {
        viewModelScope.launch {
            val updated = rule.applyTo(playerSettingsDataStore.playerSettings.first().streamRankingRules)
            playerSettingsDataStore.setStreamRankingRules(updated)
            sourceRuleRules = updated
            rankingRules = updated
            updateUiStateIfChanged { state ->
                val tab = streamTab(state.allStreams, state.selectedAddonFilter)
                streamFilterFullList = tab.streams
                // Keep as many rows loaded as before, so the list doesn't shrink under the user.
                val loaded = state.filteredStreams.size.coerceAtLeast(STREAM_FILTER_PAGE_SIZE)
                state.copy(
                    filteredStreams = tab.streams.subList(0, loaded.coerceAtMost(tab.streams.size)),
                    streamExclusions = tab.exclusions,
                    rankedStreams = tab.ranked
                )
            }
            val message = when (rule) {
                is SourceRule.PreferAddon -> context.getString(R.string.prefer_next_time_saved, rule.addon)
                is SourceRule.NeverReleaseGroup -> context.getString(R.string.source_rule_never_saved, rule.group)
            }
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun filterByAddon(addonName: String?) {
        streamFilterExpandJob?.cancel()
        updateUiStateIfChanged { state ->
            if (state.selectedAddonFilter == addonName) {
                return@updateUiStateIfChanged state
            }
            val tab = streamTab(state.allStreams, addonName)
            val fullFiltered = tab.streams
            streamFilterFullList = fullFiltered
            val paginatedStreams = if (fullFiltered.size > STREAM_FILTER_PAGE_SIZE) {
                fullFiltered.subList(0, STREAM_FILTER_PAGE_SIZE)
            } else {
                fullFiltered
            }
            state.copy(
                selectedAddonFilter = addonName,
                filteredStreams = paginatedStreams,
                streamExclusions = tab.exclusions,
                rankedStreams = tab.ranked
            )
        }
    }

    /**
     * A tab of the source list. In "All", streams the rules or the device rule out are kept at
     * the bottom as "other sources" (best first above them under Best match), and every tab
     * says why a stream was passed over; addon tabs keep the addon's own order.
     */
    private fun streamTab(streams: List<Stream>, addonName: String?): RankedStreamList {
        val ranked = rankingRules?.let { rules ->
            StreamRanker.rankedList(streams, rules, DeviceDecodeCapabilities.current, bestFirst = rankBestFirst)
        }
        val tab = if (addonName == null) ranked?.streams ?: streams else streams.filter { it.addonName == addonName }
        // Scores only explain the order on the All tab, the one Best match sorts.
        val scores = if (addonName == null) ranked?.ranked.orEmpty() else emptyMap()
        return RankedStreamList(tab, ranked?.exclusions.orEmpty(), scores)
    }

    fun expandFilteredStreamsIfNeeded() {
        val current = _uiState.value.filteredStreams
        val full = streamFilterFullList
        if (current.size >= full.size) return
        val nextEnd = (current.size + STREAM_FILTER_PAGE_SIZE).coerceAtMost(full.size)
        updateUiStateIfChanged {
            it.copy(filteredStreams = full.subList(0, nextEnd))
        }
    }

    suspend fun resolveStreamForPlayback(stream: Stream, saveLastLink: Boolean = true): StreamPlaybackInfo? {
        // A new pick replaces the last one's failure message.
        updateUiStateIfChanged { it.copy(playbackErrorMessage = null) }
        stream.serverTarget?.let { target -> return prepareServerStream(stream, target) }
        if (stream.youTubeIdToResolve() != null) {
            return resolveYouTubeStreamForPlayback(stream)
        }
        return getStreamForPlayback(stream, saveLastLink)
    }

    private suspend fun prepareServerStream(stream: Stream, target: ServerPlaybackTarget): StreamPlaybackInfo? {
        val session = try {
            serverPlayback.prepare(target)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            updateUiStateIfChanged {
                it.copy(
                    showDirectAutoPlayOverlay = false,
                    directAutoPlayMessage = null,
                    playbackErrorMessage = context.getString(error.serverPlaybackMessageRes())
                )
            }
            return null
        }
        StreamSidecarSubtitles.set(session.url, session.subtitles + stream.subtitles)
        return getStreamForPlayback(stream).copy(
            url = session.url,
            headers = session.headers.takeIf { it.isNotEmpty() },
            isServerStream = true
        )
    }

    private suspend fun resolveYouTubeStreamForPlayback(stream: Stream): StreamPlaybackInfo? {
        Log.d(TAG, "resolveStreamForPlayback: resolving YouTube stream=${stream.name} addon=${stream.addonName}")
        val showLoadingStatus = playerSettingsDataStore.playerSettings.first().showPlayerLoadingStatus
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = true,
                directAutoPlayMessage = if (showLoadingStatus) {
                    context.getString(R.string.youtube_resolving_stream)
                } else {
                    null
                },
                playbackErrorMessage = null
            )
        }

        val resolved = youTubeStreamResolver.resolve(stream)
        if (resolved == null) {
            showResolvePlaybackError(context.getString(R.string.youtube_resolution_failed), refreshStreams = false)
            return null
        }
        if (!_uiState.value.isDirectAutoPlayFlow) {
            updateUiStateIfChanged {
                it.copy(
                    showDirectAutoPlayOverlay = false,
                    directAutoPlayMessage = null
                )
            }
        } else {
            updateUiStateIfChanged {
                it.copy(directAutoPlayMessage = null)
            }
        }
        // The resolved URL stops working after a few hours, so it isn't kept for reusing the last link.
        return getStreamForPlayback(resolved, saveLastLink = false)
    }

    fun onInternalPlayerLaunching() {
        updateUiStateIfChanged {
            it.copy(showDirectAutoPlayOverlay = false, directAutoPlayMessage = null)
        }
    }

    /** True when this screen was reached by an auto-next that the user has since aborted, so its
     *  pending auto-launch should be skipped (fall back to the source list). */
    fun isAutoNextContinuationAborted(): Boolean = externalPlaybackTracker.isAutoNextContinuationAborted()

    fun consumeAbortedAutoNextContinuation() = externalPlaybackTracker.consumeAbortedAutoNextContinuation()

    /** Release the MainActivity auto-next loader once this Stream screen has settled. Hides the
     *  overlay only; it must not abort the chain, or a fast settle would suppress the next advance. */
    fun dismissExternalAutoNextOverlay(forceRelease: Boolean = false) {
        externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = forceRelease)
    }

    /** Set to true when external player is launched, reset on stop. */
    private var externalPlayerLaunched = false
    private var externalPlayerLaunchTimeMs = 0L

    // Foreground gate for the stuck-loader timeout; healthy external playback
    // backgrounds us (ON_STOP). True at init since the screen starts visible.
    private val hostInForeground = MutableStateFlow(true)

    fun onHostStopped() {
        hostInForeground.value = false
    }
    private var externalOverlayHideJob: kotlinx.coroutines.Job? = null

    fun stopExternalPlayerTracking() {
        if (!externalPlayerLaunched) return
        // Ignore if called during subtitle fetch (MAX_VALUE) or within 500ms of
        // actual player launch — this is a spurious ON_RESUME from DisposableEffect
        // registration, not a real return from external player.
        if (externalPlayerLaunchTimeMs == Long.MAX_VALUE) return
        if (System.currentTimeMillis() - externalPlayerLaunchTimeMs < 500L) return
        externalPlayerLaunched = false
        externalPlayerLaunchTimeMs = 0L
        if (com.fetch.tv.core.player.ZidooPlayerMonitor.isZidooDevice()) {
            externalPlaybackTracker.dismissOverlayOnly()
        } else {
            externalPlaybackTracker.stopTracking()
        }
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = false,
                directAutoPlayMessage = null,
                directAutoPlayProgress = null
            )
        }
        // Secondary cover. The primary flash fix is the tracker's auto-next loader (raised in
        // MainActivity.onStart on return); this just keeps the stream-screen loader up ~0.7s so
        // the episode list can't paint underneath during the handoff. On auto-next, navigation
        // replaces this screen first; on a plain exit the cover lingers ~0.7s then the list shows.
        externalOverlayHideJob?.cancel()
        externalOverlayHideJob = viewModelScope.launch {
            kotlinx.coroutines.delay(700L)
            updateUiStateIfChanged { it.copy(externalPlayerOverlayVisible = false) }
        }
    }

    private fun showResolvePlaybackError(message: String, refreshStreams: Boolean) {
        directAutoPlayFlowEnabledForSession = false
        updateUiStateIfChanged {
            it.copy(
                isDirectAutoPlayFlow = false,
                showDirectAutoPlayOverlay = false,
                directAutoPlayMessage = null,
                autoPlayStream = null,
                playbackErrorMessage = message
            )
        }
        if (refreshStreams) {
            loadStreams(forceRefresh = true)
        }
    }

    /**
     * Gets the selected stream for playback
     */
    fun getStreamForPlayback(stream: Stream, saveLastLink: Boolean = true): StreamPlaybackInfo {
        cancelStreamsLoad()
        val playbackInfo = StreamPlaybackInfo(
            url = stream.getStreamUrl(),
            title = _uiState.value.title,
            streamName = stream.name ?: stream.addonName,
            year = year,
            isExternal = stream.isExternal(),
            infoHash = stream.getEffectiveInfoHash(),
            ytId = stream.ytId,
            headers = stream.behaviorHints?.proxyHeaders?.request,
            contentId = contentId ?: videoId.substringBefore(":"),  // Use explicit contentId or extract from videoId
            contentType = contentType,
            contentName = contentName ?: title,
            poster = poster,
            backdrop = backdrop,
            logo = logo,
            videoId = videoId,
            season = season,
            episode = episode,
            episodeTitle = episodeName,
            bingeGroup = stream.behaviorHints?.bingeGroup,
            profileId = playbackProfileId,
            filename = stream.behaviorHints?.filename,
            videoHash = stream.behaviorHints?.videoHash,
            videoSize = stream.behaviorHints?.videoSize,
            addonName = stream.addonName,
            addonLogo = stream.addonLogo,
            streamDescription = stream.description,
            fileIdx = stream.getEffectiveFileIdx(),
            sources = stream.sources,
            contentLanguage = contentLanguage,
            audioDelayMs = stream.behaviorHints?.audioDelayMs
        )
        StreamSidecarSubtitles.set(playbackUrlFor(playbackInfo), stream.subtitles)

        val url = playbackInfo.url
        if (saveLastLink && !url.isNullOrBlank() && !playbackInfo.isExternal) {
            pendingCacheSaveJob = viewModelScope.launch {
                streamLinkCacheDataStore.save(
                    contentKey = streamCacheKey,
                    url = url,
                    streamName = playbackInfo.streamName,
                    headers = playbackInfo.headers,
                    filename = playbackInfo.filename,
                    videoHash = playbackInfo.videoHash,
                    videoSize = playbackInfo.videoSize,
                    bingeGroup = playbackInfo.bingeGroup,
                    contentLanguage = contentLanguage,
                    year = year,
                    audioDelayMs = playbackInfo.audioDelayMs
                )
            }
        }
        return playbackInfo
    }

    suspend fun awaitStreamLinkCacheSave() {
        pendingCacheSaveJob?.join()
    }

    private suspend fun persistBingeGroupForPlayback(playbackInfo: StreamPlaybackInfo) {
        val cid = playbackInfo.contentId?.takeIf { it.isNotBlank() } ?: return
        bingeGroupCacheDataStore.replace(cid, playbackInfo.bingeGroup, playbackInfo.filename, playbackInfo.infoHash)
    }

    fun persistBingeGroupForStream(stream: Stream) {
        val cid = contentId?.takeIf { it.isNotBlank() } ?: return
        val bg = stream.behaviorHints?.bingeGroup
        val fn = stream.behaviorHints?.filename
        val ih = stream.infoHash
        viewModelScope.launch {
            bingeGroupCacheDataStore.replace(cid, bg, fn, ih)
        }
    }

    override fun onCleared() {
        super.onCleared()
        externalOverlayHideJob?.cancel()
        streamLoadScope?.cancel()
        streamLoadScope = null
        streamLoadJob = null
    }

    /**
     * Launch external player via the centralized [ExternalPlaybackTracker].
     * Handles metadata, keep-alive service, Zidoo polling, and ActivityResult - all
     * independently of composable lifecycle.
     *
     * If "Forward subtitles to external player" is enabled, fetches subtitles in
     * preferred language before launching (with overlay feedback).
     */
    suspend fun launchExternalPlayer(
        playbackInfo: StreamPlaybackInfo,
        url: String,
        resumePositionMs: Long = 0L,
        startFromBeginning: Boolean = false,
        autoLaunch: Boolean = false,
        context: android.content.Context
    ) {
        externalOverlayHideJob?.cancel()
        // Preserve the current message; blanking it made the card's Crossfade flash
        // empty before the subtitle/skip fetch set the next one.
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = true,
                externalPlayerOverlayVisible = true
            )
        }

        // Persist only the stream that actually launches. A missing group clears stale reuse state.
        persistBingeGroupForPlayback(playbackInfo)

        externalPlayerLaunched = true
        // Block stopExternalPlayerTracking during subtitle fetch and player launch.
        // Will be set to real timestamp right before the player intent is sent.
        externalPlayerLaunchTimeMs = Long.MAX_VALUE

        val contentId = playbackInfo.contentId ?: videoId.substringBefore(":")
        val metadata = com.fetch.tv.core.player.ExternalPlaybackMetadata(
            contentId = contentId,
            contentType = playbackInfo.contentType ?: "movie",
            contentName = playbackInfo.contentName ?: playbackInfo.title,
            poster = playbackInfo.poster,
            backdrop = playbackInfo.backdrop,
            logo = playbackInfo.logo,
            videoId = playbackInfo.videoId ?: contentId,
            season = playbackInfo.season,
            episode = playbackInfo.episode,
            episodeTitle = playbackInfo.episodeTitle,
            year = playbackInfo.year,
            profileId = playbackInfo.profileId
        )

        val settings = playerSettingsDataStore.playerSettings.first()
        val subtitleInputs = if (settings.externalPlayerForwardSubtitles) {
            fetchSubtitlesForExternalPlayer(metadata, playbackInfo, settings)
        } else {
            null
        }
        if (settings.externalPlayerSendSkipSegments) {
            updateUiStateIfChanged {
                it.copy(
                    directAutoPlayMessage = if (settings.showPlayerLoadingStatus) {
                        context.getString(R.string.external_player_loading_skip_segments)
                    } else {
                        null
                    },
                    directAutoPlayProgress = null
                )
            }
        }

        // Set timestamp right before actual launch so the 500ms guard
        // protects against spurious ON_RESUME after the player intent is sent.
        externalPlayerLaunchTimeMs = System.currentTimeMillis()

        val launched = externalPlaybackTracker.launchPlayer(
            metadata = metadata,
            url = url,
            title = metadata.buildPlayerTitle(),
            headers = playbackInfo.headers,
            resumePositionMs = resumePositionMs,
            startFromBeginning = startFromBeginning,
            subtitles = subtitleInputs,
            autoLaunch = autoLaunch,
            nextEpisodeSnapshot = playbackMetaVideos?.let { videos ->
                externalPlaybackTracker.resolveNextEpisodeSnapshot(metadata, videos)
            },
            context = context
        )
        if (!launched) {
            externalPlayerLaunched = false
            externalPlayerLaunchTimeMs = 0L
            updateUiStateIfChanged {
                it.copy(
                    showDirectAutoPlayOverlay = false,
                    externalPlayerOverlayVisible = false,
                    directAutoPlayMessage = null,
                    directAutoPlayProgress = null
                )
            }
        }
    }

    /**
     * Fetch subtitles in preferred language for external player.
     * Shows "Loading subtitles..." on overlay during fetch.
     * Returns null on failure (player launches without subtitles).
     */
    private suspend fun fetchSubtitlesForExternalPlayer(
        metadata: com.fetch.tv.core.player.ExternalPlaybackMetadata,
        playbackInfo: StreamPlaybackInfo,
        settings: PlayerSettings
    ): List<com.fetch.tv.core.player.SubtitleInput>? {
        val preferred = settings.subtitleStyle.preferredLanguage.trim().lowercase()
        if (preferred == "none") return null

        val preferredLanguages = listOfNotNull(
            preferred,
            settings.subtitleStyle.secondaryPreferredLanguage?.trim()?.lowercase()
                ?.takeIf { it != "none" && it.isNotBlank() }
        ).distinct()

        if (preferredLanguages.isEmpty()) return null

        val showLoadingStatus = settings.showPlayerLoadingStatus
        updateUiStateIfChanged {
            it.copy(
                directAutoPlayMessage = if (showLoadingStatus) {
                    context.getString(R.string.subtitle_loading_addon)
                } else {
                    null
                }
            )
        }

        return try {
            val addonSubtitles = subtitleRepository.getSubtitles(
                type = metadata.contentType,
                id = metadata.contentId,
                videoId = metadata.videoId,
                videoHash = playbackInfo.videoHash,
                videoSize = playbackInfo.videoSize,
                filename = playbackInfo.filename,
                onProgress = { completed, total, addonName ->
                    val msg = if (completed == 0) {
                        context.getString(R.string.player_loading_subtitles_from, total)
                    } else if (addonName != null) {
                        context.getString(R.string.player_loading_subtitles_addon, addonName, completed, total)
                    } else {
                        context.getString(R.string.player_loading_subtitles_progress, completed, total)
                    }
                    if (showLoadingStatus) {
                        updateUiStateIfChanged { it.copy(directAutoPlayMessage = msg) }
                    }
                }
            )
            val allSubtitles = (
                StreamSidecarSubtitles.forUrl(playbackUrlFor(playbackInfo).orEmpty()) + addonSubtitles
            ).distinctBy { "${it.id}|${it.url}" }

            // Filter to preferred languages only
            val filtered = allSubtitles.filter { subtitle ->
                preferredLanguages.any { lang ->
                    com.fetch.tv.ui.screens.player.PlayerSubtitleUtils.matchesLanguageCode(
                        subtitle.lang, lang
                    )
                }
            }

            if (filtered.isEmpty()) {
                Log.d(TAG, "No subtitles found for preferred languages: $preferredLanguages")
                null
            } else {
                Log.d(TAG, "Found ${filtered.size} subtitles for external player, downloading to cache...")
                val inputs = filtered.map { subtitle ->
                    com.fetch.tv.core.player.SubtitleInput(
                        url = subtitle.url,
                        name = "${subtitle.getDisplayLanguage()} - ${subtitle.addonName}",
                        lang = subtitle.lang
                    )
                }
                // Download subtitle files to local cache and convert to content:// URIs
                subtitleFileCache.cacheSubtitles(inputs, preferredLanguages)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch subtitles for external player", e)
            null
        }
    }

}

private fun Stream.badgeMergeKey(): String {
    infoHash?.lowercase()?.let { hash -> return "$addonName|$hash:${fileIdx ?: ""}" }
    // Use the playable URL as primary key - but for streams without a playable URL
    // (e.g. statistic/informational entries that only have externalUrl), fall back
    // to name+title+description to avoid all such streams collapsing to one key.
    val playableUrl = url ?: clientResolve?.let { resolve ->
        resolve.stream?.raw?.filename ?: resolve.infoHash
    }
    if (playableUrl != null) {
        val nameSuffix = name?.takeIf { it.isNotBlank() }?.let { "|$it" } ?: ""
        return "$addonName|$playableUrl$nameSuffix"
    }
    return "$addonName|${name}:${title}:${description?.hashCode() ?: 0}"
}

data class StreamPlaybackInfo(
    val url: String?,
    val title: String,
    val streamName: String,
    val year: String?,
    val isExternal: Boolean,
    val infoHash: String?,
    val ytId: String?,
    val headers: Map<String, String>?,
    // Watch progress metadata
    val contentId: String?,
    val contentType: String?,
    val contentName: String?,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    val videoId: String?,
    val season: Int?,
    val episode: Int?,
    val episodeTitle: String?,
    val bingeGroup: String?,
    val profileId: Int,
    val filename: String? = null,
    val videoHash: String? = null,
    val videoSize: Long? = null,
    val addonName: String? = null,
    val addonLogo: String? = null,
    val streamDescription: String? = null,
    val fileIdx: Int? = null,
    val sources: List<String>? = null,
    val contentLanguage: String? = null,
    val audioDelayMs: Int? = null,
    val isServerStream: Boolean = false,
    /** Picked by auto-play (Best match, a reused link), not by hand: a placeholder clip fails over (#969). */
    val autoSelected: Boolean = false,
    /** The stream that last played on this live channel: the player asks for another if it doesn't start (#1686). */
    val rememberedLive: Boolean = false
)

private fun playbackUrlFor(playbackInfo: StreamPlaybackInfo): String? =
    playbackInfo.url?.takeIf { it.isNotBlank() }
