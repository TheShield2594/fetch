package com.fetch.tv.data.website

import android.content.Context
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.sync.SyncCatalogItem
import com.fetch.tv.core.sync.SyncHomeCatalogPayload
import com.fetch.tv.core.sync.backend.SyncAddon
import com.fetch.tv.data.local.ProfileDataStore
import com.fetch.tv.data.local.ProfileRestrictions
import com.fetch.tv.data.local.ProfileRestrictionsDataStore
import com.fetch.tv.data.repository.AddonRepositoryImpl
import com.fetch.tv.core.parental.CertificationLevel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * A TV that hasn't pulled can't put its stale copy over a change made elsewhere: addons and
 * Home rows go as the version after the one it last agreed on, merged on a 412, and profiles
 * send only what was changed on this TV (#1522).
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class VersionedWebsitePushTest {

    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("versioned_push_test", Context.MODE_PRIVATE)
    private lateinit var store: FetchWebsiteStore
    private val client = mockk<FetchWebsiteClient>(relaxed = true)
    private val profileManager = mockk<ProfileManager>(relaxed = true)
    private val profileDataStore = mockk<ProfileDataStore>(relaxed = true)
    private val restrictions = mockk<ProfileRestrictionsDataStore>(relaxed = true)
    private val addonRepository = mockk<AddonRepositoryImpl>(relaxed = true)
    private val localRestrictions = MutableStateFlow<Map<Int, ProfileRestrictions>>(emptyMap())

    private val adult = WebsiteSlottedProfile(slot = 1, id = "adult", name = "Sam")
    private val kid = WebsiteSlottedProfile(
        slot = 2, id = "kid", name = "Kid",
        parental = WebsiteParental(isKidsProfile = true, maxRating = "TEENS")
    )

    private fun service() = FetchWebsiteSyncService(
        store, client, profileManager, profileDataStore, restrictions, mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), { addonRepository }, mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true)
    )

    private val conflict get() = FetchWebsiteException("changed", 412, "version_conflict")

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        store = FetchWebsiteStore(prefs)
        store.save(FetchWebsiteSession(serverUrl = "https://fetch.example", deviceToken = "token", deviceName = "TV"))
        every { profileManager.activeProfileId } returns MutableStateFlow(1)
        coEvery { profileManager.retryPendingCleanups() } returns emptySet()
        every { restrictions.restrictions } returns localRestrictions
        every { restrictions.titleLists } returns flowOf(emptyMap())
        every { restrictions.kidsRules } returns flowOf(emptyMap())
        every { restrictions.kidsRulesChangedAt } returns flowOf(emptyMap())
        every { addonRepository.getInstalledAddons() } returns flowOf(emptyList())
        coEvery { client.profiles() } returns listOf(adult, kid)
    }

    // ─── Addons ───

    private fun addon(host: String, enabled: Boolean = true) = WebsiteAddon("https://$host/manifest.json", enabled)

    private fun agreeOnAddons(vararg addons: WebsiteAddon) = runBlocking {
        coEvery { client.putAddons("adult", any(), any(), any()) } returns WebsiteAddonsBody(addons.toList(), "t", version = 3)
        service().putAddons(1, addons.map { SyncAddon(url = "https://${it.manifestUrl.removePrefix("https://").removeSuffix("/manifest.json")}", enabled = it.enabled) })
    }

    @Test
    fun `addons go as the version after the one this TV agreed on`() = runBlocking {
        agreeOnAddons(addon("a.example"))

        service().putAddons(1, listOf(SyncAddon("https://a.example", enabled = false)))

        coVerify { client.putAddons("adult", any(), listOf(addon("a.example", enabled = false)), 3) }
    }

    @Test
    fun `a TV that never agreed on a list replaces it as before`() = runBlocking {
        service().putAddons(1, listOf(SyncAddon("https://a.example")))

        coVerify { client.putAddons("adult", any(), listOf(addon("a.example")), null) }
    }

    @Test
    fun `an addon added on the website since isn't dropped by a stale TV's change`() = runBlocking {
        agreeOnAddons(addon("a.example"), addon("b.example"))
        coEvery { client.putAddons("adult", any(), any(), 3) } throws conflict
        coEvery { client.addons("adult", any()) } returns
            WebsiteAddonsBody(listOf(addon("a.example"), addon("b.example"), addon("new.example")), "t", version = 4)
        val sent = slot<List<WebsiteAddon>>()
        coEvery { client.putAddons("adult", any(), capture(sent), 4) } returns WebsiteAddonsBody(emptyList(), "t", version = 5)

        // This TV turned b off.
        service().putAddons(1, listOf(SyncAddon("https://a.example"), SyncAddon("https://b.example", enabled = false)))

        assertEquals(listOf(addon("a.example"), addon("b.example", enabled = false), addon("new.example")), sent.captured)
    }

    @Test
    fun `a second conflict in a row is thrown, so the change stays pending`() = runBlocking {
        agreeOnAddons(addon("a.example"))
        coEvery { client.putAddons("adult", any(), any(), any()) } throws conflict
        coEvery { client.addons("adult", any()) } returns WebsiteAddonsBody(listOf(addon("a.example")), "t", version = 4)

        val result = runCatching { service().putAddons(1, emptyList()) }

        assertTrue(result.isFailure)
    }

    // ─── Home rows ───

    private fun catalog(id: String, enabled: Boolean = true) =
        SyncCatalogItem(addonId = "com.example", type = "movie", catalogId = id, enabled = enabled)

    private fun row(id: String, hidden: Boolean = false) = WebsiteHomeRow(key = "addon:com.example:movie:$id", hidden = hidden)

    @Test
    fun `a row hidden on the website since stays hidden when a stale TV moves another`() = runBlocking {
        coEvery { client.homeLayout("adult", any()) } returns
            WebsiteHomeLayout(listOf(row("top"), row("new"), WebsiteHomeRow("list:watchlist")), version = 7)
        val service = service()
        service.pullHomeLayout(1, SyncHomeCatalogPayload())
        // Since then the website hid "top"; this TV, not knowing, moved "new" first.
        coEvery { client.putHomeLayout("adult", any(), any(), 7) } throws conflict
        coEvery { client.homeLayout("adult", any()) } returns
            WebsiteHomeLayout(listOf(row("top", hidden = true), row("new"), WebsiteHomeRow("list:watchlist")), version = 8)
        val sent = slot<List<WebsiteHomeRow>>()
        coEvery { client.putHomeLayout("adult", any(), capture(sent), 8) } returns WebsiteHomeLayout(version = 9)

        service.pushHomeLayout(1, SyncHomeCatalogPayload(items = listOf(catalog("new").copy(order = 0), catalog("top").copy(order = 1))))

        assertEquals(listOf(row("new"), row("top", hidden = true), WebsiteHomeRow("list:watchlist")), sent.captured)
    }

    @Test
    fun `rows go as the version this TV last agreed on, not whatever is there now`() = runBlocking {
        coEvery { client.homeLayout("adult", any()) } returns WebsiteHomeLayout(listOf(row("top")), version = 7)
        val service = service()
        service.pullHomeLayout(1, SyncHomeCatalogPayload())

        service.pushHomeLayout(1, SyncHomeCatalogPayload(items = listOf(catalog("top", enabled = false))))

        coVerify { client.putHomeLayout("adult", any(), listOf(row("top", hidden = true)), 7) }
    }

    @Test
    fun `a pull tells the website where this TV has the built-in rows nobody arranged, once`() = runBlocking {
        val live = SyncCatalogItem(addonId = "", type = "", catalogId = "", order = 1, builtIn = "builtin_live_now")
        val local = SyncHomeCatalogPayload(items = listOf(catalog("top"), live))
        coEvery { client.homeLayout("adult", any()) } returns
            WebsiteHomeLayout(listOf(WebsiteHomeRow("builtin:live_now", placed = false), row("top")), version = 7)
        coEvery { client.putHomeLayout("adult", any(), any(), 7) } returns WebsiteHomeLayout(version = 8)
        val service = service()

        service.pullHomeLayout(1, local)

        val placed = listOf(row("top"), WebsiteHomeRow("builtin:live_now"))
        coVerify(exactly = 1) { client.putHomeLayout("adult", any(), placed, 7) }
        coEvery { client.homeLayout("adult", any()) } returns WebsiteHomeLayout(placed, version = 8)
        service.pullHomeLayout(1, local)
        coVerify(exactly = 1) { client.putHomeLayout("adult", any(), any(), any()) }
    }

    // ─── Profiles ───

    private val sentBodies = mutableMapOf<Int, JsonObject>()

    private fun localProfiles(adultName: String = "Sam") {
        every { profileManager.profiles } returns MutableStateFlow(
            // As a pull leaves them, with the one change made here since.
            listOf(
                FetchWebsiteMappings.toUserProfile(adult, null).copy(name = adultName),
                FetchWebsiteMappings.toUserProfile(kid, null)
            )
        )
        coEvery { client.putProfile(any(), any(), any(), any(), any()) } answers {
            sentBodies[firstArg()] = secondArg()
            if (firstArg<Int>() == 1) adult else kid
        }
    }

    @Test
    fun `a stale TV renaming one profile sends only the name, and leaves a limit changed elsewhere alone`() = runBlocking {
        localProfiles()
        localRestrictions.value = mapOf(2 to ProfileRestrictions(isKidsProfile = true, maxLevel = CertificationLevel.TEENS))
        val service = service()
        service.pullProfiles()
        // The website tightened Kid to PG since; this TV still has PG-13 and renames the adult.
        coEvery { client.profiles() } returns listOf(adult, kid.copy(parental = kid.parental.copy(maxRating = "PARENTAL_GUIDANCE")))
        localProfiles(adultName = "Samantha")

        service.pushProfiles().getOrThrow()

        assertEquals(setOf("name", "expectedProfileId"), sentBodies.getValue(1).keys)
        assertEquals(JsonPrimitive("Samantha"), sentBodies.getValue(1)["name"])
        assertFalse(2 in sentBodies)
    }

    @Test
    fun `a limit changed on this TV goes alone`() = runBlocking {
        localProfiles()
        localRestrictions.value = mapOf(2 to ProfileRestrictions(isKidsProfile = true, maxLevel = CertificationLevel.TEENS))
        val service = service()
        service.pullProfiles()
        localRestrictions.value = mapOf(2 to ProfileRestrictions(isKidsProfile = true, maxLevel = CertificationLevel.PARENTAL_GUIDANCE))

        service.pushProfiles().getOrThrow()

        assertEquals(JsonObject(mapOf("maxRating" to JsonPrimitive("PARENTAL_GUIDANCE"))), sentBodies.getValue(2)["parental"])
        assertFalse(sentBodies.getValue(2).containsKey("name"))
        assertFalse(1 in sentBodies)
    }

    @Test
    fun `a TV that hasn't pulled since this update sends every profile whole, as before`() = runBlocking {
        localProfiles()

        service().pushProfiles().getOrThrow()

        assertTrue(sentBodies.getValue(1).containsKey("parental"))
        assertTrue(sentBodies.getValue(2).containsKey("name"))
    }
}
