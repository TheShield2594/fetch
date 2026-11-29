package com.fetch.tv.data.website

import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.data.local.AnimeSkipSettingsDataStore
import com.fetch.tv.data.local.MDBListSettingsDataStore
import com.fetch.tv.data.local.SkipMarkerSettingsDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The API keys typed into this TV (the MDBList key, the Anime-Skip client id and the IntroDB
 * key), kept in step with the profile's other devices through the Fetch website
 * ([FetchProviderKeys]). The profile settings blob still leaves them out: the website stores
 * that readable, and these encrypted.
 *
 * The TV has no TMDB key setting of its own, so one a computer saved is left on the website as
 * it is. The IntroDB key is one for the whole TV rather than per profile: it syncs with
 * whichever profile is active, like the other two.
 */
@Singleton
class ProviderKeySyncService @Inject constructor(
    private val websiteSync: dagger.Lazy<FetchWebsiteSyncService>,
    private val profileManager: ProfileManager,
    private val mdbListSettings: MDBListSettingsDataStore,
    private val animeSkipSettings: AnimeSkipSettingsDataStore,
    private val skipMarkerSettings: SkipMarkerSettingsDataStore
) {
    private val keys: Flow<ProfileKeys> = combine(
        profileManager.activeProfileId,
        mdbListSettings.settings,
        animeSkipSettings.clientId,
        skipMarkerSettings.introDbApiKey
    ) { profileId, mdbList, animeSkipClientId, introDbApiKey ->
        ProfileKeys(profileId, providerKeysOf(mdbList.apiKey, animeSkipClientId, introDbApiKey))
    }.distinctUntilChanged()

    /** Emits when a key changes on this TV (or the profile does), after the ones it starts with. */
    val localChanges: Flow<Unit> = keys.drop(1).map { }

    /**
     * Merges the active profile's keys with the website's and applies the result here. A profile
     * switched away from in the meantime is left alone: its own pass follows the switch.
     */
    suspend fun syncActiveProfile() {
        val slot = profileManager.activeProfileId.value
        websiteSync.get().syncProviderKeys(
            slot = slot,
            names = TV_PROVIDER_KEY_NAMES,
            local = { keys.first { it.profileId == slot }.keys },
            apply = { merged ->
                if (profileManager.activeProfileId.value != slot) return@syncProviderKeys
                val current = keys.first { it.profileId == slot }.keys
                TV_PROVIDER_KEY_NAMES.forEach { name ->
                    val value = merged[name].orEmpty()
                    if (value == current[name].orEmpty()) return@forEach
                    when (name) {
                        FetchProviderKeys.MDBLIST -> mdbListSettings.setApiKey(value)
                        FetchProviderKeys.ANIME_SKIP -> animeSkipSettings.setClientId(value)
                        FetchProviderKeys.INTRODB -> skipMarkerSettings.setIntroDbApiKey(value)
                    }
                }
            }
        )
    }

    private data class ProfileKeys(val profileId: Int, val keys: Map<String, String>)
}

/** The keys the TV has a setting for. */
internal val TV_PROVIDER_KEY_NAMES = listOf(FetchProviderKeys.MDBLIST, FetchProviderKeys.ANIME_SKIP, FetchProviderKeys.INTRODB)

/** The TV's keys by name; a blank one is left out. */
internal fun providerKeysOf(mdbListApiKey: String, animeSkipClientId: String, introDbApiKey: String): Map<String, String> = buildMap {
    fun add(name: String, value: String) {
        value.trim().takeIf { it.isNotEmpty() }?.let { put(name, it) }
    }
    add(FetchProviderKeys.MDBLIST, mdbListApiKey)
    add(FetchProviderKeys.ANIME_SKIP, animeSkipClientId)
    add(FetchProviderKeys.INTRODB, introDbApiKey)
}
