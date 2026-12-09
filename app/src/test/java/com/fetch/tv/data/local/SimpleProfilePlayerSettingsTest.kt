package com.fetch.tv.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimpleProfilePlayerSettingsTest {

    @Test
    fun `a simple profile never sees sources and the next episode always starts`() {
        val stored = PlayerSettings(
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL,
            streamAutoPlayNextEpisodeEnabled = false,
            stillWatchingEnabled = true,
            postPlayRecommendationsEnabled = true,
            streamAutoPlayNextSourceOnFailure = false
        )

        val simple = stored.forSimpleProfile()

        assertEquals(StreamAutoPlayMode.BEST_MATCH, simple.streamAutoPlayMode)
        assertTrue(simple.streamAutoPlayNextEpisodeEnabled)
        assertTrue(simple.streamAutoPlayNextSourceOnFailure)
        assertFalse(simple.stillWatchingEnabled)
        assertFalse(simple.postPlayRecommendationsEnabled)
    }

    @Test
    fun `everything else stays as stored`() {
        val stored = PlayerSettings(autoPlayCountdownSeconds = 7, streamAutoPlayTimeoutSeconds = 4)

        val simple = stored.forSimpleProfile()

        assertEquals(7, simple.autoPlayCountdownSeconds)
        assertEquals(4, simple.streamAutoPlayTimeoutSeconds)
    }
}
