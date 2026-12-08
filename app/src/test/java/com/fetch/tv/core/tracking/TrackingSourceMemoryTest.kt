package com.fetch.tv.core.tracking

import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.data.local.TraktSettingsDataStore
import com.fetch.tv.data.local.WatchProgressSource
import com.fetch.tv.domain.model.LibrarySourceMode
import com.fetch.tv.data.local.ContinueWatchingEnrichmentCache
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackingSourceMemoryTest {
    private class Stored(
        var progress: WatchProgressSource,
        var library: LibrarySourceMode,
        var rememberedProgress: WatchProgressSource? = null,
        var rememberedLibrary: LibrarySourceMode? = null,
        var appliedProgress: WatchProgressSource? = null,
        var appliedLibrary: LibrarySourceMode? = null
    )

    @Test
    fun `logging out falls back on this device without overwriting the profile's choice`() = runTest {
        val stored = Stored(
            WatchProgressSource.TRAKT,
            LibrarySourceMode.TRAKT,
            appliedProgress = WatchProgressSource.TRAKT,
            appliedLibrary = LibrarySourceMode.TRAKT
        )
        val controller = controller(stored)

        val loggedOut = controller.reconcileConnectedProviders(emptySet())
        assertEquals(WatchProgressSource.FETCH_SYNC, loggedOut.watchProgressSource)
        assertEquals(LibrarySourceMode.LOCAL, loggedOut.librarySourceMode)
        // The synced choice stays, so other devices signed in to Trakt keep using it.
        assertEquals(WatchProgressSource.TRAKT, stored.progress)
        assertEquals(LibrarySourceMode.TRAKT, stored.library)
        assertNull(stored.rememberedProgress)
        assertEquals(WatchProgressSource.FETCH_SYNC, stored.appliedProgress)
        assertEquals(LibrarySourceMode.LOCAL, stored.appliedLibrary)

        val loggedIn = controller.reconcileConnectedProviders(setOf(TrackingProviderId.TRAKT))
        assertEquals(WatchProgressSource.TRAKT, loggedIn.watchProgressSource)
        assertEquals(WatchProgressSource.TRAKT, stored.progress)
        assertEquals(WatchProgressSource.TRAKT, stored.appliedProgress)
        assertEquals(LibrarySourceMode.TRAKT, stored.appliedLibrary)
    }

    @Test
    fun `a device without the provider never rewrites the synced choice`() = runTest {
        // Synced in from another device; this one has never applied anything.
        val stored = Stored(WatchProgressSource.TRAKT, LibrarySourceMode.TRAKT)

        val effective = controller(stored).reconcileConnectedProviders(emptySet())

        assertEquals(WatchProgressSource.FETCH_SYNC, effective.watchProgressSource)
        assertEquals(WatchProgressSource.TRAKT, stored.progress)
        assertEquals(LibrarySourceMode.TRAKT, stored.library)
        assertNull(stored.rememberedProgress)
        assertNull(stored.rememberedLibrary)
    }

    @Test
    fun `a fallback stored by an older build is restored when the provider signs in`() = runTest {
        val stored = Stored(
            WatchProgressSource.FETCH_SYNC,
            LibrarySourceMode.LOCAL,
            rememberedProgress = WatchProgressSource.TRAKT,
            rememberedLibrary = LibrarySourceMode.TRAKT,
            appliedProgress = WatchProgressSource.FETCH_SYNC,
            appliedLibrary = LibrarySourceMode.LOCAL
        )

        controller(stored).reconcileConnectedProviders(setOf(TrackingProviderId.TRAKT))

        assertEquals(WatchProgressSource.TRAKT, stored.progress)
        assertEquals(LibrarySourceMode.TRAKT, stored.library)
        assertNull(stored.rememberedProgress)
        assertNull(stored.rememberedLibrary)
        assertEquals(WatchProgressSource.TRAKT, stored.appliedProgress)
        assertEquals(LibrarySourceMode.TRAKT, stored.appliedLibrary)
    }

    @Test
    fun `a fallback stored by an older build switches local caches when no source was applied yet`() = runTest {
        // Upgrade from a build without the applied keys: this device was on Fetch sync.
        val stored = Stored(
            WatchProgressSource.FETCH_SYNC,
            LibrarySourceMode.LOCAL,
            rememberedProgress = WatchProgressSource.TRAKT,
            rememberedLibrary = LibrarySourceMode.TRAKT
        )
        val cache = mockk<ContinueWatchingEnrichmentCache>(relaxed = true)

        controller(stored, cache).reconcileConnectedProviders(setOf(TrackingProviderId.TRAKT))

        assertEquals(WatchProgressSource.TRAKT, stored.progress)
        assertEquals(LibrarySourceMode.TRAKT, stored.library)
        assertEquals(WatchProgressSource.TRAKT, stored.appliedProgress)
        assertEquals(LibrarySourceMode.TRAKT, stored.appliedLibrary)
        // Fetch sync's local progress must not mix into Trakt's.
        coVerify(exactly = 1) { cache.saveInProgressSnapshot(emptyList(), true, any()) }
        coVerify(exactly = 1) { cache.saveNextUpSnapshot(emptyList(), true, any()) }
    }

    @Test
    fun `the first reconcile without an applied source only records the baseline`() = runTest {
        val stored = Stored(WatchProgressSource.TRAKT, LibrarySourceMode.TRAKT)
        val cache = mockk<ContinueWatchingEnrichmentCache>(relaxed = true)

        controller(stored, cache).reconcileConnectedProviders(setOf(TrackingProviderId.TRAKT))

        assertEquals(WatchProgressSource.TRAKT, stored.appliedProgress)
        assertEquals(LibrarySourceMode.TRAKT, stored.appliedLibrary)
        coVerify(exactly = 0) { cache.saveInProgressSnapshot(any(), any(), any()) }
        coVerify(exactly = 0) { cache.saveNextUpSnapshot(any(), any(), any()) }
    }

    @Test
    fun `another provider connecting keeps the fallback and the remembered choice`() = runTest {
        val stored = Stored(
            WatchProgressSource.FETCH_SYNC,
            LibrarySourceMode.LOCAL,
            rememberedProgress = WatchProgressSource.TRAKT,
            rememberedLibrary = LibrarySourceMode.TRAKT
        )

        controller(stored).reconcileConnectedProviders(setOf(TrackingProviderId.SIMKL))

        assertEquals(WatchProgressSource.FETCH_SYNC, stored.progress)
        assertEquals(LibrarySourceMode.LOCAL, stored.library)
        assertEquals(WatchProgressSource.TRAKT, stored.rememberedProgress)
        assertEquals(LibrarySourceMode.TRAKT, stored.rememberedLibrary)
    }

    @Test
    fun `choosing a source by hand forgets the remembered one`() = runTest {
        val stored = Stored(
            WatchProgressSource.FETCH_SYNC,
            LibrarySourceMode.LOCAL,
            rememberedProgress = WatchProgressSource.TRAKT,
            rememberedLibrary = LibrarySourceMode.TRAKT
        )
        val controller = controller(stored)

        controller.selectWatchProgressSource(WatchProgressSource.FETCH_SYNC)
        controller.selectLibrarySourceMode(LibrarySourceMode.LOCAL)
        controller.reconcileConnectedProviders(setOf(TrackingProviderId.TRAKT))

        assertEquals(WatchProgressSource.FETCH_SYNC, stored.progress)
        assertEquals(LibrarySourceMode.LOCAL, stored.library)
        assertNull(stored.rememberedProgress)
        assertNull(stored.rememberedLibrary)
    }

    private fun controller(
        stored: Stored,
        enrichmentCache: ContinueWatchingEnrichmentCache = mockk(relaxed = true)
    ): TrackingSourceController {
        val settings = mockk<TraktSettingsDataStore>(relaxed = true)
        coEvery { settings.getWatchProgressSource(1) } answers { stored.progress }
        coEvery { settings.getLibrarySourceMode(1) } answers { stored.library }
        coEvery { settings.getRememberedWatchProgressSource(1) } answers { stored.rememberedProgress }
        coEvery { settings.getRememberedLibrarySourceMode(1) } answers { stored.rememberedLibrary }
        coEvery { settings.setWatchProgressSource(any(), 1) } answers { stored.progress = firstArg() }
        coEvery { settings.setLibrarySourceMode(any(), 1) } answers { stored.library = firstArg() }
        coEvery { settings.setRememberedWatchProgressSource(any(), 1) } answers { stored.rememberedProgress = firstArg() }
        coEvery { settings.setRememberedLibrarySourceMode(any(), 1) } answers { stored.rememberedLibrary = firstArg() }
        coEvery { settings.getAppliedWatchProgressSource(1) } answers { stored.appliedProgress }
        coEvery { settings.getAppliedLibrarySourceMode(1) } answers { stored.appliedLibrary }
        coEvery { settings.setAppliedWatchProgressSource(any(), 1) } answers { stored.appliedProgress = firstArg() }
        coEvery { settings.setAppliedLibrarySourceMode(any(), 1) } answers { stored.appliedLibrary = firstArg() }
        return TrackingSourceController(
            settings, TrackingProgressProviderRegistry(emptySet()), TrackingLibraryProviderRegistry(emptySet()),
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            enrichmentCache, mockk<ProfileManager> { every { activeProfileId } returns MutableStateFlow(1) }
        )
    }
}
