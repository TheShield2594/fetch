package com.fetch.tv.ui.screens.player

import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvChannels
import com.fetch.tv.core.livetv.LiveTvLineup
import com.fetch.tv.core.livetv.LiveTvZapSession
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.theme.LiveTvGuideTokens
import java.util.Date
import kotlinx.coroutines.delay

/**
 * Channel zapping in the player (#751): Channel Up/Down (and Page Up/Down, and D-pad Up/Down
 * while the controls are hidden), typed channel numbers, Last channel, and a now/next banner. Only
 * while a channel the guide tuned is playing, so these keys keep their usual meaning everywhere else.
 */
object LiveChannelZapKeys {
    /** How long a typed number waits for another digit before it tunes. */
    const val DIGIT_COMMIT_MS = 1_500L
    /** Long enough to read the banner; any key that zaps again restarts it. */
    const val BANNER_MS = 4_000L
    const val MAX_DIGITS = 4

    fun stepFor(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> 1
        KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> -1
        else -> null
    }

    /**
     * D-pad Up and Down, for remotes without channel keys (#1684): Up is the next channel, as
     * Channel Up is. Only while nothing on screen takes them.
     */
    fun dpadStepFor(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> 1
        KeyEvent.KEYCODE_DPAD_DOWN -> -1
        else -> null
    }

    fun digitFor(keyCode: Int): Int? = when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
        else -> null
    }

    fun isLastChannel(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_LAST_CHANNEL

    fun isGuide(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_GUIDE || keyCode == KeyEvent.KEYCODE_TV

    /** OK, which tunes a number being typed at once instead of waiting for another digit. */
    fun isCommit(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
}

/** What the banner shows, and the number being typed. */
@Stable
class LiveChannelZapState {
    var digits by mutableStateOf("")
    /** OK was pressed while typing: the number tunes now. */
    var commitNow by mutableStateOf(false)
    /** The channel the banner is about; null hides it. */
    var bannerChannel by mutableStateOf<LiveTvChannel?>(null)
    /** A typed number that matched no channel. */
    var missingNumber by mutableStateOf<String?>(null)
    /** Bumped on every show, so the hide timer restarts. */
    var bannerToken by mutableIntStateOf(0)

    /** The banner is about a channel, not a number being typed. */
    val showsChannel: Boolean get() = bannerChannel != null && digits.isEmpty() && missingNumber == null

    fun hide() {
        bannerChannel = null
        missingNumber = null
    }

    fun show(channel: LiveTvChannel?) {
        bannerChannel = channel
        missingNumber = null
        bannerToken += 1
    }
}

/**
 * Handles a key-down for zapping. Returns true when it was taken; [onZap] tunes another channel and
 * [onOpenGuide] opens the Channels panel, the guide over the video (#1685).
 * With [dpadSteps] (the controls and every overlay are hidden), D-pad Up and Down step too.
 */
fun handleLiveZapKey(
    keyCode: Int,
    repeatCount: Int,
    lineup: LiveTvLineup,
    state: LiveChannelZapState,
    dpadSteps: Boolean = false,
    onOpenGuide: () -> Unit = {},
    onZap: (LiveTvChannel) -> Unit
): Boolean {
    val step = LiveChannelZapKeys.stepFor(keyCode) ?: if (dpadSteps) LiveChannelZapKeys.dpadStepFor(keyCode) else null
    step?.let { delta ->
        if (repeatCount == 0) lineup.step(delta)?.let(onZap)
        return true
    }
    LiveChannelZapKeys.digitFor(keyCode)?.let { digit ->
        if (repeatCount == 0 && state.digits.length < LiveChannelZapKeys.MAX_DIGITS) {
            state.digits += digit.toString()
            state.show(lineup.current)
        }
        return true
    }
    if (state.digits.isNotEmpty() && LiveChannelZapKeys.isCommit(keyCode)) {
        if (repeatCount == 0) state.commitNow = true
        return true
    }
    if (LiveChannelZapKeys.isLastChannel(keyCode)) {
        if (repeatCount == 0) lineup.previous?.let(onZap)
        return true
    }
    if (LiveChannelZapKeys.isGuide(keyCode)) {
        if (repeatCount == 0) onOpenGuide()
        return true
    }
    return false
}

/** Tunes [channel] from the player: marks it live and records it as the lineup's current one. */
fun tuneFromPlayer(channel: LiveTvChannel, onZapChannel: (LiveTvChannel) -> Unit) {
    LiveTvChannels.markLive(channel.videoId)
    LiveTvZapSession.tuned(channel)
    onZapChannel(channel)
}

/**
 * The now/next banner at the bottom of the player, and the typed-number commit. Shown for a moment
 * after a channel change; OK while it does opens the Channels panel (#1685).
 */
@Composable
fun LiveChannelBanner(
    lineup: LiveTvLineup,
    state: LiveChannelZapState,
    onZap: (LiveTvChannel) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentOnZap by rememberUpdatedState(onZap)
    // A typed number tunes once no digit follows for a moment.
    LaunchedEffect(state.digits, state.commitNow) {
        val typed = state.digits
        if (typed.isEmpty()) return@LaunchedEffect
        // OK tunes at once; otherwise the number waits a moment for another digit.
        if (!state.commitNow) delay(LiveChannelZapKeys.DIGIT_COMMIT_MS)
        state.commitNow = false
        state.digits = ""
        val channel = lineup.byNumber(typed)
        if (channel == null) {
            state.missingNumber = typed
            state.bannerToken += 1
        } else if (channel.key != lineup.currentKey) {
            currentOnZap(channel)
        } else {
            state.show(channel)
        }
    }
    LaunchedEffect(state.bannerToken) {
        if (state.bannerChannel == null && state.missingNumber == null) return@LaunchedEffect
        delay(LiveChannelZapKeys.BANNER_MS)
        if (state.digits.isEmpty()) {
            state.bannerChannel = null
            state.missingNumber = null
        }
    }
    val channel = state.bannerChannel ?: lineup.current
    val visible = state.digits.isNotEmpty() || state.missingNumber != null || state.bannerChannel != null
    AnimatedVisibility(visible = visible && channel != null, enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        val shown = channel ?: return@AnimatedVisibility
        val context = LocalContext.current
        val format = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
        val (now, next) = lineup.nowAndNext(shown, System.currentTimeMillis())
        Column(
            modifier = Modifier
                .padding(FetchTheme.spacing.xl)
                .widthIn(max = LiveTvGuideTokens.channelBannerMaxWidth)
                .background(FetchTheme.colors.Player.Scrim, RoundedCornerShape(FetchTheme.radii.md))
                .padding(horizontal = FetchTheme.spacing.lg, vertical = FetchTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val label = when {
                    state.digits.isNotEmpty() -> stringResource(R.string.live_tv_banner_entry, state.digits)
                    state.missingNumber != null -> stringResource(R.string.live_tv_banner_no_channel, state.missingNumber!!)
                    else -> lineup.numberOf(shown)
                }
                if (label != null) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleMedium,
                        color = FetchTheme.colors.Secondary
                    )
                }
                Text(
                    text = shown.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = FetchTheme.colors.Player.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            now?.let { program ->
                Text(
                    text = "${format.format(Date(program.startMs))}–${format.format(Date(program.endMs))}  ${program.title}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = FetchTheme.colors.Player.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            next?.let { program ->
                Text(
                    text = stringResource(R.string.live_tv_banner_next, "${format.format(Date(program.startMs))}  ${program.title}"),
                    style = MaterialTheme.typography.bodySmall,
                    color = FetchTheme.colors.Player.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
