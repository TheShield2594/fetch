package com.fetch.tv.data.website

import com.fetch.tv.data.website.FetchProviderKeys.fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FetchProviderKeysTest {
    /** A TV: it has no TMDB key setting of its own. */
    private val tv = listOf(FetchProviderKeys.MDBLIST, FetchProviderKeys.ANIME_SKIP, FetchProviderKeys.INTRODB)

    private fun base(vararg keys: Pair<String, String>) = keys.toMap().mapValues { fingerprint(it.value) }

    @Test
    fun `a newly paired device takes the website's keys for the settings it has and sends nothing`() {
        val remote = mapOf("tmdb_api_key" to "t", "mdblist_api_key" to "m", "introdb_api_key" to "i")
        val merged = FetchProviderKeys.merge(emptyMap(), remote, base = null, names = tv)
        assertEquals(mapOf("mdblist_api_key" to "m", "introdb_api_key" to "i"), merged.local)
        assertFalse(merged.push)
        assertEquals(base("mdblist_api_key" to "m", "introdb_api_key" to "i"), merged.base)
    }

    @Test
    fun `a key this device has no setting for is neither taken nor removed`() {
        val merged = FetchProviderKeys.merge(
            local = mapOf("mdblist_api_key" to "new"),
            remote = mapOf("tmdb_api_key" to "desktop-only", "mdblist_api_key" to "old"),
            base = base("mdblist_api_key" to "old"),
            names = tv,
        )
        assertEquals(mapOf("mdblist_api_key" to "new"), merged.local)
        assertEquals(mapOf("tmdb_api_key" to "desktop-only", "mdblist_api_key" to "new"), merged.remote)
        assertTrue(merged.push)
    }

    @Test
    fun `a key cleared here is removed there, one removed there is cleared here, and a first sync clears nothing`() {
        val both = FetchProviderKeys.merge(
            local = mapOf("animeskip_client_id" to "a"),
            remote = mapOf("mdblist_api_key" to "m"),
            base = base("mdblist_api_key" to "m", "animeskip_client_id" to "a"),
            names = tv,
        )
        assertEquals(emptyMap<String, String>(), both.local)
        assertEquals(emptyMap<String, String>(), both.remote)

        val first = FetchProviderKeys.merge(mapOf("animeskip_client_id" to "a"), mapOf("mdblist_api_key" to "m"), null, tv)
        assertEquals(mapOf("mdblist_api_key" to "m", "animeskip_client_id" to "a"), first.local)
        assertTrue(first.push)
    }

    @Test
    fun `a blank key is no key, and keys the website can't decrypt are saved again`() {
        val blank = FetchProviderKeys.merge(mapOf("mdblist_api_key" to "  "), emptyMap(), emptyMap(), tv)
        assertEquals(emptyMap<String, String>(), blank.local)
        assertFalse(blank.push)

        // A blank key on the website doesn't replace a real one here, and is tidied away.
        val blankThere = FetchProviderKeys.merge(mapOf("mdblist_api_key" to "m"), mapOf("mdblist_api_key" to "  "), null, tv)
        assertEquals(mapOf("mdblist_api_key" to "m"), blankThere.local)
        assertEquals(mapOf("mdblist_api_key" to "m"), blankThere.remote)
        assertTrue(blankThere.push)

        val unreadable = FetchProviderKeys.merge(mapOf("mdblist_api_key" to "m"), emptyMap(), base("mdblist_api_key" to "m"), tv, remoteReadable = false)
        assertEquals(mapOf("mdblist_api_key" to "m"), unreadable.local)
        assertTrue(unreadable.push)
    }
}
