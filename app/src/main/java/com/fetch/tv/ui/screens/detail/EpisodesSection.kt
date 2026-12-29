package com.fetch.tv.ui.screens.detail

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import com.fetch.tv.ui.components.focusRequesterFor
import com.fetch.tv.ui.theme.cardCornerRadius
import com.fetch.tv.domain.model.THEME_CARD_CORNER_RADIUS
import com.fetch.tv.ui.components.cardProgressDescription
import com.fetch.tv.ui.components.fetchCardProgress
import com.fetch.tv.ui.components.FetchCardDefaults
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import com.fetch.tv.ui.theme.FetchPrimitives
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.tv.core.util.parseEpisodeReleaseLocalDate
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.transformations
import com.fetch.tv.R
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.model.EpisodeOptionsOverlayStyle
import com.fetch.tv.ui.components.FocusMarqueeText
import com.fetch.tv.ui.components.ImdbRatingSourceLabel
import com.fetch.tv.ui.components.LightweightCard
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.components.WatchedMarker
import com.fetch.tv.ui.theme.FetchTheme
import android.text.format.DateFormat
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import com.fetch.tv.ui.util.contentTextDirection
import com.fetch.tv.ui.util.formatRuntimeMinutes
import com.fetch.tv.ui.util.localizeEpisodeTitle
import com.fetch.tv.ui.util.rememberLongPressKeyTracker
import com.fetch.tv.ui.theme.FetchContentColors
import com.fetch.tv.ui.util.dpadRepeatThrottle
import com.fetch.tv.ui.util.isSelectKey

private const val EPISODE_CARD_CONTENT_TYPE = "episode_card"
private const val EPISODE_RESTORE_FALLBACK_MS = 250L
private const val EPISODE_RESTORE_FOCUS_ATTEMPTS = 24
private const val EPISODE_OVERLAY_PREFETCH_DELAY_MS = 120L
private const val SEASON_EDGE_PIN_COUNT = 4

@OptIn(ExperimentalTvMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun SeasonTabs(
    seasons: List<Int>,
    selectedSeason: Int,
    onSeasonSelected: (Int) -> Unit,
    onSeasonLongPress: (Int) -> Unit = {},
    selectedTabFocusRequester: FocusRequester,
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    isFocusEnabled: Boolean = true
) {
    // Move season 0 (specials) to the end
    val sortedSeasons = remember(seasons) {
        val regularSeasons = seasons.filter { it > 0 }.sorted()
        val specials = seasons.filter { it == 0 }
        regularSeasons + specials
    }

    val tabRadius = FetchTheme.radii.xl
    val tabShape = remember(tabRadius) { RoundedCornerShape(tabRadius) }
    val tabBorder = CardDefaults.border(
        focusedBorder = Border(
            border = FetchTheme.focusRing.border(),
            shape = RoundedCornerShape(FetchTheme.radii.xl)
        )
    )
    val tabScale = CardDefaults.scale(focusedScale = 1.0f)
    val typography = MaterialTheme.typography
    val tabTextStyle = remember(typography) { typography.titleMedium }
    val textSecondary = FetchTheme.extendedColors.textSecondary
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val initialSeasonIndex = remember(sortedSeasons, selectedSeason) {
        (sortedSeasons.indexOf(selectedSeason) - (SEASON_EDGE_PIN_COUNT - 1)).coerceAtLeast(0)
    }
    val lazyListState = rememberLazyListState(initialFirstVisibleItemIndex = initialSeasonIndex)

    var suppressFocusSwitch by remember { mutableStateOf(false) }
    var lastAppliedSeason by remember { mutableIntStateOf(selectedSeason) }
    var lastFocusedSeason by remember { mutableIntStateOf(selectedSeason) }
    val seasonFocusRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    // Clear suppress whenever selectedSeason actually settles (composition runs
    // with the new value). This guarantees reset even if the scroll coroutine is cancelled.
    if (lastAppliedSeason != selectedSeason) {
        lastAppliedSeason = selectedSeason
        suppressFocusSwitch = false
        lastFocusedSeason = selectedSeason
    }

    var pendingSeason by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(pendingSeason) {
        val target = pendingSeason ?: return@LaunchedEffect
        delay(150)
        if (pendingSeason != target) return@LaunchedEffect
        onSeasonSelected(target)
        if (pendingSeason == target) pendingSeason = null
    }

    LaunchedEffect(sortedSeasons, selectedSeason) {
        val selectedIndex = sortedSeasons.indexOf(selectedSeason)
        if (selectedIndex < 0) return@LaunchedEffect
        val lastIndex = sortedSeasons.lastIndex
        val pinToStart = selectedIndex < SEASON_EDGE_PIN_COUNT
        val pinToEnd = selectedIndex > lastIndex - SEASON_EDGE_PIN_COUNT
        var attempts = 0
        while (attempts < 2) {
            attempts++
            val info = snapshotFlow { lazyListState.layoutInfo }
                .first { it.visibleItemsInfo.isNotEmpty() }
            val visible = info.visibleItemsInfo
            val contentEnd = info.viewportEndOffset - info.afterContentPadding
            if (pinToStart) {
                if (lazyListState.firstVisibleItemIndex != 0 || lazyListState.firstVisibleItemScrollOffset != 0) {
                    suppressFocusSwitch = true
                    lazyListState.scrollToItem(0)
                    suppressFocusSwitch = false
                }
                return@LaunchedEffect
            }
            if (pinToEnd) {
                val lastItem = visible.firstOrNull { it.index == lastIndex }
                if (lastItem == null) {
                    suppressFocusSwitch = true
                    lazyListState.scrollToItem(
                        lastIndex,
                        scrollOffset = -(contentEnd - visible.last().size).coerceAtLeast(0)
                    )
                    suppressFocusSwitch = false
                    snapshotFlow { lazyListState.layoutInfo }
                        .first { it.visibleItemsInfo.any { it.index == lastIndex } }
                    continue
                }
                if (lastItem.offset + lastItem.size > contentEnd) {
                    suppressFocusSwitch = true
                    lazyListState.scrollToItem(
                        lastIndex,
                        scrollOffset = -(contentEnd - lastItem.size)
                    )
                    suppressFocusSwitch = false
                }
                return@LaunchedEffect
            }
            val item = visible.firstOrNull { it.index == selectedIndex }
            if (item == null) {
                suppressFocusSwitch = true
                if (selectedIndex > visible.last().index) {
                    lazyListState.scrollToItem(
                        selectedIndex,
                        scrollOffset = -(contentEnd - visible.last().size).coerceAtLeast(0)
                    )
                } else {
                    lazyListState.scrollToItem(selectedIndex)
                }
                suppressFocusSwitch = false
                snapshotFlow { lazyListState.layoutInfo }
                    .first { it.visibleItemsInfo.any { it.index == selectedIndex } }
                continue
            }
            when {
                item.offset < 0 -> {
                    suppressFocusSwitch = true
                    lazyListState.scrollToItem(selectedIndex)
                    suppressFocusSwitch = false
                }
                item.offset + item.size > contentEnd -> {
                    suppressFocusSwitch = true
                    lazyListState.scrollToItem(
                        selectedIndex,
                        scrollOffset = -(contentEnd - item.size)
                    )
                    suppressFocusSwitch = false
                }
            }
            break
        }
    }

    val restorerRequester = remember(lastFocusedSeason, selectedSeason, selectedTabFocusRequester) {
        when {
            lastFocusedSeason == selectedSeason -> selectedTabFocusRequester
            else -> seasonFocusRequesters.focusRequesterFor(lastFocusedSeason)
        }
    }

    val seasonActionsLabel = stringResource(R.string.episodes_season_actions)

    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .focusRestorer {
                if (suppressFocusSwitch || pendingSeason != null) {
                    FocusRequester.Cancel
                } else {
                    restorerRequester
                }
            }
            .focusGroup(),
        state = lazyListState,
        contentPadding = PaddingValues(horizontal = FetchTheme.spacing.xxxl, vertical = FetchTheme.spacing.xl),
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
    ) {
        items(sortedSeasons, key = { it }) { season ->
            val isSelected = season == selectedSeason
            val isRightEdge = if (isRtl) season == sortedSeasons.first() else season == sortedSeasons.last()
            val isLeftEdge = if (isRtl) season == sortedSeasons.last() else season == sortedSeasons.first()
            var isFocused by remember { mutableStateOf(false) }
            var longPressTriggered by remember { mutableStateOf(false) }
            val longPressKeyTracker = rememberLongPressKeyTracker()
            val seasonFocusRequester = if (isSelected) {
                selectedTabFocusRequester
            } else {
                remember(season) { seasonFocusRequesters.focusRequesterFor(season) }
            }

            Card(
                onClick = {
                    if (longPressTriggered) {
                        longPressTriggered = false
                    } else {
                        onSeasonSelected(season)
                    }
                },
                modifier = Modifier
                    .semantics {
                        role = Role.Tab
                        selected = isSelected
                        // Holding OK or pressing Menu opens these; TalkBack needs it as a long click.
                        onLongClick(label = seasonActionsLabel) {
                            onSeasonLongPress(season)
                            true
                        }
                    }
                    .focusRequester(seasonFocusRequester)
                    .focusProperties {
                        canFocus = isFocusEnabled
                        if (isRightEdge) right = FocusRequester.Cancel
                        if (isLeftEdge) left = FocusRequester.Cancel
                        if (isSelected && downFocusRequester != null) {
                            down = downFocusRequester
                        }
                        if (upFocusRequester != null) {
                            up = upFocusRequester
                        }
                    }
                    .onFocusChanged {
                    val nowFocused = it.isFocused
                    isFocused = nowFocused
                    if (nowFocused) {
                        lastFocusedSeason = season
                        if (!isSelected && !suppressFocusSwitch) {
                            pendingSeason = season
                        }
                    }
                }
                    .onPreviewKeyEvent { event ->
                        val native = event.nativeKeyEvent
                        if (native.action == AndroidKeyEvent.ACTION_DOWN) {
                            if (native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                                longPressTriggered = true
                                onSeasonLongPress(season)
                                return@onPreviewKeyEvent true
                            }
                        }
                        if (longPressKeyTracker.handle(native, ::isSelectKey) {
                                longPressTriggered = true
                                onSeasonLongPress(season)
                            }
                        ) {
                            if (native.action == AndroidKeyEvent.ACTION_UP) {
                                longPressTriggered = false
                            }
                            return@onPreviewKeyEvent true
                        }
                        if (native.action == AndroidKeyEvent.ACTION_UP &&
                            longPressTriggered &&
                            (isSelectKey(native.keyCode) || native.keyCode == AndroidKeyEvent.KEYCODE_MENU)
                        ) {
                            longPressTriggered = false
                            return@onPreviewKeyEvent true
                        }
                        false
                    },
                shape = CardDefaults.shape(shape = tabShape),
                colors = CardDefaults.colors(
                    containerColor = if (isSelected) FetchTheme.colors.SurfaceVariant else FetchTheme.colors.BackgroundCard,
                    focusedContainerColor = FetchTheme.colors.Highlight
                ),
                border = tabBorder,
                scale = tabScale
            ) {
                val labelColor = when {
                    isFocused -> FetchTheme.colors.OnHighlight
                    isSelected -> FetchTheme.colors.TextPrimary
                    else -> textSecondary
                }
                Text(
                    text = if (season == 0) stringResource(R.string.episodes_specials) else stringResource(R.string.episodes_season, season),
                    style = tabTextStyle,
                    color = labelColor,
                    modifier = Modifier
                        .selectedTabIndicator(
                            selected = isSelected,
                            color = labelColor,
                            thickness = FetchTheme.strokes.heavy,
                            inset = 20.dp
                        )
                        .padding(vertical = 10.dp, horizontal = 20.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun EpisodesRow(
    episodes: List<Video>,
    episodeProgressMap: Map<Pair<Int, Int>, com.fetch.tv.domain.model.WatchProgress> = emptyMap(),
    episodeRatings: Map<Pair<Int, Int>, Double> = emptyMap(),
    watchedEpisodes: Set<Pair<Int, Int>> = emptySet(),
    episodeWatchedPendingKeys: Set<String> = emptySet(),
    blurUnwatchedEpisodes: Boolean = false,
    episodeOptionsOverlayStyle: EpisodeOptionsOverlayStyle = EpisodeOptionsOverlayStyle.ARTWORK,
    posterCardCornerRadiusDp: Int = THEME_CARD_CORNER_RADIUS,
    onEpisodeClick: (Video) -> Unit,
    canPlayEpisode: (Video) -> Boolean = { true },
    onEpisodeManualPlayClick: (Video) -> Unit = onEpisodeClick,
    onEpisodeStartFromBeginningClick: (Video) -> Unit = onEpisodeClick,
    onToggleEpisodeWatched: (Video) -> Unit,
    /** "Mark as watched on…" for an unwatched episode. */
    onMarkEpisodeWatchedOn: (Video) -> Unit = {},
    showManualPlayOption: Boolean = false,
    onMarkSeasonWatched: (Int) -> Unit = {},
    onMarkSeasonUnwatched: (Int) -> Unit = {},
    isSeasonFullyWatched: Boolean = false,
    selectedSeason: Int = 1,
    onOpenEpisodeComments: (Video) -> Unit = {},
    showOpenEpisodeComments: Boolean = false,
    onMarkPreviousEpisodesWatched: (Video) -> Unit = {},
    upFocusRequester: FocusRequester,
    downFocusRequester: FocusRequester? = null,
    episodeFocusRequesters: MutableMap<String, FocusRequester> = mutableMapOf(),
    /** The episode Play starts, marked "Up next" on its card. */
    nextEpisodeId: String? = null,
    restoreEpisodeId: String? = null,
    restoreFocusToken: Int = 0,
    onRestoreFocusHandled: () -> Unit = {},
    onEpisodeFocused: (episodeId: String) -> Unit = {},
    scrollToEpisodeId: String? = null,
    onScrollToEpisodeHandled: () -> Unit = {},
    anchorEpisodeId: String? = null,
    windowResetKey: String? = null
) {
    val dedupedEpisodes = remember(episodes) { episodes.distinctBy { it.id } }
    var optionsEpisode by remember { mutableStateOf<Video?>(null) }
    val isOverlayOpen = optionsEpisode != null
    val cardMetrics = rememberEpisodeCardMetrics(posterCardCornerRadiusDp)
    val density = LocalDensity.current
    val rowPrefetchStrategy = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 2) }
    val initialEpisodeIndex = remember(dedupedEpisodes, restoreEpisodeId, scrollToEpisodeId, anchorEpisodeId) {
        val initialEpisodeId = restoreEpisodeId ?: scrollToEpisodeId ?: anchorEpisodeId
        val targetIndex = dedupedEpisodes.indexOfFirst { it.id == initialEpisodeId }
        if (restoreEpisodeId != null) {
            (targetIndex - 1).coerceAtLeast(0)
        } else {
            targetIndex.coerceAtLeast(0)
        }
    }
    val lazyListState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialEpisodeIndex,
        prefetchStrategy = rowPrefetchStrategy
    )
    val episodeWindowIds = remember(dedupedEpisodes) { dedupedEpisodes.map { it.id } }
    lazyListState.keepDetailRowWindow(
        itemIds = episodeWindowIds,
        lazyKeyAt = { index -> dedupedEpisodes.getOrNull(index)?.id },
        resetKey = windowResetKey
    )
    val episodeIds = remember(dedupedEpisodes) { dedupedEpisodes.mapTo(mutableSetOf()) { it.id } }
    LaunchedEffect(episodeIds, episodeFocusRequesters) {
        episodeFocusRequesters.keys.retainAll(episodeIds)
    }

    LaunchedEffect(restoreFocusToken, restoreEpisodeId, dedupedEpisodes) {
        if (restoreFocusToken <= 0 || restoreEpisodeId.isNullOrBlank()) return@LaunchedEffect
        if (dedupedEpisodes.none { it.id == restoreEpisodeId }) {
            if (dedupedEpisodes.isEmpty()) return@LaunchedEffect
            delay(EPISODE_RESTORE_FALLBACK_MS)
            if (dedupedEpisodes.none { it.id == restoreEpisodeId }) {
                onRestoreFocusHandled()
            }
            return@LaunchedEffect
        }
        val index = dedupedEpisodes.indexOfFirst { it.id == restoreEpisodeId }
        if (index >= 0) {
            val offsetPx = with(density) { (cardMetrics.cardWidth * 2f / 3f - cardMetrics.itemSpacing).roundToPx() }
            lazyListState.scrollToItem(index, scrollOffset = -offsetPx)
        }
        repeat(EPISODE_RESTORE_FOCUS_ATTEMPTS) {
            val requester = episodeFocusRequesters[restoreEpisodeId]
            if (requester != null && requester.requestFocusAfterFrames(frames = 1)) {
                delay(EPISODE_RESTORE_FALLBACK_MS)
                onRestoreFocusHandled()
                return@LaunchedEffect
            }
            withFrameNanos { }
        }
    }

    LaunchedEffect(scrollToEpisodeId, dedupedEpisodes) {
        if (scrollToEpisodeId.isNullOrBlank()) return@LaunchedEffect
        val index = dedupedEpisodes.indexOfFirst { it.id == scrollToEpisodeId }
        if (index < 0) return@LaunchedEffect
        val offsetPx = with(density) { (cardMetrics.cardWidth * 2f / 3f - cardMetrics.itemSpacing).roundToPx() }
        lazyListState.scrollToItem(index, scrollOffset = -offsetPx)
        onScrollToEpisodeHandled()
    }

    var anchorPlaced by remember { mutableStateOf(false) }
    LaunchedEffect(dedupedEpisodes) {
        if (anchorPlaced) return@LaunchedEffect
        if (!restoreEpisodeId.isNullOrBlank() || !scrollToEpisodeId.isNullOrBlank()) {
            anchorPlaced = true
            return@LaunchedEffect
        }
        val anchor = anchorEpisodeId ?: run {
            anchorPlaced = true
            return@LaunchedEffect
        }
        val index = dedupedEpisodes.indexOfFirst { it.id == anchor }
        if (index < 0) return@LaunchedEffect
        snapshotFlow { lazyListState.layoutInfo.visibleItemsInfo.map { it.index } }
            .first { it.isNotEmpty() }
        if (index !in lazyListState.layoutInfo.visibleItemsInfo.map { it.index }) {
            lazyListState.scrollToItem(index)
        }
        anchorPlaced = true
    }

    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            // Horizontal repeats only; vertical keys leave the row and belong to the page's own scroll.
            .dpadRepeatThrottle(verticalGateMs = 0L, moveFocusOnRepeat = false),
        state = lazyListState,
        contentPadding = PaddingValues(
            horizontal = cardMetrics.rowHorizontalPadding,
            vertical = cardMetrics.rowVerticalPadding
        ),
        horizontalArrangement = Arrangement.spacedBy(cardMetrics.itemSpacing)
    ) {
        items(
            items = dedupedEpisodes,
            key = { it.id },
            contentType = { EPISODE_CARD_CONTENT_TYPE }
        ) { episode ->
            val seasonEp = remember(episode.season, episode.episode) { episode.season?.let { s -> episode.episode?.let { e -> s to e } } }
            val progress = remember(seasonEp, episodeProgressMap) { seasonEp?.let { episodeProgressMap[it] } }
            val imdbRating = remember(seasonEp, episodeRatings) { seasonEp?.let { episodeRatings[it] } }
            val isMarkedWatched = remember(seasonEp, watchedEpisodes) { seasonEp?.let { watchedEpisodes.contains(it) } ?: false }
            val episodeFocusRequester = remember(episode.id) { episodeFocusRequesters.focusRequesterFor(episode.id) }
            val episodeOnClick = remember(episode, onEpisodeClick) { { onEpisodeClick(episode) } }
            val episodeOnLongPress = remember(episode.id) { { optionsEpisode = episode } }
            val episodeOnFocused = remember(episode.id) { { onEpisodeFocused(episode.id) } }
            val isRestoreTarget = episode.id == restoreEpisodeId
            val episodeOnFocusRestored = remember(isRestoreTarget, onRestoreFocusHandled) {
                if (isRestoreTarget) onRestoreFocusHandled else null
            }
            EpisodeCard(
                episode = episode,
                watchProgress = progress,
                imdbRating = imdbRating,
                isMarkedWatched = isMarkedWatched,
                isUpNext = episode.id == nextEpisodeId,
                blurUnwatched = blurUnwatchedEpisodes,
                suppressMarquee = isOverlayOpen,
                cardMetrics = cardMetrics,
                onClick = episodeOnClick,
                onLongPress = episodeOnLongPress,
                upFocusRequester = upFocusRequester,
                downFocusRequester = downFocusRequester,
                focusRequester = episodeFocusRequester,
                isFocusEnabled = restoreEpisodeId.isNullOrBlank() || isRestoreTarget,
                onFocused = episodeOnFocused,
                onFocusRestored = episodeOnFocusRestored
            )
        }
    }

    optionsEpisode?.let { selectedEpisode ->
        val selectedWatched = selectedEpisode.season?.let { season ->
            selectedEpisode.episode?.let { episode ->
                episodeProgressMap[season to episode]?.isCompleted() == true
                    || watchedEpisodes.contains(season to episode)
            }
        } ?: false
        val isPending = episodeWatchedPendingKeys.contains(episodePendingKey(selectedEpisode))
        val firstEpisodeInSeason = dedupedEpisodes.minByOrNull { it.episode ?: Int.MAX_VALUE }
        val selectedNumber = selectedEpisode.episode
        val firstNumber = firstEpisodeInSeason?.episode
        val hasPreviousEpisodes = selectedNumber != null &&
            firstNumber != null &&
            selectedNumber > firstNumber

        EpisodeOptionsOverlay(
            episode = selectedEpisode,
            imdbRating = selectedEpisode.season?.let { season ->
                selectedEpisode.episode?.let { episode -> episodeRatings[season to episode] }
            },
            isWatched = selectedWatched,
            blurUnwatchedEpisodes = blurUnwatchedEpisodes,
            style = episodeOptionsOverlayStyle,
            isPending = isPending,
            isSeasonFullyWatched = isSeasonFullyWatched,
            hasPreviousEpisodes = hasPreviousEpisodes,
            hasProgress = selectedEpisode.season?.let { season ->
                selectedEpisode.episode?.let { episode ->
                    episodeProgressMap[season to episode]?.let { progress ->
                        !progress.isCompleted() && progress.position > 0
                    }
                }
            } ?: false,
            onDismiss = { optionsEpisode = null },
            onNavigateEpisode = { step ->
                adjacentEpisode(dedupedEpisodes, selectedEpisode, step)?.let { optionsEpisode = it }
            },
            canNavigatePrevious = adjacentEpisode(dedupedEpisodes, selectedEpisode, -1) != null,
            canNavigateNext = adjacentEpisode(dedupedEpisodes, selectedEpisode, 1) != null,
            isPlayEnabled = canPlayEpisode(selectedEpisode),
            onPlay = {
                onEpisodeClick(selectedEpisode)
                optionsEpisode = null
            },
            onStartFromBeginning = {
                onEpisodeStartFromBeginningClick(selectedEpisode)
                optionsEpisode = null
            },
            onOpenEpisodeComments = {
                onOpenEpisodeComments(selectedEpisode)
                optionsEpisode = null
            },
            showOpenEpisodeComments = showOpenEpisodeComments,
            onPlayManually = {
                onEpisodeManualPlayClick(selectedEpisode)
                optionsEpisode = null
            },
            showPlayManually = showManualPlayOption && canPlayEpisode(selectedEpisode),
            onToggleWatched = {
                onToggleEpisodeWatched(selectedEpisode)
                optionsEpisode = null
            },
            onMarkWatchedOn = {
                onMarkEpisodeWatchedOn(selectedEpisode)
                optionsEpisode = null
            },
            onMarkSeasonWatched = {
                onMarkSeasonWatched(selectedSeason)
                optionsEpisode = null
            },
            onMarkSeasonUnwatched = {
                onMarkSeasonUnwatched(selectedSeason)
                optionsEpisode = null
            },
            onMarkPreviousEpisodesWatched = {
                onMarkPreviousEpisodesWatched(selectedEpisode)
                optionsEpisode = null
            }
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun EpisodeCard(
    episode: Video,
    watchProgress: com.fetch.tv.domain.model.WatchProgress? = null,
    imdbRating: Double? = null,
    isMarkedWatched: Boolean = false,
    isUpNext: Boolean = false,
    blurUnwatched: Boolean = false,
    suppressMarquee: Boolean = false,
    cardMetrics: EpisodeCardMetrics,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    upFocusRequester: FocusRequester,
    downFocusRequester: FocusRequester? = null,
    focusRequester: FocusRequester,
    isFocusEnabled: Boolean = true,
    onFocused: (() -> Unit)? = null,
    onFocusRestored: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val formattedDate = remember(episode.released) {
        episode.released?.let(::formatEpisodeCardDate).orEmpty()
    }
    val runtimeLabel = remember(episode.runtime) {
        episode.runtime?.takeIf { it > 0 }?.let(::formatEpisodeRuntime)
    }
    val displayLocale = configuration.locales[0]
    val ratingLabel = remember(imdbRating, displayLocale) {
        imdbRating?.takeIf { it > 0.0 }?.let { String.format(displayLocale, "%.1f", it) }
    }
    val isWatched = remember(watchProgress, isMarkedWatched) { watchProgress?.isCompleted() == true || isMarkedWatched }
    val shouldBlur = remember(blurUnwatched, isWatched) { blurUnwatched && !isWatched }
    val progressPercent = remember(watchProgress) { watchProgress?.progressPercentage ?: 0f }
    val showProgress = remember(watchProgress) { watchProgress?.isInProgress() == true }
    val showCompletedBadge = isWatched
    val showNotStartedBadge = remember(showCompletedBadge, progressPercent) { !showCompletedBadge && progressPercent < 0.02f }
    val isUnavailable = remember(episode.available) { episode.available == false }
    val cardBgColor = FetchTheme.colors.BackgroundCard
    val isFocusedState = remember { mutableStateOf(false) }
    val cardCornerRadius = remember(cardMetrics.cornerRadius, density) {
        with(density) { cardMetrics.cornerRadius.toPx() }
    }
    var isFocused by isFocusedState
    var longPressTriggered by remember { mutableStateOf(false) }
    val longPressKeyTracker = rememberLongPressKeyTracker()
    val shape = remember(cardMetrics.cornerRadius) { RoundedCornerShape(cardMetrics.cornerRadius) }
    val thumbnailWidthPx = remember(cardMetrics.cardWidth, density) {
        with(density) { cardMetrics.cardWidth.roundToPx() }
    }
    val thumbnailHeightPx = remember(cardMetrics.cardHeight, density) {
        with(density) { cardMetrics.cardHeight.roundToPx() }
    }
    val overlayBrush = remember {
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.0f to Color.Transparent,
                0.15f to Color.Black.copy(alpha = 0.08f),
                0.35f to Color.Black.copy(alpha = 0.28f),
                0.60f to Color.Black.copy(alpha = 0.72f),
                0.85f to Color.Black.copy(alpha = 0.90f),
                1.0f to Color.Black.copy(alpha = 0.96f)
            )
        )
    }
    val typography = MaterialTheme.typography
    val episodeBadgeStyle = remember(typography, cardMetrics) {
        typography.labelSmall.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = cardMetrics.episodeBadgeLetterSpacing,
            color = Color.White.copy(alpha = 0.9f)
        )
    }
    val titleStyle = remember(typography, cardMetrics) {
        typography.titleMedium.copy(
            fontWeight = FontWeight.ExtraBold,
            lineHeight = cardMetrics.titleLineHeight,
            shadow = Shadow(
                color = Color.Black,
                offset = Offset(0f, 1f),
                blurRadius = 1f
            )
        )
    }
    val descriptionStyle = remember(typography, cardMetrics) {
        typography.bodySmall.copy(
            color = Color.White.copy(alpha = 0.9f),
            lineHeight = cardMetrics.descriptionLineHeight,
            shadow = Shadow(
                color = Color.Black,
                offset = Offset(0f, 1f),
                blurRadius = 1f
            )
        )
    }
    val textSecondary = FetchTheme.colors.TextSecondary
    val metaLabelStyle = remember(typography, textSecondary) {
        typography.labelSmall.copy(color = textSecondary)
    }
    val ratingStyle = remember(typography) {
        typography.labelSmall.copy(
            color = FetchPrimitives.imdb,
            fontWeight = FontWeight.SemiBold
        )
    }
    val badgeBgColor = remember { Color.Black.copy(alpha = 0.42f) }
    val badgeShape = remember(cardMetrics.episodeBadgeCornerRadius) { RoundedCornerShape(cardMetrics.episodeBadgeCornerRadius) }
    val notStartedBadgeColor = remember(textSecondary) { textSecondary.copy(alpha = 0.9f) }
    val thumbnailRequest = remember(context, episode.thumbnail, thumbnailWidthPx, thumbnailHeightPx, shouldBlur) {
        ImageRequest.Builder(context)
            .data(episode.thumbnail)
            .crossfade(true)
            .size(width = thumbnailWidthPx, height = thumbnailHeightPx)
            .apply {
                if (shouldBlur) {
                    transformations(com.fetch.tv.ui.util.BlurTransformation())
                }
            }
            .build()
    }
    val overlayBackdropUrl = remember(episode.thumbnail) {
        episodeOverlayBackdropUrl(episode.thumbnail)
    }
    val overlayBackdropWidthPx = remember(configuration, density) {
        with(density) { configuration.screenWidthDp.dp.roundToPx() }
    }
    val overlayBackdropHeightPx = remember(configuration, density) {
        with(density) { configuration.screenHeightDp.dp.roundToPx() }
    }
    val imageLoader = context.imageLoader
    val overlayPrefetchUrl = remember(episode.thumbnail, shouldBlur) {
        if (shouldBlur) {
            episode.thumbnail?.takeIf { it.isNotBlank() }
        } else {
            overlayBackdropUrl
        }
    }
    LaunchedEffect(
        isFocused,
        overlayPrefetchUrl,
        overlayBackdropWidthPx,
        overlayBackdropHeightPx,
        shouldBlur
    ) {
        if (!isFocused) return@LaunchedEffect
        val url = overlayPrefetchUrl ?: return@LaunchedEffect
        if (overlayBackdropWidthPx <= 0 || overlayBackdropHeightPx <= 0) return@LaunchedEffect
        delay(EPISODE_OVERLAY_PREFETCH_DELAY_MS)
        val (decodeWidthPx, decodeHeightPx) = episodeOverlayBackdropDecodeSize(
            overlayBackdropWidthPx,
            overlayBackdropHeightPx,
            shouldBlur
        )
        val cacheKey = episodeOverlayBackdropMemoryCacheKey(
            url,
            decodeWidthPx,
            decodeHeightPx,
            shouldBlur
        )
        if (imageLoader.memoryCache?.get(MemoryCache.Key(cacheKey)) != null) return@LaunchedEffect
        imageLoader.enqueue(
            episodeOverlayBackdropRequest(
                context,
                url,
                overlayBackdropWidthPx,
                overlayBackdropHeightPx,
                blur = shouldBlur
            )
        )
    }
    val strEpisode = stringResource(R.string.episodes_episode)
    val strUnavailable = stringResource(R.string.episodes_unavailable)
    val strUpNext = stringResource(R.string.episodes_up_next)
    val episodeCode = remember(episode.episode, strEpisode, isUpNext, strUpNext) {
        val prefix = strEpisode.uppercase(Locale.getDefault())
        val code = episode.episode?.let { number -> "$prefix $number" } ?: prefix
        if (isUpNext) "$code · ${strUpNext.uppercase(Locale.getDefault())}" else code
    }

    val progressColor = FetchTheme.colors.Accent
    val textPrimary = FetchTheme.colors.TextPrimary
    val focusRingBorder = FetchTheme.focusRing.border()
    // The spoiler option hides the text as well as the thumbnail: an unwatched episode shows
    // "Episode N" and no overview.
    val spoilerText = remember(context, episode.title, episode.overview, episode.episode, shouldBlur, strEpisode) {
        episodeSpoilerText(
            title = episode.title.localizeEpisodeTitle(context),
            overview = episode.overview,
            hideSpoilers = blurUnwatched,
            isWatched = isWatched,
            hiddenTitle = neutralEpisodeTitle(strEpisode, episode.episode)
        )
    }
    val description = spoilerText.overview
    val localizedEpisodeTitle = spoilerText.title
    val episodeCardLabel = remember(episodeCode, localizedEpisodeTitle) {
        listOf(episodeCode, localizedEpisodeTitle).filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.getDefault()) }
            .joinToString(", ")
    }

    // LightweightCard reads the focus animation only while placing the card, so moving along
    // the episodes row recomposes each card once instead of on every animation frame.
    LightweightCard(
        onClick = {
            if (longPressTriggered) {
                longPressTriggered = false
            } else {
                onClick()
            }
        },
        onLongPress = onLongPress,
        modifier = Modifier
            .width(cardMetrics.cardWidth)
            .focusRequester(focusRequester)
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) {
                    onFocused?.invoke()
                    onFocusRestored?.invoke()
                }
            }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == AndroidKeyEvent.ACTION_DOWN) {
                    if (native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                        longPressTriggered = true
                        onLongPress()
                        return@onPreviewKeyEvent true
                    }
                }
                if (longPressKeyTracker.handle(native, ::isSelectKey) {
                        longPressTriggered = true
                        onLongPress()
                    }
                ) {
                    if (native.action == AndroidKeyEvent.ACTION_UP) {
                        longPressTriggered = false
                    }
                    return@onPreviewKeyEvent true
                }
                if (native.action == AndroidKeyEvent.ACTION_UP &&
                    longPressTriggered &&
                    (isSelectKey(native.keyCode) || native.keyCode == AndroidKeyEvent.KEYCODE_MENU)
                ) {
                    longPressTriggered = false
                    return@onPreviewKeyEvent true
                }
                false
            }
            .focusProperties {
                canFocus = isFocusEnabled
                up = upFocusRequester
                if (downFocusRequester != null) {
                    down = downFocusRequester
                }
            },
        shape = shape,
        containerColor = Color.Transparent,
        focusedBorder = Border(
            border = focusRingBorder,
            shape = shape
        ),
        focusedScale = FetchTheme.focus.cardScale,
        focusedShadow = FetchTheme.focus.cardShadow,
        // Read once: the thumbnail, the episode code and the title text would each repeat it.
        label = episodeCardLabel,
        stateDescription = when {
            isWatched -> stringResource(R.string.episodes_cd_watched)
            showProgress -> cardProgressDescription(progressPercent)
            else -> null
        }
    ) {
        Box(
            modifier = Modifier
                .width(cardMetrics.cardWidth)
                .height(cardMetrics.cardHeight)
                .clip(shape)
                .border(1.dp, Color.White.copy(alpha = 0.12f), shape)
        ) {
            val bgPainter = remember(cardBgColor) { androidx.compose.ui.graphics.painter.ColorPainter(cardBgColor) }
            AsyncImage(
                model = thumbnailRequest,
                contentDescription = localizedEpisodeTitle,
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()

                    // Gradient for text legibility. Built once per size in drawWithCache instead of
                    // on every draw, and drawn source-over without an offscreen layer per card (the
                    // card's clip already rounds it).
                    .drawWithCache {
                        // Floor-fade text-protection scrim across the whole card: fully transparent
                        // over the artwork up top, easing in gradually (no abrupt onset, which banded
                        // into a visible "line" over smooth/blurred thumbnails) and ramping to ~95%
                        // black in the bottom strip where the text sits. The scrim — not the shadow —
                        // carries legibility (WCAG 3:1 title / ~4.5:1 description).
                        val localBrush = Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Transparent,
                                0.20f to FetchPrimitives.black.copy(alpha = 0.04f),
                                0.38f to FetchPrimitives.black.copy(alpha = 0.26f),
                                0.54f to FetchPrimitives.black.copy(alpha = 0.56f),
                                0.70f to FetchPrimitives.black.copy(alpha = 0.76f),
                                0.86f to FetchPrimitives.black.copy(alpha = 0.88f),
                                1.0f to FetchPrimitives.black.copy(alpha = 0.95f)
                            ),
                            startY = 0f,
                            endY = size.height
                        )
                        onDrawWithContent {
                            drawContent()
                            drawRect(
                                brush = localBrush,
                                alpha = if (isFocusedState.value) 1f else 0.94f
                            )
                        }
                    },
                contentScale = ContentScale.Crop,
                placeholder = bgPainter,
                error = bgPainter,
                fallback = bgPainter
            )

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(
                        start = cardMetrics.contentPadding,
                        end = cardMetrics.contentPadding,
                        top = cardMetrics.contentPadding,
                        bottom = cardMetrics.contentBottomPadding
                    ),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // The next episode's badge takes the accent, the colour of the Play that starts it.
                Box(
                    modifier = Modifier
                        .background(
                            color = if (isUpNext) progressColor else badgeBgColor,
                            shape = badgeShape
                        )
                        .padding(
                            horizontal = cardMetrics.episodeBadgeHorizontalPadding,
                            vertical = cardMetrics.episodeBadgeVerticalPadding
                        )
                ) {
                    Text(
                        text = episodeCode,
                        style = episodeBadgeStyle,
                        maxLines = 1
                    )
                }

                FocusMarqueeText(
                    text = localizedEpisodeTitle,
                    focused = isFocused && !suppressMarquee,
                    style = titleStyle,
                    color = textPrimary,
                )

                if (description.isNotBlank()) {
                    Text(
                        text = description,
                        style = descriptionStyle.copy(textDirection = description.contentTextDirection()),
                        maxLines = cardMetrics.descriptionMaxLines,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (runtimeLabel != null || ratingLabel != null || formattedDate.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        runtimeLabel?.let { runtime ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Schedule,
                                    contentDescription = null,
                                    tint = textSecondary,
                                    modifier = Modifier.size(cardMetrics.metadataIconSize)
                                )
                                Text(
                                    text = runtime,
                                    style = metaLabelStyle,
                                    maxLines = 1
                                )
                            }
                        }

                        ratingLabel?.let { rating ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ImdbRatingSourceLabel(
                                    modifier = Modifier
                                        .width(cardMetrics.imdbLogoWidth)
                                        .height(cardMetrics.imdbLogoHeight)
                                )
                                Text(
                                    text = rating,
                                    style = ratingStyle,
                                    maxLines = 1
                                )
                            }
                        }

                        if (formattedDate.isNotBlank()) {
                            Text(
                                text = formattedDate,
                                style = metaLabelStyle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.End,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            if (showProgress) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(
                            start = cardMetrics.contentPadding,
                            end = cardMetrics.contentPadding,
                            bottom = cardMetrics.contentPadding * 0.5f
                        )
                        .fetchCardProgress(progressPercent, progressColor)
                )
            }

            if (showCompletedBadge) {
                WatchedMarker(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(
                            start = cardMetrics.statusBadgeInset,
                            top = cardMetrics.statusBadgeInset
                        ),
                    size = cardMetrics.statusBadgeSize,
                    iconSize = cardMetrics.statusIconSize
                )
            }

            if (isUnavailable) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(
                            end = cardMetrics.statusBadgeInset,
                            top = cardMetrics.statusBadgeInset
                        )
                        .background(
                            color = FetchContentColors.episodeUnavailableBadge,
                            shape = badgeShape
                        )
                        .padding(
                            horizontal = cardMetrics.episodeBadgeHorizontalPadding,
                            vertical = cardMetrics.episodeBadgeVerticalPadding
                        )
                ) {
                    Text(
                        text = strUnavailable.uppercase(LocalConfiguration.current.locales[0]),
                        style = episodeBadgeStyle,
                        maxLines = 1
                    )
                }
            } else if (showNotStartedBadge) {
                val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(7f, 5f), 0f) }
                Canvas(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(
                            start = cardMetrics.statusBadgeInset,
                            top = cardMetrics.statusBadgeInset
                        )
                        .size(cardMetrics.statusBadgeSize)
                ) {
                    drawCircle(
                        color = notStartedBadgeColor,
                        style = Stroke(
                            width = FetchTheme.spacing.xxs.toPx(),
                            pathEffect = dashEffect
                        )
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SeasonOptionsDialog(
    season: Int,
    isFullyWatched: Boolean,
    hasPreviousSeasons: Boolean = false,
    onDismiss: () -> Unit,
    onMarkSeasonWatched: () -> Unit,
    onMarkSeasonUnwatched: () -> Unit,
    onMarkPreviousSeasonsWatched: () -> Unit = {},
    /** "Mark season as watched on…"; offered while the season isn't fully watched. */
    onMarkSeasonWatchedOn: () -> Unit = {}
) {
    val primaryFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        primaryFocusRequester.requestFocus()
    }

    FetchDialog(
        onDismiss = onDismiss,
        title = if (season == 0) stringResource(R.string.episodes_specials) else stringResource(R.string.episodes_season, season),
        subtitle = stringResource(R.string.episodes_season_actions)
    ) {
        DetailButton(
            onClick = if (isFullyWatched) onMarkSeasonUnwatched else onMarkSeasonWatched,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(primaryFocusRequester)
        ) {
            Text(if (isFullyWatched) stringResource(R.string.episodes_mark_season_unwatched) else stringResource(R.string.episodes_mark_season_watched))
        }

        if (!isFullyWatched) {
            DetailButton(
                onClick = onMarkSeasonWatchedOn,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.episodes_mark_season_watched_on))
            }
        }

        if (hasPreviousSeasons && season > 0) {
            DetailButton(
                onClick = onMarkPreviousSeasonsWatched,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.episodes_mark_previous_seasons_watched))
            }
        }
    }
}

private data class EpisodeCardMetrics(
    val rowHorizontalPadding: Dp,
    val rowVerticalPadding: Dp,
    val itemSpacing: Dp,
    val cardWidth: Dp,
    val cardHeight: Dp,
    val cornerRadius: Dp,
    val contentPadding: Dp,
    val contentBottomPadding: Dp,
    val episodeBadgeHorizontalPadding: Dp,
    val episodeBadgeVerticalPadding: Dp,
    val episodeBadgeCornerRadius: Dp,
    val episodeBadgeLetterSpacing: androidx.compose.ui.unit.TextUnit,
    val titleLineHeight: androidx.compose.ui.unit.TextUnit,
    val descriptionLineHeight: androidx.compose.ui.unit.TextUnit,
    val descriptionMaxLines: Int,
    val metadataIconSize: Dp,
    val imdbLogoWidth: Dp,
    val imdbLogoHeight: Dp,
    val progressBarHeight: Dp,
    val statusBadgeSize: Dp,
    val statusIconSize: Dp,
    val statusBadgeInset: Dp
)

@Composable
private fun rememberEpisodeCardMetrics(posterCardCornerRadiusDp: Int = THEME_CARD_CORNER_RADIUS): EpisodeCardMetrics {
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val userCornerRadius = cardCornerRadius(posterCardCornerRadiusDp)
    return remember(screenWidthDp, userCornerRadius) {
        when {
            screenWidthDp >= 1300 -> EpisodeCardMetrics(
                rowHorizontalPadding = FetchTheme.spacing.huge,
                rowVerticalPadding = 18.dp,
                itemSpacing = 20.dp,
                cardWidth = 400.dp,
                cardHeight = 263.dp,
                cornerRadius = userCornerRadius,
                contentPadding = 20.dp,
                contentBottomPadding = FetchTheme.spacing.xl,
                episodeBadgeHorizontalPadding = 10.dp,
                episodeBadgeVerticalPadding = 5.dp,
                episodeBadgeCornerRadius = FetchTheme.spacing.sm,
                episodeBadgeLetterSpacing = 1.0.sp,
                titleLineHeight = 28.sp,
                descriptionLineHeight = 22.sp,
                descriptionMaxLines = 4,
                metadataIconSize = FetchTheme.spacing.lg,
                imdbLogoWidth = 28.dp,
                imdbLogoHeight = 14.dp,
                progressBarHeight = FetchTheme.spacing.xs,
                statusBadgeSize = FetchTheme.spacing.xxl,
                statusIconSize = 20.dp,
                statusBadgeInset = FetchTheme.spacing.lg
            )

            screenWidthDp >= 1000 -> EpisodeCardMetrics(
                rowHorizontalPadding = 52.dp,
                rowVerticalPadding = 18.dp,
                itemSpacing = 18.dp,
                cardWidth = 360.dp,
                cardHeight = 235.dp,
                cornerRadius = userCornerRadius,
                contentPadding = 18.dp,
                contentBottomPadding = 22.dp,
                episodeBadgeHorizontalPadding = 9.dp,
                episodeBadgeVerticalPadding = FetchTheme.spacing.xs,
                episodeBadgeCornerRadius = 7.dp,
                episodeBadgeLetterSpacing = 0.9.sp,
                titleLineHeight = 25.sp,
                descriptionLineHeight = 20.sp,
                descriptionMaxLines = 4,
                metadataIconSize = 15.dp,
                imdbLogoWidth = 26.dp,
                imdbLogoHeight = 13.dp,
                progressBarHeight = FetchTheme.spacing.xs,
                statusBadgeSize = 28.dp,
                statusIconSize = 18.dp,
                statusBadgeInset = 14.dp
            )

            screenWidthDp >= 760 -> EpisodeCardMetrics(
                rowHorizontalPadding = FetchTheme.spacing.xxxl,
                rowVerticalPadding = FetchTheme.spacing.lg,
                itemSpacing = FetchTheme.spacing.lg,
                cardWidth = 320.dp,
                cardHeight = 207.dp,
                cornerRadius = userCornerRadius,
                contentPadding = FetchTheme.spacing.lg,
                contentBottomPadding = 20.dp,
                episodeBadgeHorizontalPadding = FetchTheme.spacing.sm,
                episodeBadgeVerticalPadding = FetchTheme.spacing.xs,
                episodeBadgeCornerRadius = 6.dp,
                episodeBadgeLetterSpacing = 0.9.sp,
                titleLineHeight = 22.sp,
                descriptionLineHeight = 18.sp,
                descriptionMaxLines = 3,
                metadataIconSize = 14.dp,
                imdbLogoWidth = FetchTheme.spacing.xl,
                imdbLogoHeight = FetchTheme.spacing.md,
                progressBarHeight = FetchTheme.spacing.xs,
                statusBadgeSize = FetchTheme.spacing.xl,
                statusIconSize = FetchTheme.spacing.lg,
                statusBadgeInset = FetchTheme.spacing.md
            )

            else -> EpisodeCardMetrics(
                rowHorizontalPadding = FetchTheme.spacing.xxl,
                rowVerticalPadding = 14.dp,
                itemSpacing = 14.dp,
                cardWidth = 280.dp,
                cardHeight = 179.dp,
                cornerRadius = userCornerRadius,
                contentPadding = 14.dp,
                contentBottomPadding = FetchTheme.spacing.lg,
                episodeBadgeHorizontalPadding = 7.dp,
                episodeBadgeVerticalPadding = 3.dp,
                episodeBadgeCornerRadius = 5.dp,
                episodeBadgeLetterSpacing = 0.8.sp,
                titleLineHeight = 19.sp,
                descriptionLineHeight = 16.sp,
                descriptionMaxLines = 3,
                metadataIconSize = 13.dp,
                imdbLogoWidth = 22.dp,
                imdbLogoHeight = 11.dp,
                progressBarHeight = FetchTheme.spacing.xs,
                statusBadgeSize = 22.dp,
                statusIconSize = 14.dp,
                statusBadgeInset = 10.dp
            )
        }
    }
}

private fun formatEpisodeRuntime(runtimeMinutes: Int): String {
    if (runtimeMinutes <= 0) return ""
    return formatRuntimeMinutes(runtimeMinutes)
}

private fun formatEpisodeCardDate(isoDate: String): String {
    val locale = Locale.getDefault()
    val bestPattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMMMy")
    val formatter = java.time.format.DateTimeFormatter.ofPattern(bestPattern, locale)
    val localDate = parseEpisodeReleaseLocalDate(isoDate) ?: return ""
    return formatter.format(localDate)
}

private fun episodePendingKey(video: Video): String {
    return "${video.id}:${video.season ?: -1}:${video.episode ?: -1}"
}
