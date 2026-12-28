@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.player

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.theme.FetchTheme
import kotlin.math.roundToInt

/**
 * Subtitle timing over the video: a slider, Reset and Sync by line. Each is really focused, so a
 * screen reader follows along, hears the slider as an adjustable value and can set it (#1743).
 * The arrow keys stay between the three: nothing else over the video takes focus from here.
 */
@Composable
internal fun SubtitleDelayOverlay(
    subtitleDelayMs: Int,
    sliderFocusRequester: FocusRequester,
    /** Moves the delay by this many milliseconds. */
    onAdjustDelay: (Int) -> Unit,
    onResetDelay: () -> Unit,
    onOpenSyncByLine: () -> Unit
) {
    val resetFocusRequester = remember { FocusRequester() }
    val syncLineFocusRequester = remember { FocusRequester() }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val towardSyncLine = if (isRtl) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
    val towardReset = if (isRtl) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT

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

        Spacer(modifier = Modifier.height(FetchTheme.spacing.lg))

        DelaySlider(
            subtitleDelayMs = subtitleDelayMs,
            onAdjustDelay = onAdjustDelay,
            onDown = { syncLineFocusRequester.requestFocus() },
            modifier = Modifier.focusRequester(sliderFocusRequester)
        )

        Spacer(modifier = Modifier.height(FetchTheme.spacing.lg))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .onKeyEvent { event ->
                    if (!isDpadDirection(event.nativeKeyEvent.keyCode)) return@onKeyEvent false
                    if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                        when (event.nativeKeyEvent.keyCode) {
                            KeyEvent.KEYCODE_DPAD_UP -> sliderFocusRequester.requestFocus()
                            towardSyncLine -> syncLineFocusRequester.requestFocus()
                            towardReset -> resetFocusRequester.requestFocus()
                        }
                    }
                    true
                },
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DelayButton(
                text = stringResource(R.string.subtitle_delay_reset),
                onClick = {
                    onResetDelay()
                    sliderFocusRequester.requestFocus()
                },
                modifier = Modifier.weight(1f).focusRequester(resetFocusRequester)
            )
            DelayButton(
                text = stringResource(R.string.player_sync_line),
                onClick = onOpenSyncByLine,
                modifier = Modifier.weight(1f).focusRequester(syncLineFocusRequester)
            )
        }
    }
}

/** Left is always earlier and Right later, whichever way the language reads. */
@Composable
private fun DelaySlider(
    subtitleDelayMs: Int,
    onAdjustDelay: (Int) -> Unit,
    onDown: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }
    val fraction = ((subtitleDelayMs - SUBTITLE_DELAY_MIN_MS).toFloat() /
        (SUBTITLE_DELAY_MAX_MS - SUBTITLE_DELAY_MIN_MS).toFloat()).coerceIn(0f, 1f)
    val accent = if (isFocused) FetchTheme.colors.Secondary else FetchTheme.colors.Player.TextSecondary
    val label = stringResource(R.string.player_subtitle_delay)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(FetchTheme.spacing.xl)
            .onFocusChanged { isFocused = it.isFocused }
            .onKeyEvent { event ->
                val keyCode = event.nativeKeyEvent.keyCode
                // OK has nothing to do here, and mustn't pause the video behind.
                if (!isDpadDirection(keyCode) && !isConfirmKey(keyCode)) return@onKeyEvent false
                if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> onAdjustDelay(-SUBTITLE_DELAY_STEP_MS)
                        KeyEvent.KEYCODE_DPAD_RIGHT -> onAdjustDelay(SUBTITLE_DELAY_STEP_MS)
                        KeyEvent.KEYCODE_DPAD_DOWN -> onDown()
                    }
                }
                true
            }
            .semantics {
                contentDescription = label
                stateDescription = formatSubtitleDelay(subtitleDelayMs)
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = subtitleDelayMs.toFloat(),
                    range = SUBTITLE_DELAY_MIN_MS.toFloat()..SUBTITLE_DELAY_MAX_MS.toFloat(),
                    steps = (SUBTITLE_DELAY_MAX_MS - SUBTITLE_DELAY_MIN_MS) / SUBTITLE_DELAY_STEP_MS - 1
                )
                setProgress { target ->
                    val deltaMs = subtitleDelayTargetMs(target) - subtitleDelayMs
                    if (deltaMs != 0) onAdjustDelay(deltaMs)
                    deltaMs != 0
                }
            }
            .focusable()
    ) {
        val thumbWidth = FetchTheme.spacing.xl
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
                val tickHeight = if (index == 2) FetchTheme.spacing.md else FetchTheme.spacing.sm
                Box(
                    modifier = Modifier
                        .width(FetchTheme.spacing.hairline)
                        .height(tickHeight)
                        .background(accent.copy(alpha = if (isFocused) 0.52f else 0.22f))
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
                .background(accent)
        )
    }
}

@Composable
private fun DelayButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        onClick = onClick,
        modifier = modifier,
        colors = CardDefaults.colors(
            containerColor = FetchTheme.colors.Player.Control,
            contentColor = FetchTheme.colors.Player.TextPrimary,
            focusedContainerColor = FetchTheme.colors.Player.Focus,
            focusedContentColor = FetchTheme.colors.Player.OnFocus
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
                text = text,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                textAlign = TextAlign.Center,
                maxLines = 1
            )
        }
    }
}

/** Where a screen reader's slider position puts the delay: on a step, inside the range. */
internal fun subtitleDelayTargetMs(target: Float): Int =
    ((target / SUBTITLE_DELAY_STEP_MS).roundToInt() * SUBTITLE_DELAY_STEP_MS)
        .coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)

internal fun isDpadDirection(keyCode: Int): Boolean =
    keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
        keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
