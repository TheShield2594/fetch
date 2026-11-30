package com.fetch.desktop.playback

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A sleep timer set from the player, as on TV (#764). */
sealed interface SleepTimerSetting {
    /** Pauses and asks "Are you still watching?" once [endsAtMs] (on [SleepTimer]'s clock) has passed. */
    data class Minutes(val minutes: Int, val endsAtMs: Long) : SleepTimerSetting

    /** Lets the current title play to its end, then leaves the player instead of playing the next. */
    data object EndOfTitle : SleepTimerSetting
}

/** One row of the sleep timer menu; "Off" is a null choice, listed first. */
sealed interface SleepTimerChoice {
    data class Minutes(val minutes: Int) : SleepTimerChoice
    data object EndOfTitle : SleepTimerChoice
}

/**
 * The app's sleep timer, the TV's (`core/player/SleepTimer.kt`, which is Android-only) on the
 * desktop. It lives in the app, not the player, so it keeps running when Up Next loads the next
 * episode; it uses a monotonic clock so a clock change can't move it. The player drives it with
 * [tick] once a second: when the time is up it pauses and asks "Are you still watching?", and
 * the player closes when nobody answers within [PROMPT_SECONDS]. A timer that ran out while
 * nothing played is dropped when a player opens ([clearIfExpired]) rather than stopping the new
 * title at once. Compose state, so the button and the prompt follow it.
 */
class SleepTimer(private val clock: () -> Long = { System.nanoTime() / 1_000_000L }) {

    var setting: SleepTimerSetting? by mutableStateOf(null)
        private set

    /** Minutes left (rounded up) on a minutes timer, for the button; kept current by [tick]. */
    var minutesLeft: Int? by mutableStateOf(null)
        private set

    /** Seconds until the player closes, while "Are you still watching?" is up; null otherwise. */
    var promptSecondsLeft: Int? by mutableStateOf(null)
        private set

    private var promptEndsAtMs = 0L

    /** What a [tick] asks the player to do. */
    enum class Tick {
        NOTHING,
        /** The time is up: pause, take down Up Next, and show the prompt. */
        SHOW_PROMPT,
        /** Nobody answered the prompt: close the player. */
        CLOSE
    }

    fun now(): Long = clock()

    /** The menu row the current setting came from, or null when the timer is off. */
    fun currentChoice(): SleepTimerChoice? = when (val current = setting) {
        null -> null
        is SleepTimerSetting.Minutes -> SleepTimerChoice.Minutes(current.minutes)
        SleepTimerSetting.EndOfTitle -> SleepTimerChoice.EndOfTitle
    }

    fun set(choice: SleepTimerChoice?): SleepTimerSetting? {
        setting = when (choice) {
            null -> null
            is SleepTimerChoice.Minutes -> SleepTimerSetting.Minutes(choice.minutes, clock() + choice.minutes * MINUTE_MS)
            SleepTimerChoice.EndOfTitle -> SleepTimerSetting.EndOfTitle
        }
        refreshMinutes()
        return setting
    }

    fun cancel() {
        setting = null
        promptSecondsLeft = null
        minutesLeft = null
    }

    /** Milliseconds left on a minutes timer, never below zero; null for no timer or end of title. */
    fun remainingMs(): Long? = (setting as? SleepTimerSetting.Minutes)?.let { (it.endsAtMs - clock()).coerceAtLeast(0L) }

    fun hasExpired(): Boolean = remainingMs() == 0L

    val stopsAtEndOfTitle: Boolean get() = setting == SleepTimerSetting.EndOfTitle

    /** A player opens: a timer that ran out while nothing played doesn't stop it at once. */
    fun clearIfExpired() {
        if (promptSecondsLeft == null && hasExpired()) cancel()
    }

    /** Once a second while the player is open. */
    fun tick(): Tick {
        val prompt = promptSecondsLeft
        if (prompt != null) {
            val left = promptSecondsLeft(promptEndsAtMs, clock())
            if (left == null) {
                cancel()
                return Tick.CLOSE
            }
            if (left != prompt) promptSecondsLeft = left
            return Tick.NOTHING
        }
        if (hasExpired()) {
            promptEndsAtMs = clock() + PROMPT_SECONDS * 1_000L
            promptSecondsLeft = PROMPT_SECONDS
            minutesLeft = null
            return Tick.SHOW_PROMPT
        }
        refreshMinutes()
        return Tick.NOTHING
    }

    /** "Keep watching": the timer is off and playback carries on. */
    fun keepWatching() = cancel()

    /** "15 more minutes": a fresh timer, and playback carries on. */
    fun extend() {
        promptSecondsLeft = null
        set(SleepTimerChoice.Minutes(EXTEND_MINUTES))
    }

    private fun refreshMinutes() {
        val left = remainingMs()?.let(::minutesLeft)
        if (left != minutesLeft) minutesLeft = left
    }

    companion object {
        const val MINUTE_MS = 60_000L

        /** How long "Are you still watching?" waits for an answer before the player closes. */
        const val PROMPT_SECONDS = 60

        /** Minutes "15 more minutes" adds from the prompt. */
        const val EXTEND_MINUTES = 15

        /** The menu, after "Off": 15, 30, 45, 60, 90 minutes, then the end of the title. */
        val CHOICES: List<SleepTimerChoice> = listOf(
            SleepTimerChoice.Minutes(15),
            SleepTimerChoice.Minutes(30),
            SleepTimerChoice.Minutes(45),
            SleepTimerChoice.Minutes(60),
            SleepTimerChoice.Minutes(90),
            SleepTimerChoice.EndOfTitle
        )

        /** Every row of the menu in order: "Off" (null) first. */
        val MENU: List<SleepTimerChoice?> = listOf<SleepTimerChoice?>(null) + CHOICES

        /** Minutes left, rounded up, so a timer never reads "0 min" while it is still running. */
        fun minutesLeft(remainingMs: Long): Int = ((remainingMs + MINUTE_MS - 1) / MINUTE_MS).toInt()

        /** Seconds left on the prompt, rounded up, from its deadline; null once it has run out. */
        fun promptSecondsLeft(endsAtMs: Long, nowMs: Long): Int? =
            ((endsAtMs - nowMs + 999L) / 1_000L).toInt().takeIf { it > 0 }

        /** The sleep timer button: its name while off, else what it's set to (the TV's wording). */
        fun buttonLabel(setting: SleepTimerSetting?, minutesLeft: Int?, isMovie: Boolean): String = when (setting) {
            null -> "Sleep timer"
            is SleepTimerSetting.Minutes -> "Sleep timer: ${minutesLeft ?: setting.minutes} min left"
            SleepTimerSetting.EndOfTitle -> if (isMovie) "Sleep timer: end of this movie" else "Sleep timer: end of this episode"
        }

        /** A menu row's text (the TV's wording). */
        fun choiceLabel(choice: SleepTimerChoice?, isMovie: Boolean): String = when (choice) {
            null -> "Off"
            is SleepTimerChoice.Minutes -> if (choice.minutes == 1) "1 minute" else "${choice.minutes} minutes"
            SleepTimerChoice.EndOfTitle -> if (isMovie) "End of this movie" else "End of this episode"
        }
    }
}
