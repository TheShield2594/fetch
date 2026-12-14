package com.fetch.tv.data.website

import android.content.Context
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.data.local.ProfileDataStore
import com.fetch.tv.data.local.ProfileRestrictionsDataStore
import com.fetch.tv.domain.model.UserProfile
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * The website can delete a profile and give its slot to a new one while this TV is off. The TV
 * remembers which profile each slot held, so it neither keeps the deleted profile's data for the
 * new one nor sends its copy of the deleted profile over the new one (#1521).
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class ProfileReplacedOnWebsiteTest {

    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("replaced_on_website_test", Context.MODE_PRIVATE)
    private lateinit var store: FetchWebsiteStore
    private val client = mockk<FetchWebsiteClient>(relaxed = true)
    private val profileManager = mockk<ProfileManager>(relaxed = true)
    private val profileDataStore = mockk<ProfileDataStore>(relaxed = true)
    private val restrictions = mockk<ProfileRestrictionsDataStore>(relaxed = true)

    private fun profile(id: Int) = UserProfile(id = id, name = "Profile $id", avatarColorHex = "#1E88E5")
    private fun remote(slot: Int, id: String = "website-$slot") = WebsiteSlottedProfile(slot = slot, id = id, name = "Profile $slot")

    private fun service() = FetchWebsiteSyncService(
        store, client, profileManager, profileDataStore, restrictions, mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true)
    )

    /** Each PUT body sent, by slot. */
    private val sent = mutableMapOf<Int, JsonObject>()

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        store = FetchWebsiteStore(prefs)
        store.save(FetchWebsiteSession(serverUrl = "https://fetch.example", deviceToken = "token", deviceName = "TV"))
        every { profileManager.profiles } returns MutableStateFlow(listOf(profile(1), profile(2)))
        every { profileManager.activeProfileId } returns MutableStateFlow(1)
        coEvery { profileManager.retryPendingCleanups() } returns emptySet()
        every { restrictions.restrictions } returns flowOf(emptyMap())
        every { restrictions.titleLists } returns flowOf(emptyMap())
        every { restrictions.kidsRules } returns flowOf(emptyMap())
        every { restrictions.kidsRulesChangedAt } returns flowOf(emptyMap())
        coEvery { client.putProfile(any(), any(), any(), any(), any()) } answers {
            val slot = firstArg<Int>()
            sent[slot] = secondArg()
            remote(slot)
        }
    }

    @Test
    fun `a slot whose profile was replaced on the website is wiped before the new one takes it`() = runBlocking {
        val service = service()
        coEvery { client.profiles() } returns listOf(remote(1), remote(2, "kid"))
        assertTrue(service.pullProfiles())
        coVerify(exactly = 0) { profileManager.deleteProfile(any()) }

        coEvery { client.profiles() } returns listOf(remote(1), remote(2, "guest"))
        assertTrue(service.pullProfiles())

        coVerifyOrder {
            profileManager.deleteProfile(2)
            profileDataStore.replaceAllProfiles(any(), keepSimple = true)
        }
        assertEquals(mapOf(1 to "website-1", 2 to "guest"), store.slotProfileIds)
    }

    @Test
    fun `a replaced slot whose old data isn't all gone waits for the next pull`() = runBlocking {
        val service = service()
        coEvery { client.profiles() } returns listOf(remote(1), remote(2, "kid"))
        service.pullProfiles()
        coEvery { profileManager.retryPendingCleanups() } returns emptySet() andThen setOf(2) andThen emptySet()

        coEvery { client.profiles() } returns listOf(remote(1), remote(2, "guest"))
        assertFalse(service.pullProfiles())

        coVerify(exactly = 1) { profileDataStore.replaceAllProfiles(any(), any()) }
    }

    @Test
    fun `the first list after pairing or an update replaces nothing`() = runBlocking {
        assertNull(store.slotProfileIds)
        coEvery { client.profiles() } returns listOf(remote(1), remote(2, "guest"))

        service().pullProfiles()

        coVerify(exactly = 0) { profileManager.deleteProfile(any()) }
        assertEquals(mapOf(1 to "website-1", 2 to "guest"), store.slotProfileIds)
    }

    @Test
    fun `a push names the profile each slot holds, and none for one made here`() = runBlocking {
        store.setSlotProfileIds(mapOf(1 to "website-1"))
        coEvery { client.profiles() } returns listOf(remote(1))

        service().pushProfiles().getOrThrow()

        assertEquals(JsonPrimitive("website-1"), sent.getValue(1)["expectedProfileId"])
        assertEquals(JsonNull, sent.getValue(2)["expectedProfileId"])
        assertEquals(mapOf(1 to "website-1", 2 to "website-2"), store.slotProfileIds)
    }

    @Test
    fun `a push before this TV has seen the website's list names nothing`() = runBlocking {
        coEvery { client.profiles() } returns listOf(remote(1))

        service().pushProfiles().getOrThrow()

        assertFalse(sent.getValue(2).containsKey("expectedProfileId"))
        assertNull(store.slotProfileIds)
    }

    @Test
    fun `a change to a profile the website replaced is dropped, and the others still go`() = runBlocking {
        store.setSlotProfileIds(mapOf(1 to "website-1", 2 to "kid"))
        store.markProfilesChanged()
        coEvery { client.profiles() } returns listOf(remote(1), remote(2, "guest"))
        coEvery { client.putProfile(2, any(), any(), any(), any()) } throws
            FetchWebsiteException("This slot holds a different profile now", 409, "slot_changed")

        assertTrue(service().pushProfiles().isSuccess)

        coVerify { client.putProfile(1, any(), any(), any(), any()) }
        assertEquals(0L, store.profilesRevision)
        assertEquals("kid", store.slotProfileIds?.get(2))
    }

    @Test
    fun `a profile deleted here is a new one when its slot is used again`() = runBlocking {
        store.setSlotProfileIds(mapOf(1 to "website-1", 2 to "kid"))
        coEvery { client.profiles() } returns listOf(remote(1), remote(2, "kid"))

        service().deleteProfile(2).getOrThrow()

        assertEquals(mapOf(1 to "website-1"), store.slotProfileIds)
    }

    @Test
    fun `signing out forgets which profile each slot held`() {
        store.setSlotProfileIds(mapOf(1 to "website-1"))

        store.clear()

        assertNull(store.slotProfileIds)
    }
}
