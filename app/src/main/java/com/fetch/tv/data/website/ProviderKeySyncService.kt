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
 * it is. The IntroDB key is one for the whole TV rather than per profile, so it syncs with the
 * primary profile only ([providerKeyNamesFor]): synced with whichever profile was active, a
 * profile switch would copy one profile's key over another's on the website.
 *
 * A pass is for one profile from start to finish. It reads and writes that profile's own
 * settings by its id, never "the active profile's", so switching profiles while it runs can
 * neither send one profile's keys to another's account nor leave the pass waiting.
 */
@Singleton
class ProviderKeySyncService @Inject constructor(
    private val websiteSync: dagger.Lazy<FetchWebsiteSyncService>,
    private val profileManager: ProfileManager,
    private val mdbListSettings: MDBListSettingsDataStore,
    private val animeSkipSettings: AnimeSkipSettingsDataStore,
    private val skipMarkerSettings: SkipMarkerSettingsDataStore
) {
    /**
     * Emits when a key changes on this TV (or the profile does), after the ones it starts with.
     * Only a reason to run a pass: the pass reads the keys itself.
     */
    val localChanges: Flow<Unit> = combine(
        profileManager.activeProfileId,
        mdbListSettings.settings.map { it.apiKey },
        animeSkipSettings.clientId,
        skipMarkerSettings.introDbApiKey
    ) { profileId, mdbListApiKey, animeSkipClientId, introDbApiKey ->
        profileId to providerKeysOf(mdbListApiKey, animeSkipClientId, introDbApiKey)
    }.distinctUntilChanged().drop(1).map { }

    /** Merges the active profile's keys with the website's and applies the result to that profile. */
    suspend fun syncActiveProfile() {
        val slot = profileManager.activeProfileId.value
        val names = providerKeyNamesFor(slot)
        websiteSync.get().syncProviderKeys(
            slot = slot,
            names = names,
            local = { keysOf(slot).filterKeys { it in names } },
            apply = { read, merged ->
                names.forEach { name ->
                    val was = read[name].orEmpty()
                    val now = merged[name].orEmpty()
                    if (was == now) return@forEach
                    // Only over the value that was merged: a key typed since stays, and goes up next pass.
                    when (name) {
                        FetchProviderKeys.MDBLIST -> mdbListSettings.replaceApiKey(slot, was, now)
                        FetchProviderKeys.ANIME_SKIP -> animeSkipSettings.replaceClientId(slot, was, now)
                        FetchProviderKeys.INTRODB -> skipMarkerSettings.replaceIntroDbApiKey(was, now)
                    }
                }
            }
        )
    }

    private suspend fun keysOf(slot: Int): Map<String, String> = providerKeysOf(
        mdbListApiKey = mdbListSettings.apiKey(slot),
        animeSkipClientId = animeSkipSettings.clientId(slot),
        introDbApiKey = skipMarkerSettings.introDbApiKey.first()
    )
}

/** The keys the TV has a setting for. */
internal val TV_PROVIDER_KEY_NAMES = listOf(FetchProviderKeys.MDBLIST, FetchProviderKeys.ANIME_SKIP, FetchProviderKeys.INTRODB)

/** The TV's primary profile, whose keys on the website the TV-wide IntroDB key is kept with. */
private const val PRIMARY_PROFILE_SLOT = 1

/**
 * The keys a sync pass for the profile in [slot] reads and writes. The per-profile ones for every
 * profile; the TV-wide IntroDB key for the primary profile only, so no other profile's pass can
 * send it to, or take it from, that profile's keys on the website.
 */
internal fun providerKeyNamesFor(slot: Int): List<String> =
    if (slot == PRIMARY_PROFILE_SLOT) TV_PROVIDER_KEY_NAMES else TV_PROVIDER_KEY_NAMES - FetchProviderKeys.INTRODB

/** The TV's keys by name; a blank one is left out. */
internal fun providerKeysOf(mdbListApiKey: String, animeSkipClientId: String, introDbApiKey: String): Map<String, String> = buildMap {
    fun add(name: String, value: String) {
        value.trim().takeIf { it.isNotEmpty() }?.let { put(name, it) }
    }
    add(FetchProviderKeys.MDBLIST, mdbListApiKey)
    add(FetchProviderKeys.ANIME_SKIP, animeSkipClientId)
    add(FetchProviderKeys.INTRODB, introDbApiKey)
}
