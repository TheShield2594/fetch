package com.fetch.desktop.ui

import androidx.compose.ui.semantics.Role
import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.ui.draganddrop.dragData
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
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
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage

/** The window, so the player can go fullscreen. */
val LocalWindowState = staticCompositionLocalOf<WindowState?> { null }

/** The AWT window itself, for keeping it on top (#763). */
val LocalAwtWindow = staticCompositionLocalOf<java.awt.Window?> { null }

/**
 * The mini player (#763): the window shrinks to a corner of the screen and stays above other
 * windows; leaving puts its size, place and placement back.
 */
class PlayerMiniWindow(private val window: WindowState?, private val awt: java.awt.Window?) {
    private var before: Triple<WindowPlacement, androidx.compose.ui.unit.DpSize, androidx.compose.ui.window.WindowPosition>? = null

    var active by mutableStateOf(false)
        private set

    fun enter() {
        val w = window ?: return
        if (active) return
        before = Triple(w.placement, w.size, w.position)
        w.placement = WindowPlacement.Floating
        w.size = MiniSize
        // The bottom-right corner of the screen the window is on, inside its usable area.
        val bounds = awt?.graphicsConfiguration?.let { config ->
            val insets = Toolkit.getDefaultToolkit().getScreenInsets(config)
            val b = config.bounds
            java.awt.Rectangle(b.x + insets.left, b.y + insets.top, b.width - insets.left - insets.right, b.height - insets.top - insets.bottom)
        }
        if (bounds != null) {
            val scale = awt.graphicsConfiguration.defaultTransform.scaleX.takeIf { it > 0 } ?: 1.0
            val x = bounds.x / scale + bounds.width / scale - MiniSize.width.value - 24
            val y = bounds.y / scale + bounds.height / scale - MiniSize.height.value - 24
            w.position = androidx.compose.ui.window.WindowPosition(x.toInt().dp, y.toInt().dp)
        }
        awt?.isAlwaysOnTop = true
        active = true
    }

    fun exit() {
        val w = window ?: return
        if (!active) return
        awt?.isAlwaysOnTop = false
        before?.let { (placement, size, position) ->
            w.size = size
            w.position = position
            w.placement = placement
        }
        before = null
        active = false
    }

    fun toggle() = if (active) exit() else enter()

    companion object {
        val MiniSize = androidx.compose.ui.unit.DpSize(480.dp, 300.dp)
    }
}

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
    if (java.awt.GraphicsEnvironment.isHeadless()) PointerIcon.Default
    else PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "hidden"))
}

/**
 * The built-in player, with Fetch's own controls over the picture as on the TV app: title and
 * back at the top, a seek bar, play/pause, ±10 s, audio and subtitle tracks, volume and
 * fullscreen at the bottom, and a Skip button for intros and credits.
 *
 * Keys ([PlayerKeys], listed by `?` in the player and in docs/desktop.md, #763): Space or K
 * play/pause, ←/→ (J/L) 10 s, Shift+←/→ 1 s, `,`/`.` a frame, 0–9 a tenth of the length,
 * Home/End, ↑/↓ volume, M mute, [ ] speed, hold S for 2×, C/V subtitles, A audio, F fullscreen,
 * Tab the buttons (they stay while one has focus), Esc closes a panel, goes back from the buttons
 * to the picture, leaves fullscreen, then the player. With Ctrl, Alt or Meta held a key is
 * left alone, and holding a key repeats only seeks, volume and frame steps. Media keys, where the
 * system passes them to the window: play/pause, play, pause, stop (leaves), next episode,
 * fast-forward/rewind 10 s. Mouse: click play/pause (or closes an open panel), double-click
 * fullscreen, wheel volume; the seek bar shows the time under the pointer and seeks while dragged.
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
    // Keys show a note over the picture rather than the whole control bar (#763).
    val toast = remember { PlayerToast() }
    val dropTarget = remember(mpv) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val files = (event.dragData() as? DragData.FilesList)?.readFiles().orEmpty()
                val subtitles = PlayerDrops.subtitlePaths(files)
                subtitles.forEach { path -> mpv.addSubtitle(path, java.io.File(path).nameWithoutExtension, null) }
                toast.show(
                    when {
                        subtitles.isEmpty() -> tr("Only subtitle files can be dropped here")
                        subtitles.size == 1 -> tr("Subtitles: %1\$s", java.io.File(subtitles.first()).name)
                        else -> tr("%1\$d subtitle files added", subtitles.size)
                    }
                )
                return subtitles.isNotEmpty()
            }
        }
    }
    // When the last live seek went to mpv while the seek bar is dragged (#763).
    var lastScrubSeekMs by remember { mutableStateOf(0L) }
    val focus = remember { PlayerFocus() }
    val focusManager = LocalFocusManager.current
    var helpOpen by remember { mutableStateOf(false) }
    val held = remember { HeldKeys() }
    // The speed to go back to when S is let go; null while S isn't held.
    var heldSpeed by remember { mutableStateOf<Double?>(null) }
    // The pointer is on the control bar: the controls stay (#763).
    var overControls by remember { mutableStateOf(false) }
    // A regular file's chapters, for marks on the seek bar and the hover time (#763). YouTube's
    // come from its own extras.
    var fileChapters by remember(mpv) { mutableStateOf(emptyList<com.fetch.tv.data.youtube.YouTubeChapter>()) }
    LaunchedEffect(mpv, mpv.fileOpened, mpv.duration > 0) {
        fileChapters = if (mpv.fileOpened && session.youTube == null) {
            com.fetch.desktop.youtube.YouTubeChapters.fromMpv(mpv.property("chapter-list"))
        } else emptyList()
    }
    val poke = {
        lastActivity = System.currentTimeMillis()
        controlsVisible = true
    }
    val fullscreen = remember(window) { PlayerFullscreen(window) }
    val awtWindow = LocalAwtWindow.current
    val mini = remember(window, awtWindow) { PlayerMiniWindow(window, awtWindow) }
    fun toggleFullscreen() {
        if (mini.active) mini.exit()
        fullscreen.toggle()
    }
    fun toggleMini() {
        if (fullscreen.active) fullscreen.exit()
        mini.toggle()
    }
    // Elapsed or remaining, by a click on the time (#763).
    var showRemaining by remember { mutableStateOf(false) }
    fun leave() = state.closePlayer()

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
    val sleepPrompt = state.sleepTimer.promptSecondsLeft
    val live = com.fetch.desktop.playback.LivePlayback.isLive(mpv.duration, mpv.playbackStarted, session.target?.contentType) ||
        session.channel != null
    val channelEntry = remember(session) { ChannelEntry() }
    val canSeek = com.fetch.desktop.playback.LivePlayback.canSeek(live, mpv.seekable, mpv.duration)
    // "Start in fullscreen", as mpv's own window does with --fs (#761).
    LaunchedEffect(fullscreen) { if (state.settings.player.fullscreen) fullscreen.enter() }
    // However the player closes (Esc, the end of the file, "still watching?", a trailer or video
    // ending), the window goes back to what it was, maximized included (#760).
    DisposableEffect(fullscreen) { onDispose { fullscreen.exit() } }
    // The mini player is the player's: closing it gives the window back (#763).
    DisposableEffect(mini) { onDispose { mini.exit() } }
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
    LaunchedEffect(lastActivity, mpv.paused, pauseOverlay, panelOpen, overControls, focus.byKeyboard) {
        // The pointer resting on the control bar keeps it (#763), and so does the keyboard on a button.
        if (overControls || focus.byKeyboard) return@LaunchedEffect
        if (!mpv.paused) {
            delay(3_000)
            controlsVisible = false
        } else if (pauseOverlay && !panelOpen) {
            delay(PAUSE_OVERLAY_AFTER_MS)
            controlsVisible = false
        }
    }
    val controlsShown = controlsVisible || (mpv.paused && !pauseOverlay)
    val anyPanel = panelOpen || state.extras.queuePanelOpen || session.extras.stylePanelOpen || session.extras.lineSyncAtMs != null
    PlayerFocusEffects(
        focus,
        panelOpen = anyPanel,
        prompt = sleepPrompt != null || state.stillWatching != null || (mpv.failure != null && !session.tuning)
    )
    // Tab with the controls hidden: they come back first, then it moves to one of them.
    var tabInto by remember { mutableStateOf<FocusDirection?>(null) }
    LaunchedEffect(tabInto) {
        val direction = tabInto ?: return@LaunchedEffect
        withFrameNanos {}
        focus.move(focusManager, direction)
        tabInto = null
    }
    /** Closes the open side panel, whichever it is; false when none is. */
    fun closePanel(): Boolean {
        when {
            closeExtraPanels(session) -> Unit
            state.extras.queuePanelOpen -> state.extras.queuePanelOpen = false
            session.panel != null -> session.panel = null
            session.youTube?.panel != null -> session.youTube?.panel = null
            else -> return false
        }
        return true
    }

    CompositionLocalProvider(LocalPlayerFocus provides focus) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onFocusChanged {
                focus.inPlayer = it.hasFocus
                focus.onControl = it.hasFocus && !it.isFocused
            }
            .onPreviewKeyEvent { event ->
                if (event.key != Key.Tab || !event.isPlainKeyDown()) return@onPreviewKeyEvent false
                val direction = if (event.isShiftPressed) FocusDirection.Previous else FocusDirection.Next
                val hidden = !controlsShown
                poke()
                if (hidden) tabInto = direction else focus.move(focusManager, direction)
                true
            }
            .focusRequester(focus.picture)
            .focusable()
            .onPointerEvent(PointerEventType.Move) { poke() }
            .pointerHoverIcon(if (controlsVisible) PointerIcon.Default else HiddenCursor)
            .onFocusChanged { if (!it.hasFocus) held.clear() }
            // Subtitle files dropped on the player are added and shown (#763).
            .dragAndDropTarget(
                shouldStartDragAndDrop = { it.dragData() is DragData.FilesList },
                target = dropTarget
            )
            .playerKeys { event ->
                val press = PlayerKeys.map(event.key, event.isShiftPressed, event.isCtrlPressed, event.isAltPressed, event.isMetaPressed)
                if (event.type == KeyEventType.KeyUp) {
                    held.release(event.key)
                    if (event.key in ScrubKeys) scrub.release()
                    // Hold S: back to the speed before it (#763).
                    if (event.key == Key.S) heldSpeed?.let { speed ->
                        controls.changeSpeed(speed)
                        heldSpeed = null
                        toast.show(tr("Speed %1\$s", tr(speedLabel(speed))))
                    }
                    return@playerKeys false
                }
                if (event.type != KeyEventType.KeyDown) return@playerKeys false
                val isRepeat = held.press(event.key)
                // "Are you still watching?" from the sleep timer takes the keys while it's up.
                if (sleepPrompt != null) {
                    if (isRepeat) return@playerKeys true
                    when (event.key) {
                        Key.Enter, Key.NumPadEnter, Key.Spacebar -> state.answerSleepTimer(keepWatching = true)
                        Key.Escape -> state.answerSleepTimer(keepWatching = false)
                        else -> return@playerKeys false
                    }
                    return@playerKeys true
                }
                // With a panel open the arrows are for it (#1752). A field in it has had its turn with them.
                val direction = arrowDirections[event.key].takeIf { anyPanel && event.isPlainKeyDown() && !event.isShiftPressed }
                if (direction != null) {
                    if (focus.inPanel) focusManager.moveFocus(direction) else focus.panel.tryFocus()
                    return@playerKeys true
                }
                press ?: return@playerKeys false
                // Letters go into a panel's text field, not to the player.
                if (focus.typing && press.action != PlayerKeyAction.BACK) return@playerKeys false
                // A held key repeats only what's meant to repeat; the rest is still the player's.
                if (!PlayerKeys.accepts(press, isRepeat)) return@playerKeys true
                if (helpOpen && press.action != PlayerKeyAction.HELP && press.action != PlayerKeyAction.BACK) helpOpen = false
                fun seekNote(delta: Double) {
                    val to = (mpv.position + delta).coerceIn(0.0, mpv.duration.coerceAtLeast(0.0))
                    toast.show("${if (delta < 0) "−" else "+"}${formatSeconds(kotlin.math.abs(delta))} · ${clock(to)}")
                }
                fun seekBy(delta: Double) {
                    controls.seekBy(delta)
                    seekNote(delta)
                }
                fun seekTo(to: Double, label: String? = null) {
                    controls.seekTo(to)
                    toast.show(listOfNotNull(label, clock(to)).joinToString(" · "))
                }
                fun volumeBy(delta: Int) {
                    val to = (mpv.volume + delta).coerceIn(0.0, MaxVolume.toDouble())
                    mpv.changeVolume(to)
                    toast.show(tr("Volume %1\$s%%", to.toInt()))
                }
                fun speed(to: Double) {
                    controls.changeSpeed(to)
                    toast.show(tr("Speed %1\$s", tr(speedLabel(to))))
                }
                when (press.action) {
                    PlayerKeyAction.TOGGLE_PAUSE -> controls.togglePause()
                    PlayerKeyAction.PLAY -> if (mpv.paused) controls.togglePause()
                    PlayerKeyAction.PAUSE -> if (!mpv.paused) controls.togglePause()
                    PlayerKeyAction.STOP -> leave()
                    PlayerKeyAction.NEXT_EPISODE -> if (session.nextEpisode != null) state.playNextNow() else return@playerKeys false
                    PlayerKeyAction.CHANNEL_UP, PlayerKeyAction.CHANNEL_DOWN -> {
                        if (session.channel == null) return@playerKeys false
                        state.stepChannel(if (press.action == PlayerKeyAction.CHANNEL_UP) 1 else -1)
                    }
                    PlayerKeyAction.MEDIA_FAST_FORWARD -> if (canSeek) seekBy(10.0)
                    PlayerKeyAction.MEDIA_REWIND -> if (canSeek) seekBy(-10.0)
                    PlayerKeyAction.SEEK_BACK -> if (canSeek) seekBy(scrub.press(false, System.currentTimeMillis()))
                    PlayerKeyAction.SEEK_FORWARD -> if (canSeek) seekBy(scrub.press(true, System.currentTimeMillis()))
                    PlayerKeyAction.FINE_BACK -> if (canSeek) seekBy(-PlayerKeys.FINE_SEEK_SEC)
                    PlayerKeyAction.FINE_FORWARD -> if (canSeek) seekBy(PlayerKeys.FINE_SEEK_SEC)
                    // mpv's frame steps pause first, as its own , and . do.
                    PlayerKeyAction.FRAME_BACK -> if (canSeek) {
                        mpv.runCommand("frame-back-step")
                        toast.show(tr("Previous frame"))
                    }
                    PlayerKeyAction.FRAME_FORWARD -> {
                        mpv.runCommand("frame-step")
                        toast.show(tr("Next frame"))
                    }
                    PlayerKeyAction.SEEK_PERCENT -> if (session.channel != null) channelEntry.digit(press.tenths) else if (canSeek) seekTo(PlayerKeys.percentTarget(press.tenths, mpv.duration), "${press.tenths * 10}%")
                    PlayerKeyAction.SEEK_START -> if (canSeek) seekTo(0.0, tr("Start"))
                    PlayerKeyAction.SEEK_END -> if (canSeek) seekTo(PlayerKeys.endTarget(mpv.duration), tr("End"))
                    PlayerKeyAction.VOLUME_UP -> volumeBy(5)
                    PlayerKeyAction.VOLUME_DOWN -> volumeBy(-5)
                    PlayerKeyAction.MUTE -> {
                        toast.show(if (mpv.muted) tr("Sound on") else tr("Muted"))
                        mpv.toggleMute()
                    }
                    PlayerKeyAction.FULLSCREEN -> toggleFullscreen()
                    PlayerKeyAction.INFO -> session.showInfo = !session.showInfo
                    PlayerKeyAction.SUBTITLE_DELAY_DOWN, PlayerKeyAction.SUBTITLE_DELAY_UP -> {
                        val to = mpv.subtitleDelay + if (press.action == PlayerKeyAction.SUBTITLE_DELAY_UP) 0.1 else -0.1
                        mpv.changeSubtitleDelay(to)
                        toast.show(tr("Subtitle delay %1\$s s", "%+.1f".format(java.util.Locale.ROOT, to)))
                    }
                    PlayerKeyAction.SPEED_DOWN -> if (!live) speed(previousSpeed(controls.speed))
                    PlayerKeyAction.SPEED_UP -> if (!live) speed(nextSpeed(controls.speed))
                    PlayerKeyAction.SPEED_RESET -> if (session.channel != null) state.lastChannel() else speed(1.0)
                    PlayerKeyAction.HOLD_FAST -> if (!live && heldSpeed == null) {
                        heldSpeed = controls.speed
                        controls.changeSpeed(PlayerKeys.HOLD_SPEED)
                        toast.show(tr("%1\$s while S is held", speedLabel(PlayerKeys.HOLD_SPEED)))
                    }
                    PlayerKeyAction.CYCLE_SUBTITLE -> {
                        val subs = mpv.tracks.filter { it.type == "sub" }
                        if (subs.isEmpty()) toast.show(tr("No subtitles")) else {
                            val next = nextInCycle(subs, subs.firstOrNull { it.selected }, withOff = true)
                            if (next == null) state.trackMemory.subtitlesOff(session) else state.trackMemory.pickSubtitle(session, next, session.extras.syncedFiles)
                            toast.show(tr("Subtitles: %1\$s", next?.label ?: tr("Off")))
                        }
                    }
                    PlayerKeyAction.TOGGLE_SUBTITLES -> {
                        val visible = mpv.property("sub-visibility") != "no"
                        mpv.setProperty("sub-visibility", if (visible) "no" else "yes")
                        toast.show(if (visible) tr("Subtitles hidden") else tr("Subtitles shown"))
                    }
                    PlayerKeyAction.CYCLE_AUDIO -> {
                        val audio = mpv.tracks.filter { it.type == "audio" }
                        if (audio.size < 2) toast.show(tr("No other audio track")) else {
                            val next = nextInCycle(audio, audio.firstOrNull { it.selected }, withOff = false) ?: audio.first()
                            state.trackMemory.pickAudio(session, next)
                            toast.show(tr("Audio: %1\$s", next.label))
                        }
                    }
                    PlayerKeyAction.SCREENSHOT -> {
                        val folder = PlayerScreenshots.folder()
                        val file = java.io.File(folder, PlayerScreenshots.fileName(session.title, mpv.position))
                        if (folder.isDirectory || folder.mkdirs()) {
                            mpv.runCommand("screenshot-to-file", file.absolutePath, "video")
                            toast.show(tr("Screenshot saved to %1\$s", file.parentFile.absolutePath.replace(System.getProperty("user.home"), "~")))
                        } else {
                            toast.show(tr("Couldn't save the screenshot"))
                        }
                    }
                    PlayerKeyAction.HELP -> helpOpen = !helpOpen
                    PlayerKeyAction.BACK -> when {
                        helpOpen -> helpOpen = false
                        closePanel() -> Unit
                        // From a button back to the picture, and the controls can hide again.
                        focus.byKeyboard && mpv.failure == null && state.stillWatching == null -> focus.picture.requestFocus()
                        window?.placement == WindowPlacement.Fullscreen -> toggleFullscreen()
                        mini.active -> mini.exit()
                        else -> leave()
                    }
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
                // The player has the keys already; this would only be a stop on Tab's way with nothing to show.
                .focusProperties { canFocus = false }
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onDoubleClick = {
                        poke()
                        toggleFullscreen()
                    },
                    onClick = {
                        poke()
                        // With a side panel open, a click on the picture closes it rather than
                        // pausing (#763).
                        when {
                            helpOpen -> helpOpen = false
                            closePanel() -> Unit
                            else -> controls.togglePause()
                        }
                    }
                )
                .onPointerEvent(PointerEventType.Scroll) { event ->
                    val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: return@onPointerEvent
                    if (dy == 0f) return@onPointerEvent
                    // Wheel up is a negative delta: louder. A note rather than the controls (#763).
                    val to = (mpv.volume + if (dy < 0f) 5 else -5).coerceIn(0.0, MaxVolume.toDouble())
                    mpv.changeVolume(to)
                    toast.show(tr("Volume %1\$s%%", to.toInt()))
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
        LiveChannelLayer(state, session, channelEntry, controlsShown)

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
                // Resting the pointer here keeps the controls up (#763).
                DisposableEffect(Unit) { onDispose { overControls = false } }
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .onPointerEvent(PointerEventType.Enter) { overControls = true }
                        .onPointerEvent(PointerEventType.Exit) { overControls = false }
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
                        .padding(horizontal = 32.dp, vertical = 20.dp)
                ) {
                    val duration = mpv.duration.coerceAtLeast(0.0)
                    val shown = seeking ?: mpv.position.toFloat()
                    // A live stream has no length to seek in: a Live label instead of a bar of length zero (#764).
                    if (canSeek) YouTubeSeekBar(session, duration, fileChapters) {
                    Slider(
                        value = shown.coerceIn(0f, duration.toFloat().coerceAtLeast(0.01f)),
                        onValueChange = {
                            poke()
                            seeking = it
                            // The picture follows while dragging: a keyframe seek every so often,
                            // then the exact one on release (#763).
                            val now = System.currentTimeMillis()
                            if (now - lastScrubSeekMs >= ScrubSeekEveryMs) {
                                lastScrubSeekMs = now
                                mpv.runCommand("seek", "%.3f".format(java.util.Locale.ROOT, it.toDouble()), "absolute+keyframes")
                            }
                        },
                        onValueChangeFinished = {
                            seeking?.let { controls.seekTo(it.toDouble()) }
                            seeking = null
                            lastScrubSeekMs = 0L
                        },
                        valueRange = 0f..duration.toFloat().coerceAtLeast(0.01f),
                        // Mouse only: focused, it would take the arrow keys from the player's seek.
                        modifier = Modifier.named(tr("Playback position")).focusProperties { canFocus = false },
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
                            val timeInteraction = remember { MutableInteractionSource() }
                            Text(
                                if (showRemaining) "−${clock(duration - shown)} / ${clock(duration)}" else "${clock(shown.toDouble())} / ${clock(duration)}",
                                color = Color.White,
                                fontSize = 15.sp,
                                modifier = Modifier.padding(start = 8.dp)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .fetchFocusRing(timeInteraction, RoundedCornerShape(6.dp))
                                    .clickable(interactionSource = timeInteraction, indication = null, role = Role.Button) { showRemaining = !showRemaining }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                            // Resumed: back to the start, for the first minute after (#763).
                            val resumedFrom = session.resumedFromSec
                            if (canSeek && resumedFrom != null && mpv.position < resumedFrom + 60) {
                                SecondaryButton("Start over", icon = FetchIcons.Replay10, onClick = {
                                    controls.seekTo(0.0)
                                    session.resumedFromSec = null
                                })
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        CircleIconButton(if (mpv.muted) FetchIcons.VolumeOff else FetchIcons.VolumeUp, "Mute", onClick = mpv::toggleMute)
                        // Past 100 % amplifies, up to mpv's volume-max (in-player audio boost, #764).
                        Slider(
                            value = mpv.volume.toFloat().coerceIn(0f, MaxVolume),
                            onValueChange = { mpv.changeVolume(it.toDouble()) },
                            valueRange = 0f..MaxVolume,
                            modifier = Modifier.named(tr("Volume")).width(120.dp).focusProperties { canFocus = false },
                            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.3f))
                        )
                        if (awtWindow != null) {
                            SecondaryButton(if (mini.active) "Full size" else "Mini player", onClick = ::toggleMini)
                        }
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
                        PlayerPanel.entries.filter { panelAvailable(state, session, it) }.forEach { panel ->
                            SecondaryButton(panel.label, modifier = Modifier.playerPanelButton(), onClick = {
                                session.panel = if (session.panel == panel) null else panel
                            })
                        }
                        // Built-in player titles only (not a trailer or YouTube), as on TV's More row.
                        if (session.target != null && session.youTube == null) SleepTimerButton(state, session)
                        SecondaryButton("Queue", modifier = Modifier.playerPanelButton(), icon = FetchIcons.List, onClick = {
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

        // What a key just did (#763).
        PlayerToastView(toast, Modifier.align(Alignment.TopCenter).padding(top = 96.dp))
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
        // The sleep timer's question comes first; help opens over it.
        mpv.failure?.takeIf { session.panel == null && !session.tuning && sleepPrompt == null }?.let { failure ->
            PlayerErrorOverlay(state, session, failure, onClose = ::leave)
        }
        if (helpOpen) ShortcutHelpOverlay(onClose = { helpOpen = false })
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
}

/** How often dragging the seek bar moves the picture (#763). */
private const val ScrubSeekEveryMs = 120L

/** A seek's size for its note: "10 s", "1 s", "1:30". */
internal fun formatSeconds(seconds: Double): String =
    if (seconds >= 60) clock(seconds) else "${"%.0f".format(java.util.Locale.ROOT, seconds)} s"

/** The keys that scrub; letting one go starts the next press from the first step. */
private val ScrubKeys = setOf(Key.DirectionLeft, Key.DirectionRight, Key.J, Key.L)

/** The volume slider's top: mpv's volume-max. */
private val MaxVolume = com.fetch.desktop.player.embedded.EmbeddedMpv.MAX_VOLUME.toFloat()

/** "Live" in place of the time on a live stream, as the TV's live label. */
@Composable
private fun LiveBadge(modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier) {
        Box(Modifier.size(8.dp).background(FetchPalette.Live, androidx.compose.foundation.shape.CircleShape))
        Text(tr("Live").uppercase(), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

/** The speeds the TV player offers. */
internal val Speeds = listOf(0.25, 0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0)

private fun previousSpeed(current: Double) = Speeds.lastOrNull { it < current - 0.001 } ?: Speeds.first()
private fun nextSpeed(current: Double) = Speeds.firstOrNull { it > current + 0.001 } ?: Speeds.last()
internal fun speedLabel(speed: Double) = if (speed == 1.0) "Normal" else "${"%.2f".format(java.util.Locale.ROOT, speed).trimEnd('0').trimEnd('.')}×"

internal fun panelAvailable(state: AppState, session: PlayerSession, panel: PlayerPanel): Boolean = when (panel) {
    PlayerPanel.EPISODES -> session.target?.episodes?.any { it.season != null } == true
    PlayerPanel.SOURCES -> session.target != null
    PlayerPanel.CHANNELS -> session.channel != null && (state.liveTv.lineup?.channels?.size ?: 0) > 1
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
                FetchMenuItem(selected = value == selected, text = { Text(text, color = if (value == selected) FetchPalette.AccentText else Color.White) }, onClick = {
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
