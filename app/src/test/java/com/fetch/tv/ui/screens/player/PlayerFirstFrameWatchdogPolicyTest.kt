package com.fetch.tv.ui.screens.player

import androidx.media3.common.Player
import com.fetch.tv.ui.screens.player.PlayerFirstFrameWatchdogPolicy.RecoveryAction
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerFirstFrameWatchdogPolicyTest {

    private fun evaluate(
        hasRenderedFirstFrame: Boolean = false,
        currentStreamHasVideoTrack: Boolean = true,
        playbackState: Int = Player.STATE_READY,
        playWhenReady: Boolean = false,
        userPausedManually: Boolean = false,
    ) = PlayerFirstFrameWatchdogPolicy.evaluate(
        PlayerFirstFrameWatchdogPolicy.Input(
            hasRenderedFirstFrame = hasRenderedFirstFrame,
            currentStreamHasVideoTrack = currentStreamHasVideoTrack,
            playbackState = playbackState,
            playWhenReady = playWhenReady,
            userPausedManually = userPausedManually,
        )
    )

    @Test
    fun `a ready video stream left paused without the user asking is forced to play`() {
        assertEquals(RecoveryAction.ForcePlayWhenReady, evaluate())
    }

    @Test
    fun `nothing is done once the first frame has rendered`() {
        assertEquals(RecoveryAction.None, evaluate(hasRenderedFirstFrame = true))
    }

    @Test
    fun `nothing is done for a stream without a video track`() {
        assertEquals(RecoveryAction.None, evaluate(currentStreamHasVideoTrack = false))
    }

    @Test
    fun `nothing is done until the player is ready`() {
        for (state in listOf(Player.STATE_IDLE, Player.STATE_BUFFERING, Player.STATE_ENDED)) {
            assertEquals("state $state", RecoveryAction.None, evaluate(playbackState = state))
        }
    }

    @Test
    fun `a player already set to play is left alone`() {
        assertEquals(RecoveryAction.None, evaluate(playWhenReady = true))
    }

    @Test
    fun `a manual pause by the user is respected`() {
        assertEquals(RecoveryAction.None, evaluate(userPausedManually = true))
        assertEquals(RecoveryAction.None, evaluate(playWhenReady = true, userPausedManually = true))
    }
}
