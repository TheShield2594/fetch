package com.fetch.tv.core.livetv

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.fetch.tv.core.parental.ParentalControls
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.data.local.ProfileDataStoreFactory
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one-time offer to turn on Live TV (#1681). */
class LiveTvOfferTest {
    private class MemoryPreferences : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    private val activeProfile = MutableStateFlow(1)
    private val stores = mutableMapOf<Int, MemoryPreferences>()
    private val factory = mockk<ProfileDataStoreFactory> {
        every { get(any(), any()) } answers { stores.getOrPut(firstArg(), ::MemoryPreferences) }
    }
    private val profiles = mockk<ProfileManager> { every { activeProfileId } returns this@LiveTvOfferTest.activeProfile }
    private val settings = LiveTvSettingsDataStore(factory, profiles)

    private val source = mockk<LiveTvSource.AddonCatalog> { every { addon.displayName } returns "IPTV" }
    private val sources = MutableStateFlow(listOf(source))
    private val restricted = MutableStateFlow<Boolean?>(false)
    private val offer = LiveTvOffer(
        repository = mockk { every { addonSources } returns sources },
        settings = settings,
        parentalControls = mockk<ParentalControls> { every { activeProfileRestricted } returns restricted }
    )

    @Test
    fun `offered once an addon has live channels`() = runTest {
        assertEquals("IPTV", offer.addonName.first())
        sources.value = emptyList()
        assertNull(offer.addonName.first())
    }

    @Test
    fun `never offered to a limited profile, nor before its limits are read`() = runTest {
        restricted.value = true
        assertNull(offer.addonName.first())
        restricted.value = null
        assertNull(offer.addonName.first())
    }

    @Test
    fun `turning it on turns on Live TV and ends the offer`() = runTest {
        offer.turnOn()
        assertTrue(settings.enabled.first())
        assertNull(offer.addonName.first())
    }

    @Test
    fun `turned down, it isn't made again to that profile`() = runTest {
        offer.answered()
        assertFalse(settings.enabled.first())
        assertNull(offer.addonName.first())
        activeProfile.value = 2
        assertEquals("IPTV", offer.addonName.first())
    }

    @Test
    fun `someone who set Live TV themselves is never asked`() = runTest {
        settings.setEnabled(false)
        assertNull(offer.addonName.first())
    }
}
