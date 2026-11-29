@file:OptIn(
    androidx.tv.material3.ExperimentalTvMaterial3Api::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class
)

package com.fetch.tv.ui.screens.player

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalResources
import com.fetch.tv.ui.components.focusRequesterFor
import com.fetch.tv.ui.theme.FetchMotion
import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.tv.material3.Border
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.Video
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.components.FocusScrollingText
import com.fetch.tv.ui.components.LoadingIndicator
import com.fetch.tv.ui.components.SourceChipStatus
import com.fetch.tv.ui.screens.detail.EpisodeOptionsOverlay
import com.fetch.tv.ui.screens.detail.adjacentEpisode
import com.fetch.tv.ui.screens.detail.formatReleaseDate
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalConfiguration
import com.fetch.tv.core.util.isEpisodeReleaseAired
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.ui.components.fetchCardProgress
import com.fetch.tv.ui.util.formatRuntimeMinutes
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.transformations
import androidx.compose.ui.platform.LocalContext
import com.fetch.tv.ui.util.contentTextDirection
import com.fetch.tv.ui.util.localizeEpisodeTitle
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.launch as coroutineLaunch
import androidx.compose.ui.res.stringResource
import com.fetch.tv.R
import com.fetch.tv.ui.screens.stream.StreamCard
import com.fetch.tv.ui.util.dpadRepeatThrottle
import androidx.compose.ui.semantics.Role

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun EpisodesSidePanel(
    uiState: PlayerUiState,
    episodesFocusRequester: FocusRequester,
    onClose: () -> Unit,
    onBackToEpisodes: () -> Unit,
    onReloadEpisodeStreams: () -> Unit,
    onSeasonSelected: (Int) -> Unit,
    onAddonFilterSelected: (String?) -> Unit,
    onEpisodeSelected: (Video) -> Unit,
    onStreamSelected: (Stream) -> Unit,
    modifier: Modifier = Modifier
) {
    LaunchedEffect(
        uiState.showEpisodeStreams
    ) {
        try {
            if (!uiState.showEpisodeStreams) {
                episodesFocusRequester.requestFocus()
            }
        } catch (_: Exception) {
            // Focus requester may not be ready yet
        }
    }

    // Right panel only (scrim is handled in PlayerScreen)
    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(PlayerSidePanelListWidth)
            .clip(RoundedCornerShape(topStart = FetchTheme.spacing.lg, bottomStart = FetchTheme.spacing.lg))
            .background(FetchTheme.colors.BackgroundElevated)
    ) {
        Column(modifier = Modifier.padding(FetchTheme.spacing.xl)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (uiState.showEpisodeStreams) stringResource(R.string.episodes_panel_streams_title) else stringResource(R.string.episodes_panel_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = FetchTheme.colors.TextPrimary
                    )

                    DialogButton(
                        text = stringResource(R.string.episodes_panel_close),
                        onClick = onClose,
                        isPrimary = false
                    )
                }

                Spacer(modifier = Modifier.height(FetchTheme.spacing.lg))

                if (uiState.showEpisodeStreams) {
                    EpisodeStreamsView(
                        uiState = uiState,
                        onBackToEpisodes = onBackToEpisodes,
                        onReload = onReloadEpisodeStreams,
                        onAddonFilterSelected = onAddonFilterSelected,
                        onStreamSelected = onStreamSelected
                    )
                } else {
                    EpisodesListView(
                        uiState = uiState,
                        episodesFocusRequester = episodesFocusRequester,
                        onSeasonSelected = onSeasonSelected,
                        onEpisodeSelected = onEpisodeSelected
                    )
                }
            }
        }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun EpisodeStreamsView(
    uiState: PlayerUiState,
    onBackToEpisodes: () -> Unit,
    onReload: () -> Unit,
    onAddonFilterSelected: (String?) -> Unit,
    onStreamSelected: (Stream) -> Unit
) {
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val streamListState = rememberLazyListState()
    var userMovedFromFirstResult by remember { mutableStateOf(false) }
    var firstResultFocusAssigned by remember { mutableStateOf(false) }
    var firstStreamFocusRequestId by remember { mutableIntStateOf(0) }
    var listHasFocus by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var focusJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val backButtonFocusRequester = remember { FocusRequester() }

    val orderedAddonNames = remember(uiState.episodeAvailableAddons, uiState.episodeSourceChips) {
        buildList {
            addAll(uiState.episodeAvailableAddons)
            uiState.episodeSourceChips.forEach { if (it.name !in this) add(it.name) }
        }
    }
    val refreshFocusRequester = remember { FocusRequester() }
    val allFocusRequester = remember { FocusRequester() }
    val addonFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val chipFocusRequesters = remember(orderedAddonNames) {
        // Remove stale entries for addons that no longer exist
        addonFocusRequesters.keys.retainAll(orderedAddonNames.toSet())
        buildList {
            add(refreshFocusRequester)
            add(allFocusRequester)
            orderedAddonNames.forEach { addon ->
                add(addonFocusRequesters.focusRequesterFor(addon))
            }
        }
    }

    val streamKeys = remember(uiState.episodeFilteredStreams) {
        val seen = mutableMapOf<String, Int>()
        uiState.episodeFilteredStreams.map { stream ->
            val base = stream.stableKey(0)
            val count = seen.getOrDefault(base, 0)
            seen[base] = count + 1
            stream.stableKey(count)
        }
    }
    val firstStreamKey = streamKeys.firstOrNull()
    // Only the episode on screen has a playing stream; any other episode's list marks nothing.
    val playingStreamIndex = remember(
        uiState.episodeFilteredStreams,
        uiState.episodeStreamsSeason,
        uiState.episodeStreamsEpisode,
        uiState.currentSeason,
        uiState.currentEpisode,
        uiState.currentStreamInfoHash,
        uiState.currentStreamFileIdx,
        uiState.currentStreamAddonName,
        uiState.currentStreamUrl,
        uiState.currentStreamName,
    ) {
        val isCurrentEpisode = uiState.episodeStreamsSeason != null &&
            uiState.episodeStreamsSeason == uiState.currentSeason &&
            uiState.episodeStreamsEpisode == uiState.currentEpisode
        if (!isCurrentEpisode) -1 else findCurrentStreamIndex(
            streams = uiState.episodeFilteredStreams,
            currentStreamInfoHash = uiState.currentStreamInfoHash,
            currentStreamFileIdx = uiState.currentStreamFileIdx,
            currentStreamAddonName = uiState.currentStreamAddonName,
            currentStreamUrl = uiState.currentStreamUrl,
            currentStreamName = uiState.currentStreamName
        )
    }
    val streamFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    streamKeys.forEach { key ->
        streamFocusRequesters.focusRequesterFor(key)
    }
    var firstCardHasFocus by remember(firstStreamKey) { mutableStateOf(false) }

    var focusedStreamKey by remember { mutableStateOf<String?>(null) }
    var backButtonHasFocus by remember { mutableStateOf(false) }
    var chipsHasFocus by remember { mutableStateOf(false) }

    LaunchedEffect(streamKeys, focusedStreamKey, userMovedFromFirstResult) {
        if (!userMovedFromFirstResult) return@LaunchedEffect
        val key = focusedStreamKey ?: return@LaunchedEffect
        val newIndex = streamKeys.indexOf(key)
        if (newIndex < 0) return@LaunchedEffect
        val firstVisible = streamListState.firstVisibleItemIndex
        val lastVisible = streamListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: firstVisible
        if (newIndex < firstVisible || newIndex > lastVisible) {
            streamListState.scrollToItem(newIndex)
        }
        if (backButtonHasFocus || chipsHasFocus) return@LaunchedEffect
        val requester = streamFocusRequesters[key]
        if (requester != null) {
            withFrameNanos { }
            runCatching { requester.requestFocus() }
        }
    }

    LaunchedEffect(uiState.isLoadingEpisodeStreams, firstStreamKey, userMovedFromFirstResult, firstResultFocusAssigned) {
        if (!uiState.isLoadingEpisodeStreams && firstStreamKey != null &&
            !userMovedFromFirstResult && !firstResultFocusAssigned
        ) {
            firstResultFocusAssigned = true
            firstStreamFocusRequestId += 1
        }
    }

    var trackedFirstStreamKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(firstStreamKey, uiState.episodeSelectedAddonFilter, listHasFocus) {
        if (uiState.episodeSelectedAddonFilter != null) {
            trackedFirstStreamKey = firstStreamKey
            return@LaunchedEffect
        }
        if (firstStreamKey != null && trackedFirstStreamKey != null &&
            firstStreamKey != trackedFirstStreamKey &&
            listHasFocus && !userMovedFromFirstResult
        ) {
            firstStreamFocusRequestId += 1
        }
        trackedFirstStreamKey = firstStreamKey
    }

    LaunchedEffect(firstStreamFocusRequestId) {
        val requestedKey = firstStreamKey
        if (firstStreamFocusRequestId <= 0 || requestedKey == null) return@LaunchedEffect
        streamListState.scrollToItem(0)
        repeat(30) {
            withFrameNanos { }
            if (firstCardHasFocus) return@LaunchedEffect
            runCatching { streamFocusRequesters.getValue(requestedKey).requestFocus() }
        }
    }

    fun requestChipFocus(index: Int) {
        if (index !in chipFocusRequesters.indices) return
        userMovedFromFirstResult = true
        focusJob?.cancel()
        focusJob = scope.coroutineLaunch {
            withFrameNanos { }
            runCatching { chipFocusRequesters[index].requestFocus() }
        }
    }

    fun onAddonFilterSelectedGuarded(addon: String?) {
        userMovedFromFirstResult = true
        onAddonFilterSelected(addon)
        focusJob?.cancel()
        focusJob = scope.coroutineLaunch {
            withFrameNanos {}
            val targetRequester = if (addon == null) {
                chipFocusRequesters.getOrNull(1)
            } else {
                addonFocusRequesters[addon]
            }
            runCatching { targetRequester?.requestFocus() }
        }
    }

    LaunchedEffect(uiState.episodeSelectedAddonFilter) {
        streamListState.scrollToItem(0)
    }

    // --- Header ---
    Row(
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        DialogButton(
            text = stringResource(R.string.episodes_panel_back),
            onClick = onBackToEpisodes,
            isPrimary = false,
            modifier = Modifier
                .focusRequester(backButtonFocusRequester)
                .onFocusChanged { backButtonHasFocus = it.isFocused }
                .onKeyEvent { event ->
                    if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                        event.key == androidx.compose.ui.input.key.Key.DirectionDown
                    ) {
                        val activeIdx = if (uiState.episodeSelectedAddonFilter == null) 1
                            else (orderedAddonNames.indexOf(uiState.episodeSelectedAddonFilter) + 2).coerceAtLeast(1)
                        requestChipFocus(activeIdx)
                        true
                    } else false
                }
        )

        val season = uiState.episodeStreamsSeason
        val episode = uiState.episodeStreamsEpisode
        val title = uiState.episodeStreamsTitle
        Text(
            text = joinPlayerMeta(
                if (season != null && episode != null) {
                    stringResource(R.string.season_episode_format, season, episode)
                } else {
                    null
                },
                title
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = FetchTheme.extendedColors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }

    Spacer(modifier = Modifier.height(FetchTheme.spacing.lg))

    // --- Filter chips ---
    AnimatedVisibility(
        visible = uiState.episodeSourceChips.isNotEmpty() || uiState.episodeAvailableAddons.isNotEmpty(),
        enter = fadeIn(animationSpec = tween(FetchMotion.tokens.durations.fast)),
        exit = fadeOut(animationSpec = tween(FetchMotion.tokens.durations.quick))
    ) {
        Box(modifier = Modifier.onFocusChanged { chipsHasFocus = it.hasFocus }) {
            AddonFilterChips(
                addons = uiState.episodeAvailableAddons,
                sourceChips = uiState.episodeSourceChips,
                selectedAddon = uiState.episodeSelectedAddonFilter,
                isStillFetching = uiState.isLoadingEpisodeStreams ||
                    uiState.episodeSourceChips.any { it.status == SourceChipStatus.LOADING },
                onRefresh = {
                    userMovedFromFirstResult = false
                    firstResultFocusAssigned = false
                    onReload()
                },
                onAddonSelected = { onAddonFilterSelected(it) },
                externalFocusRequesters = chipFocusRequesters,
                externalOrderedNames = orderedAddonNames,
                onUpKey = {
                    try { backButtonFocusRequester.requestFocus() } catch (_: Exception) {}
                }
            )
        }
    }

    Spacer(modifier = Modifier.height(FetchTheme.spacing.lg))

    // --- Content ---
    when {
        uiState.isLoadingEpisodeStreams -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = FetchTheme.spacing.xl),
                contentAlignment = Alignment.Center
            ) {
                LoadingIndicator()
            }
        }

        uiState.episodeStreamsError != null -> {
            Text(
                text = uiState.episodeStreamsError,
                style = MaterialTheme.typography.bodyLarge,
                color = FetchTheme.colors.Player.TextSecondary
            )
        }

        uiState.episodeFilteredStreams.isEmpty() -> {
            Text(
                text = stringResource(R.string.episodes_panel_no_streams),
                style = MaterialTheme.typography.bodyLarge,
                color = FetchTheme.colors.Player.TextTertiary
            )
        }

        else -> {

            LazyColumn(
                state = streamListState,
                verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
                contentPadding = PaddingValues(top = FetchTheme.spacing.xs),
                modifier = Modifier
                    .fillMaxHeight()
                    .onFocusChanged { listHasFocus = it.hasFocus }
                    .dpadRepeatThrottle(moveFocusOnRepeat = false)
                    .onKeyEvent { event ->
                        if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onKeyEvent false

                        if (event.key == androidx.compose.ui.input.key.Key.DirectionDown) {
                            userMovedFromFirstResult = true
                        }

                        if (orderedAddonNames.isEmpty()) return@onKeyEvent false
                        val allOptions = listOf<String?>(null) + orderedAddonNames
                        val currentIdx = allOptions.indexOf(uiState.episodeSelectedAddonFilter)
                        when (event.key) {
                            androidx.compose.ui.input.key.Key.DirectionLeft -> {
                                if (isRtl) {
                                    if (currentIdx < allOptions.lastIndex) {
                                        onAddonFilterSelectedGuarded(allOptions[currentIdx + 1])
                                        true
                                    } else { true }
                                } else {
                                    if (currentIdx > 0) {
                                        onAddonFilterSelectedGuarded(allOptions[currentIdx - 1])
                                        true
                                    } else {
                                        true
                                    }
                                }
                            }
                            androidx.compose.ui.input.key.Key.DirectionRight -> {
                                if (isRtl) {
                                    if (currentIdx > 0) {
                                        onAddonFilterSelectedGuarded(allOptions[currentIdx - 1])
                                        true
                                    } else {
                                        true
                                    }
                                } else {
                                    if (currentIdx < allOptions.lastIndex) {
                                        onAddonFilterSelectedGuarded(allOptions[currentIdx + 1])
                                        true
                                    } else { true }
                                }
                            }
                            else -> false
                        }
                    }
            ) {
                itemsIndexed(uiState.episodeFilteredStreams, key = { index, _ ->
                    streamKeys[index]
                }) { index, stream ->
                    val isPlayingStream = index == playingStreamIndex
                    StreamCard(
                        stream = stream,
                        focusRequester = streamFocusRequesters.getValue(streamKeys[index]),
                        marked = isPlayingStream,
                        markedLabel = if (isPlayingStream) stringResource(R.string.sources_playing) else null,
                        showFileSizeBadges = uiState.showFileSizeBadges,
                        showAddonLogo = uiState.showAddonLogo,
                        badgePlacement = uiState.streamBadgePlacement,
                        exclusion = uiState.episodeStreamExclusions.takeIf { it.isNotEmpty() }?.get(stream.stableKey()),
                        onClick = { onStreamSelected(stream) },
                        onFocusChanged = { focused ->
                            if (focused) {
                                focusedStreamKey = streamKeys[index]
                            }
                            if (index == 0) {
                                firstCardHasFocus = focused
                            }
                        },
                        onUpKey = if (index == 0 && chipFocusRequesters.isNotEmpty()) {{
                            val idx = if (uiState.episodeSelectedAddonFilter == null) 1
                                      else orderedAddonNames.indexOf(uiState.episodeSelectedAddonFilter) + 2
                            requestChipFocus(idx)
                        }} else null
                    )
                }
            }
        }
    }
}

@Composable
private fun EpisodesListView(
    uiState: PlayerUiState,
    episodesFocusRequester: FocusRequester,
    onSeasonSelected: (Int) -> Unit,
    onEpisodeSelected: (Video) -> Unit
) {
    val seasonTabFocusRequester = remember { FocusRequester() }
    val episodesListState = rememberLazyListState()
    var seasonTabsFocused by remember { mutableStateOf(false) }
    var detailsEpisode by remember { mutableStateOf<Video?>(null) }
    val isEpisodeWatched: (Video) -> Boolean = { episode ->
        val episodeKey = episode.season?.let { s -> episode.episode?.let { e -> s to e } }
        episodeKey != null && (
            uiState.episodeWatchProgressMap[episodeKey]?.isCompleted() == true ||
                uiState.watchedEpisodeKeys.contains(episodeKey)
            )
    }
    val lastOpenedEpisodeIndex = remember(
        uiState.episodes,
        uiState.episodeStreamsForVideoId
    ) {
        val targetId = uiState.episodeStreamsForVideoId
        if (targetId.isNullOrBlank()) -1
        else uiState.episodes.indexOfFirst { it.id == targetId }
    }
    val currentEpisodeIndex = remember(uiState.episodes, uiState.currentSeason, uiState.currentEpisode) {
        uiState.episodes.indexOfFirst { episode ->
            episode.season == uiState.currentSeason && episode.episode == uiState.currentEpisode
        }
    }

    LaunchedEffect(uiState.showEpisodeStreams, uiState.episodes, currentEpisodeIndex) {
        if (uiState.showEpisodeStreams || uiState.episodes.isEmpty()) return@LaunchedEffect

        val targetIndex = when {
            lastOpenedEpisodeIndex >= 0 -> lastOpenedEpisodeIndex
            currentEpisodeIndex >= 0 -> currentEpisodeIndex
            else -> 0
        }
        runCatching {
            episodesListState.scrollToItem(targetIndex)
            // Focusing a tab loads its season and re-runs this effect, so pulling focus down here would drag the user off the tab row while browsing.
            if (seasonTabsFocused) return@runCatching
            delay(32)
            episodesFocusRequester.requestFocus()
        }
    }

    when {
        uiState.isLoadingEpisodes -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = FetchTheme.spacing.xl),
                contentAlignment = Alignment.Center
            ) {
                LoadingIndicator()
            }
        }

        uiState.episodesError != null -> {
            Text(
                text = uiState.episodesError,
                style = MaterialTheme.typography.bodyLarge,
                color = FetchTheme.colors.Player.TextSecondary
            )
        }

        uiState.episodes.isEmpty() -> {
            Text(
                text = stringResource(R.string.episodes_panel_no_episodes),
                style = MaterialTheme.typography.bodyLarge,
                color = FetchTheme.colors.Player.TextTertiary
            )
        }

        else -> {
            val sortedSeasons = remember(uiState.episodesAvailableSeasons) {
                val regular = uiState.episodesAvailableSeasons.filter { it > 0 }.sorted()
                val specials = uiState.episodesAvailableSeasons.filter { it == 0 }
                regular + specials
            }

            Column(modifier = Modifier.fillMaxHeight()) {
                if (sortedSeasons.isNotEmpty()) {
                    // hasFocus covers the whole row, so this stays true while moving between tabs and clears only once focus leaves for the list.
                    Box(modifier = Modifier.onFocusChanged { seasonTabsFocused = it.hasFocus }) {
                        EpisodesSeasonTabs(
                            seasons = sortedSeasons,
                            selectedSeason = uiState.episodesSelectedSeason,
                            selectedTabFocusRequester = seasonTabFocusRequester,
                            onSeasonSelected = onSeasonSelected
                        )
                    }

                    Spacer(modifier = Modifier.height(FetchTheme.spacing.md))
                }

                LazyColumn(
                    state = episodesListState,
                    verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
                    contentPadding = PaddingValues(top = FetchTheme.spacing.xs),
                    modifier = Modifier
                        .fillMaxHeight()
                        .focusProperties { up = seasonTabFocusRequester }
                ) {
                    itemsIndexed(uiState.episodes, key = { _, episode -> episode.id }) { index, episode ->
                        val isCurrent = episode.season == uiState.currentSeason &&
                            episode.episode == uiState.currentEpisode
                        val episodeKey = episode.season?.let { s -> episode.episode?.let { e -> s to e } }
                        // The episode playing now has evidently aired, whatever its listed date says.
                        val isUnaired = !isCurrent && isEpisodeUnaired(episode)
                        val requestInitialFocus = when {
                            lastOpenedEpisodeIndex >= 0 -> index == lastOpenedEpisodeIndex
                            currentEpisodeIndex >= 0 -> isCurrent
                            else -> index == 0
                        }
                        EpisodeItem(
                            episode = episode,
                            isCurrent = isCurrent,
                            isWatched = isEpisodeWatched(episode),
                            watchProgress = episodeKey?.let { uiState.episodeWatchProgressMap[it] },
                            isUnaired = isUnaired,
                            blurUnwatched = uiState.blurUnwatchedEpisodes,
                            focusRequester = episodesFocusRequester,
                            requestInitialFocus = requestInitialFocus,
                            availableSeasons = sortedSeasons,
                            currentSeason = uiState.episodesSelectedSeason,
                            onSeasonNavigate = onSeasonSelected,
                            onPreviousFromFirstSeason = {
                                runCatching { seasonTabFocusRequester.requestFocus() }.isSuccess
                            },
                            // An unaired episode has nothing to play yet, so it does not start a stream search.
                            onClick = { if (!isUnaired) onEpisodeSelected(episode) },
                            onLongClick = { detailsEpisode = episode }
                        )
                    }
                }
            }
        }
    }

    detailsEpisode?.let { episode ->
        val isCurrentlyPlaying = episode.season == uiState.currentSeason &&
            episode.episode == uiState.currentEpisode
        EpisodeOptionsOverlay(
            episode = episode,
            imdbRating = episode.rating,
            isWatched = isEpisodeWatched(episode),
            blurUnwatchedEpisodes = uiState.blurUnwatchedEpisodes,
            style = uiState.episodeOptionsOverlayStyle,
            isPending = false,
            showWatchedActions = false,
            isCurrentlyPlaying = isCurrentlyPlaying,
            isPlayEnabled = isCurrentlyPlaying || !isEpisodeUnaired(episode),
            onDismiss = { detailsEpisode = null },
            onNavigateEpisode = { step ->
                adjacentEpisode(uiState.episodes, episode, step)?.let { detailsEpisode = it }
            },
            canNavigatePrevious = adjacentEpisode(uiState.episodes, episode, -1) != null,
            canNavigateNext = adjacentEpisode(uiState.episodes, episode, 1) != null,
            onPlay = {
                detailsEpisode = null
                onEpisodeSelected(episode)
            },
            onToggleWatched = {}
        )
    }
}

/** True when the episode has a release date that is still in the future. Undated episodes count as aired. */
private fun isEpisodeUnaired(episode: Video): Boolean =
    isEpisodeReleaseAired(episode.released) == false

// The panel clips descriptions to two lines, so it starts revealing the rest a little sooner than the default.
private const val EpisodeDescriptionScrollDelayMillis = 5000L

// Matches the debounce the details screen uses for the same focus-driven season switch.
private const val SeasonFocusSelectDelayMillis = 150L

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun EpisodesSeasonTabs(
    seasons: List<Int>,
    selectedSeason: Int?,
    selectedTabFocusRequester: FocusRequester,
    onSeasonSelected: (Int) -> Unit
) {
    val seasonTabsListState = rememberLazyListState()
    // Falls back to the first tab for an unknown season, so the focus requester always has a tab to attach to.
    val focusEntryIndex = remember(seasons, selectedSeason) {
        seasons.indexOf(selectedSeason).coerceAtLeast(0)
    }

    LaunchedEffect(selectedSeason, seasons) {
        val targetIndex = seasons.indexOf(selectedSeason)
        if (seasonTabsListState.layoutInfo.visibleItemsInfo.any { it.index == targetIndex }) return@LaunchedEffect
        if (targetIndex >= 0) {
            runCatching { seasonTabsListState.animateScrollToItem(targetIndex) }
        }
    }

    // Debounced so holding the D-pad across the row does not load every season it passes through.
    var pendingSeason by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(pendingSeason) {
        val target = pendingSeason ?: return@LaunchedEffect
        delay(SeasonFocusSelectDelayMillis)
        onSeasonSelected(target)
        pendingSeason = null
    }

    LazyRow(
        state = seasonTabsListState,
        modifier = Modifier
            .fillMaxWidth()
            .focusRestorer(selectedTabFocusRequester),
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
        contentPadding = PaddingValues(horizontal = FetchTheme.spacing.xs, vertical = FetchTheme.spacing.xs)
    ) {
        itemsIndexed(seasons, key = { _, season -> season }) { index, season ->
            val isSelected = selectedSeason == season
            var isFocused by remember { mutableStateOf(false) }

            Card(
                onClick = { onSeasonSelected(season) },
                modifier = Modifier
                    .playerChoiceSemantics(selected = isSelected, role = Role.Tab)
                    .then(if (index == focusEntryIndex) Modifier.focusRequester(selectedTabFocusRequester) else Modifier)
                    .onFocusChanged {
                        isFocused = it.isFocused
                        if (it.isFocused && season != selectedSeason) pendingSeason = season
                    },
                shape = CardDefaults.shape(shape = RoundedCornerShape(FetchTheme.spacing.xl)),
                colors = CardDefaults.colors(
                    // Focus is white on any tab; the selected season, unfocused, is the lighter
                    // fill. Before, selected was white and focus was the accent, the reverse of
                    // every other screen.
                    containerColor = if (isSelected) FetchTheme.colors.Player.ControlSelected else FetchTheme.colors.BackgroundCard,
                    focusedContainerColor = FetchTheme.colors.Player.Focus
                ),
                border = CardDefaults.border(
                    border = Border(
                        border = BorderStroke(FetchTheme.spacing.hairline, if (isSelected) Color.Transparent else FetchTheme.colors.Border),
                        shape = RoundedCornerShape(FetchTheme.spacing.xl)
                    ),
                    focusedBorder = Border(
                        border = FetchTheme.focusRing.border(),
                        shape = RoundedCornerShape(FetchTheme.spacing.xl)
                    )
                ),
                scale = CardDefaults.scale(focusedScale = 1.0f)
            ) {
                Text(
                    text = if (season == 0) stringResource(R.string.episodes_specials) else stringResource(R.string.episodes_season, season),
                    style = MaterialTheme.typography.labelLarge,
                    color = when {
                        isFocused -> FetchTheme.colors.Player.OnFocus
                        isSelected -> FetchTheme.colors.Player.TextPrimary
                        else -> FetchTheme.extendedColors.textSecondary
                    },
                    modifier = Modifier.padding(vertical = 10.dp, horizontal = 20.dp)
                )
            }
        }
    }
}

@Composable
private fun EpisodeItem(
    episode: Video,
    isCurrent: Boolean,
    isWatched: Boolean = false,
    watchProgress: WatchProgress? = null,
    isUnaired: Boolean = false,
    blurUnwatched: Boolean = false,
    focusRequester: FocusRequester,
    requestInitialFocus: Boolean,
    availableSeasons: List<Int> = emptyList(),
    currentSeason: Int? = null,
    onSeasonNavigate: (Int) -> Unit = {},
    onPreviousFromFirstSeason: () -> Boolean = { false },
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    val shouldBlur = blurUnwatched && !isWatched
    var isFocused by remember { mutableStateOf(false) }
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val context = LocalContext.current
    val resources = LocalResources.current
    // The spoiler option hides an unwatched episode's title and overview as well as its thumbnail.
    // The episode playing now is already on screen, so it keeps its text.
    val spoilerText = com.fetch.tv.ui.screens.detail.episodeSpoilerText(
        title = episode.title.localizeEpisodeTitle(context).ifBlank { resources.getString(R.string.episodes_episode) },
        overview = episode.overview,
        hideSpoilers = blurUnwatched && !isCurrent,
        isWatched = isWatched,
        hiddenTitle = com.fetch.tv.ui.screens.detail.neutralEpisodeTitle(
            resources.getString(R.string.episodes_episode),
            episode.episode
        )
    )
    val episodeTitle = spoilerText.title
    val formattedDate = remember(episode.released) {
        episode.released?.let { formatReleaseDate(it) }?.takeIf { it.isNotBlank() }
    }
    val dateLabel = when {
        !isUnaired -> formattedDate
        formattedDate != null -> stringResource(R.string.cw_airs_date, formattedDate)
        else -> stringResource(R.string.next_episode_unaired)
    }
    val runtimeLabel = remember(episode.runtime) {
        episode.runtime?.takeIf { it > 0 }?.let { formatRuntimeMinutes(it) }
    }
    val displayLocale = LocalConfiguration.current.locales[0]
    val ratingLabel = remember(episode.rating, displayLocale) {
        episode.rating?.takeIf { it > 0.0 }?.let { String.format(displayLocale, "%.1f", it) }
    }
    val metaLine = remember(dateLabel, runtimeLabel, ratingLabel) {
        listOfNotNull(dateLabel, runtimeLabel, ratingLabel?.let { "★ $it" })
            .takeIf { it.isNotEmpty() }
            ?.joinToString(" · ")
    }
    // Partly watched only; a finished episode already shows the watched check.
    val progressFraction = watchProgress
        ?.takeIf { !isWatched && it.isInProgress() }
        ?.progressPercentage
    val episodeCode = remember(episode.season, episode.episode, resources) {
        val s = episode.season
        val e = episode.episode
        if (s != null && e != null) {
            resources.getString(R.string.season_episode_format, s, e)
        } else {
            null
        }
    }

    Card(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (requestInitialFocus) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { isFocused = it.isFocused }
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                    // In RTL, DPAD_LEFT visually moves toward later items and
                    // DPAD_RIGHT toward earlier items (mirrors the season tabs row).
                    val isPreviousKey = if (isRtl) {
                        keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    } else {
                        keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    }
                    val isNextKey = if (isRtl) {
                        keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    } else {
                        keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    }

                    if (isPreviousKey) {
                        // Navigate to previous season
                        if (currentSeason != null && availableSeasons.isNotEmpty()) {
                            val currentIndex = availableSeasons.indexOf(currentSeason)
                            if (currentIndex > 0) {
                                val previousSeason = availableSeasons[currentIndex - 1]
                                onSeasonNavigate(previousSeason)
                                return@onPreviewKeyEvent true
                            }
                            if (onPreviousFromFirstSeason()) return@onPreviewKeyEvent true
                        }
                    } else if (isNextKey) {
                        // Navigate to next season
                        if (currentSeason != null && availableSeasons.isNotEmpty()) {
                            val currentIndex = availableSeasons.indexOf(currentSeason)
                            if (currentIndex < availableSeasons.size - 1) {
                                val nextSeason = availableSeasons[currentIndex + 1]
                                onSeasonNavigate(nextSeason)
                                return@onPreviewKeyEvent true
                            }
                        }
                    }
                }
                false
            },
        colors = CardDefaults.colors(
            containerColor = FetchTheme.colors.BackgroundCard,
            focusedContainerColor = FetchTheme.colors.FocusBackground
        ),
        border = CardDefaults.border(
            focusedBorder = Border(
                border = FetchTheme.focusRing.border(),
                shape = RoundedCornerShape(FetchTheme.radii.xl)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1.01f),
        shape = CardDefaults.shape(shape = RoundedCornerShape(FetchTheme.radii.xl))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top
        ) {
            // Thumbnail with episode badge
            Box(
                modifier = Modifier
                    .width(130.dp)
                    .height(90.dp)
                    .clip(RoundedCornerShape(FetchTheme.radii.md))
                    .background(FetchTheme.colors.SurfaceVariant)
            ) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(episode.thumbnail)
                        .crossfade(true)
                        .apply {
                            if (shouldBlur) {
                                transformations(com.fetch.tv.ui.util.BlurTransformation())
                            }
                        }
                        .build(),
                    contentDescription = episodeTitle,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (isUnaired) Modifier.alpha(UnairedThumbnailAlpha) else Modifier),
                    contentScale = ContentScale.Crop
                )

                if (progressFraction != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(horizontal = FetchTheme.spacing.sm, vertical = FetchTheme.spacing.xs)
                            .fetchCardProgress(progressFraction, FetchTheme.colors.Accent)
                    )
                }

                if (episodeCode != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(FetchTheme.spacing.sm)
                            .clip(RoundedCornerShape(FetchTheme.radii.sm))
                            .background(FetchTheme.colors.Player.Scrim)
                            .padding(horizontal = FetchTheme.spacing.sm, vertical = FetchTheme.spacing.xs)
                    ) {
                        Text(
                            text = episodeCode,
                            style = MaterialTheme.typography.labelMedium,
                            color = FetchTheme.colors.Player.TextPrimary
                        )
                    }
                }

                if (isCurrent) {
                    // A play glyph and the word, as the Sources panel marks the playing stream; the
                    // old eye icon read as "watched".
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(FetchTheme.radii.md))
                            .background(FetchTheme.colors.Player.Scrim)
                            .padding(horizontal = FetchTheme.spacing.xs, vertical = FetchTheme.spacing.xxs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xxs)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = FetchTheme.colors.Primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = stringResource(R.string.sources_playing),
                            style = MaterialTheme.typography.labelSmall,
                            color = FetchTheme.colors.Player.TextPrimary
                        )
                    }
                } else if (isWatched) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(22.dp)
                            .clip(RoundedCornerShape(FetchTheme.radii.md))
                            .background(FetchTheme.colors.Player.Scrim),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            // Read with the episode, not left to the green tick (#739).
                            contentDescription = stringResource(R.string.episodes_cd_watched),
                            tint = FetchTheme.colors.Primary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            // Episode info
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
            ) {
                Text(
                    text = episodeTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = FetchTheme.colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (metaLine != null) {
                    Text(
                        text = metaLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isUnaired) FetchTheme.extendedColors.textSecondary else FetchTheme.extendedColors.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                spoilerText.overview.takeIf { it.isNotBlank() }?.let {
                    FocusScrollingText(
                        text = it,
                        focused = isFocused,
                        style = MaterialTheme.typography.bodySmall.copy(
                            textDirection = it.contentTextDirection()
                        ),
                        maxLines = 2,
                        color = FetchTheme.extendedColors.textSecondary,
                        startDelayMillis = EpisodeDescriptionScrollDelayMillis
                    )
                }
            }
        }
    }
}

private const val UnairedThumbnailAlpha = 0.45f
