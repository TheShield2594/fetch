package com.fetch.tv.ui.screens.player

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvLineup
import com.fetch.tv.ui.components.FetchChip
import com.fetch.tv.ui.components.FetchFocusSpec
import com.fetch.tv.ui.components.LightweightCard
import com.fetch.tv.ui.screens.livetv.LiveChannelNumberDialog
import com.fetch.tv.ui.screens.livetv.LiveTvRecordState
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.theme.LiveTvGuideTokens
import com.fetch.tv.ui.util.LongPressKeyTracker
import com.fetch.tv.ui.util.isSelectKey
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** What the Channels panel can do. */
internal class LiveChannelsPanelActions(
    val onTune: (LiveTvChannel) -> Unit,
    val onToggleFavourite: (LiveTvChannel) -> Unit,
    val onFavouritesOnly: (Boolean) -> Unit,
    val onSelectGroup: (String?) -> Unit,
    /** Records what is on the channel playing, or takes that back (#1695). */
    val onToggleRecording: () -> Unit,
    /** The rows on screen, whose now and next are kept current (#1688). */
    val onShown: (List<LiveTvChannel>) -> Unit,
    val onClose: () -> Unit
)

/**
 * The player's Channels panel (#1684), the guide over the video (#1685): the channels with what is
 * on each and what follows, opened on the one playing. OK tunes, holding it (or Menu) makes the
 * channel a favourite, and the chips narrow the list to favourites or one of the source's groups
 * (#1695). Above them: the last channel, a number pad (#1719), and recording what is on. Left or
 * Right on a channel goes up to those, however far down the list it is.
 */
@Composable
internal fun LiveChannelsSidePanel(
    lineup: LiveTvLineup,
    panel: LiveChannelsPanelState,
    favourites: Set<String>,
    actions: LiveChannelsPanelActions,
    modifier: Modifier = Modifier
) {
    val listed = if (panel.group == null) lineup.channels else panel.channels.orEmpty()
    val channels = remember(listed, panel.favouritesOnly, favourites) {
        if (panel.favouritesOnly) listed.filter { it.key in favourites } else listed
    }
    val currentFocusRequester = remember { FocusRequester() }
    val shortcutsFocusRequester = remember { FocusRequester() }
    var enteringNumber by remember { mutableStateOf(false) }
    if (enteringNumber) {
        LiveChannelNumberDialog(
            // The numbers belong to the lineup; a group picked in the panel shows them too.
            find = remember(lineup.channels) { lineup::byNumber },
            subchannels = remember(lineup.channels) { lineup.hasSubchannels },
            onTune = {
                enteringNumber = false
                actions.onTune(it)
            },
            onDismiss = { enteringNumber = false }
        )
    }
    var panelHasFocus by remember { mutableStateOf(false) }
    val currentIndex = remember { lineup.channels.indexOfFirst { it.key == lineup.currentKey }.coerceAtLeast(0) }
    // A couple of channels above the one playing show that the list goes both ways.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (currentIndex - 2).coerceAtLeast(0))
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val context = LocalContext.current
    val timeFormat = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }

    LaunchedEffect(channels) {
        val byKey = channels.associateBy { it.key }
        fun shown() = listState.layoutInfo.visibleItemsInfo.mapNotNull { byKey[it.key] }
        launch {
            snapshotFlow { shown() }.distinctUntilChanged().collectLatest {
                delay(SHOWN_DEBOUNCE_MS)
                actions.onShown(it)
            }
        }
        // Left open, the panel moves on with the clock.
        while (true) {
            delay(CLOCK_TICK_MS)
            nowMs = System.currentTimeMillis()
            actions.onShown(shown())
        }
    }

    LaunchedEffect(Unit) {
        repeat(10) {
            withFrameNanos { }
            if (panelHasFocus) return@LaunchedEffect
            runCatching { currentFocusRequester.requestFocus() }
        }
    }

    // Panel content only; PlayerSidePanel draws the scrim, surface and width.
    Column(
        modifier = modifier
            .onFocusChanged { panelHasFocus = it.hasFocus }
            // The Guide key that opened the panel closes it.
            .onPreviewKeyEvent { event ->
                if (!LiveChannelZapKeys.isGuide(event.nativeKeyEvent.keyCode)) return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) actions.onClose()
                true
            }
            .fillMaxSize()
    ) {
        PlayerPanelHeader(title = stringResource(R.string.live_tv_channels), onClose = actions.onClose) {}
        PanelShortcuts(
            previous = lineup.previous,
            record = panel.record,
            onTune = actions.onTune,
            onEnterNumber = { enteringNumber = true },
            onToggleRecording = actions.onToggleRecording,
            firstFocusRequester = shortcutsFocusRequester
        )
        PanelFilters(panel, showFavourites = panel.favouritesOnly || listed.any { it.key in favourites }, actions = actions)
        if (channels.isEmpty()) {
            Text(
                text = stringResource(
                    when {
                        panel.group != null && panel.channels == null -> R.string.live_tv_panel_loading
                        panel.failed -> R.string.live_tv_error_title
                        panel.favouritesOnly -> R.string.live_tv_no_favourites
                        else -> R.string.live_tv_no_channels
                    }
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = FetchTheme.colors.TextSecondary
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
                val sideways = event.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_DPAD_LEFT ||
                    event.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_DPAD_RIGHT
                if (sideways && event.type == KeyEventType.KeyDown) runCatching { shortcutsFocusRequester.requestFocus() }
                sideways
            },
            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
        ) {
            items(channels, key = { it.key }) { channel ->
                val isCurrent = channel.key == lineup.currentKey
                val (now, next) = remember(lineup.programs[channel.key], nowMs) { lineup.nowAndNext(channel, nowMs) }
                ChannelRow(
                    number = remember(lineup.channels, channel) { lineup.numberOf(channel) },
                    name = channel.name,
                    onNow = now?.title,
                    onNext = next?.let {
                        stringResource(R.string.live_tv_banner_next, "${timeFormat.format(Date(it.startMs))}  ${it.title}")
                    },
                    isCurrent = isCurrent,
                    favourite = channel.key in favourites,
                    onClick = { actions.onTune(channel) },
                    onToggleFavourite = { actions.onToggleFavourite(channel) },
                    modifier = if (isCurrent) Modifier.focusRequester(currentFocusRequester) else Modifier
                )
            }
        }
    }
}

private const val SHOWN_DEBOUNCE_MS = 250L
private const val CLOCK_TICK_MS = 30_000L

/** Last channel, Channel number, and recording what is on when its server can. */
@Composable
private fun PanelShortcuts(
    previous: LiveTvChannel?,
    record: LiveTvRecordState?,
    onTune: (LiveTvChannel) -> Unit,
    onEnterNumber: () -> Unit,
    onToggleRecording: () -> Unit,
    firstFocusRequester: FocusRequester
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
        modifier = Modifier.padding(bottom = FetchTheme.spacing.md)
    ) {
        if (previous != null) {
            item(key = "last") {
                FetchChip(
                    label = stringResource(R.string.live_tv_last_channel, previous.name),
                    selected = false,
                    onClick = { onTune(previous) },
                    modifier = Modifier.focusRequester(firstFocusRequester)
                )
            }
        }
        item(key = "number") {
            FetchChip(
                label = stringResource(R.string.live_tv_channel_number),
                selected = false,
                onClick = onEnterNumber,
                modifier = if (previous == null) Modifier.focusRequester(firstFocusRequester) else Modifier
            )
        }
        record?.schedule?.let { schedule ->
            val recording = schedule.recordingId != null
            item(key = "record") {
                FetchChip(
                    label = if (recording) {
                        stringResource(R.string.live_tv_record_cancel)
                    } else {
                        stringResource(R.string.live_tv_record_now, record.program.title)
                    },
                    selected = recording,
                    onClick = onToggleRecording
                )
            }
        }
    }
    record?.error?.let {
        Text(
            text = stringResource(it),
            style = MaterialTheme.typography.bodySmall,
            color = FetchTheme.colors.Error,
            modifier = Modifier.padding(bottom = FetchTheme.spacing.md)
        )
    }
}

/** Favourites and the source's groups, only when there is something to pick. */
@Composable
private fun PanelFilters(panel: LiveChannelsPanelState, showFavourites: Boolean, actions: LiveChannelsPanelActions) {
    if (!showFavourites && panel.groups.isEmpty()) return
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
        modifier = Modifier.padding(bottom = FetchTheme.spacing.md)
    ) {
        if (showFavourites) {
            item(key = "favourites") {
                FetchChip(
                    label = stringResource(R.string.live_tv_favourites),
                    selected = panel.favouritesOnly,
                    onClick = { actions.onFavouritesOnly(!panel.favouritesOnly) }
                )
            }
        }
        if (panel.groups.isNotEmpty()) {
            item(key = "guide") {
                FetchChip(
                    label = stringResource(R.string.live_tv_panel_guide),
                    selected = panel.group == null,
                    onClick = { actions.onSelectGroup(null) }
                )
            }
        }
        items(panel.groups, key = { "group:$it" }) { group ->
            FetchChip(label = group, selected = group == panel.group, onClick = { actions.onSelectGroup(group) })
        }
    }
}

@Composable
private fun ChannelRow(
    number: String?,
    name: String,
    onNow: String?,
    onNext: String?,
    isCurrent: Boolean,
    favourite: Boolean,
    onClick: () -> Unit,
    onToggleFavourite: () -> Unit,
    modifier: Modifier = Modifier
) {
    val holdTracker = remember { LongPressKeyTracker() }

    val shape = RoundedCornerShape(FetchTheme.radii.xl)
    LightweightCard(
        onClick = onClick,
        shape = shape,
        containerColor = FetchTheme.colors.BackgroundCard,
        onLongPress = onToggleFavourite,
        modifier = modifier
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                    if (event.type == KeyEventType.KeyUp) onToggleFavourite()
                    return@onPreviewKeyEvent true
                }
                holdTracker.handle(native, ::isSelectKey, onToggleFavourite)
            }
            .fillMaxWidth()
            .semantics { selected = isCurrent },
        // Full width in the panel, so the ring alone shows focus: growing would clip it.
        focusedBorder = FetchFocusSpec.border(shape)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = FetchTheme.spacing.lg, vertical = FetchTheme.spacing.md),
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (number != null) {
                Text(
                    text = number,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isCurrent) FetchTheme.colors.Secondary else FetchTheme.colors.TextTertiary,
                    maxLines = 1
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isCurrent) FetchTheme.colors.Secondary else FetchTheme.colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!onNow.isNullOrBlank()) {
                    Text(
                        text = onNow,
                        style = MaterialTheme.typography.bodyMedium,
                        color = FetchTheme.colors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!onNext.isNullOrBlank()) {
                    Text(
                        text = onNext,
                        style = MaterialTheme.typography.bodySmall,
                        color = FetchTheme.colors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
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
}
