package com.fetch.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.fetch.desktop.AppState
import com.fetch.desktop.PlayerSession
import com.fetch.desktop.i18n.tr
import kotlinx.coroutines.delay

/** A channel number being typed in the player: it tunes a moment after the last digit. */
class ChannelEntry {
    var typed by mutableStateOf("")
        private set
    /** No channel has the number just typed; it shows for a moment. */
    var notFound by mutableStateOf(false)

    fun digit(value: Int) {
        typed = (if (notFound) "" else typed).plus(value).takeLast(MAX_DIGITS)
        notFound = false
    }

    fun clear() {
        typed = ""
        notFound = false
    }

    companion object {
        const val MAX_DIGITS = 5
        const val COMMIT_AFTER_MS = 1_500L
    }
}

/** What's on the channel, when it changes and with the controls; and the number being typed. */
@Composable
internal fun BoxScope.LiveChannelLayer(state: AppState, session: PlayerSession, entry: ChannelEntry, controlsShown: Boolean) {
    val live = state.liveTv
    val channel = session.channel ?: return
    LaunchedEffect(entry.typed, entry.notFound) {
        if (entry.typed.isEmpty()) return@LaunchedEffect
        delay(ChannelEntry.COMMIT_AFTER_MS)
        if (entry.notFound) return@LaunchedEffect entry.clear()
        val found = live.lineup?.byNumber(entry.typed)
        if (found == null) {
            entry.notFound = true
        } else {
            entry.clear()
            if (found.key != session.channel?.key) state.playChannel(found, builtIn = true)
        }
    }
    // The banner's now and next, while it plays: a long session outlasts the guide it started with.
    var clock by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(channel.key) {
        while (true) {
            clock = System.currentTimeMillis()
            live.refreshLineup(listOf(channel))
            delay(30_000)
        }
    }
    var tunedLately by remember { mutableStateOf(true) }
    LaunchedEffect(channel.key) {
        tunedLately = true
        delay(6_000)
        tunedLately = false
    }
    if (entry.typed.isNotEmpty()) {
        Text(
            tr(if (entry.notFound) "No channel %1\$s" else "Channel %1\$s", entry.typed),
            color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 96.dp, end = 48.dp).clip(RoundedCornerShape(12.dp))
                .background(Color.Black.copy(alpha = 0.75f)).padding(horizontal = 24.dp, vertical = 14.dp)
        )
    }
    if ((controlsShown || tunedLately) && session.panel == null) {
        val lineup = live.lineup
        val (now, next) = lineup?.nowAndNext(channel, clock) ?: (null to null)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 32.dp, bottom = 170.dp).widthIn(max = 620.dp)
                .clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.72f)).padding(18.dp)
        ) {
            channel.logo?.let { AsyncImage(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.width(84.dp).height(56.dp)) }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    listOfNotNull(lineup?.numberOf(channel)?.takeIf { lineup.channels.size > 1 }, channel.name).joinToString("  "),
                    color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                now?.let {
                    Text("${it.title} · ${programmeTimes(it)}", color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val done = ((clock - it.startMs).toFloat() / (it.endMs - it.startMs)).coerceIn(0f, 1f)
                    Box(Modifier.width(260.dp).height(3.dp).background(Color.White.copy(alpha = 0.25f))) {
                        Box(Modifier.width(260.dp * done).height(3.dp).background(FetchPalette.Live))
                    }
                }
                next?.let {
                    Text(
                        "${tr("Next: %1\$s", it.title)} · ${guideTime(it.startMs)}", color = Color.White.copy(alpha = 0.65f), fontSize = 14.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** The player's Channels panel: the lineup, with what's on each. */
internal fun LazyListScope.channelPanelItems(state: AppState, session: PlayerSession) {
    val lineup = state.liveTv.lineup ?: return
    items(lineup.channels, key = { "channel|${it.key}" }) { channel ->
        LaunchedEffect(channel.key) {
            delay(200)
            state.liveTv.refreshLineup(listOf(channel))
        }
        PanelRow(
            title = listOfNotNull(lineup.numberOf(channel), channel.name).joinToString("  "),
            detail = lineup.nowAndNext(channel, System.currentTimeMillis()).first?.title,
            selected = channel.key == session.channel?.key
        ) {
            session.panel = null
            if (channel.key != session.channel?.key) state.playChannel(channel, builtIn = true)
        }
    }
}
