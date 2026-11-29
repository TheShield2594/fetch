package com.fetch.tv.data.local

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.domain.model.MDBListSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MDBListSettingsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val FEATURE = "mdblist_settings"
    }

    private fun store(profileId: Int) =
        factory.get(profileId, FEATURE)

    private val enabledKey = booleanPreferencesKey("mdblist_enabled")
    private val apiKeyKey = stringPreferencesKey("mdblist_api_key")
    private val showTraktKey = booleanPreferencesKey("mdblist_show_trakt")
    private val showImdbKey = booleanPreferencesKey("mdblist_show_imdb")
    private val showTmdbKey = booleanPreferencesKey("mdblist_show_tmdb")
    private val showLetterboxdKey = booleanPreferencesKey("mdblist_show_letterboxd")
    private val showTomatoesKey = booleanPreferencesKey("mdblist_show_tomatoes")
    private val showAudienceKey = booleanPreferencesKey("mdblist_show_audience")
    private val showMetacriticKey = booleanPreferencesKey("mdblist_show_metacritic")
    private val showMalKey = booleanPreferencesKey("mdblist_show_mal")
    private val showOnHeroKey = booleanPreferencesKey("mdblist_show_on_hero")
    private val ratingOrderKey = stringPreferencesKey("mdblist_rating_order")

    val settings: Flow<MDBListSettings> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map(::readSettings)
    }

    /** What the settings are before the profile changes any: [readSettings] on empty preferences. */
    val defaultSettings: MDBListSettings by lazy { readSettings(emptyPreferences()) }

    private fun readSettings(prefs: Preferences): MDBListSettings =
        MDBListSettings(
            enabled = prefs[enabledKey] ?: false,
            apiKey = prefs[apiKeyKey] ?: "",
            showTrakt = prefs[showTraktKey] ?: true,
            showImdb = prefs[showImdbKey] ?: true,
            showTmdb = prefs[showTmdbKey] ?: true,
            showLetterboxd = prefs[showLetterboxdKey] ?: true,
            showTomatoes = prefs[showTomatoesKey] ?: true,
            showAudience = prefs[showAudienceKey] ?: true,
            showMetacritic = prefs[showMetacriticKey] ?: true,
            showMal = prefs[showMalKey] ?: true,
            showOnHero = prefs[showOnHeroKey] ?: false,
            ratingOrder = prefs[ratingOrderKey]?.split(",")?.filter { it.isNotBlank() }
                ?: MDBListSettings.DEFAULT_RATING_ORDER
        )

    suspend fun setEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[enabledKey] = enabled }
    }

    suspend fun setApiKey(apiKey: String) {
        store(profileManager.currentProfileId()).edit { it[apiKeyKey] = apiKey.trim() }
    }

    /** [profileId]'s API key, whichever profile is active (key sync names the profile it is for). */
    suspend fun apiKey(profileId: Int): String = store(profileId).data.first()[apiKeyKey].orEmpty()

    /**
     * Sets [profileId]'s API key to [apiKey] if it is still [expected], in one edit, so a key typed
     * while a sync was on its way isn't put back. False when it had changed.
     */
    suspend fun replaceApiKey(profileId: Int, expected: String, apiKey: String): Boolean {
        var replaced = false
        store(profileId).edit { prefs ->
            if (prefs[apiKeyKey].orEmpty().trim() == expected.trim()) {
                prefs[apiKeyKey] = apiKey.trim()
                replaced = true
            }
        }
        return replaced
    }

    suspend fun setShowTrakt(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[showTraktKey] = enabled }
    }

    suspend fun setShowImdb(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[showImdbKey] = enabled }
    }

    suspend fun setShowTmdb(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[showTmdbKey] = enabled }
    }

    suspend fun setShowLetterboxd(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[showLetterboxdKey] = enabled }
    }

    suspend fun setShowTomatoes(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[showTomatoesKey] = enabled }
    }

    suspend fun setShowAudience(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[showAudienceKey] = enabled }
    }

    suspend fun setShowMetacritic(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[showMetacriticKey] = enabled }
    }

    suspend fun setShowMal(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[showMalKey] = enabled }
    }

    suspend fun setShowOnHero(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[showOnHeroKey] = enabled }
    }

    suspend fun setRatingOrder(order: List<String>) {
        store(profileManager.currentProfileId()).edit { it[ratingOrderKey] = order.joinToString(",") }
    }
}
