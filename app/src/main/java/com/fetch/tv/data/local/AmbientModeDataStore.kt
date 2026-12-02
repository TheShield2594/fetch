package com.fetch.tv.data.local

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.domain.model.AmbientFace
import com.fetch.tv.domain.model.AmbientModeSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import javax.inject.Inject
import javax.inject.Singleton

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class AmbientModeDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        const val FEATURE = "ambient_mode_settings"
    }

    private fun store(profileId: Int) = factory.get(profileId, FEATURE)

    private val enabledKey = booleanPreferencesKey("ambient_enabled")
    private val timeoutMinutesKey = intPreferencesKey("ambient_timeout_minutes")
    private val catalogKeysKey = stringPreferencesKey("ambient_catalog_keys")
    private val faceKey = stringPreferencesKey("ambient_face")

    val settings: Flow<AmbientModeSettings> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map(::readSettings)
    }.distinctUntilChanged()

    /** What the settings are before the profile changes any: [readSettings] on empty preferences. */
    val defaultSettings: AmbientModeSettings by lazy { readSettings(emptyPreferences()) }

    private fun readSettings(prefs: Preferences): AmbientModeSettings =
        AmbientModeSettings(
            enabled = prefs[enabledKey] ?: true,
            timeoutMinutes = prefs[timeoutMinutesKey] ?: AmbientModeSettings.DEFAULT_TIMEOUT_MINUTES,
            catalogKeys = decodeKeys(prefs[catalogKeysKey]),
            face = prefs[faceKey]?.let { name -> AmbientFace.entries.firstOrNull { it.name == name } }
        )

    suspend fun setEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[enabledKey] = enabled }
    }

    suspend fun setTimeoutMinutes(minutes: Int) {
        store(profileManager.currentProfileId()).edit { it[timeoutMinutesKey] = minutes }
    }

    suspend fun setFace(face: AmbientFace) {
        store(profileManager.currentProfileId()).edit { it[faceKey] = face.name }
    }

    suspend fun setCatalogKeys(keys: List<String>) {
        val limited = keys.distinct().take(AmbientModeSettings.MAX_CATALOGS)
        store(profileManager.currentProfileId()).edit { it[catalogKeysKey] = JSONArray(limited).toString() }
    }

    /** Back to [defaultSettings]: the "Reset to default" under the ambient rows (#900). */
    suspend fun resetToDefaults() {
        store(profileManager.currentProfileId()).edit { prefs ->
            listOf(enabledKey, timeoutMinutesKey, catalogKeysKey, faceKey).forEach { prefs.remove(it) }
        }
    }

    private fun decodeKeys(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            List(array.length()) { index -> array.getString(index) }
        }.getOrDefault(emptyList())
    }
}
