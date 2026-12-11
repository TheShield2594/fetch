package com.fetch.tv.core.tracking

import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.data.local.ContinueWatchingEnrichmentCache
import com.fetch.tv.data.local.TraktSettingsDataStore
import com.fetch.tv.data.local.WatchProgressPreferences
import com.fetch.tv.data.local.WatchProgressSource
import com.fetch.tv.data.local.WatchedItemsPreferences
import com.fetch.tv.data.local.WatchedSeriesStateHolder
import com.fetch.tv.domain.model.LibrarySourceMode
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
class TrackingSourceController @Inject constructor(
    private val settingsDataStore: TraktSettingsDataStore,
    private val progressProviders: TrackingProgressProviderRegistry,
    private val libraryProviders: TrackingLibraryProviderRegistry,
    private val watchedItemsPreferences: WatchedItemsPreferences,
    private val watchProgressPreferences: WatchProgressPreferences,
    private val watchedSeriesStateHolder: WatchedSeriesStateHolder,
    private val continueWatchingEnrichmentCache: ContinueWatchingEnrichmentCache,
    private val profileManager: ProfileManager
) {
    val watchProgressSource = settingsDataStore.watchProgressSource
    val librarySourceMode = settingsDataStore.librarySourceMode

    private val mutationMutex = Mutex()

    suspend fun selectWatchProgressSource(source: WatchProgressSource) {
        val profileId = profileManager.activeProfileId.value
        mutationMutex.withLock {
            if (profileManager.activeProfileId.value != profileId) return
            settingsDataStore.setRememberedWatchProgressSource(null, profileId)
            if (settingsDataStore.getWatchProgressSource(profileId) == source) return
            settingsDataStore.setWatchProgressSource(source, profileId)
            switchLocalWatchProgressSource(source, profileId)
        }
    }

    suspend fun selectLibrarySourceMode(mode: LibrarySourceMode) {
        val profileId = profileManager.activeProfileId.value
        mutationMutex.withLock {
            if (profileManager.activeProfileId.value != profileId) return
            settingsDataStore.setRememberedLibrarySourceMode(null, profileId)
            if (settingsDataStore.getLibrarySourceMode(profileId) == mode) return
            settingsDataStore.setLibrarySourceMode(mode, profileId)
            switchLocalLibrarySourceMode(mode, profileId)
        }
    }

    /**
     * Brings this device in line with what is signed in here. The stored choice is the profile's
     * and syncs to the website and the profile's other devices, so a provider that isn't signed in
     * on this device never overwrites it: this device falls back to Fetch sync (or its own library)
     * by itself, as every reader of the choice already does, and switches back when the provider is
     * signed in again. Writing the fallback made devices flip each other's choice: a TV without
     * Trakt turned a Trakt profile into Fetch sync everywhere, until a TV with Trakt turned it back.
     *
     * A fallback stored by an older build (Fetch sync, with the provider remembered) is still
     * restored once that provider is signed in.
     */
    suspend fun reconcileConnectedProviders(
        connectedProviderIds: Set<TrackingProviderId>
    ): TrackingSourceSelection = mutationMutex.withLock {
        val profileId = profileManager.activeProfileId.value
        val stored = TrackingSourceSelection(
            watchProgressSource = settingsDataStore.getWatchProgressSource(profileId),
            librarySourceMode = settingsDataStore.getLibrarySourceMode(profileId)
        )
        val rememberedProgress = settingsDataStore.getRememberedWatchProgressSource(profileId)
        val rememberedLibrary = settingsDataStore.getRememberedLibrarySourceMode(profileId)
        val requested = TrackingSourceSelection(
            watchProgressSource = rememberedProgress?.takeIf {
                stored.watchProgressSource == WatchProgressSource.FETCH_SYNC && it.providerId in connectedProviderIds
            } ?: stored.watchProgressSource,
            librarySourceMode = rememberedLibrary?.takeIf {
                stored.librarySourceMode == LibrarySourceMode.LOCAL && it.providerId in connectedProviderIds
            } ?: stored.librarySourceMode
        )
        val effective = effectiveTrackingSourceSelection(requested, connectedProviderIds)
        // What this device was using before any restoration below: the baseline when no applied
        // source has been recorded yet (first run with this build).
        val previouslyEffective = effectiveTrackingSourceSelection(stored, connectedProviderIds)
        if (profileManager.activeProfileId.value != profileId) return@withLock effective

        // The source first, then the remembered one: interrupted in between, a stale remembered
        // source is harmless (it is only read while the source is Fetch sync), but a cleared one
        // with the source not yet restored would lose the choice for good.
        if (requested.watchProgressSource != stored.watchProgressSource) {
            settingsDataStore.setWatchProgressSource(requested.watchProgressSource, profileId)
            settingsDataStore.setRememberedWatchProgressSource(null, profileId)
        }
        val appliedProgress = settingsDataStore.getAppliedWatchProgressSource(profileId)
        // First run with this build: the source in use before this reconcile is the baseline, so
        // restoring an older build's fallback still switches (and clears) the local caches.
        val baselineProgress = appliedProgress ?: previouslyEffective.watchProgressSource
        if (baselineProgress == effective.watchProgressSource) {
            if (appliedProgress == null) {
                settingsDataStore.setAppliedWatchProgressSource(effective.watchProgressSource, profileId)
            }
        } else {
            switchLocalWatchProgressSource(effective.watchProgressSource, profileId)
        }

        if (requested.librarySourceMode != stored.librarySourceMode) {
            settingsDataStore.setLibrarySourceMode(requested.librarySourceMode, profileId)
            settingsDataStore.setRememberedLibrarySourceMode(null, profileId)
        }
        val appliedLibrary = settingsDataStore.getAppliedLibrarySourceMode(profileId)
        val baselineLibrary = appliedLibrary ?: previouslyEffective.librarySourceMode
        if (baselineLibrary == effective.librarySourceMode) {
            if (appliedLibrary == null) {
                settingsDataStore.setAppliedLibrarySourceMode(effective.librarySourceMode, profileId)
            }
        } else {
            switchLocalLibrarySourceMode(effective.librarySourceMode, profileId)
        }
        effective
    }

    /** Switches this device's caches to [source], the source it now reads progress from. */
    private suspend fun switchLocalWatchProgressSource(source: WatchProgressSource, profileId: Int) {
        settingsDataStore.setAppliedWatchProgressSource(source, profileId)
        if (profileManager.activeProfileId.value != profileId) return
        continueWatchingEnrichmentCache.saveInProgressSnapshot(emptyList(), force = true)
        continueWatchingEnrichmentCache.saveNextUpSnapshot(emptyList(), force = true)
        val provider = source.providerId?.let(progressProviders::provider)
        if (provider != null) {
            if (provider.clearsLocalProgressOnSelection) {
                watchProgressPreferences.clearAllPreservingNonTraktIds(profileId) { contentId ->
                    provider.retainsLocalProgress(contentId)
                }
            }
            watchedItemsPreferences.clearAll(profileId)
            watchedSeriesStateHolder.update(emptySet())
            provider.refresh(TrackingRefreshIntent.USER_INITIATED)
        }
    }

    private suspend fun switchLocalLibrarySourceMode(mode: LibrarySourceMode, profileId: Int) {
        settingsDataStore.setAppliedLibrarySourceMode(mode, profileId)
        if (profileManager.activeProfileId.value != profileId) return
        mode.providerId?.let(libraryProviders::provider)?.refresh(TrackingRefreshIntent.USER_INITIATED)
    }
}
