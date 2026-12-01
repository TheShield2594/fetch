@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player

/**
 * Where the MediaSession's transport commands go instead of the raw player (#768), so a command
 * from the Assistant, Google Home, a phone remote or HDMI-CEC takes the remote's path: the app's
 * pause flag, scrobbles, progress sync after a seek and the screen-time modal all see it.
 */
internal class MediaSessionRoutes(
    val play: () -> Unit,
    val pause: () -> Unit,
    /** An absolute seek, as the seek bar commits one. */
    val seekTo: (positionMs: Long) -> Unit,
    /** One seek-back or seek-forward step, as the remote's buttons take it. */
    val seekStep: (forward: Boolean) -> Unit,
    /** The user's seek steps, so a controller that shows them labels its buttons right. */
    val seekBackIncrementMs: () -> Long,
    val seekForwardIncrementMs: () -> Long,
    /** True when "next" has somewhere to go (an aired next episode). */
    val hasNext: () -> Boolean,
    val next: () -> Unit,
    /** "Previous" with nothing before it: back to the start of this title. */
    val previous: () -> Unit,
    /** A session "stop" (Google Home's stop button): never a dead screen. */
    val stop: () -> Unit,
)

/**
 * Wraps a [Player] so that [getBufferedPercentage] never throws when
 * Media3 [MediaSession] internals call [androidx.media3.common.util.Util.percentInt].
 *
 * Play and pause from the session (Assistant, Google Home, a phone remote) go to [onPlay] and
 * [onPause] when given, so they take the same path as the remote's keys. Calling the raw player
 * left the app's pause flag unset, and the next seek or rebuffer resumed playback (#705).
 *
 * With [routes], every transport command goes through them instead (#768): seeks use the user's
 * steps and schedule the progress sync, next and previous are advertised (next episode, restart)
 * and a stop pauses instead of leaving the player idle on a dead screen.
 */
internal class SafeMediaSessionPlayer(
    player: Player,
    private val onPlay: (() -> Unit)? = null,
    private val onPause: (() -> Unit)? = null,
    private val routes: MediaSessionRoutes? = null,
) : ForwardingPlayer(player) {

    /** The session's listeners, each with the wrapper the wrapped player calls instead. */
    private val listeners = LinkedHashMap<Player.Listener, Player.Listener>()

    override fun getBufferedPercentage(): Int {
        return try {
            super.getBufferedPercentage().coerceIn(0, 100)
        } catch (_: IllegalArgumentException) {
            // Util.percentInt overflow — live stream with huge bufferedPosition
            100
        }
    }

    override fun addListener(listener: Player.Listener) {
        if (routes == null) {
            super.addListener(listener)
            return
        }
        if (listener in listeners) return
        // The wrapped player reports its own commands (mpv's when it becomes seekable, say),
        // which leave out next; the session must hear the routed set instead (#768).
        val wrapper = CommandsRewritingListener(listener) { native -> sessionCommands(native, routes) }
        listeners[listener] = wrapper
        super.addListener(wrapper)
    }

    override fun removeListener(listener: Player.Listener) {
        val wrapper = listeners.remove(listener)
        super.removeListener(wrapper ?: listener)
    }

    override fun play() {
        val route = routes?.play ?: onPlay
        if (route != null) route() else super.play()
    }

    override fun pause() {
        val route = routes?.pause ?: onPause
        if (route != null) route() else super.pause()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) play() else pause()
    }

    override fun seekTo(positionMs: Long) {
        val r = routes ?: return super.seekTo(positionMs)
        r.seekTo(positionMs.coerceAtLeast(0L))
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        val r = routes ?: return super.seekTo(mediaItemIndex, positionMs)
        // One title is ever in the playlist: any other index has nothing to seek to.
        if (mediaItemIndex == currentMediaItemIndex) {
            r.seekTo(if (positionMs == C.TIME_UNSET) 0L else positionMs.coerceAtLeast(0L))
        }
    }

    override fun seekToDefaultPosition() {
        val r = routes ?: return super.seekToDefaultPosition()
        r.previous()
    }

    override fun seekBack() {
        val r = routes ?: return super.seekBack()
        r.seekStep(false)
    }

    override fun seekForward() {
        val r = routes ?: return super.seekForward()
        r.seekStep(true)
    }

    override fun getSeekBackIncrement(): Long =
        routes?.seekBackIncrementMs?.invoke() ?: super.getSeekBackIncrement()

    override fun getSeekForwardIncrement(): Long =
        routes?.seekForwardIncrementMs?.invoke() ?: super.getSeekForwardIncrement()

    override fun hasNextMediaItem(): Boolean =
        routes?.hasNext?.invoke() ?: super.hasNextMediaItem()

    override fun seekToNext() {
        val r = routes ?: return super.seekToNext()
        if (r.hasNext()) r.next()
    }

    override fun seekToNextMediaItem() {
        val r = routes ?: return super.seekToNextMediaItem()
        if (r.hasNext()) r.next()
    }

    override fun seekToPrevious() {
        val r = routes ?: return super.seekToPrevious()
        r.previous()
    }

    override fun seekToPreviousMediaItem() {
        val r = routes ?: return super.seekToPreviousMediaItem()
        r.previous()
    }

    override fun stop() {
        val r = routes ?: return super.stop()
        r.stop()
    }

    override fun getAvailableCommands(): Player.Commands {
        val base = super.getAvailableCommands()
        val r = routes ?: return base
        return sessionCommands(base, r)
    }

    override fun isCommandAvailable(command: Int): Boolean {
        val r = routes ?: return super.isCommandAvailable(command)
        return sessionCommands(super.getAvailableCommands(), r).contains(command)
    }

    /**
     * Tells the session the commands changed, when [MediaSessionRoutes.hasNext] does: the wrapped
     * player doesn't know about the next episode, so it never reports that change itself.
     */
    fun refreshAvailableCommands() {
        if (routes == null) return
        val commands = availableCommands
        listeners.keys.toList().forEach { runCatching { it.onAvailableCommandsChanged(commands) } }
    }

    // sessionCommandChange only ever lists Player.COMMAND_* constants; lint can't follow them
    // through the list, so it would flag each one as an unknown command.
    @android.annotation.SuppressLint("WrongConstant")
    private fun sessionCommands(base: Player.Commands, r: MediaSessionRoutes): Player.Commands {
        val change = sessionCommandChange(
            canSeekInItem = base.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),
            hasNext = r.hasNext()
        )
        val builder = base.buildUpon()
        change.added.forEach { builder.add(it) }
        change.removed.forEach { builder.remove(it) }
        return builder.build()
    }
}

/** What the routed session adds to and takes from the wrapped player's commands (#768). */
internal data class SessionCommandChange(val added: List<Int>, val removed: List<Int>)

/**
 * Set media item, for play-from-search; seek back, forward and previous (restart) wherever the
 * title can be seeked in; next only with a next episode to go to, and withdrawn otherwise.
 */
internal fun sessionCommandChange(canSeekInItem: Boolean, hasNext: Boolean): SessionCommandChange {
    val next = listOf(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
    val added = buildList {
        // Lets a controller's play-from-search reach the session callback, which takes it to
        // Fetch's search and never changes what is playing (PlayFromSearchSessionCallback).
        add(Player.COMMAND_SET_MEDIA_ITEM)
        if (canSeekInItem) addAll(listOf(Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_TO_PREVIOUS))
        if (hasNext) addAll(next)
    }
    return SessionCommandChange(added = added, removed = if (hasNext) emptyList() else next)
}

/**
 * Passes every event on to [listener] unchanged, except the available commands, which go through
 * [rewrite] first.
 */
internal class CommandsRewritingListener(
    private val listener: Player.Listener,
    private val rewrite: (Player.Commands) -> Player.Commands
) : Player.Listener by listener {
    override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
        listener.onAvailableCommandsChanged(rewrite(availableCommands))
    }
}
