package com.fetch.tv.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fetch.tv.TestPreferencesStore
import com.fetch.tv.core.profile.ProfileManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A synced setting can arrive as another type than this app version stores it (another
 * device, another app version, the website). That one setting falls back to its default;
 * the rest keep what the viewer chose.
 */
class PlayerSettingsMistypedValueTest {

    @Test
    fun `a value of the wrong type falls back alone, keeping every other setting`() = runBlocking {
        val store = TestPreferencesStore(
            mutablePreferencesOf(
                stringPreferencesKey("tunneling_enabled") to "yes",
                booleanPreferencesKey("skip_silence") to true,
                intPreferencesKey("audio_amplification_db") to 4,
                // A set language, so reading needs no device locale (absent in JVM tests).
                stringPreferencesKey("subtitle_preferred_language") to "en",
            )
        )
        val factory = mockk<ProfileDataStoreFactory> { every { get(any(), any()) } returns store }
        val profileManager = mockk<ProfileManager> { every { activeProfileId } returns MutableStateFlow(1) }
        val dataStore = PlayerSettingsDataStore(factory, profileManager, mockk<Context>(relaxed = true))

        val settings = withTimeout(10_000) { dataStore.playerSettingsFor(1).first() }

        assertEquals(false, settings.tunnelingEnabled) // its default
        assertEquals("en", settings.subtitleStyle.preferredLanguage)
        assertEquals(true, settings.skipSilence)
        assertEquals(4, settings.audioAmplificationDb)
    }
}
