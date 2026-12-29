package com.fetch.tv.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Star
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.tv.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.fetch.tv.R
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvLineup
import com.fetch.tv.core.livetv.LiveTvProgram
import com.fetch.tv.core.livetv.LiveTvRecording
import com.fetch.tv.core.livetv.LiveTvReminder
import com.fetch.tv.ui.screens.detail.DetailButton
import com.fetch.tv.ui.screens.settings.SettingsTextDialog
import com.fetch.tv.ui.components.EmptyScreenState
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.components.FetchChip
import com.fetch.tv.ui.components.LoadingIndicator
import com.fetch.tv.ui.components.StateAction
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.theme.LiveTvGuideTokens
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged

private val CHANNEL_COLUMN_WIDTH = LiveTvGuideTokens.channelColumnWidth
private val ROW_HEIGHT = LiveTvGuideTokens.rowHeight
private const val VISIBLE_ROWS_DEBOUNCE_MS = 250L

/**
 * Live TV (#660): the channels of the profile's live-TV addons and media servers, with a guide.
 * The top row picks the source; each row is a channel, and to its right what's on over the next
 * three hours when the source has a guide; Left and Right at a row's ends move those hours (#684).
 * Selecting a channel, or anything on its row, tunes in.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun LiveTvScreen(
    onPlayChannel: (LiveTvChannel) -> Unit,
    onPlayRecording: (LiveTvRecording) -> Unit,
    onPlayCatchUp: (LiveTvChannel, LiveTvProgram) -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: LiveTvViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Once per visit, so Back from the channel stays on the guide (#1695).
    var startChecked by rememberSaveable { mutableStateOf(false) }
    val startChannel by rememberUpdatedState(onPlayChannel)
    LaunchedEffect(Unit) {
        if (startChecked) return@LaunchedEffect
        startChecked = true
        viewModel.channelToStartOn()?.let { startChannel(it) }
    }
    // The "now" marker moves on its own, and the guide moves on to the next half hour once the
    // one it starts on has passed (#748), on resume (back from the player, say) or while showing.
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LifecycleResumeEffect(viewModel) {
        nowMs = System.currentTimeMillis()
        viewModel.refreshGuideIfStale(nowMs)
        onPauseOrDispose { }
    }
    LaunchedEffect(viewModel) {
        while (true) {
            delay(30_000L)
            nowMs = System.currentTimeMillis()
            viewModel.refreshGuideIfStale(nowMs)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FetchTheme.colors.Background)
            .padding(
                horizontal = FetchTheme.spacing.screen.horizontal,
                vertical = FetchTheme.spacing.screen.vertical
            ),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
    ) {
        Text(
            text = stringResource(R.string.live_tv_title),
            style = MaterialTheme.typography.headlineMedium,
            color = FetchTheme.colors.TextPrimary
        )

        when {
            state.loadingSources -> Box(Modifier.fillMaxWidth().height(LiveTvGuideTokens.loadingAreaHeight), contentAlignment = Alignment.Center) {
                LoadingIndicator(Modifier.size(LiveTvGuideTokens.loadingIndicatorSize))
            }
            state.sources.isEmpty() -> EmptyScreenState(
                title = stringResource(R.string.live_tv_empty_title),
                subtitle = stringResource(R.string.live_tv_empty_subtitle),
                icon = Icons.Default.LiveTv,
                action = StateAction(stringResource(R.string.live_tv_open_settings), onOpenSettings)
            )
            else -> {
                if (state.sources.size > 1 || state.recordings.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
                        items(state.sources, key = { it.key }) { source ->
                            FetchChip(
                                label = source.label,
                                selected = !state.showRecordings && source.key == state.selectedKey,
                                onClick = { viewModel.pickSource(source.key) }
                            )
                        }
                        // Recordings from every server, after the sources (#1690).
                        if (state.recordings.isNotEmpty()) {
                            item(key = "recordings") {
                                FetchChip(
                                    label = stringResource(R.string.live_tv_recordings),
                                    selected = state.showRecordings,
                                    onClick = viewModel::showRecordings
                                )
                            }
                        }
                    }
                }
                if (state.showRecordings) {
                    RecordingsGrid(state.recordings, onPlayRecording, Modifier.weight(1f))
                    return@Column
                }
                GuideFilters(
                    state = state,
                    nowMs = nowMs,
                    onSelectGenre = viewModel::selectGenre,
                    onFavouritesOnly = viewModel::setFavouritesOnly,
                    onSearch = viewModel::search,
                    onPlayChannel = { channel ->
                        viewModel.onPlay(channel)
                        onPlayChannel(channel)
                    },
                    onNow = viewModel::onGuideNow,
                    onPage = { back -> viewModel.onGuidePage(back) }
                )
                LiveTvGuide(
                    state = state,
                    nowMs = nowMs,
                    onPlayChannel = { channel ->
                        viewModel.onPlay(channel)
                        onPlayChannel(channel)
                    },
                    onPlayCatchUp = onPlayCatchUp,
                    onRetry = { state.selectedKey?.let(viewModel::select) },
                    onRetryGuide = viewModel::retryGuide,
                    onProgramOpened = viewModel::onProgramOpened,
                    onToggleRecording = viewModel::toggleRecording,
                    onGuideEdge = { left, first, last -> viewModel.onGuideEdge(left, first, last) },
                    onGuidePage = { back -> viewModel.onGuidePage(back) },
                    onClearSearch = { viewModel.search("") },
                    onToggleFavourite = viewModel::toggleFavourite,
                    onToggleReminder = viewModel::toggleReminder,
                    onVisibleChannels = viewModel::onVisibleChannels,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/**
 * What the guide shows and when: search, Now and the arrows that move it three hours (#1689),
 * Favourites, and the selected catalog's own genre options as filters (#751). Favourites and the
 * genres are there only when there's something to pick.
 */
@Composable
private fun GuideFilters(
    state: LiveTvUiState,
    nowMs: Long,
    onSelectGenre: (String?) -> Unit,
    onFavouritesOnly: (Boolean) -> Unit,
    onSearch: (String) -> Unit,
    onPlayChannel: (LiveTvChannel) -> Unit,
    onNow: () -> Unit,
    onPage: (back: Boolean) -> Unit
) {
    val showFavourites = state.favouritesOnly || state.channels.any { it.key in state.favourites }
    // Nothing to search or move in yet, but a genre that failed can still be left.
    val hasGuide = state.channels.isNotEmpty() && state.error == null
    if (state.genres.isEmpty() && !showFavourites && !hasGuide) return
    var searching by remember { mutableStateOf(false) }
    if (searching) {
        SettingsTextDialog(
            title = stringResource(R.string.live_tv_search_title),
            subtitle = stringResource(R.string.live_tv_search_subtitle),
            initialValue = state.query,
            saveLabel = stringResource(R.string.live_tv_search),
            onSave = {
                searching = false
                onSearch(it)
            },
            onDismiss = { searching = false }
        )
    }
    var enteringNumber by remember { mutableStateOf(false) }
    if (enteringNumber) {
        // Any channel by its own number; by place, in the list the player is given ([LiveTvViewModel.onPlay]).
        val lineup = remember(state.channels, state.shownChannels) {
            val numbered = state.channels.any { !it.number.isNullOrBlank() }
            LiveTvLineup(if (numbered) state.channels else state.shownChannels, currentKey = "")
        }
        LiveChannelNumberDialog(
            find = remember(lineup) { lineup::byNumber },
            subchannels = remember(lineup) { lineup.hasSubchannels },
            onTune = {
                enteringNumber = false
                onPlayChannel(it)
            },
            onDismiss = { enteringNumber = false }
        )
    }
    val atNow = state.windowStartMs == LiveTvGuideWindow.startFor(nowMs)
    Column(verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
            if (hasGuide) {
                item(key = "search") {
                    FetchChip(
                        label = if (state.query.isEmpty()) {
                            stringResource(R.string.live_tv_search)
                        } else {
                            stringResource(R.string.live_tv_search_active, state.query)
                        },
                        selected = state.query.isNotEmpty(),
                        onClick = { searching = true }
                    )
                }
                item(key = "number") {
                    FetchChip(
                        label = stringResource(R.string.live_tv_channel_number),
                        selected = false,
                        onClick = { enteringNumber = true }
                    )
                }
                // All three stay in place at the ends of the guide, so the one just pressed keeps focus.
                item(key = "earlier") {
                    FetchChip(
                        label = stringResource(R.string.live_tv_earlier),
                        selected = false,
                        onClick = { onPage(true) }
                    )
                }
                item(key = "now") {
                    FetchChip(label = stringResource(R.string.live_tv_now), selected = atNow, onClick = onNow)
                }
                item(key = "later") {
                    FetchChip(
                        label = stringResource(R.string.live_tv_later),
                        selected = false,
                        onClick = { onPage(false) }
                    )
                }
            }
            if (showFavourites) {
                item(key = "favourites") {
                    FetchChip(
                        label = stringResource(R.string.live_tv_favourites),
                        selected = state.favouritesOnly,
                        onClick = { onFavouritesOnly(!state.favouritesOnly) }
                    )
                }
            }
            if (state.genres.isNotEmpty() && !state.genreRequired) {
                item(key = "genre-all") {
                    FetchChip(
                        label = stringResource(R.string.live_tv_genre_all),
                        selected = state.selectedGenre == null,
                        onClick = { onSelectGenre(null) }
                    )
                }
            }
            items(state.genres, key = { "genre:$it" }) { genre ->
                FetchChip(
                    label = genre,
                    selected = genre == state.selectedGenre,
                    onClick = { onSelectGenre(genre) }
                )
            }
        }
        if (state.genreWidened && state.selectedGenre != null) {
            Text(
                text = stringResource(R.string.live_tv_genre_widened, state.selectedGenre),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
                color = FetchTheme.colors.TextSecondary
            )
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun LiveTvGuide(
    state: LiveTvUiState,
    nowMs: Long,
    onPlayChannel: (LiveTvChannel) -> Unit,
    onPlayCatchUp: (LiveTvChannel, LiveTvProgram) -> Unit,
    onRetry: () -> Unit,
    onRetryGuide: () -> Unit,
    onProgramOpened: (LiveTvChannel, LiveTvProgram) -> Unit,
    onToggleRecording: (series: Boolean) -> Unit,
    onGuideEdge: (left: Boolean, firstBlock: Boolean, lastBlock: Boolean) -> Boolean,
    onGuidePage: (back: Boolean) -> Boolean,
    onClearSearch: () -> Unit,
    onToggleFavourite: (LiveTvChannel) -> Unit,
    onToggleReminder: (LiveTvChannel, LiveTvProgram) -> Unit,
    onVisibleChannels: (Set<String>) -> Unit,
    modifier: Modifier = Modifier
) {
    // A programme opened for its details: one that hasn't started (#751), or any held (#1692).
    var detail by remember { mutableStateOf<Pair<LiveTvChannel, LiveTvProgram>?>(null) }
    LaunchedEffect(detail) { detail?.let { (channel, program) -> onProgramOpened(channel, program) } }
    detail?.let { (channel, program) ->
        ProgramDetailDialog(
            channel = channel,
            program = program,
            // One left open until it starts has nothing to remind of any more.
            upcoming = program.startMs > nowMs,
            onWatchFromStart = program.catchUpUrl?.takeIf { program.startMs <= nowMs }?.let {
                {
                    detail = null
                    onPlayCatchUp(channel, program)
                }
            },
            reminderSet = LiveTvReminder.keyOf(channel.key, program.startMs) in state.reminders,
            onToggleReminder = { onToggleReminder(channel, program) },
            record = state.record?.takeIf { it.program == program && it.channel.key == channel.key && program.endMs > nowMs },
            onToggleRecording = onToggleRecording,
            onWatch = {
                detail = null
                onPlayChannel(channel)
            },
            onDismiss = { detail = null }
        )
    }
    when {
        state.loadingChannels -> Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            LoadingIndicator(Modifier.size(LiveTvGuideTokens.loadingIndicatorSize))
        }
        state.error != null -> EmptyScreenState(
            title = stringResource(R.string.live_tv_error_title),
            subtitle = stringResource(state.error.headline) + "\n" + stringResource(state.error.advice),
            action = StateAction(stringResource(R.string.action_retry), onRetry),
            modifier = modifier
        )
        state.channels.isEmpty() -> EmptyScreenState(
            title = stringResource(R.string.live_tv_no_channels),
            modifier = modifier
        )
        state.shownChannels.isEmpty() && state.query.isNotEmpty() -> EmptyScreenState(
            title = stringResource(R.string.live_tv_search_none, state.query),
            subtitle = stringResource(R.string.live_tv_search_none_hint),
            action = StateAction(stringResource(R.string.live_tv_search_clear), onClearSearch),
            modifier = modifier
        )
        state.shownChannels.isEmpty() -> EmptyScreenState(
            title = stringResource(R.string.live_tv_no_favourites),
            modifier = modifier
        )
        else -> BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
            val gridWidth = maxWidth - CHANNEL_COLUMN_WIDTH - FetchTheme.spacing.sm
            val dpPerMs = gridWidth.value / LiveTvGuideWindow.WIDTH_MS
            val listState = rememberLazyListState()
            val channelKeys = remember(state.channels) { state.channels.mapTo(HashSet()) { it.key } }
            // An addon's guide is fetched for the rows on screen only (#684), so report them as they change.
            LaunchedEffect(listState, channelKeys) {
                snapshotFlow {
                    listState.layoutInfo.visibleItemsInfo.mapNotNullTo(HashSet()) { item ->
                        (item.key as? String)?.takeIf { it.startsWith(CHANNEL_ITEM_PREFIX) }
                            ?.removePrefix(CHANNEL_ITEM_PREFIX)?.takeIf { it in channelKeys }
                    }
                }
                    .distinctUntilChanged()
                    .debounce(VISIBLE_ROWS_DEBOUNCE_MS)
                    .collect { onVisibleChannels(it) }
            }
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs),
                contentPadding = PaddingValues(bottom = FetchTheme.spacing.xl)
            ) {
                if (state.guideFailed) {
                    item(key = "guide-failed") {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.live_tv_guide_failed),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.bodyMedium,
                                color = FetchTheme.colors.TextSecondary
                            )
                            FetchChip(
                                label = stringResource(R.string.action_retry),
                                selected = false,
                                onClick = onRetryGuide
                            )
                        }
                    }
                }
                item(key = "ruler") {
                    TimeRuler(state.windowStartMs, nowMs, gridWidth, dpPerMs)
                }
                items(state.shownChannels, key = { CHANNEL_ITEM_PREFIX + it.key }) { channel ->
                    ChannelRow(
                        channel = channel,
                        programs = LiveTvGuideWindow.visible(state.programs[channel.key].orEmpty(), state.windowStartMs),
                        windowStartMs = state.windowStartMs,
                        nowMs = nowMs,
                        gridWidth = gridWidth,
                        dpPerMs = dpPerMs,
                        favourite = channel.key in state.favourites,
                        reminders = state.reminders,
                        onPlay = { onPlayChannel(channel) },
                        onOpenProgram = { program ->
                            when {
                                program.startMs > nowMs -> detail = channel to program
                                program.endMs > nowMs -> onPlayChannel(channel)
                                program.catchUpUrl != null -> onPlayCatchUp(channel, program)
                                // Over, with nothing to watch again: the channel would play something else.
                                else -> detail = channel to program
                            }
                        },
                        onShowDetails = { program -> detail = channel to program },
                        onToggleFavourite = { onToggleFavourite(channel) },
                        onEdge = onGuideEdge,
                        onPage = onGuidePage
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeRuler(windowStartMs: Long, nowMs: Long, gridWidth: Dp, dpPerMs: Float) {
    val format = rememberGuideTimeFormat()
    Row(Modifier.fillMaxWidth().height(LiveTvGuideTokens.rulerHeight)) {
        Box(Modifier.width(CHANNEL_COLUMN_WIDTH + FetchTheme.spacing.sm)) {
            // Which day it is, once the guide has moved past today (#1689).
            if (!isSameDay(windowStartMs, nowMs)) {
                Text(
                    text = rememberGuideDayFormat().format(Date(windowStartMs)),
                    style = MaterialTheme.typography.labelMedium,
                    color = FetchTheme.colors.TextPrimary
                )
            }
        }
        Box(Modifier.width(gridWidth).fillMaxHeight()) {
            val slots = (LiveTvGuideWindow.WIDTH_MS / LiveTvGuideWindow.SLOT_MS).toInt()
            for (index in 0 until slots) {
                val slotStart = windowStartMs + index * LiveTvGuideWindow.SLOT_MS
                Text(
                    text = format.format(Date(slotStart)),
                    style = MaterialTheme.typography.labelMedium,
                    color = FetchTheme.colors.TextSecondary,
                    modifier = Modifier.offset(x = (index * LiveTvGuideWindow.SLOT_MS * dpPerMs).dp)
                )
            }
            val nowOffset = (nowMs - windowStartMs) * dpPerMs
            if (nowOffset in 0f..gridWidth.value) {
                Box(
                    Modifier
                        .offset(x = nowOffset.dp)
                        .width(LiveTvGuideTokens.nowMarkerWidth)
                        .fillMaxHeight()
                        .background(FetchTheme.colors.Error)
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ChannelRow(
    channel: LiveTvChannel,
    programs: List<LiveTvProgram>,
    windowStartMs: Long,
    nowMs: Long,
    gridWidth: Dp,
    dpPerMs: Float,
    favourite: Boolean,
    reminders: Set<String>,
    onPlay: () -> Unit,
    onOpenProgram: (LiveTvProgram) -> Unit,
    onShowDetails: (LiveTvProgram) -> Unit,
    onToggleFavourite: () -> Unit,
    onEdge: (left: Boolean, firstBlock: Boolean, lastBlock: Boolean) -> Boolean,
    onPage: (back: Boolean) -> Boolean
) {
    val channelFocus = remember { FocusRequester() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(ROW_HEIGHT)
            .guidePageKeys { back ->
                // The block in focus goes with the hours it is in, so the row's channel takes focus.
                runCatching { channelFocus.requestFocus() }
                onPage(back)
            },
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Hold OK on a channel to make it a favourite (#751).
        GuideCell(
            onClick = onPlay,
            onLongClick = onToggleFavourite,
            onLongClickLabel = stringResource(if (favourite) R.string.live_tv_favourite_remove else R.string.live_tv_favourite_add),
            modifier = Modifier.focusRequester(channelFocus).width(CHANNEL_COLUMN_WIDTH).fillMaxHeight()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
            ) {
                if (channel.logo != null) {
                    AsyncImage(
                        model = channel.logo,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(width = LiveTvGuideTokens.channelLogoWidth, height = LiveTvGuideTokens.channelLogoHeight)
                    )
                }
                Column(Modifier.weight(1f, fill = false)) {
                    channel.number?.let {
                        Text(text = it, style = MaterialTheme.typography.labelSmall, color = FetchTheme.colors.TextTertiary)
                    }
                    Text(
                        text = channel.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = FetchTheme.colors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (favourite) {
                    Icon(
                        imageVector = Icons.Default.Star,
                        contentDescription = stringResource(R.string.live_tv_favourite),
                        tint = FetchTheme.colors.Secondary,
                        modifier = Modifier.size(LiveTvGuideTokens.favouriteIconSize)
                    )
                }
            }
        }
        Box(Modifier.width(gridWidth).fillMaxHeight()) {
            if (programs.isEmpty()) {
                // No guide for this channel: one block, live now, which is both ends of the row.
                GuideCell(
                    onClick = onPlay,
                    modifier = Modifier.fillMaxSize().guideEdgeKeys(firstBlock = true, lastBlock = true, onEdge = onEdge)
                ) {
                    ProgramText(
                        title = stringResource(R.string.live_tv_on_now),
                        subtitle = channel.description,
                        live = true
                    )
                }
            } else {
                val windowEnd = windowStartMs + LiveTvGuideWindow.WIDTH_MS
                val format = rememberGuideTimeFormat()
                val shown = programs.filter { program ->
                    val start = program.startMs.coerceAtLeast(windowStartMs)
                    val end = program.endMs.coerceAtMost(windowEnd)
                    ((end - start) * dpPerMs).dp - LiveTvGuideTokens.programGap > Dp.Hairline
                }
                shown.forEachIndexed { index, program ->
                    val start = program.startMs.coerceAtLeast(windowStartMs)
                    val end = program.endMs.coerceAtMost(windowEnd)
                    val width = ((end - start) * dpPerMs).dp - LiveTvGuideTokens.programGap
                    val live = nowMs in program.startMs until program.endMs
                    val reminderSet = LiveTvReminder.keyOf(channel.key, program.startMs) in reminders
                    val reminderText = stringResource(R.string.live_tv_reminder_set)
                    val watchAgain = program.catchUpUrl != null && program.startMs <= nowMs
                    val watchAgainText = stringResource(R.string.live_tv_catch_up)
                    val liveText = stringResource(R.string.live_tv_on_now)
                    // Keyed by programme, so the focused block keeps focus while the window moves under it.
                    key(program.startMs) {
                        GuideCell(
                            onClick = { onOpenProgram(program) },
                            // Hold OK, or Menu, for the details of any programme (#1692).
                            onLongClick = { onShowDetails(program) },
                            onLongClickLabel = stringResource(R.string.live_tv_program_details),
                            modifier = Modifier
                                .menuKey { onShowDetails(program) }
                                .guideEdgeKeys(firstBlock = index == 0, lastBlock = index == shown.lastIndex, onEdge = onEdge)
                                .offset(x = ((start - windowStartMs) * dpPerMs).dp)
                                .width(width)
                                .fillMaxHeight()
                                .semantics {
                                    contentDescription = "${channel.name}, ${program.title}, " +
                                        "${format.format(Date(program.startMs))}–${format.format(Date(program.endMs))}" +
                                        (if (live) ", $liveText" else "") +
                                        (if (reminderSet) ", $reminderText" else "") +
                                        if (watchAgain) ", $watchAgainText" else ""
                                }
                        ) {
                            ProgramText(
                                title = program.title,
                                subtitle = "${format.format(Date(program.startMs))}–${format.format(Date(program.endMs))}",
                                live = live,
                                reminderSet = reminderSet,
                                watchAgain = watchAgain
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Left on a row's first block and Right on its last move the guide's window by half an hour
 * (#684); [onEdge] says whether it moved. When it didn't, the key moves focus as usual.
 */
private fun Modifier.guideEdgeKeys(
    firstBlock: Boolean,
    lastBlock: Boolean,
    onEdge: (left: Boolean, firstBlock: Boolean, lastBlock: Boolean) -> Boolean
): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    when (event.key) {
        Key.DirectionLeft -> firstBlock && onEdge(true, firstBlock, lastBlock)
        Key.DirectionRight -> lastBlock && onEdge(false, firstBlock, lastBlock)
        else -> false
    }
}

/**
 * Rewind and Fast-forward (or Previous and Next, on remotes that have only those) move the guide
 * three hours (#1689).
 */
private fun Modifier.guidePageKeys(onPage: (back: Boolean) -> Unit): Modifier = onPreviewKeyEvent { event ->
    val back = when (event.key) {
        Key.MediaRewind, Key.MediaPrevious -> true
        Key.MediaFastForward, Key.MediaNext -> false
        else -> return@onPreviewKeyEvent false
    }
    if (event.type == KeyEventType.KeyDown) onPage(back)
    true
}

/** The Menu key, on remotes that have one. */
private fun Modifier.menuKey(onMenu: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    if (event.key != Key.Menu) return@onPreviewKeyEvent false
    if (event.type == KeyEventType.KeyUp) onMenu()
    true
}

private fun isSameDay(firstMs: Long, secondMs: Long): Boolean {
    val zone = java.time.ZoneId.systemDefault()
    fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    return day(firstMs) == day(secondMs)
}

/** "Tue, Dec 22", in the locale's own order. */
@Composable
private fun rememberGuideDayFormat(): DateFormat {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) {
        java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEMMMd"), locale)
    }
}

/** Guide times in the system's 12- or 24-hour clock, not just the locale's (#748). */
@Composable
private fun rememberGuideTimeFormat(): DateFormat {
    val context = LocalContext.current
    return remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
}

@Composable
private fun ProgramText(title: String, subtitle: String?, live: Boolean, reminderSet: Boolean = false, watchAgain: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
    ) {
        val mark = when {
            reminderSet -> Icons.Default.Notifications
            watchAgain -> Icons.Default.Replay
            else -> null
        }
        if (mark != null) {
            // Named by the cell's own description.
            Icon(
                imageVector = mark,
                contentDescription = null,
                tint = FetchTheme.colors.Secondary,
                modifier = Modifier.size(LiveTvGuideTokens.favouriteIconSize)
            )
        }
        ProgramLines(title, subtitle, live)
    }
}

@Composable
private fun ProgramLines(title: String, subtitle: String?, live: Boolean) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = if (live) FetchTheme.colors.TextPrimary else FetchTheme.colors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = FetchTheme.colors.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * A programme's details (#751): its picture, time and description, a reminder for when it starts
 * (#1680), and the channel to watch now.
 */
@Composable
private fun ProgramDetailDialog(
    channel: LiveTvChannel,
    program: LiveTvProgram,
    /** It hasn't started, so it can be reminded of, and the channel shows something else now. */
    upcoming: Boolean,
    /** Plays it from its start (#1695); null when it can't be, or hasn't begun. */
    onWatchFromStart: (() -> Unit)?,
    reminderSet: Boolean,
    onToggleReminder: () -> Unit,
    /** What the server will record of it (#1690); null when it can't be recorded. */
    record: LiveTvRecordState?,
    onToggleRecording: (series: Boolean) -> Unit,
    onWatch: () -> Unit,
    onDismiss: () -> Unit
) {
    val format = rememberGuideTimeFormat()
    FetchDialog(
        onDismiss = onDismiss,
        title = program.title,
        subtitle = "${channel.name} · " + stringResource(
            R.string.live_tv_program_time,
            format.format(Date(program.startMs)),
            format.format(Date(program.endMs))
        )
    ) {
        program.image?.let { image ->
            // Decoration: the title says what it is, and one that doesn't load takes no space.
            var failed by remember(image) { mutableStateOf(false) }
            if (!failed) {
                AsyncImage(
                    model = image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onError = { failed = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(LiveTvGuideTokens.programDetailImageHeight)
                        .clip(RoundedCornerShape(FetchTheme.radii.md))
                )
            }
        }
        program.description?.let {
            Text(text = it, style = MaterialTheme.typography.bodyMedium, color = FetchTheme.colors.TextSecondary)
        }
        if (upcoming) {
            Text(
                text = stringResource(R.string.live_tv_later_hint),
                style = MaterialTheme.typography.bodySmall,
                color = FetchTheme.colors.TextTertiary
            )
            DetailButton(onClick = onToggleReminder, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (reminderSet) R.string.live_tv_reminder_remove else R.string.live_tv_remind_me))
            }
        }
        if (onWatchFromStart != null) {
            DetailButton(onClick = onWatchFromStart, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.live_tv_watch_from_start))
            }
        }
        DetailButton(onClick = onWatch, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.live_tv_watch_channel, channel.name))
        }
        // Last, as they come in once the server has answered.
        record?.schedule?.let { schedule ->
            DetailButton(onClick = { onToggleRecording(false) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (schedule.recordingId != null) R.string.live_tv_record_cancel else R.string.live_tv_record))
            }
            if (program.inSeries) {
                DetailButton(onClick = { onToggleRecording(true) }, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(
                            if (schedule.seriesId != null) R.string.live_tv_record_series_cancel else R.string.live_tv_record_series
                        )
                    )
                }
            }
            record.error?.let {
                Text(
                    text = stringResource(it),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = FetchTheme.colors.Error
                )
            }
        }
    }
}

/** LazyColumn keys of channel rows, told apart from the ruler and the notices. */
private const val CHANNEL_ITEM_PREFIX = "channel:"

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun GuideCell(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    /** What holding OK does, for TalkBack. */
    onLongClickLabel: String? = null,
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(FetchTheme.radii.sm)
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = if (onLongClick == null) modifier else modifier.semantics {
            onLongClick(label = onLongClickLabel) {
                onLongClick()
                true
            }
        },
        colors = ClickableSurfaceDefaults.colors(
            containerColor = FetchTheme.colors.BackgroundCard,
            focusedContainerColor = FetchTheme.colors.FocusBackground
        ),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = Border(border = FetchTheme.focusRing.border(), shape = shape)
        ),
        shape = ClickableSurfaceDefaults.shape(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = LiveTvGuideTokens.FOCUSED_SCALE)
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(horizontal = FetchTheme.spacing.md),
            contentAlignment = Alignment.CenterStart
        ) {
            content()
        }
    }
}

/** Every server's recordings, newest first, in place of the guide (#1690). */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun RecordingsGrid(
    recordings: List<LiveTvRecording>,
    onPlay: (LiveTvRecording) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(LiveTvGuideTokens.recordingWidth),
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
        // Room for the focused card to grow.
        contentPadding = PaddingValues(FetchTheme.spacing.sm)
    ) {
        items(recordings, key = { it.videoId }) { recording ->
            GuideCell(
                onClick = { onPlay(recording) },
                modifier = Modifier.fillMaxWidth().height(LiveTvGuideTokens.recordingHeight)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)) {
                    if (recording.image != null) {
                        AsyncImage(
                            model = recording.image,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().height(LiveTvGuideTokens.recordingImageHeight)
                        )
                    }
                    Text(
                        text = recording.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = FetchTheme.colors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = recording.sourceLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = FetchTheme.colors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
