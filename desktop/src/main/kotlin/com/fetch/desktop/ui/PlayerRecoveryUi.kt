package com.fetch.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.fetch.desktop.AppState
import com.fetch.desktop.PlayerPanel
import com.fetch.desktop.PlayerSession
import com.fetch.tv.data.history.episodeTag
import com.fetch.desktop.i18n.tr
import com.fetch.desktop.player.PlaybackFailure
import com.fetch.desktop.playback.SleepTimer

/**
 * The player's error screen (#764): what went wrong in plain words, what to do, mpv's own words
 * small underneath, and the ways out: Retry from where it stopped, the next source, all sources,
 * or Close. Over a dark scrim, so it never sits on top of a spinner or the last frame's text.
 */
@Composable
internal fun PlayerErrorOverlay(state: AppState, session: PlayerSession, failure: PlaybackFailure, onClose: () -> Unit) {
    val recoverable = state.canRecoverPlayback(session)
    Announce(listOfNotNull(tr(failure.headline), failure.advice?.let { tr(it) }).joinToString(". "))
    // The player's keys still work, for the next channel or to leave with Escape.
    PanelLayer(onDismiss = null, passKeys = true) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.78f)), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.widthIn(max = 640.dp).padding(horizontal = 32.dp)
            ) {
                Text(tr(failure.headline), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                failure.advice?.let {
                    Text(tr(it), color = FetchPalette.TextSecondary, fontSize = 16.sp, textAlign = TextAlign.Center)
                }
                failure.detail?.let {
                    Text(it, color = FetchPalette.TextMuted, fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                    if (recoverable) {
                        PrimaryButton("Retry", onClick = state::retryPlayback, icon = null)
                        SecondaryButton("Try next source", onClick = state::tryNextSourceNow, icon = FetchIcons.ChevronRight)
                        SecondaryButton("All sources", onClick = { session.panel = PlayerPanel.SOURCES }, icon = FetchIcons.List)
                    }
                    SecondaryButton("Close", onClick = onClose)
                }
            }
        }
    }
}

/**
 * While a file opens (#764): the title's backdrop, dimmed, with its logo or name, the episode,
 * and what the player is doing ("Preparing stream…", "Starting stream…"), as the TV's loading
 * overlay. Once playing, buffering is the plain spinner with "Buffering…" under it.
 */
@Composable
internal fun PlayerLoadingOverlay(session: PlayerSession) {
    val mpv = session.mpv
    // A channel between two streams: another is on its way, whatever the last one ended with.
    val opening = session.tuning || (mpv.failure == null && !mpv.playbackStarted)
    val buffering = !session.tuning && mpv.failure == null && mpv.playbackStarted && mpv.buffering
    AnimatedVisibility(opening, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
        val target = session.target
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            target?.backdrop?.let { url ->
                AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.85f)))))
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.align(Alignment.Center).widthIn(max = 720.dp).padding(horizontal = 32.dp)
            ) {
                var logoFailed by remember(target?.logo) { mutableStateOf(false) }
                val logo = target?.logo?.takeIf { it.isNotBlank() && !logoFailed }
                if (logo != null) {
                    AsyncImage(
                        model = logo,
                        contentDescription = target.name,
                        contentScale = ContentScale.Fit,
                        onError = { logoFailed = true },
                        modifier = Modifier.height(110.dp).widthIn(max = 460.dp)
                    )
                } else {
                    Text(
                        target?.name ?: session.title,
                        color = Color.White,
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                target?.video?.let { v ->
                    Text(
                        listOfNotNull(episodeTag(v.season, v.episode), v.title.takeIf { it.isNotBlank() }).joinToString(" · "),
                        color = FetchPalette.TextSecondary,
                        fontSize = 18.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                CircularProgressIndicator(Modifier.padding(top = 10.dp).size(44.dp), color = FetchPalette.Accent)
                Text(tr(if (mpv.fileOpened) "Starting stream…" else "Preparing stream…"), color = FetchPalette.TextMuted, fontSize = 14.sp)
            }
        }
    }
    if (buffering) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize().padding(top = 0.dp),
        ) {
            Box(Modifier.weight(1f))
            CircularProgressIndicator(Modifier.size(56.dp), color = FetchPalette.Accent)
            Text(tr("Buffering…"), color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp)
            Box(Modifier.weight(1f))
        }
    }
}

/** The sleep timer's button: what it's set to, opening the menu (Off, 15 to 90 minutes, the end of this title). */
@Composable
internal fun SleepTimerButton(state: AppState, session: PlayerSession) {
    var open by remember { mutableStateOf(false) }
    val timer = state.sleepTimer
    val isMovie = session.target?.video == null
    val current = timer.currentChoice()
    Box {
        SecondaryButton(
            SleepTimer.buttonLabel(timer.setting, timer.minutesLeft, isMovie),
            onClick = { open = true },
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = FetchPalette.SurfaceRaised) {
            SleepTimer.MENU.forEach { choice ->
                FetchMenuItem(
                    selected = choice == current,
                    text = { Text(tr(SleepTimer.choiceLabel(choice, isMovie)), color = if (choice == current) FetchPalette.AccentText else Color.White) },
                    onClick = {
                        open = false
                        state.setSleepTimer(choice)
                    }
                )
            }
        }
    }
}

/**
 * The sleep timer ran out: playback is paused and the player closes when [secondsLeft] reaches
 * zero, as on TV. Enter keeps watching, Esc stops.
 */
@Composable
internal fun SleepTimerPrompt(secondsLeft: Int, onKeepWatching: () -> Unit, onExtend: () -> Unit, onStop: () -> Unit) {
    val opened = remember { secondsLeft }
    Announce("${tr("Are you still watching?")} ${tr("The sleep timer paused playback. The player closes in %d seconds.", opened)}")
    PanelLayer(onDismiss = onStop) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.8f)), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.widthIn(max = 640.dp).padding(horizontal = 32.dp)
            ) {
                Text(tr("Are you still watching?"), color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Text(
                    tr("The sleep timer paused playback. The player closes in %d seconds.", secondsLeft),
                    color = FetchPalette.TextSecondary,
                    fontSize = 17.sp,
                    textAlign = TextAlign.Center
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PrimaryButton("Keep watching", onClick = onKeepWatching)
                    SecondaryButton(tr("%d more minutes", SleepTimer.EXTEND_MINUTES), onClick = onExtend)
                    SecondaryButton("Stop", onClick = onStop)
                }
            }
        }
    }
}
