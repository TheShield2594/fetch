package com.fetch.tv.ui.screens.player

import androidx.media3.common.Player
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeMediaSessionPlayerTest {
    @Test
    fun sessionPlayAndPauseTakeTheAppsPath() {
        val player = mockk<Player>(relaxed = true)
        val calls = mutableListOf<String>()
        val wrapped = SafeMediaSessionPlayer(player, onPlay = { calls += "play" }, onPause = { calls += "pause" })

        wrapped.pause()
        wrapped.play()
        wrapped.setPlayWhenReady(false)
        wrapped.setPlayWhenReady(true)

        assertEquals(listOf("pause", "play", "pause", "play"), calls)
        verify(exactly = 0) { player.pause() }
        verify(exactly = 0) { player.play() }
        verify(exactly = 0) { player.setPlayWhenReady(any()) }
    }

    @Test
    fun withoutRoutesTheRawPlayerIsUsed() {
        val player = mockk<Player>(relaxed = true)
        val wrapped = SafeMediaSessionPlayer(player)

        wrapped.pause()
        wrapped.play()

        verify(exactly = 1) { player.pause() }
        verify(exactly = 1) { player.play() }
    }

    private fun routes(calls: MutableList<String>, hasNext: () -> Boolean = { false }) = MediaSessionRoutes(
        play = { calls += "play" },
        pause = { calls += "pause" },
        seekTo = { calls += "seekTo:$it" },
        seekStep = { forward -> calls += if (forward) "forward" else "back" },
        seekBackIncrementMs = { 7_000L },
        seekForwardIncrementMs = { 25_000L },
        hasNext = hasNext,
        next = { calls += "next" },
        previous = { calls += "previous" },
        stop = { calls += "stop" },
    )

    @Test
    fun sessionTransportCommandsTakeTheRoutes() {
        val player = mockk<Player>(relaxed = true)
        every { player.currentMediaItemIndex } returns 0
        val calls = mutableListOf<String>()
        val wrapped = SafeMediaSessionPlayer(player, routes = routes(calls, hasNext = { true }))

        wrapped.seekTo(42_000L)
        wrapped.seekTo(0, 5_000L)
        wrapped.seekTo(3, 5_000L)
        wrapped.seekBack()
        wrapped.seekForward()
        wrapped.seekToNext()
        wrapped.seekToNextMediaItem()
        wrapped.seekToPrevious()
        wrapped.stop()

        assertEquals(
            listOf("seekTo:42000", "seekTo:5000", "back", "forward", "next", "next", "previous", "stop"),
            calls
        )
        verify(exactly = 0) { player.seekTo(any()) }
        verify(exactly = 0) { player.seekTo(any(), any()) }
        verify(exactly = 0) { player.seekBack() }
        verify(exactly = 0) { player.seekForward() }
        verify(exactly = 0) { player.stop() }
    }

    @Test
    fun seekIncrementsAreTheUsersSteps() {
        val wrapped = SafeMediaSessionPlayer(mockk(relaxed = true), routes = routes(mutableListOf()))

        assertEquals(7_000L, wrapped.seekBackIncrement)
        assertEquals(25_000L, wrapped.seekForwardIncrement)
    }

    @Test
    fun nextIsAdvertisedOnlyWithANextEpisode() {
        val withoutNext = sessionCommandChange(canSeekInItem = true, hasNext = false)
        assertEquals(
            listOf(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_TO_PREVIOUS),
            withoutNext.added
        )
        assertEquals(listOf(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM), withoutNext.removed)

        val withNext = sessionCommandChange(canSeekInItem = false, hasNext = true)
        assertEquals(
            listOf(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM),
            withNext.added
        )
        assertTrue(withNext.removed.isEmpty())
    }

    @Test
    fun nextGoesNowhereWithoutANextEpisode() {
        var hasNext = false
        val calls = mutableListOf<String>()
        val wrapped = SafeMediaSessionPlayer(mockk(relaxed = true), routes = routes(calls, hasNext = { hasNext }))

        assertFalse(wrapped.hasNextMediaItem())
        wrapped.seekToNext()
        assertTrue(calls.isEmpty())

        hasNext = true
        assertTrue(wrapped.hasNextMediaItem())
        wrapped.seekToNext()
        assertEquals(listOf("next"), calls)
    }

    @Test
    fun refreshTellsListenersTheCommandsChanged() {
        val wrapped = SafeMediaSessionPlayer(mockk(relaxed = true), routes = routes(mutableListOf()))
        val listener = mockk<Player.Listener>(relaxed = true)
        wrapped.addListener(listener)

        wrapped.refreshAvailableCommands()

        verify(exactly = 1) { listener.onAvailableCommandsChanged(any()) }
    }

    @Test
    fun theWrappedPlayersCommandsReachTheSessionRewritten() {
        val player = mockk<Player>(relaxed = true)
        val registered = io.mockk.slot<Player.Listener>()
        every { player.addListener(capture(registered)) } returns Unit
        val wrapped = SafeMediaSessionPlayer(player, routes = routes(mutableListOf(), hasNext = { true }))
        val listener = mockk<Player.Listener>(relaxed = true)
        wrapped.addListener(listener)
        val native = mockk<Player.Commands>(relaxed = true)
        val rewritten = mockk<Player.Commands>(relaxed = true)
        val builder = mockk<Player.Commands.Builder>(relaxed = true)
        every { native.buildUpon() } returns builder
        every { builder.addAll(*anyIntVararg()) } returns builder
        every { builder.removeAll(*anyIntVararg()) } returns builder
        every { builder.build() } returns rewritten

        registered.captured.onAvailableCommandsChanged(native)

        verify { listener.onAvailableCommandsChanged(rewritten) }
        verify(exactly = 0) { listener.onAvailableCommandsChanged(native) }
    }

    @Test
    fun aRemovedListenerTakesItsWrapperWithIt() {
        val player = mockk<Player>(relaxed = true)
        val registered = io.mockk.slot<Player.Listener>()
        every { player.addListener(capture(registered)) } returns Unit
        val wrapped = SafeMediaSessionPlayer(player, routes = routes(mutableListOf()))
        val listener = mockk<Player.Listener>(relaxed = true)

        wrapped.addListener(listener)
        wrapped.removeListener(listener)
        wrapped.refreshAvailableCommands()

        verify(exactly = 0) { listener.onAvailableCommandsChanged(any()) }
    }
}
