package com.fetch.desktop.sync

import com.fetch.desktop.data.DesktopSettings
import com.fetch.desktop.data.PlayerExtras
import com.fetch.desktop.data.PlayerSettings
import com.fetch.desktop.mdblist.MdbListSettings
import com.fetch.desktop.sync.ProviderKeySync.fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ProviderKeySyncTest {
    private fun base(vararg keys: Pair<String, String>) = keys.toMap().mapValues { fingerprint(it.value) }

    @Test
    fun `settings give their keys by name and take them back`() {
        val settings = DesktopSettings(
            tmdbApiKey = " tmdb ",
            mdblist = MdbListSettings(enabled = true, apiKey = "mdb"),
            player = PlayerSettings(extras = PlayerExtras(animeSkipClientId = "skip"), introDbApiKey = ""),
        )
        val keys = ProviderKeySync.keysOf(settings)
        assertEquals(mapOf("tmdb_api_key" to "tmdb", "mdblist_api_key" to "mdb", "animeskip_client_id" to "skip"), keys)

        val applied = ProviderKeySync.applyTo(DesktopSettings(tmdbApiKey = "old", mdblist = MdbListSettings(enabled = true)), keys + ("introdb_api_key" to "intro"))
        assertEquals("tmdb", applied.tmdbApiKey)
        assertEquals(MdbListSettings(enabled = true, apiKey = "mdb"), applied.mdblist)
        assertEquals("skip", applied.player.extras.animeSkipClientId)
        assertEquals("intro", applied.player.introDbApiKey)
        // A name the website no longer has is cleared.
        assertNull(ProviderKeySync.applyTo(applied, emptyMap()).tmdbApiKey)
    }

    @Test
    fun `a first sync clears nothing - the website's keys win and this computer's fill in the rest`() {
        val merged = ProviderKeySync.merge(
            local = mapOf("tmdb_api_key" to "mine", "introdb_api_key" to "intro"),
            remote = mapOf("tmdb_api_key" to "theirs", "mdblist_api_key" to "mdb"),
            base = null,
        )
        assertEquals(mapOf("tmdb_api_key" to "theirs", "mdblist_api_key" to "mdb", "introdb_api_key" to "intro"), merged.local)
        assertEquals(merged.local, merged.remote)
        assertTrue(merged.push)
        assertEquals(base("tmdb_api_key" to "theirs", "mdblist_api_key" to "mdb", "introdb_api_key" to "intro"), merged.base)
    }

    @Test
    fun `a key changed here goes to the website and one changed there comes here`() {
        val merged = ProviderKeySync.merge(
            local = mapOf("tmdb_api_key" to "new-here", "mdblist_api_key" to "same"),
            remote = mapOf("tmdb_api_key" to "old", "mdblist_api_key" to "new-there"),
            base = base("tmdb_api_key" to "old", "mdblist_api_key" to "same"),
        )
        assertEquals(mapOf("tmdb_api_key" to "new-here", "mdblist_api_key" to "new-there"), merged.local)
        assertTrue(merged.push)
    }

    @Test
    fun `a key cleared here is removed from the website and one removed there is cleared here`() {
        val merged = ProviderKeySync.merge(
            local = mapOf("mdblist_api_key" to "mdb"),
            remote = mapOf("tmdb_api_key" to "tmdb"),
            base = base("tmdb_api_key" to "tmdb", "mdblist_api_key" to "mdb"),
        )
        assertEquals(emptyMap<String, String>(), merged.local)
        assertEquals(emptyMap<String, String>(), merged.remote)
        assertTrue(merged.push)
    }

    @Test
    fun `nothing changed is nothing to save, and keys only a TV has are kept`() {
        val remote = mapOf("tmdb_api_key" to "tmdb", "tv_only_key" to "x")
        val same = ProviderKeySync.merge(mapOf("tmdb_api_key" to "tmdb"), remote, base("tmdb_api_key" to "tmdb"))
        assertFalse(same.push)
        assertEquals(mapOf("tmdb_api_key" to "tmdb"), same.local)

        val changed = ProviderKeySync.merge(mapOf("tmdb_api_key" to "new"), remote, base("tmdb_api_key" to "tmdb"))
        assertEquals(mapOf("tv_only_key" to "x", "tmdb_api_key" to "new"), changed.remote)
    }

    @Test
    fun `keys the website can't decrypt are saved again, not taken as removed`() {
        val merged = ProviderKeySync.merge(
            local = mapOf("tmdb_api_key" to "tmdb"),
            remote = emptyMap(),
            base = base("tmdb_api_key" to "tmdb"),
            remoteReadable = false,
        )
        assertEquals(mapOf("tmdb_api_key" to "tmdb"), merged.local)
        assertTrue(merged.push)
        assertFalse(ProviderKeySync.merge(emptyMap(), emptyMap(), null, remoteReadable = false).push)
    }

    @Test
    fun `a key changed here while a sync was on its way keeps its newer value`() {
        val read = mapOf("tmdb_api_key" to "first", "mdblist_api_key" to "old")
        val merged = mapOf("tmdb_api_key" to "first", "mdblist_api_key" to "from-website", "introdb_api_key" to "idb")
        val now = mapOf("tmdb_api_key" to "second", "mdblist_api_key" to "old")
        assertEquals(
            mapOf("tmdb_api_key" to "second", "mdblist_api_key" to "from-website", "introdb_api_key" to "idb"),
            ProviderKeySync.afterSync(now, read, merged)
        )
        // Cleared here meanwhile: stays cleared.
        assertEquals(emptyMap<String, String>(), ProviderKeySync.afterSync(emptyMap(), mapOf("tmdb_api_key" to "first"), mapOf("tmdb_api_key" to "first")))
    }

    @Test
    fun `the base is kept per website profile and holds no key`() {
        val file = File(Files.createTempDirectory("keys").toFile(), "synced-keys.json")
        val store = ProviderKeyBaseStore(file)
        val scope = ProviderKeyBaseStore.scope("http://web.test", "profile-a")
        assertNull(store.load(scope))
        store.save(scope, base("tmdb_api_key" to "super-secret-key"))
        assertEquals(base("tmdb_api_key" to "super-secret-key"), store.load(scope))
        // Another website, or another account's profile on the same one, starts over.
        assertNull(store.load(ProviderKeyBaseStore.scope("http://other.test", "profile-a")))
        assertNull(store.load(ProviderKeyBaseStore.scope("http://web.test", "profile-b")))
        assertFalse(file.readText().contains("super-secret-key"))
    }
}
