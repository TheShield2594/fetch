package com.fetch.desktop.player.mpris

import androidx.compose.runtime.snapshotFlow
import com.fetch.desktop.PlayerSession
import com.fetch.tv.data.history.PlaybackTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Locale
import javax.swing.SwingUtilities

/**
 * The built-in player's entry in the desktop's "now playing" (#762), from [session]'s state as
 * it changes, until [close]. Media keys act as the player's own buttons do, on the UI thread.
 */
class BuiltInMpris(
    private val session: PlayerSession,
    scope: CoroutineScope,
    /** True while the movie's recommendation trailer plays in this player: it isn't the target's. */
    private val trailerPlaying: () -> Boolean,
    /** Next: the Up Next card's "Play now". */
    private val onNext: () -> Unit,
    /** Stop: closes the player, as Back does. */
    private val onStop: () -> Unit
) {
    private val handle = Mpris.open(object : MprisControls {
        private val mpv get() = session.mpv
        override fun positionSec(): Double = mpv.position
        override fun playPause() = ui { session.controls.togglePause() }
        override fun play() = ui { mpv.pause(false) }
        override fun pause() = ui { mpv.pause(true) }
        override fun stop() = ui(onStop)
        override fun seekBy(seconds: Double) = ui { session.controls.seekBy(seconds) }
        override fun seekTo(seconds: Double) = ui { session.controls.seekTo(seconds) }
        override fun next() = ui(onNext)
        override fun setVolume(value: Double) = ui { mpv.changeVolume(value * 100) }
    })

    // Position is left out, so this runs on a change worth sending, not on every frame.
    private val job = scope.launch {
        snapshotFlow { snapshot() }.collect { handle.update(it) }
    }

    private fun snapshot(): NowPlaying {
        val mpv = session.mpv
        val target = session.target.takeUnless { trailerPlaying() }
        return MprisModel.nowPlaying(
            trackKey = "${target?.videoId ?: session.title}#${session.loads}",
            target = target,
            label = session.title,
            durationSec = mpv.duration,
            paused = mpv.paused,
            buffering = mpv.buffering,
            rate = mpv.speed,
            volume = if (mpv.muted) 0.0 else mpv.volume / 100,
            canGoNext = session.nextEpisode != null && !trailerPlaying()
        )
    }

    fun close() {
        job.cancel()
        handle.close()
    }

    private fun ui(block: () -> Unit) = SwingUtilities.invokeLater(block)
}

/**
 * mpv's window's entry in the desktop's "now playing" (#762), driven over its JSON IPC socket
 * ([com.fetch.desktop.player.MpvProgress.followToEnd]'s `onCommands`, `onPause` and `onTimes`).
 */
class ExternalMpris(private val target: PlaybackTarget?, private val label: String) {
    @Volatile private var send: ((List<String>) -> Unit)? = null
    @Volatile private var position = 0.0
    @Volatile private var duration = 0.0
    @Volatile private var paused = false
    @Volatile private var volume: Double? = null
    @Volatile private var rate = 1.0
    private val trackKey = "${target?.videoId ?: label}#${System.nanoTime()}"

    private val handle = Mpris.open(object : MprisControls {
        override fun positionSec(): Double = position
        override fun playPause() = command("""["cycle","pause"]""")
        override fun play() = command("""["set_property","pause",false]""")
        override fun pause() = command("""["set_property","pause",true]""")
        // Closes mpv's window; the follow saves the position as it ends.
        override fun stop() = command("""["quit"]""")
        override fun seekBy(seconds: Double) = command("""["seek",${number(seconds)},"relative"]""")
        override fun seekTo(seconds: Double) = command("""["seek",${number(seconds)},"absolute"]""")
        override fun setVolume(value: Double) = command("""["set_property","volume",${number(value * 100)}]""")
    })

    /** mpv answered on its socket: the entry shows, and its controls reach mpv. */
    fun connected(send: (List<String>) -> Unit) {
        this.send = send
        publish()
    }

    fun times(positionSec: Double, durationSec: Double) {
        position = positionSec
        if (durationSec != duration) {
            duration = durationSec
            publish()
        }
    }

    fun paused(value: Boolean) {
        paused = value
        publish()
    }

    /** mpv's `volume` (percent; MPRIS reads 50 as 0.5) or `speed` changed. */
    fun level(property: String, value: Double) {
        when (property) {
            "volume" -> volume = value / 100.0
            "speed" -> rate = value
            else -> return
        }
        publish()
    }

    fun close() = handle.close()

    private fun publish() {
        if (send == null) return
        handle.update(MprisModel.nowPlaying(trackKey, target, label, duration, paused, rate = rate, volume = volume))
    }

    private fun command(json: String) {
        send?.invoke(listOf("{\"command\":$json}"))
    }

    private fun number(value: Double): String = String.format(Locale.ROOT, "%.3f", value)
}
