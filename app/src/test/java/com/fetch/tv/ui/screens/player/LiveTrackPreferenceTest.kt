package com.fetch.tv.ui.screens.player

import com.fetch.tv.data.local.PersistedTrackPreference
import com.fetch.tv.data.local.toTrackPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audio and subtitle choices held for a Live TV source, not one channel (#1688). */
class LiveTrackPreferenceTest {
    private val picked = PersistedTrackPreference(
        subtitleType = "INTERNAL", subtitleLanguage = "en", subtitleName = "English", subtitleTrackId = "3",
        addonSubtitleId = null, addonSubtitleUrl = null, addonSubtitleAddonName = null,
        audioLanguage = "es", audioName = "Español", audioTrackId = "2"
    )

    @Test
    fun `the key is the source's own and gives away nothing of its address`() {
        val key = liveTrackPreferenceKey("addon:https://iptv.example/secret-token:tv:live")
        assertTrue(isLiveTrackPreferenceKey(key))
        assertFalse("secret" in key || "iptv" in key)
        assertEquals(key, liveTrackPreferenceKey("addon:https://iptv.example/secret-token:tv:live"))
        assertNotEquals(key, liveTrackPreferenceKey("server:jf"))
        assertFalse(isLiveTrackPreferenceKey("tt0111161"))
    }

    @Test
    fun `languages carry to the next channel, one stream's track ids and files do not`() {
        val kept = picked.forAnyChannel()
        assertEquals("es", kept.audioLanguage)
        assertNull(kept.audioTrackId)
        assertEquals("en", kept.subtitleLanguage)
        assertNull(kept.subtitleTrackId)

        val addon = picked.copy(subtitleType = "ADDON", addonSubtitleUrl = "https://sub").forAnyChannel()
        assertNull(addon.toTrackPreference()?.subtitle)
        assertEquals("es", addon.toTrackPreference()?.audio?.language)
        // Subtitles turned off stay off.
        assertEquals("DISABLED", picked.copy(subtitleType = "DISABLED").forAnyChannel().subtitleType)
    }
}
