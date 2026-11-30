package com.fetch.desktop.ui

import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import com.fetch.desktop.AppState
import com.fetch.desktop.PlayerPanel
import com.fetch.desktop.PlayerSession
import com.fetch.desktop.data.VideoFit
import kotlinx.coroutines.delay
import java.awt.Cursor
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage

/** The window, so the player can go fullscreen. */
val LocalWindowState = staticCompositionLocalOf<WindowState?> { null }

/**
 * The player's fullscreen on [window]: remembers how the window was placed before, so leaving
 * fullscreen puts a maximized window back maximized instead of floating (#760).
 */
class PlayerFullscreen(private val window: WindowState?) {
    private var before: WindowPlacement? = null

    val active: Boolean get() = window?.placement == WindowPlacement.Fullscreen

    fun enter() {
        val w = window ?: return
        if (w.placement == WindowPlacement.Fullscreen) return
        before = w.placement
        w.placement = WindowPlacement.Fullscreen
    }

    /** Back to the placement [enter] found; nothing when the window isn't fullscreen. */
    fun exit() {
        val w = window ?: return
        if (w.placement != WindowPlacement.Fullscreen) return
        w.placement = before ?: WindowPlacement.Floating
        before = null
    }

    fun toggle() = if (active) exit() else enter()
}

/** How long paused without the pointer moving before the controls give way to the pause overlay. */
private const val PAUSE_OVERLAY_AFTER_MS = 5_000L

/** An invisible cursor, for while the controls are hidden. */
private val HiddenCursor: PointerIcon by lazy {
    PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "hidden"))
}

/**
 * The built-in player, with Fetch's own controls over the picture as on the TV app: title and
 * back at the top, a seek bar, play/pause, ±10 s, audio and subtitle tracks, volume and
 * fullscreen at the bottom, and a Skip button for intros and credits.
 *
 * Keys: Space or K play/pause, ←/→ (J/L) 10 s, ↑/↓ volume, M mute, F fullscreen, Esc leaves
 * fullscreen, then the player. Media keys, where the system passes them to the window: play/pause,
 * play, pause, stop (leaves), next episode, fast-forward/rewind 10 s. Mouse: click play/pause,
 * double-click fullscreen, wheel volume.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun PlayerScreen(state: AppState, session: PlayerSession) {
    val mpv = session.mpv
    // Pause, seek and speed.
    val controls = session.controls
    val window = LocalWindowState.current
    var controlsVisible by remember { mutableStateOf(true) }
    var lastActivity by remember { mutableStateOf(System.currentTimeMillis()) }
    var seeking by remember { mutableStateOf<Float?>(null) }
    val focus = remember { FocusRequester() }
    val poke = {
        lastActivity = System.currentTimeMillis()
        controlsVisible = true
    }
    val fullscreen = remember(window) { PlayerFullscreen(window) }
    fun toggleFullscreen() = fullscreen.toggle()
    fun leave() = state.closePlayer()

    LaunchedEffect(Unit) { focus.requestFocus() }
    // The sleep timer, once a second while the player is open (#764).
    LaunchedEffect(session) {
        state.sleepTimerPlayerOpened()
        while (true) {
            delay(1_000)
            state.sleepTimerTick()
        }
    }
    // Held ←/→ scrub faster (#764).
    val scrub = remember { com.fetch.desktop.playback.ScrubRamp() }
    fun scrubBy(forward: Boolean) = controls.seekBy(scrub.press(forward, System.currentTimeMillis()))
    val sleepPrompt = state.sleepTimer.promptSecondsLeft
    val live = com.fetch.desktop.playback.LivePlayback.isLive(mpv.duration, mpv.playbackStarted, session.target?.contentType)
    val canSeek = com.fetch.desktop.playback.LivePlayback.canSeek(live, mpv.seekable, mpv.duration)
    // "Start in fullscreen", as mpv's own window does with --fs (#761).
    LaunchedEffect(fullscreen) { if (state.settings.player.fullscreen) fullscreen.enter() }
    // However the player closes (Esc, the end of the file, "still watching?", a trailer or video
    // ending), the window goes back to what it was, maximized included (#760).
    DisposableEffect(fullscreen) { onDispose { fullscreen.exit() } }
    // The display stays on while a file plays, and may blank again once it's paused or closed (#755).
    // A live stream has no duration, so a moving position counts as playing too.
    val keepAwake = !mpv.paused && (mpv.duration > 0 || mpv.position > 0) && mpv.error == null
    DisposableEffect(keepAwake) {
        if (keepAwake) com.fetch.desktop.player.IdleInhibitor.hold()
        onDispose { if (keepAwake) com.fetch.desktop.player.IdleInhibitor.release() }
    }
    // Minimized: the sound plays on, the picture isn't read back from the GPU for nobody.
    val minimized = window?.isMinimized == true
    LaunchedEffect(mpv, minimized) { mpv.setHidden(minimized) }
    // Controls hide after three seconds without the pointer moving. Paused, they stay, unless
    // the pause overlay is on: then they make way for it after a few seconds (#759).
    val pauseOverlay = state.settings.player.pauseOverlay
    // Any side panel, the player's or YouTube's own (which keeps its panel apart).
    val panelOpen = session.panel != null || session.youTube?.panel != null
    LaunchedEffect(lastActivity, mpv.paused, pauseOverlay, panelOpen) {
        if (!mpv.paused) {
            delay(3_000)
            controlsVisible = false
        } else if (pauseOverlay && !panelOpen) {
            delay(PAUSE_OVERLAY_AFTER_MS)
            controlsVisible = false
        }
    }
    val controlsShown = controlsVisible || (mpv.paused && !pauseOverlay)

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .focusable()
            .onPointerEvent(PointerEventType.Move) { poke() }
            .pointerHoverIcon(if (controlsVisible) PointerIcon.Default else HiddenCursor)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp) {
                    if (event.key in ScrubKeys) scrub.release()
                    return@onKeyEvent false
                }
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                poke()
                // "Are you still watching?" from the sleep timer takes the keys while it's up.
                if (sleepPrompt != null) {
                    when (event.key) {
                        Key.Enter, Key.NumPadEnter, Key.Spacebar -> state.answerSleepTimer(keepWatching = true)
                        Key.Escape -> state.answerSleepTimer(keepWatching = false)
                        else -> return@onKeyEvent false
                    }
                    return@onKeyEvent true
                }
                when (event.key) {
                    Key.Spacebar, Key.K, Key.MediaPlayPause -> controls.togglePause()
                    Key.MediaPlay -> if (mpv.paused) controls.togglePause()
                    Key.MediaPause -> if (!mpv.paused) controls.togglePause()
                    Key.MediaStop -> leave()
                    Key.MediaNext -> if (session.nextEpisode != null) state.playNextNow() else return@onKeyEvent false
                    Key.MediaFastForward -> controls.seekBy(10.0)
                    Key.MediaRewind -> controls.seekBy(-10.0)
                    Key.I -> session.showInfo = !session.showInfo
                    Key.N -> if (session.nextEpisode != null) state.playNextNow() else return@onKeyEvent false
                    Key.Z -> mpv.changeSubtitleDelay(mpv.subtitleDelay - 0.1)
                    Key.X -> mpv.changeSubtitleDelay(mpv.subtitleDelay + 0.1)
                    Key.LeftBracket -> controls.changeSpeed(previousSpeed(controls.speed))
                    Key.RightBracket -> controls.changeSpeed(nextSpeed(controls.speed))
                    Key.Backspace -> controls.changeSpeed(1.0)
                    Key.DirectionLeft, Key.J -> if (canSeek) scrubBy(forward = false)
                    Key.DirectionRight, Key.L -> if (canSeek) scrubBy(forward = true)
                    Key.DirectionUp -> mpv.changeVolume(mpv.volume + 5)
                    Key.DirectionDown -> mpv.changeVolume(mpv.volume - 5)
                    Key.M -> mpv.toggleMute()
                    Key.F -> toggleFullscreen()
                    Key.Escape -> when {
                        closeExtraPanels(session) -> Unit
                        state.extras.queuePanelOpen -> state.extras.queuePanelOpen = false
                        session.panel != null -> session.panel = null
                        window?.placement == WindowPlacement.Fullscreen -> toggleFullscreen()
                        else -> leave()
                    }
                    else -> return@onKeyEvent false
                }
                true
            }
    ) {
        // The picture, letterboxed. A click toggles pause, a double-click fullscreen (the single
        // click waits out the double-click window, so a double-click doesn't pause and resume),
        // and the wheel changes the volume.
        Canvas(
            Modifier
                .fillMaxSize()
                .onSizeChanged { mpv.setViewSize(it.width, it.height) }
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onDoubleClick = {
                        poke()
                        toggleFullscreen()
                    },
                    onClick = {
                        poke()
                        controls.togglePause()
                    }
                )
                .onPointerEvent(PointerEventType.Scroll) { event ->
                    val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: return@onPointerEvent
                    if (dy == 0f) return@onPointerEvent
                    poke()
                    // Wheel up is a negative delta: louder.
                    mpv.changeVolume(mpv.volume + if (dy < 0f) 5 else -5)
                    event.changes.forEach { it.consume() }
                }
        ) {
            @Suppress("UNUSED_EXPRESSION") mpv.frameVersion // redraw on every new frame
            val frame = mpv.frame() ?: return@Canvas
            val scale = minOf(size.width / frame.width, size.height / frame.height)
            val w = (frame.width * scale).toInt()
            val h = (frame.height * scale).toInt()
            drawImage(
                frame.asComposeImageBitmap(),
                dstOffset = IntOffset(((size.width - w) / 2).toInt(), ((size.height - h) / 2).toInt()),
                dstSize = IntSize(w, h),
                filterQuality = FilterQuality.Medium
            )
        }

        // Opening: the title's art and what the player is doing; buffering: the spinner. Never
        // under an error (#764).
        PlayerLoadingOverlay(session)
        // Started, but the first picture isn't drawn yet; never for sound alone.
        if (mpv.failure == null && mpv.playbackStarted && !mpv.buffering && mpv.hasVideo && mpv.frame() == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(56.dp), color = FetchPalette.Accent)
        }

        // Paused for a few seconds with the controls gone: what's on, as on TV.
        if (pauseOverlay) PauseOverlay(session, visible = mpv.paused && !controlsVisible && !panelOpen)
        if (session.showInfo) StreamInfoOverlay(session, Modifier.align(Alignment.TopEnd).padding(top = 96.dp, end = 32.dp), footer = { StatsHudToggle(state) })
        session.upNextCard(mpv.position, mpv.duration)?.takeIf { mpv.failure == null }?.let { card ->
            UpNextCard(
                session = session,
                seconds = card.secondsLeft,
                countsDown = card.countsDown,
                status = state.extras.upNextStatus,
                onPlay = state::playNextNow,
                onCancel = state::cancelUpNext,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 150.dp)
            )
        }

        // Skip intro / recap / credits (the TV's wording and timing), stats overlay, live subtitle style and audio extras.
        PlayerExtrasLayer(state, session, controlsShown)

        AnimatedVisibility(controlsShown, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                // Top: back and title.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent)))
                        .padding(horizontal = 32.dp, vertical = 24.dp)
                ) {
                    CircleIconButton(FetchIcons.Back, "Back", onClick = ::leave)
                    Text(session.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                // Bottom: seek bar and buttons.
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
                        .padding(horizontal = 32.dp, vertical = 20.dp)
                ) {
                    val duration = mpv.duration.coerceAtLeast(0.0)
                    val shown = seeking ?: mpv.position.toFloat()
                    // A live stream has no length to seek in: a Live label instead of a bar of length zero (#764).
                    if (canSeek) YouTubeSeekBar(session, duration) {
                    Slider(
                        value = shown.coerceIn(0f, duration.toFloat().coerceAtLeast(0.01f)),
                        onValueChange = {
                            poke()
                            seeking = it
                        },
                        onValueChangeFinished = {
                            seeking?.let { controls.seekTo(it.toDouble()) }
                            seeking = null
                        },
                        valueRange = 0f..duration.toFloat().coerceAtLeast(0.01f),
                        // Mouse only: focused, it would take the arrow keys from the player's seek.
                        modifier = Modifier.focusProperties { canFocus = false },
                        colors = SliderDefaults.colors(
                            thumbColor = FetchPalette.Accent,
                            activeTrackColor = FetchPalette.Accent,
                            inactiveTrackColor = Color.White.copy(alpha = 0.3f)
                        )
                    )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircleIconButton(if (mpv.paused) FetchIcons.Play else FetchIcons.Pause, if (mpv.paused) "Play" else "Pause", onClick = controls::togglePause)
                        if (canSeek) {
                            CircleIconButton(FetchIcons.Replay10, "Back 10 seconds", onClick = { controls.seekBy(-10.0) })
                            CircleIconButton(FetchIcons.Forward10, "Forward 10 seconds", onClick = { controls.seekBy(10.0) })
                        }
                        if (live) {
                            LiveBadge(Modifier.padding(start = 8.dp))
                            if (mpv.position > 0) Text(clock(mpv.position), color = Color.White.copy(alpha = 0.7f), fontSize = 15.sp)
                        } else {
                            Text(
                                "${clock(shown.toDouble())} / ${clock(duration)}",
                                color = Color.White,
                                fontSize = 15.sp,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        CircleIconButton(if (mpv.muted) FetchIcons.VolumeOff else FetchIcons.VolumeUp, "Mute", onClick = mpv::toggleMute)
                        // Past 100 % amplifies, up to mpv's volume-max (in-player audio boost, #764).
                        Slider(
                            value = mpv.volume.toFloat().coerceIn(0f, MaxVolume),
                            onValueChange = { mpv.changeVolume(it.toDouble()) },
                            valueRange = 0f..MaxVolume,
                            modifier = Modifier.width(120.dp).focusProperties { canFocus = false },
                            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.3f))
                        )
                        CircleIconButton(FetchIcons.Fullscreen, "Fullscreen", onClick = ::toggleFullscreen)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        // Scrolls in a narrow window, so the last buttons stay reachable.
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        if (session.nextEpisode != null) {
                            SecondaryButton("Next episode", onClick = state::playNextNow, icon = FetchIcons.ChevronRight)
                        }
                        if (!live) ValueMenu(tr("Speed"), speedLabel(controls.speed), Speeds.map { it to speedLabel(it) }, controls.speed) { controls.changeSpeed(it) }
                        ValueMenu(tr("Picture"), tr(session.fit.label), VideoFit.entries.map { it to tr(it.label) }, session.fit) { state.setFit(it) }
                        YouTubePlayerButtons(session)
                        PlayerPanel.entries.filter { panelAvailable(session, it) }.forEach { panel ->
                            SecondaryButton(panel.label, onClick = {
                                session.panel = if (session.panel == panel) null else panel
                            })
                        }
                        // Built-in player titles only (not a trailer or YouTube), as on TV's More row.
                        if (session.target != null && session.youTube == null) SleepTimerButton(state, session)
                        SecondaryButton("Queue", icon = FetchIcons.List, onClick = {
                            session.panel = null
                            state.extras.queuePanelOpen = !state.extras.queuePanelOpen
                        })
                        // Mark an intro (or a movie's credits) for IntroDB: start, then end (the TV's flag button).
                        session.extras.markerTarget?.let { marker ->
                            val marking = session.extras.markerStartSec != null
                            SecondaryButton(
                                com.fetch.desktop.skip.SkipMarkerRules.markLabel(marker.isMovie, marking),
                                onClick = { state.markSkipSegment(session) },
                                icon = if (marking) FetchIcons.Check else null
                            )
                        }
                        CircleIconButton(FetchIcons.Info, "Stream info (I)", onClick = { session.showInfo = !session.showInfo })
                    }
                }
            }
        }

        YouTubePlayerLayer(state, session, controlsShown)
        session.panel?.let { panel ->
            PlayerSidePanel(state, session, panel, Modifier.align(Alignment.CenterEnd))
        }
        PlayerExtrasPanels(state, session)
        // Content warnings, the Queue panel and "Up next in queue", the movie's recommendation.
        PlayerExtrasLayer(state, session)
        state.stillWatching?.let { prompt ->
            StillWatchingOverlay(prompt.label, onContinue = { state.answerStillWatching(true) }, onStop = { state.answerStillWatching(false) })
        }
        // What went wrong and the ways out (#764): over everything but the side panels' Sources.
        mpv.failure?.takeIf { session.panel == null }?.let { failure ->
            PlayerErrorOverlay(state, session, failure, onClose = ::leave)
        }
        sleepPrompt?.let { seconds ->
            SleepTimerPrompt(
                secondsLeft = seconds,
                onKeepWatching = { state.answerSleepTimer(keepWatching = true) },
                onExtend = { state.answerSleepTimer(keepWatching = true, extend = true) },
                onStop = { state.answerSleepTimer(keepWatching = false) }
            )
        }
    }
}

/** The keys that scrub; letting one go starts the next press from the first step. */
private val ScrubKeys = setOf(Key.DirectionLeft, Key.DirectionRight, Key.J, Key.L)

/** The volume slider's top: mpv's volume-max. */
private val MaxVolume = com.fetch.desktop.player.embedded.EmbeddedMpv.MAX_VOLUME.toFloat()

/** "Live" in place of the time on a live stream, as the TV's live label. */
@Composable
private fun LiveBadge(modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier) {
        Box(Modifier.size(8.dp).background(Color(0xFFE53935), androidx.compose.foundation.shape.CircleShape))
        Text(tr("Live").uppercase(), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

/** The speeds the TV player offers. */
internal val Speeds = listOf(0.25, 0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0)

private fun previousSpeed(current: Double) = Speeds.lastOrNull { it < current - 0.001 } ?: Speeds.first()
private fun nextSpeed(current: Double) = Speeds.firstOrNull { it > current + 0.001 } ?: Speeds.last()
internal fun speedLabel(speed: Double) = if (speed == 1.0) "Normal" else "${"%.2f".format(java.util.Locale.ROOT, speed).trimEnd('0').trimEnd('.')}×"

private fun panelAvailable(session: PlayerSession, panel: PlayerPanel): Boolean = when (panel) {
    PlayerPanel.EPISODES -> session.target?.episodes?.any { it.season != null } == true
    PlayerPanel.SOURCES -> session.target != null
    else -> true
}

/** A pill opening a menu of values, the current one highlighted. */
@Composable
private fun <T> ValueMenu(label: String, current: String, options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        SecondaryButton("$label: $current", onClick = { open = true }, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = FetchPalette.SurfaceRaised) {
            options.forEach { (value, text) ->
                DropdownMenuItem(text = { Text(text, color = if (value == selected) FetchPalette.Accent else Color.White) }, onClick = {
                    open = false
                    onPick(value)
                })
            }
        }
    }
}

internal fun clock(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
