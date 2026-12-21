package com.fetch.tv.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Star
import androidx.tv.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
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
import com.fetch.tv.core.livetv.LiveTvProgram
import com.fetch.tv.core.livetv.LiveTvRecording
import com.fetch.tv.core.livetv.LiveTvReminder
import com.fetch.tv.ui.screens.detail.DetailButton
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
    onOpenSettings: () -> Unit,
    viewModel: LiveTvViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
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
                if (state.sources.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
                        items(state.sources, key = { it.key }) { source ->
                            FetchChip(
                                label = source.label,
                                selected = source.key == state.selectedKey,
                                onClick = { viewModel.select(source.key) }
                            )
                        }
                    }
                }
                GuideFilters(
                    state = state,
                    onSelectGenre = viewModel::selectGenre,
                    onFavouritesOnly = viewModel::setFavouritesOnly
                )
                LiveTvGuide(
                    state = state,
                    nowMs = nowMs,
                    onPlayChannel = { channel ->
                        viewModel.onPlay(channel)
                        onPlayChannel(channel)
                    },
                    onRetry = { state.selectedKey?.let(viewModel::select) },
                    onRetryGuide = viewModel::retryGuide,
                    onPlayRecording = onPlayRecording,
                    onGuideEdge = { left, first, last -> viewModel.onGuideEdge(left, first, last) },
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
 * The selected catalog's own genre options as filters (#751), and Favourites. Shown only when
 * there's something to pick.
 */
@Composable
private fun GuideFilters(
    state: LiveTvUiState,
    onSelectGenre: (String?) -> Unit,
    onFavouritesOnly: (Boolean) -> Unit
) {
    val showFavourites = state.favouritesOnly || state.channels.any { it.key in state.favourites }
    if (state.genres.isEmpty() && !showFavourites) return
    Column(verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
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
    onRetry: () -> Unit,
    onRetryGuide: () -> Unit,
    onPlayRecording: (LiveTvRecording) -> Unit,
    onGuideEdge: (left: Boolean, firstBlock: Boolean, lastBlock: Boolean) -> Boolean,
    onToggleFavourite: (LiveTvChannel) -> Unit,
    onToggleReminder: (LiveTvChannel, LiveTvProgram) -> Unit,
    onVisibleChannels: (Set<String>) -> Unit,
    modifier: Modifier = Modifier
) {
    // A programme that hasn't started, opened for its details rather than tuned (#751).
    var detail by remember { mutableStateOf<Pair<LiveTvChannel, LiveTvProgram>?>(null) }
    detail?.let { (channel, program) ->
        ProgramDetailDialog(
            channel = channel,
            program = program,
            // One left open until it starts has nothing to remind of any more.
            canRemind = program.startMs > nowMs,
            reminderSet = LiveTvReminder.keyOf(channel.key, program.startMs) in state.reminders,
            onToggleReminder = { onToggleReminder(channel, program) },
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
            subtitle = state.error,
            action = StateAction(stringResource(R.string.action_retry), onRetry),
            modifier = modifier
        )
        state.channels.isEmpty() -> EmptyScreenState(
            title = stringResource(R.string.live_tv_no_channels),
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
                            if (program.startMs > nowMs) detail = channel to program else onPlayChannel(channel)
                        },
                        onToggleFavourite = { onToggleFavourite(channel) },
                        onEdge = onGuideEdge
                    )
                }
                if (state.recordings.isNotEmpty()) {
                    item(key = "recordings") {
                        RecordingsRow(state.recordings, onPlayRecording)
                    }
                }
            }
        }
    }
}

@Composable
private fun TimeRuler(windowStartMs: Long, nowMs: Long, gridWidth: Dp, dpPerMs: Float) {
    val format = rememberGuideTimeFormat()
    Row(Modifier.fillMaxWidth().height(LiveTvGuideTokens.rulerHeight)) {
        Spacer(Modifier.width(CHANNEL_COLUMN_WIDTH + FetchTheme.spacing.sm))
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
    onToggleFavourite: () -> Unit,
    onEdge: (left: Boolean, firstBlock: Boolean, lastBlock: Boolean) -> Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(ROW_HEIGHT),
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Hold OK on a channel to make it a favourite (#751).
        GuideCell(
            onClick = onPlay,
            onLongClick = onToggleFavourite,
            modifier = Modifier.width(CHANNEL_COLUMN_WIDTH).fillMaxHeight()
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
                    // Keyed by programme, so the focused block keeps focus while the window moves under it.
                    key(program.startMs) {
                        GuideCell(
                            onClick = { onOpenProgram(program) },
                            modifier = Modifier
                                .guideEdgeKeys(firstBlock = index == 0, lastBlock = index == shown.lastIndex, onEdge = onEdge)
                                .offset(x = ((start - windowStartMs) * dpPerMs).dp)
                                .width(width)
                                .fillMaxHeight()
                                .semantics {
                                    contentDescription = "${channel.name}, ${program.title}, " +
                                        "${format.format(Date(program.startMs))}–${format.format(Date(program.endMs))}" +
                                        if (reminderSet) ", $reminderText" else ""
                                }
                        ) {
                            ProgramText(
                                title = program.title,
                                subtitle = "${format.format(Date(program.startMs))}–${format.format(Date(program.endMs))}",
                                live = live,
                                reminderSet = reminderSet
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

/** Guide times in the system's 12- or 24-hour clock, not just the locale's (#748). */
@Composable
private fun rememberGuideTimeFormat(): DateFormat {
    val context = LocalContext.current
    return remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
}

@Composable
private fun ProgramText(title: String, subtitle: String?, live: Boolean, reminderSet: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
    ) {
        if (reminderSet) {
            // Named by the cell's own description.
            Icon(
                imageVector = Icons.Default.Notifications,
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
    canRemind: Boolean,
    reminderSet: Boolean,
    onToggleReminder: () -> Unit,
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
        Text(
            text = stringResource(R.string.live_tv_later_hint),
            style = MaterialTheme.typography.bodySmall,
            color = FetchTheme.colors.TextTertiary
        )
        if (canRemind) {
            DetailButton(onClick = onToggleReminder, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (reminderSet) R.string.live_tv_reminder_remove else R.string.live_tv_remind_me))
            }
        }
        DetailButton(onClick = onWatch, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.live_tv_watch_channel, channel.name))
        }
    }
}

/** LazyColumn keys of channel rows, told apart from the ruler, the notices and recordings. */
private const val CHANNEL_ITEM_PREFIX = "channel:"

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun GuideCell(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(FetchTheme.radii.sm)
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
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

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun RecordingsRow(recordings: List<LiveTvRecording>, onPlay: (LiveTvRecording) -> Unit) {
    Column(
        modifier = Modifier.padding(top = FetchTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
    ) {
        Text(
            text = stringResource(R.string.live_tv_recordings),
            style = MaterialTheme.typography.titleMedium,
            color = FetchTheme.colors.TextPrimary
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)) {
            items(recordings, key = { it.videoId }) { recording ->
                GuideCell(
                    onClick = { onPlay(recording) },
                    modifier = Modifier.width(LiveTvGuideTokens.recordingWidth).height(LiveTvGuideTokens.recordingHeight)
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
}
