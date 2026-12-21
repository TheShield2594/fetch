package com.fetch.tv.core.livetv

import com.fetch.tv.core.parental.ParentalControls
import com.fetch.tv.core.profile.ProfileManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one-time offer to turn on Live TV (#1681). Live TV is off by default, so someone who
 * installs an addon with live channels would see nothing of them, and nothing would say why.
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvOffer @Inject constructor(
    repository: LiveTvRepository,
    private val settings: LiveTvSettingsDataStore,
    parentalControls: ParentalControls,
    profileManager: ProfileManager
) {
    /** An offer for the live-TV addon [addonName], made to [profileId]: the answer is that profile's, whoever is active by then. */
    data class Offer(val profileId: Int, val addonName: String)

    /** The offer to make to the active profile, or null when there is none. */
    val current: Flow<Offer?> = profileManager.activeProfileId.flatMapLatest { profileId ->
        combine(
            repository.addonSources,
            settings.offerPending(profileId),
            parentalControls.profileRestricted(profileId)
        ) { sources, pending, restricted ->
            // Null: the profile's limits aren't read yet, and nothing is offered until they are.
            if (pending && restricted == false) sources.firstOrNull()?.let { Offer(profileId, it.addon.displayName) } else null
        }
    }.distinctUntilChanged()

    suspend fun turnOn(offer: Offer) = settings.answerOffer(offer.profileId, turnOn = true)

    /** Turned down, or taken to the settings instead. */
    suspend fun answered(offer: Offer) = settings.answerOffer(offer.profileId, turnOn = false)
}
