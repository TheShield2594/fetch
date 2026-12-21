package com.fetch.tv.core.livetv

import com.fetch.tv.core.parental.ParentalControls
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one-time offer to turn on Live TV (#1681). Live TV is off by default, so someone who
 * installs an addon with live channels would see nothing of them, and nothing would say why.
 */
@Singleton
class LiveTvOffer @Inject constructor(
    repository: LiveTvRepository,
    private val settings: LiveTvSettingsDataStore,
    parentalControls: ParentalControls
) {
    /** The name of the live-TV addon to make the offer for, or null when there is none to make. */
    val addonName: Flow<String?> = combine(
        repository.addonSources,
        settings.offerPending,
        parentalControls.activeProfileRestricted
    ) { sources, pending, restricted -> offerFor(sources, pending, restricted) }
        .distinctUntilChanged()

    suspend fun turnOn() {
        settings.setEnabled(true)
        settings.setOffered()
    }

    /** Turned down, or taken to the settings instead. */
    suspend fun answered() = settings.setOffered()

    companion object {
        /** A null [restricted] means the profile's limits aren't read yet: nothing is offered until they are. */
        internal fun offerFor(sources: List<LiveTvSource.AddonCatalog>, pending: Boolean, restricted: Boolean?): String? =
            if (pending && restricted == false) sources.firstOrNull()?.addon?.displayName else null
    }
}
