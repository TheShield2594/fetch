package com.fetch.tv.ui.screens.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvLineup
import com.fetch.tv.ui.components.FetchFocusSpec
import com.fetch.tv.ui.components.LightweightCard
import com.fetch.tv.ui.theme.FetchTheme
import kotlinx.coroutines.delay

private const val CLOCK_STEP_MS = 30_000L

/**
 * The player's Channels panel (#1684): the guide's channels with what is on each, opened on the
 * one playing. For remotes whose Up and Down don't change the channel.
 */
@Composable
internal fun LiveChannelsSidePanel(
    lineup: LiveTvLineup,
    onTune: (LiveTvChannel) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentFocusRequester = remember { FocusRequester() }
    var panelHasFocus by remember { mutableStateOf(false) }
    val currentIndex = remember(lineup) { lineup.channels.indexOfFirst { it.key == lineup.currentKey }.coerceAtLeast(0) }
    // A couple of channels above the one playing show that the list goes both ways.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (currentIndex - 2).coerceAtLeast(0))
    // What is on moves along while the panel stays open.
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(CLOCK_STEP_MS)
            nowMs = System.currentTimeMillis()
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
            .fillMaxSize()
    ) {
        PlayerPanelHeader(title = stringResource(R.string.live_tv_channels), onClose = onClose) {}
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
        ) {
            items(lineup.channels, key = { it.key }) { channel ->
                val isCurrent = channel.key == lineup.currentKey
                ChannelRow(
                    number = remember(lineup, channel) { lineup.numberOf(channel) },
                    name = channel.name,
                    onNow = remember(lineup, channel, nowMs) { lineup.nowAndNext(channel, nowMs).first?.title },
                    isCurrent = isCurrent,
                    onClick = { onTune(channel) },
                    modifier = if (isCurrent) Modifier.focusRequester(currentFocusRequester) else Modifier
                )
            }
        }
    }
}

@Composable
private fun ChannelRow(
    number: String?,
    name: String,
    onNow: String?,
    isCurrent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(FetchTheme.radii.xl)
    LightweightCard(
        onClick = onClick,
        shape = shape,
        containerColor = FetchTheme.colors.BackgroundCard,
        modifier = modifier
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
            }
        }
    }
}
