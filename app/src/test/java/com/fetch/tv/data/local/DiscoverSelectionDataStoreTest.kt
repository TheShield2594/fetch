package com.fetch.tv.data.local

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fetch.tv.core.profile.ProfileManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** How Discover's stored Hide watched reads back, including what the writer before it left. */
class DiscoverSelectionDataStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val preferences by lazy {
        PreferenceDataStoreFactory.create(scope = scope) { folder.root.resolve("discover.preferences_pb") }
    }

    private val store by lazy {
        val factory = mockk<ProfileDataStoreFactory> { every { get(any(), any()) } returns preferences }
        val profiles = mockk<ProfileManager> { every { currentProfileId() } returns 1 }
        DiscoverSelectionDataStore(factory, profiles)
    }

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a type never saved has no Hide watched choice`() = runBlocking {
        assertNull(store.getFilters("movie").hideWatched)
    }

    @Test
    fun `Hide watched saved on or off reads back as saved`() = runBlocking {
        store.setFilters(StoredDiscoverFilters(hideWatched = false), "movie")
        store.setFilters(StoredDiscoverFilters(hideWatched = true), "series")
        assertEquals(false, store.getFilters("movie").hideWatched)
        assertEquals(true, store.getFilters("series").hideWatched)
    }

    @Test
    fun `a type the old writer saved without Hide watched had it off`() = runBlocking {
        // The writer before this one stored Hide watched only when on, and marked the type saved.
        preferences.edit {
            it[stringPreferencesKey("stored:movie")] = "1"
            it[stringPreferencesKey("sort:movie")] = "RATING"
        }
        assertEquals(false, store.getFilters("movie").hideWatched)
        assertNull(store.getFilters("series").hideWatched)
    }
}
