package com.fetch.desktop.ui

import androidx.compose.ui.input.key.Key

/**
 * What a key does in the built-in player (#763). [repeats] says whether holding the key repeats
 * it: seeking, volume and frame steps do; anything that toggles or starts something happens once
 * per press, so holding N doesn't start the next episode over and over.
 */
enum class PlayerKeyAction(val repeats: Boolean) {
    TOGGLE_PAUSE(false),
    PLAY(false),
    PAUSE(false),
    STOP(false),
    NEXT_EPISODE(false),
    CHANNEL_UP(true),
    CHANNEL_DOWN(true),
    SEEK_BACK(true),
    SEEK_FORWARD(true),
    FINE_BACK(true),
    FINE_FORWARD(true),
    MEDIA_REWIND(true),
    MEDIA_FAST_FORWARD(true),
    FRAME_BACK(true),
    FRAME_FORWARD(true),
    SEEK_PERCENT(false),
    SEEK_START(false),
    SEEK_END(false),
    VOLUME_UP(true),
    VOLUME_DOWN(true),
    MUTE(false),
    FULLSCREEN(false),
    INFO(false),
    SUBTITLE_DELAY_DOWN(true),
    SUBTITLE_DELAY_UP(true),
    SPEED_DOWN(false),
    SPEED_UP(false),
    SPEED_RESET(false),
    CYCLE_SUBTITLE(false),
    TOGGLE_SUBTITLES(false),
    CYCLE_AUDIO(false),
    HOLD_FAST(false),
    SCREENSHOT(false),
    HELP(false),
    BACK(false)
}

/** A key's action, with the tenths of the length for 0–9. */
data class PlayerKeyPress(val action: PlayerKeyAction, val tenths: Int = 0)

/** The player's keys (#763): one place for the handler, the `?` sheet and the docs. */
object PlayerKeys {
    /** Fine seek, Shift with ←/→. */
    const val FINE_SEEK_SEC = 1.0

    /** The speed while S is held. */
    const val HOLD_SPEED = 2.0

    private val Digits = listOf(Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)
    private val NumPadDigits = listOf(
        Key.NumPad0, Key.NumPad1, Key.NumPad2, Key.NumPad3, Key.NumPad4, Key.NumPad5, Key.NumPad6, Key.NumPad7, Key.NumPad8, Key.NumPad9
    )

    /**
     * The action for [key], or null when the player leaves it alone. With Ctrl, Alt or Meta held
     * nothing is the player's (Ctrl+M isn't mute); Shift only changes ←/→ into a fine seek, S
     * into a screenshot and `/` into `?`.
     */
    fun map(key: Key, shift: Boolean = false, ctrl: Boolean = false, alt: Boolean = false, meta: Boolean = false): PlayerKeyPress? {
        if (ctrl || alt || meta) return null
        if (shift) {
            return when (key) {
                Key.DirectionLeft -> PlayerKeyPress(PlayerKeyAction.FINE_BACK)
                Key.DirectionRight -> PlayerKeyPress(PlayerKeyAction.FINE_FORWARD)
                Key.Slash -> PlayerKeyPress(PlayerKeyAction.HELP)
                Key.S -> PlayerKeyPress(PlayerKeyAction.SCREENSHOT)
                else -> null
            }
        }
        val digit = Digits.indexOf(key).takeIf { it >= 0 } ?: NumPadDigits.indexOf(key).takeIf { it >= 0 }
        if (digit != null) return PlayerKeyPress(PlayerKeyAction.SEEK_PERCENT, digit)
        val action = when (key) {
            Key.Spacebar, Key.K, Key.MediaPlayPause -> PlayerKeyAction.TOGGLE_PAUSE
            Key.MediaPlay -> PlayerKeyAction.PLAY
            Key.MediaPause -> PlayerKeyAction.PAUSE
            Key.MediaStop -> PlayerKeyAction.STOP
            Key.MediaNext, Key.N -> PlayerKeyAction.NEXT_EPISODE
            Key.MediaFastForward -> PlayerKeyAction.MEDIA_FAST_FORWARD
            Key.MediaRewind -> PlayerKeyAction.MEDIA_REWIND
            Key.DirectionLeft, Key.J -> PlayerKeyAction.SEEK_BACK
            Key.DirectionRight, Key.L -> PlayerKeyAction.SEEK_FORWARD
            Key.Comma -> PlayerKeyAction.FRAME_BACK
            Key.Period -> PlayerKeyAction.FRAME_FORWARD
            Key.PageUp -> PlayerKeyAction.CHANNEL_UP
            Key.PageDown -> PlayerKeyAction.CHANNEL_DOWN
            Key.MoveHome -> PlayerKeyAction.SEEK_START
            Key.MoveEnd -> PlayerKeyAction.SEEK_END
            Key.DirectionUp -> PlayerKeyAction.VOLUME_UP
            Key.DirectionDown -> PlayerKeyAction.VOLUME_DOWN
            Key.M -> PlayerKeyAction.MUTE
            Key.F -> PlayerKeyAction.FULLSCREEN
            Key.I -> PlayerKeyAction.INFO
            Key.Z -> PlayerKeyAction.SUBTITLE_DELAY_DOWN
            Key.X -> PlayerKeyAction.SUBTITLE_DELAY_UP
            Key.LeftBracket -> PlayerKeyAction.SPEED_DOWN
            Key.RightBracket -> PlayerKeyAction.SPEED_UP
            Key.Backspace -> PlayerKeyAction.SPEED_RESET
            Key.C -> PlayerKeyAction.CYCLE_SUBTITLE
            Key.V -> PlayerKeyAction.TOGGLE_SUBTITLES
            Key.A -> PlayerKeyAction.CYCLE_AUDIO
            Key.S -> PlayerKeyAction.HOLD_FAST
            Key.F1 -> PlayerKeyAction.HELP
            Key.Escape -> PlayerKeyAction.BACK
            else -> null
        }
        return action?.let { PlayerKeyPress(it) }
    }

    /** Whether a press runs: always the first, again while held only for [PlayerKeyAction.repeats]. */
    fun accepts(press: PlayerKeyPress, isRepeat: Boolean): Boolean = !isRepeat || press.action.repeats

    /** Where 0–9 seeks: that many tenths of [durationSec]. */
    fun percentTarget(tenths: Int, durationSec: Double): Double = durationSec.coerceAtLeast(0.0) * tenths.coerceIn(0, 9) / 10.0

    /** End: a moment before the end, so the file's own end (Up Next, closing) still comes. */
    fun endTarget(durationSec: Double): Double = (durationSec - 3.0).coerceAtLeast(0.0)

    /**
     * The `?` sheet, in the order it lists them: the keys as printed and what they do. The
     * handler's [map] is the source; this is its description.
     */
    val Help: List<Pair<String, String>> = listOf(
        "Space · K" to "Play / pause",
        "← → · J L" to "Back / forward 10 s (hold to go faster)",
        "Shift + ← →" to "Back / forward 1 s",
        ", ." to "Previous / next frame (paused)",
        "0 – 9" to "Jump to 0 % – 90 %",
        "Home · End" to "Start / end",
        "↑ ↓ · wheel" to "Volume",
        "M" to "Mute",
        "[ ] · Backspace" to "Slower / faster · normal speed",
        "Hold S" to "Play at 2× while held",
        "C · V" to "Next subtitle · subtitles on / off",
        "A" to "Next audio track",
        "Z X" to "Subtitle delay −/+ 0.1 s",
        "N" to "Next episode",
        "Page Up · Page Down" to "Next / previous channel (Live TV)",
        "0 – 9 · Backspace" to "Channel number · last channel (Live TV)",
        "F · double-click" to "Fullscreen",
        "I" to "Stream info",
        "Shift + S" to "Screenshot to Pictures",
        "Click the time" to "Elapsed / remaining",
        "? · F1" to "This list",
        "Tab · Enter" to "To the buttons · press one (Esc goes back to the picture)",
        "Esc" to "Close a panel, leave fullscreen, then the player"
    )
}

/** Which keys are down, to tell a held key's auto-repeat from a new press. */
class HeldKeys {
    private val down = mutableSetOf<Key>()

    /** A key went down; true when it was already down (auto-repeat). */
    fun press(key: Key): Boolean = !down.add(key)

    fun release(key: Key) {
        down.remove(key)
    }

    /** Focus went elsewhere: releases may never come. */
    fun clear() = down.clear()
}

/** The next subtitle after the selected one, then off (null), then the first again (C). */
internal fun <T> nextInCycle(items: List<T>, selected: T?, withOff: Boolean): T? {
    if (items.isEmpty()) return null
    val index = items.indexOf(selected)
    return when {
        index < 0 -> items.first()
        index == items.lastIndex -> if (withOff) null else items.first()
        else -> items[index + 1]
    }
}

/**
 * Where Shift+S saves a screenshot (#763): `~/Pictures/Fetch` (the XDG pictures folder when one
 * is set), named after the title and the time in it.
 */
internal object PlayerScreenshots {
    fun folder(env: Map<String, String> = System.getenv(), home: String = System.getProperty("user.home")): java.io.File {
        val pictures = env["XDG_PICTURES_DIR"]?.takeIf { it.isNotBlank() }?.replace("\$HOME", home) ?: "$home/Pictures"
        return java.io.File(pictures, "Fetch")
    }

    fun fileName(title: String, positionSec: Double): String {
        val safe = title.replace(Regex("""[^\p{L}\p{N} ._-]+"""), " ").trim().replace(Regex("\\s+"), " ").take(80).ifBlank { "Fetch" }
        return "$safe ${clock(positionSec).replace(':', '.')}.png"
    }
}

/** Files dropped on the player (#763): subtitle files are added; anything else is left alone. */
internal object PlayerDrops {
    private val SubtitleExtensions = setOf("srt", "ass", "ssa", "vtt", "sub", "sup", "smi", "lrc")

    /** The local paths among [uris] (`file:` URIs or plain paths) that are subtitle files. */
    fun subtitlePaths(uris: List<String>): List<String> = uris.mapNotNull { raw ->
        val path = if (raw.startsWith("file:")) runCatching { java.io.File(java.net.URI(raw)).path }.getOrNull() else raw
        path?.takeIf { it.substringAfterLast('.', "").lowercase() in SubtitleExtensions }
    }
}
