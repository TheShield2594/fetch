package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings changed on an Apple TV that isn't signed in to a website stay on it, as on the Android TV. */
class UnpairedSettingsKitTest {

    private fun kit(scope: TestScope, files: MemoryFiles = MemoryFiles(), secrets: MemorySecrets = MemorySecrets()) =
        FetchKit(AddonClient(AddonTransport { AddonHttpResponse(404, "") }), scope, files, secrets, HttpTransport { error("offline") }, "Apple TV")

    private fun <T : Any> await(scope: TestScope, call: ((T?, String?) -> Unit) -> FetchRequest): T? {
        var result: T? = null
        call { value, _ -> result = value }
        scope.testScheduler.advanceUntilIdle()
        return result
    }

    @Test
    fun `layout and TMDB settings and API keys are kept here while unpaired`() {
        val scope = TestScope()
        val files = MemoryFiles()
        val secrets = MemorySecrets()
        val kit = kit(scope, files, secrets)
        assertTrue(kit.layoutSettings().posterLabels)
        assertEquals(true, await<Boolean>(scope) { kit.setSyncedToggle("layout_settings", "poster_labels_enabled", false, it) })
        assertFalse(kit.layoutSettings().posterLabels)
        assertEquals(true, await<Boolean>(scope) { kit.setSyncedToggle("tmdb_settings", "tmdb_enabled", true, it) })
        assertTrue(kit.syncedSettings("tmdb").first().rows.first().on)

        assertNull(kit.providerKeyValue(ProviderKeyNames.TMDB))
        assertEquals(true, await<Boolean>(scope) { kit.setProviderKey(ProviderKeyNames.TMDB, " tmdb-key ", it) })
        assertEquals("tmdb-key", kit.providerKeyValue(ProviderKeyNames.TMDB))
        // In the Keychain, not in the profile's files.
        assertTrue(files.values.values.none { "tmdb-key" in it })

        // Kept across launches.
        val again = kit(TestScope(), files, secrets)
        assertFalse(again.layoutSettings().posterLabels)
        assertEquals("tmdb-key", again.providerKeyValue(ProviderKeyNames.TMDB))
    }

    @Test
    fun `tracking sources aren't offered unpaired`() {
        val scope = TestScope()
        val kit = kit(scope)
        assertTrue(kit.syncedSettings("tracking").isEmpty())
        assertEquals(false, await<Boolean>(scope) { kit.setSyncedChoice("trakt_settings", "watch_progress_source", "SIMKL", it) })
    }

    @Test
    fun `MDBList's ratings are listed and moved in the profile's order`() {
        val scope = TestScope()
        val kit = kit(scope)
        val before = kit.syncedSettings("mdblist")[1].rows.map { it.key }
        assertEquals("mdblist_show_imdb", before.first())
        assertEquals(true, await<Boolean>(scope) { kit.moveMdbListRating("trakt", -1, it) })
        assertEquals(listOf("mdblist_show_trakt", "mdblist_show_imdb"), kit.syncedSettings("mdblist")[1].rows.map { it.key }.take(2))
    }
}
