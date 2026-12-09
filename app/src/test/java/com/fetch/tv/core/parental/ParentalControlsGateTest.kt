package com.fetch.tv.core.parental

import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.data.local.KidsRules
import com.fetch.tv.data.local.LocalListsDataStore
import com.fetch.tv.data.local.ProfileRestrictions
import com.fetch.tv.data.local.ProfileRestrictionsDataStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParentalControlsGateTest {

    private val activeProfileId = MutableStateFlow(2)
    private val loadedActiveProfileId = MutableStateFlow<Int?>(null)

    private fun controls(
        restrictionsFlow: Flow<Map<Int, ProfileRestrictions>> = emptyFlow(),
        kidsRulesFlow: Flow<Map<Int, KidsRules>> = emptyFlow()
    ): ParentalControls {
        val profileManager = mockk<ProfileManager> {
            every { this@mockk.activeProfileId } returns this@ParentalControlsGateTest.activeProfileId
            every { this@mockk.loadedActiveProfileId } returns this@ParentalControlsGateTest.loadedActiveProfileId
        }
        val restrictionsDataStore = mockk<ProfileRestrictionsDataStore> {
            every { restrictions } returns restrictionsFlow
            every { titleLists } returns emptyFlow()
            every { kidsRules } returns kidsRulesFlow
            every { lockUnrestrictedProfiles } returns emptyFlow()
        }
        val pinManager = mockk<ProfilePinManager> {
            every { pinEnabled } returns emptyFlow()
        }
        val resolver = mockk<CertificationResolver> {
            every { revision } returns MutableStateFlow(0L)
        }
        val localLists = mockk<LocalListsDataStore> {
            every { listsFor(any()) } returns emptyFlow()
        }
        return ParentalControls(
            profileManager = profileManager,
            restrictionsDataStore = restrictionsDataStore,
            pinManager = pinManager,
            resolver = resolver,
            websiteSync = mockk(relaxed = true),
            localLists = localLists
        )
    }

    @Test
    fun `an unlock times out after the window when no guarded screen is open`() {
        val controls = controls()
        controls.markGateUnlocked(nowMs = 0L)

        assertTrue(controls.isGateUnlocked(nowMs = 60_000L))
        assertFalse(controls.isGateUnlocked(nowMs = 10 * 60_000L))
    }

    @Test
    fun `an unlock stays open past the window while a guarded screen is open`() {
        val controls = controls()
        controls.markGateUnlocked(nowMs = 0L)
        controls.holdGateOpen(true)

        assertTrue(controls.isGateUnlocked(nowMs = 60 * 60_000L))

        controls.holdGateOpen(false)
        assertFalse(controls.isGateUnlocked(nowMs = 60 * 60_000L))
    }

    @Test
    fun `holding the gate open never unlocks a locked gate`() {
        val controls = controls()
        controls.holdGateOpen(true)
        assertFalse(controls.isGateUnlocked(nowMs = 0L))

        controls.markGateUnlocked(nowMs = 0L)
        controls.lockGate()
        assertFalse(controls.isGateUnlocked(nowMs = 0L))
    }

    @Test
    fun `a held unlock doesn't carry over to another profile`() {
        val controls = controls()
        controls.markGateUnlocked(nowMs = 0L)
        controls.holdGateOpen(true)

        activeProfileId.value = 3

        assertFalse(controls.isGateUnlocked(nowMs = 0L))
    }

    @Test
    fun `YouTube Kids reads as unknown until the profile and its rules load, then follows the rule`() = runBlocking {
        val restrictions = MutableStateFlow(mapOf(2 to ProfileRestrictions(isKidsProfile = true)))
        val kidsRules = MutableStateFlow(mapOf(2 to KidsRules(youTubeKids = true)))
        val controls = controls(restrictions, kidsRules)

        // Before the active profile has loaded, the defaults would read as "off": it's unknown instead.
        assertNull(controls.youTubeKidsEnabled.value)

        loadedActiveProfileId.value = 2
        assertEquals(true, withTimeout(5_000) { controls.youTubeKidsEnabled.first { it != null } })

        kidsRules.value = mapOf(2 to KidsRules(youTubeKids = false))
        assertEquals(false, withTimeout(5_000) { controls.youTubeKidsEnabled.first { it == false } })
    }
}
