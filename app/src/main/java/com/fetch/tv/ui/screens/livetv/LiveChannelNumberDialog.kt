package com.fetch.tv.ui.screens.livetv

import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.ui.components.FetchButton
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.screens.detail.DetailButton
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import com.fetch.tv.ui.screens.player.LiveChannelZapKeys
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.theme.LiveTvGuideTokens

/**
 * A channel's number on a pad, for remotes without number keys (#1719); typed digits work too. The
 * channel it means shows as it is entered, and [onTune] plays it. [subchannels] adds a point, for
 * numbers such as 7.1.
 */
@Composable
internal fun LiveChannelNumberDialog(
    find: (String) -> LiveTvChannel?,
    subchannels: Boolean,
    onTune: (LiveTvChannel) -> Unit,
    onDismiss: () -> Unit
) {
    var digits by remember { mutableStateOf("") }
    val channel = remember(digits, find) { digits.takeIf { it.isNotEmpty() }?.let(find) }
    val firstKey = remember { FocusRequester() }
    LaunchedEffect(Unit) { firstKey.requestFocusAfterFrames() }

    fun enter(digit: Int) {
        if (digits.length < if ('.' in digits) MAX_SUBCHANNEL_LENGTH else LiveChannelZapKeys.MAX_DIGITS) digits += digit
    }

    fun enterPoint() {
        if (digits.isNotEmpty() && '.' !in digits) digits += '.'
    }

    FetchDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.live_tv_channel_number),
        subtitle = stringResource(R.string.live_tv_channel_number_hint),
        width = LiveTvGuideTokens.numberPadWidth,
        scrollable = true,
        modifier = Modifier.onPreviewKeyEvent { event ->
            val native = event.nativeKeyEvent
            val digit = LiveChannelZapKeys.digitFor(native.keyCode)
            val point = subchannels && (native.keyCode == KeyEvent.KEYCODE_PERIOD || native.keyCode == KeyEvent.KEYCODE_NUMPAD_DOT)
            if (digit == null && !point && native.keyCode != KeyEvent.KEYCODE_DEL) return@onPreviewKeyEvent false
            if (native.action == KeyEvent.ACTION_DOWN && native.repeatCount == 0) {
                if (digit != null) enter(digit) else if (point) enterPoint() else digits = digits.dropLast(1)
            }
            true
        }
    ) {
        Text(
            text = when {
                digits.isEmpty() -> "–"
                channel != null -> "$digits  ${channel.name}"
                else -> stringResource(R.string.live_tv_banner_no_channel, digits)
            },
            style = MaterialTheme.typography.titleLarge,
            color = if (channel != null) FetchTheme.colors.TextPrimary else FetchTheme.colors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Column(verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
            for (row in listOf(1..3, 4..6, 7..9)) {
                Row(horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
                    for (digit in row) {
                        PadKey(
                            label = digit.toString(),
                            onClick = { enter(digit) },
                            modifier = Modifier.weight(1f)
                                .then(if (digit == 1) Modifier.focusRequester(firstKey) else Modifier)
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
                PadKey(stringResource(R.string.custom_theme_hex_delete), { digits = digits.dropLast(1) }, Modifier.weight(1f))
                PadKey("0", { enter(0) }, Modifier.weight(1f))
                // A fourth key would leave no room for the words: Delete clears it too.
                if (subchannels) {
                    PadKey(".", ::enterPoint, Modifier.weight(1f))
                } else {
                    PadKey(stringResource(R.string.custom_theme_hex_clear), { digits = "" }, Modifier.weight(1f))
                }
            }
        }
        // Always there, so the pad doesn't move under the remote as numbers match and stop matching.
        DetailButton(onClick = { channel?.let(onTune) }, enabled = channel != null, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.live_tv_reminder_watch))
        }
    }
}

/** Four digits, the point and two more. */
private const val MAX_SUBCHANNEL_LENGTH = 7

@Composable
private fun PadKey(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    FetchButton(onClick = onClick, modifier = modifier.height(LiveTvGuideTokens.numberPadKeyHeight)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(text = label, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        }
    }
}
