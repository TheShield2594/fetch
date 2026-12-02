package com.fetch.tv.ui.screens.player

import androidx.media3.common.C
import com.fetch.tv.data.local.FrameRateMatchingMode
import org.junit.Assert.assertEquals
import org.junit.Test

class ExoFrameRateStrategyTest {
    @Test
    fun `the surface hint is seamless-only on Android 11+ when Fetch's matching is off`() {
        assertEquals(
            C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS,
            PlayerDisplayModeUtils.exoFrameRateStrategy(FrameRateMatchingMode.OFF, sdkInt = 30)
        )
    }

    @Test
    fun `the surface hint stays off while Fetch switches the display mode itself`() {
        for (mode in listOf(FrameRateMatchingMode.START, FrameRateMatchingMode.START_STOP)) {
            assertEquals(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, PlayerDisplayModeUtils.exoFrameRateStrategy(mode, sdkInt = 34))
        }
    }

    @Test
    fun `the surface hint stays off before Android 11`() {
        assertEquals(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, PlayerDisplayModeUtils.exoFrameRateStrategy(FrameRateMatchingMode.OFF, sdkInt = 29))
    }
}
