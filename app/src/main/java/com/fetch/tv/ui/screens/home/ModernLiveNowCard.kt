package com.fetch.tv.ui.screens.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.fetch.tv.R
import com.fetch.tv.ui.components.FetchBadge
import com.fetch.tv.ui.components.FetchBadgeTone
import com.fetch.tv.ui.components.FetchCardDefaults
import com.fetch.tv.ui.components.LightweightCard
import com.fetch.tv.ui.components.fetchCardProgress
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.theme.LiveTvGuideTokens
import kotlinx.coroutines.delay

/** How often a Live Now card moves its progress bar on. */
private const val LIVE_NOW_PROGRESS_TICK_MS = 30_000L

/**
 * A Live Now card: the programme's picture when the guide has one, the channel's logo, a LIVE tag and the league, the game's title, the channel
 * and when it ends, and how far through the broadcast it is. OK tunes to the channel.
 */
@Composable
internal fun ModernLiveNowRowItem(
    payload: ModernPayload.LiveProgram,
    requester: FocusRequester,
    isTargetItem: Boolean,
    cardWidth: Dp,
    cardHeight: Dp,
    cornerRadius: Dp,
    onFocused: () -> Unit,
    onClick: (ModernPayload.LiveProgram) -> Unit,
    modifier: Modifier = Modifier
) {
    var isCardFocused by remember { mutableStateOf(false) }
    val latestOnFocused by rememberUpdatedState(onFocused)
    var focusEventId by remember { mutableLongStateOf(0L) }
    LaunchedEffect(focusEventId, isCardFocused) {
        if (focusEventId == 0L || !isCardFocused) return@LaunchedEffect
        latestOnFocused()
    }
    val contentFilterFocused = LocalHomeContentFilterFocused.current
    LaunchedEffect(isTargetItem) {
        if (isTargetItem && !isCardFocused && !contentFilterFocused.value) {
            runCatching { requester.requestFocus() }
        }
    }

    val program = payload.item.program
    // The bar moves on while the card is up, without Home rebuilding the row.
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(program.startMs, program.endMs) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(LIVE_NOW_PROGRESS_TICK_MS)
        }
    }
    val progress = payload.item.progress(nowMs)

    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val leagueName = payload.item.league?.shortName
    val liveText = stringResource(R.string.home_row_live_now_tag)
    LightweightCard(
        onClick = { onClick(payload) },
        shape = shape,
        containerColor = FetchTheme.colors.BackgroundCard,
        focusedBorder = FetchCardDefaults.focusedBorder(shape),
        restingBorder = FetchCardDefaults.restingBorder(shape),
        focusedScale = FetchTheme.focus.cardScale,
        focusedShadow = FetchTheme.focus.cardShadow,
        label = listOfNotNull(program.title, leagueName, payload.channelName, payload.endsText).joinToString(", "),
        stateDescription = stringResource(R.string.home_row_live_now_progress, (progress * 100).toInt()),
        modifier = modifier
            .width(cardWidth)
            .height(cardHeight)
            .focusRequester(requester)
            .onFocusChanged {
                isCardFocused = it.isFocused
                if (it.isFocused) focusEventId += 1
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
        ) {
            // Under the logo and text, so a picture that is missing or fails leaves the plain card.
            val picture = program.image
            if (!picture.isNullOrBlank()) {
                AsyncImage(
                    model = picture,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(modifier = Modifier.fillMaxSize().background(FetchTheme.colors.ImageScrim))
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(FetchTheme.spacing.md),
                verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
                ) {
                    val logo = payload.item.channel.logo
                    if (!logo.isNullOrBlank()) {
                        AsyncImage(
                            model = logo,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(
                                width = LiveTvGuideTokens.channelLogoWidth,
                                height = LiveTvGuideTokens.channelLogoHeight
                            )
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    leagueName?.let { FetchBadge(text = it) }
                    FetchBadge(text = liveText, tone = FetchBadgeTone.Live)
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = program.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = FetchTheme.colors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = listOf(payload.channelName, payload.endsText).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = FetchTheme.colors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Box(modifier = Modifier.fetchCardProgress(progress, FetchTheme.colors.Error))
            }
        }
    }
}
