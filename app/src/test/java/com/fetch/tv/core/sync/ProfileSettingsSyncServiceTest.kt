package com.fetch.tv.core.sync

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.sync.backend.SyncBackend
import com.fetch.tv.core.sync.backend.SyncBackends
import com.fetch.tv.data.local.ProfileDataStoreFactory
import com.fetch.tv.domain.model.UserProfile
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The profile settings blob (#580): every synced DataStore feature survives export and import
 * unchanged, values that belong to one device or carry credentials never leave it and survive an
 * import, and keys this version doesn't know are ignored rather than breaking the import.
 */
class ProfileSettingsSyncServiceTest {

    /** The features the blob carries, as the service lists them: one added is covered below on its own. */
    private val syncedFeatures = profileSettingsSyncedFeatures

    /**
     * The blob's feature names as the website and backups already store them. A feature dropped
     * from the service, or a store renamed (the service reads its name from the store), fails
     * here instead of quietly leaving every other device's copy unread.
     */
    private val wireNames = listOf(
        "theme_settings",
        "layout_settings",
        "experience_settings",
        "player_settings",
        "stream_badge_settings",
        "trailer_settings",
        "tmdb_settings",
        "mdblist_settings",
        "trakt_settings",
        "animeskip_settings",
        "track_preference",
        "episode_queue",
        "hidden_titles",
        "live_tv_settings"
    )

    /** One value of every supported type in every synced feature. */
    private fun MutablePreferencesScope.syncedValues(feature: String) {
        this[stringPreferencesKey("${feature}_string")] = "value of $feature"
        this[booleanPreferencesKey("${feature}_boolean")] = true
        this[intPreferencesKey("${feature}_int")] = 42
        this[longPreferencesKey("${feature}_long")] = 9_000_000_000L
        this[floatPreferencesKey("${feature}_float")] = 1.5f
        this[doublePreferencesKey("${feature}_double")] = 2.25
        this[stringSetPreferencesKey("${feature}_set")] = setOf("b", "a")
    }

    @Test
    fun theSyncedFeaturesKeepTheirNamesOnTheWire() {
        assertEquals(wireNames, syncedFeatures)
        // Every feature kept partly on the device is one the blob carries.
        assertTrue(syncedFeatures.containsAll(profileSettingsKeysKeptOnDevice.keys))
    }

    /**
     * Each key the service keeps on the device names a key its store still writes. Matched by
     * name only, so a key renamed in its store and not in the service would start syncing a
     * device's decoder choice, or an API key, to every other TV.
     */
    @Test
    fun everyKeyKeptOnTheDeviceIsOneItsStoreWrites() {
        val sources = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.toList()
        fun storeOf(feature: String): File {
            val declared = sources.filter { """const val FEATURE = "$feature"""" in it.readText() }
            assertEquals("stores named $feature: $declared", 1, declared.size)
            return declared.single()
        }
        syncedFeatures.forEach(::storeOf)
        profileSettingsKeysKeptOnDevice.forEach { (feature, keys) ->
            val store = storeOf(feature).readText()
            keys.forEach { key -> assertTrue("$feature/$key isn't a key of ${storeOf(feature).name}", "\"$key\"" in store) }
        }
    }

    @Test
    fun everySyncedFeatureAndValueTypeRoundTrips() = runBlocking {
        val harness = Harness()
        syncedFeatures.forEach { feature -> harness.edit(1, feature) { syncedValues(feature) } }
        harness.edit(1, "layout_settings") { this[stringPreferencesKey("discover_location")] = "IN_SIDEBAR" }

        val exported = harness.service.exportLocalSettings(1)
        assertEquals(syncedFeatures.toSet(), exported.keys)

        harness.service.importLocalSettings(2, exported)

        syncedFeatures.forEach { feature ->
            assertEquals(feature, harness.read(1, feature).asMap(), harness.read(2, feature).asMap().filterKeys {
                it.name != "last_non_off_discover_location"
            })
        }
        assertEquals("IN_SIDEBAR", harness.read(2, "layout_settings")[stringPreferencesKey("last_non_off_discover_location")])
    }

    @Test
    fun deviceOnlyAndCredentialKeysStayOnTheDevice() = runBlocking {
        val harness = Harness()
        // Every key the service keeps back, so one added to its list is covered too.
        val kept = profileSettingsKeysKeptOnDevice.flatMap { (feature, keys) -> keys.map { feature to it } }
        listOf(
            "player_settings" to "decoder_priority",
            "trailer_settings" to "trailer_allow_4k",
            "mdblist_settings" to "mdblist_api_key",
            "animeskip_settings" to "animeskip_client_id",
            "layout_settings" to "home_catalog_order_keys",
            "layout_settings" to "last_non_off_discover_location"
        ).forEach { assertTrue("$it is no longer kept on the device", it in kept) }
        kept.forEach { (feature, key) ->
            harness.edit(1, feature) { this[stringPreferencesKey(key)] = "source $key" }
            harness.edit(2, feature) { this[stringPreferencesKey(key)] = "target $key" }
        }
        harness.edit(1, "player_settings") { this[stringPreferencesKey("subtitle_size")] = "LARGE" }
        harness.edit(2, "player_settings") { this[stringPreferencesKey("stale_synced_value")] = "gone" }

        val exported = harness.service.exportLocalSettings(1)
        kept.forEach { (feature, key) ->
            assertFalse("$feature/$key was exported", key in exported.getValue(feature).jsonObject)
        }

        harness.service.importLocalSettings(2, exported)

        val player = harness.read(2, "player_settings")
        assertEquals("LARGE", player[stringPreferencesKey("subtitle_size")])
        // An import replaces the synced values, so one the source no longer has goes.
        assertNull(player[stringPreferencesKey("stale_synced_value")])
        kept.forEach { (feature, key) ->
            assertEquals("$feature/$key", "target $key", harness.read(2, feature)[stringPreferencesKey(key)])
        }
    }

    @Test
    fun unknownFeaturesTypesAndMalformedValuesAreIgnored() = runBlocking {
        val harness = Harness()
        harness.edit(2, "theme_settings") { this[stringPreferencesKey("accent")] = "BLUE" }
        val blob = buildJsonObject {
            put("feature_from_a_newer_version", buildJsonObject { put("x", typed("string", "y")) })
            put("theme_settings", buildJsonObject {
                put("accent", typed("string", "RED"))
                put("future_type", buildJsonObject { put("type", "color"); put("value", "#fff") })
                put("bad_boolean", typed("boolean", "yes"))
                put("bad_int", typed("int", "many"))
                put("no_type", buildJsonObject { put("value", "1") })
                put("not_an_object", "plain")
                put("good_int", typed("int", "7"))
            })
        }

        harness.service.importLocalSettings(2, blob)

        val theme = harness.read(2, "theme_settings").asMap().mapKeys { it.key.name }
        assertEquals(mapOf("accent" to "RED", "good_int" to 7), theme)
        assertFalse(harness.opened.any { it.second == "feature_from_a_newer_version" })
        // A feature the blob leaves out keeps what the device has.
        harness.edit(2, "tmdb_settings") { this[stringPreferencesKey("language")] = "fr" }
        harness.service.importLocalSettings(2, blob)
        assertEquals("fr", harness.read(2, "tmdb_settings")[stringPreferencesKey("language")])
    }

    @Test
    fun legacyDiscoverSwitchBecomesALocation() = runBlocking {
        val harness = Harness()
        fun legacy(enabled: Boolean) = buildJsonObject {
            put("layout_settings", buildJsonObject { put("search_discover_enabled", typed("boolean", "$enabled")) })
        }
        val discover = stringPreferencesKey("discover_location")

        // Off on the other device turns it off here.
        harness.edit(2, "layout_settings") {
            this[discover] = "IN_SIDEBAR"
            this[stringPreferencesKey("last_non_off_discover_location")] = "IN_SIDEBAR"
        }
        harness.service.importLocalSettings(2, legacy(false))
        assertEquals("OFF", harness.read(2, "layout_settings")[discover])

        // On keeps the place this device already shows it in, and otherwise restores the last one.
        harness.edit(3, "layout_settings") { this[discover] = "IN_SIDEBAR" }
        harness.service.importLocalSettings(3, legacy(true))
        assertEquals("IN_SIDEBAR", harness.read(3, "layout_settings")[discover])

        harness.service.importLocalSettings(2, legacy(true))
        assertEquals("IN_SIDEBAR", harness.read(2, "layout_settings")[discover])

        harness.service.importLocalSettings(4, legacy(true))
        assertEquals("IN_SEARCH", harness.read(4, "layout_settings")[discover])
        assertNull(harness.read(4, "layout_settings")[booleanPreferencesKey("search_discover_enabled")])

        // A well-formed new key wins over the legacy switch.
        harness.service.importLocalSettings(4, buildJsonObject {
            put("layout_settings", buildJsonObject {
                put("search_discover_enabled", typed("boolean", "false"))
                put("discover_location", typed("string", "IN_SIDEBAR"))
            })
        })
        assertEquals("IN_SIDEBAR", harness.read(4, "layout_settings")[discover])
    }

    @Test
    fun pullAppliesARemoteBlobOnlyWhenItDiffers() = runBlocking {
        val backend = FakeBackend()
        val harness = Harness(backend)
        harness.edit(1, "theme_settings") { this[stringPreferencesKey("accent")] = "BLUE" }
        harness.edit(1, "player_settings") { this[stringPreferencesKey("decoder_priority")] = "PREFER_DEVICE" }

        backend.remote = blobOf("theme_settings" to buildJsonObject { put("accent", typed("string", "BLUE")) })
        assertFalse(harness.service.pullCurrentProfileFromRemote().getOrThrow())

        backend.remote = blobOf(
            "theme_settings" to buildJsonObject { put("accent", typed("string", "GREEN")) },
            "player_settings" to buildJsonObject { put("decoder_priority", typed("string", "PREFER_APP")) }
        )
        assertTrue(harness.service.pullCurrentProfileFromRemote().getOrThrow())
        assertEquals("GREEN", harness.read(1, "theme_settings")[stringPreferencesKey("accent")])
        assertEquals("PREFER_DEVICE", harness.read(1, "player_settings")[stringPreferencesKey("decoder_priority")])

        backend.remote = null
        assertFalse(harness.service.pullCurrentProfileFromRemote().getOrThrow())
        assertEquals("GREEN", harness.read(1, "theme_settings")[stringPreferencesKey("accent")])
    }

    @Test
    fun pushSendsSyncedKeysAndAppliesWhatTheServerMerged() = runBlocking {
        val backend = FakeBackend()
        val harness = Harness(backend)
        harness.edit(1, "theme_settings") { this[stringPreferencesKey("accent")] = "BLUE" }
        harness.edit(1, "mdblist_settings") { this[stringPreferencesKey("mdblist_api_key")] = "secret" }
        backend.merged = blobOf(
            "theme_settings" to buildJsonObject {
                put("accent", typed("string", "BLUE"))
                put("clock", typed("boolean", "true"))
            }
        )

        harness.service.pushCurrentProfileToRemote().getOrThrow()

        val pushed = backend.pushed.single().getValue("features").jsonObject
        assertEquals(syncedFeatures.toSet(), pushed.keys)
        assertFalse("mdblist_api_key" in pushed.getValue("mdblist_settings").jsonObject)
        assertEquals(true, harness.read(1, "theme_settings")[booleanPreferencesKey("clock")])
        assertEquals("secret", harness.read(1, "mdblist_settings")[stringPreferencesKey("mdblist_api_key")])
    }

    @Test
    fun copyingAProfileTakesItsSettingsAndItsKeysOnlyWhenAsked() = runBlocking {
        val harness = Harness()
        harness.edit(1, "theme_settings") { this[stringPreferencesKey("accent")] = "RED" }
        harness.edit(1, "mdblist_settings") { this[stringPreferencesKey("mdblist_api_key")] = "source-key" }
        harness.edit(1, "animeskip_settings") { this[stringPreferencesKey("animeskip_client_id")] = "source-id" }
        harness.edit(1, "player_settings") { this[stringPreferencesKey("decoder_priority")] = "PREFER_APP" }
        harness.edit(2, "player_settings") { this[stringPreferencesKey("decoder_priority")] = "PREFER_DEVICE" }
        val key = stringPreferencesKey("mdblist_api_key")
        val clientId = stringPreferencesKey("animeskip_client_id")

        harness.service.copyProfileSetup(1, 2).getOrThrow()
        assertEquals("RED", harness.read(2, "theme_settings")[stringPreferencesKey("accent")])
        assertEquals("PREFER_DEVICE", harness.read(2, "player_settings")[stringPreferencesKey("decoder_priority")])
        assertNull(harness.read(2, "mdblist_settings")[key])

        // Asked to, the keys go too, but never over one the target already has.
        harness.edit(3, "animeskip_settings") { this[clientId] = "target-id" }
        harness.service.copyProfileSetup(1, 3, copyProviderCredentials = true).getOrThrow()
        assertEquals("source-key", harness.read(3, "mdblist_settings")[key])
        assertEquals("target-id", harness.read(3, "animeskip_settings")[clientId])

        // A profile can't be copied onto itself or from one that doesn't exist.
        assertTrue(harness.service.copyProfileSetup(1, 1).isFailure)
        assertTrue(harness.service.copyProfileSetup(9, 2).isFailure)
    }

    @Test
    fun theHomeLayoutABackupCarriesRoundTrips() = runBlocking {
        val harness = Harness()
        assertNull(harness.service.exportHomeLayout(1))

        harness.edit(1, "layout_settings") {
            this[stringPreferencesKey("home_catalog_order_keys")] = """["a","b"]"""
            this[stringPreferencesKey("custom_catalog_titles")] = """{"a":"Mine"}"""
            this[stringPreferencesKey("disabled_home_catalog_keys")] = " "
            this[stringPreferencesKey("accent")] = "not a layout key"
        }
        val layout = harness.service.exportHomeLayout(1)!!
        // Blank values and other layout settings stay out.
        assertEquals(setOf("home_catalog_order_keys", "custom_catalog_titles"), layout.keys)

        harness.edit(2, "layout_settings") { this[stringPreferencesKey("disabled_home_catalog_keys")] = """["c"]""" }
        harness.service.importHomeLayout(2, layout)
        val imported = harness.read(2, "layout_settings")
        assertEquals("""["a","b"]""", imported[stringPreferencesKey("home_catalog_order_keys")])
        assertEquals("""{"a":"Mine"}""", imported[stringPreferencesKey("custom_catalog_titles")])
        // A key the backup doesn't have is left as it was.
        assertEquals("""["c"]""", imported[stringPreferencesKey("disabled_home_catalog_keys")])
    }

    @Test
    fun aStoreResetByCorruptionIsLeftOutUntilThePullRefillsIt() = runBlocking {
        val backend = FakeBackend()
        val harness = Harness(backend)
        harness.edit(1, "theme_settings") { this[stringPreferencesKey("accent")] = "BLUE" }
        harness.resets += 1 to "player_settings"

        // Empty after the reset: exported, it would read as "every key removed" and wipe the copy
        // on the website and every other TV (#615). Left out, the merge keeps the other side's.
        val exported = harness.service.exportLocalSettings(1)
        assertFalse("player_settings" in exported)
        assertTrue("theme_settings" in exported)

        backend.remote = blobOf(
            "theme_settings" to buildJsonObject { put("accent", typed("string", "BLUE")) },
            "player_settings" to buildJsonObject { put("subtitle_size", typed("string", "LARGE")) }
        )
        assertTrue(harness.service.pullCurrentProfileFromRemote().getOrThrow())

        assertEquals("LARGE", harness.read(1, "player_settings")[stringPreferencesKey("subtitle_size")])
        assertFalse(1 to "player_settings" in harness.resets)
        assertTrue("player_settings" in harness.service.exportLocalSettings(1))
    }

    @Test
    fun theMergedBlobIsCommittedOnlyOnceTheTvHoldsIt() = runBlocking {
        val backend = FakeBackend()
        val harness = Harness(backend)
        harness.edit(1, "theme_settings") { this[stringPreferencesKey("accent")] = "BLUE" }
        val merged = blobOf("theme_settings" to buildJsonObject { put("accent", typed("string", "GREEN")) })
        backend.merged = merged
        backend.onCommit = { harness.read(1, "theme_settings")[stringPreferencesKey("accent")] }

        harness.service.pushCurrentProfileToRemote().getOrThrow()
        // The merge base is recorded after the apply, never before (#621).
        assertEquals(listOf<Any?>("GREEN"), backend.commits)

        backend.remote = merged
        harness.service.pullCurrentProfileFromRemote().getOrThrow()
        assertEquals(2, backend.commits.size)

        // An apply that fails leaves the old base, so the next merge takes the website's values again.
        harness.failWrites = true
        backend.remote = blobOf("theme_settings" to buildJsonObject { put("accent", typed("string", "RED")) })
        assertTrue(harness.service.pullCurrentProfileFromRemote().isFailure)
        assertEquals(2, backend.commits.size)
    }

    private fun typed(type: String, value: String) = buildJsonObject {
        put("type", type)
        put("value", value)
    }

    private fun blobOf(vararg features: Pair<String, JsonObject>) = buildJsonObject {
        put("version", 1)
        put("features", JsonObject(features.toMap()))
    }

    private class FakeBackend : SyncBackend by mockk(relaxed = true) {
        var remote: JsonObject? = null
        var merged: JsonObject? = null
        val pushed = mutableListOf<JsonObject>()
        var onCommit: suspend () -> Any? = { null }
        val commits = mutableListOf<Any?>()

        override suspend fun commitSettings(profileId: Int) {
            commits += onCommit()
        }

        override suspend fun pullSettings(profileId: Int, local: suspend () -> JsonObject): Result<JsonObject?> =
            Result.success(remote)

        override suspend fun pushSettings(profileId: Int, blob: JsonObject): Result<JsonObject?> {
            pushed += blob
            return Result.success(merged)
        }
    }

    /** In-memory DataStores per profile and feature, behind a mocked [ProfileDataStoreFactory]. */
    private class Harness(backend: SyncBackend? = null) {
        private val stores = ConcurrentHashMap<Pair<Int, String>, MemoryStore>()
        val opened: Set<Pair<Int, String>> get() = stores.keys

        /** Stores reset to empty after corruption, as [ProfileDataStoreFactory] marks them. */
        val resets: MutableSet<Pair<Int, String>> = ConcurrentHashMap.newKeySet()

        /** Makes every store refuse writes, as a full or failing disk would. */
        var failWrites = false

        private val factory = mockk<ProfileDataStoreFactory> {
            every { get(any(), any()) } answers { store(firstArg(), secondArg()) }
            every { corruptedFileNames } returns ConcurrentHashMap.newKeySet()
            every { wasResetAfterCorruption(any(), any()) } answers { (firstArg<Int>() to secondArg<String>()) in resets }
            every { clearCorruptionReset(any(), any()) } answers {
                resets.remove(firstArg<Int>() to secondArg<String>())
                Unit
            }
        }
        private val profileManager = mockk<ProfileManager> {
            every { activeProfileId } returns MutableStateFlow(1)
            every { profiles } returns MutableStateFlow((1..4).map { UserProfile(it, "Profile $it", "#ffffff") })
        }
        // canSync stays false: it only gates the debounced auto-push and importLocalSettings'
        // push, so a slow setup edit can't race an explicit push or pull, which use `active`.
        private val backends = mockk<SyncBackends> {
            every { active } returns backend
            every { canSync } returns false
        }

        val service = ProfileSettingsSyncService(
            profileManager, factory, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), backends
        )

        private fun store(profileId: Int, feature: String) =
            stores.getOrPut(profileId to feature) { MemoryStore { failWrites } }

        suspend fun edit(profileId: Int, feature: String, block: MutablePreferencesScope.() -> Unit) {
            store(profileId, feature).edit { MutablePreferencesScope(it).block() }
        }

        suspend fun read(profileId: Int, feature: String): Preferences = store(profileId, feature).data.first()
    }

    private class MemoryStore(private val failWrites: () -> Boolean = { false }) : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        private val lock = Mutex()
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            lock.withLock {
                if (failWrites()) throw java.io.IOException("disk full")
                transform(state.value).also { state.value = it }
            }
    }

    /** Lets the value table above read as assignments. */
    private class MutablePreferencesScope(private val prefs: androidx.datastore.preferences.core.MutablePreferences) {
        operator fun <T> set(key: Preferences.Key<T>, value: T) {
            prefs[key] = value
        }
    }
}
