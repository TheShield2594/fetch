package com.fetch.tv.data.local

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fetch.tv.core.profile.ProfileManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AnimeSkipSettingsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val FEATURE = "animeskip_settings"
    }

    private fun store(profileId: Int) = factory.get(profileId, FEATURE)

    private val enabledKey = booleanPreferencesKey("animeskip_enabled")
    private val clientIdKey = stringPreferencesKey("animeskip_client_id")

    val enabled: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { it[enabledKey] ?: false }
    }

    val clientId: Flow<String> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { it[clientIdKey] ?: "" }
    }

    suspend fun setEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[enabledKey] = enabled }
    }

    suspend fun setClientId(clientId: String) {
        store(profileManager.currentProfileId()).edit { it[clientIdKey] = clientId.trim() }
    }

    /** [profileId]'s client id, whichever profile is active (key sync names the profile it is for). */
    suspend fun clientId(profileId: Int): String = store(profileId).data.first()[clientIdKey].orEmpty()

    /** Sets [profileId]'s client id to [clientId] if it is still [expected], in one edit. False when it had changed. */
    suspend fun replaceClientId(profileId: Int, expected: String, clientId: String): Boolean {
        var replaced = false
        store(profileId).edit { prefs ->
            if (prefs[clientIdKey].orEmpty().trim() == expected.trim()) {
                prefs[clientIdKey] = clientId.trim()
                replaced = true
            }
        }
        return replaced
    }
}
