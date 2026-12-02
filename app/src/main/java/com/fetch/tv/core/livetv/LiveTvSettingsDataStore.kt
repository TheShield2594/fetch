package com.fetch.tv.core.livetv

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.data.local.ProfileDataStoreFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether this profile shows Live TV in the sidebar (#660). Off by default: the entry also needs
 * a Live TV source (an addon with a `tv` catalog, or a media server with channels), so a profile
 * that turns it on with neither still sees nothing.
 *
 * Also the XMLTV guide address set for each live-TV addon (#684), by the addon's base URL.
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvSettingsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    private val enabledKey = booleanPreferencesKey("live_tv_enabled")
    private val xmltvKey = stringPreferencesKey("xmltv_urls")

    private val preferences = profileManager.activeProfileId.flatMapLatest { id ->
        factory.get(id, FEATURE).data
            .catch { error -> if (error is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw error }
    }

    val enabled: Flow<Boolean> = preferences.map { it[enabledKey] ?: DEFAULT_ENABLED }

    /** XMLTV guide addresses by addon base URL; empty when none is set. */
    val xmltvUrls: Flow<Map<String, String>> = preferences.map { decodeUrls(it[xmltvKey]) }

    suspend fun setEnabled(enabled: Boolean) {
        factory.get(profileManager.activeProfileId.value, FEATURE).edit { it[enabledKey] = enabled }
    }

    /** Sets the XMLTV guide for the addon at [addonBaseUrl]; a blank [url] removes it. */
    suspend fun setXmltvUrl(addonBaseUrl: String, url: String?) {
        factory.get(profileManager.activeProfileId.value, FEATURE).edit { prefs ->
            prefs[xmltvKey] = encodeUrls(withXmltvUrl(decodeUrls(prefs[xmltvKey]), addonBaseUrl, url))
        }
    }

    companion object {
        const val FEATURE = "live_tv_settings"
        const val DEFAULT_ENABLED = false

        private val json = Json { ignoreUnknownKeys = true }
        private val urlsSerializer = MapSerializer(String.serializer(), String.serializer())

        internal fun decodeUrls(raw: String?): Map<String, String> =
            raw?.let { runCatching { json.decodeFromString(urlsSerializer, it) }.getOrNull() }.orEmpty()

        internal fun encodeUrls(urls: Map<String, String>): String = json.encodeToString(urlsSerializer, urls)

        /** [urls] with [addonBaseUrl]'s guide set to [url], trimmed, or removed when it is blank. */
        internal fun withXmltvUrl(urls: Map<String, String>, addonBaseUrl: String, url: String?): Map<String, String> {
            val value = url?.trim().orEmpty()
            return if (value.isEmpty()) urls - addonBaseUrl else urls + (addonBaseUrl to value)
        }

        /** Whether [url] can be a guide address: an http(s) link. */
        fun isValidXmltvUrl(url: String): Boolean {
            val value = url.trim()
            return (value.startsWith("https://", ignoreCase = true) || value.startsWith("http://", ignoreCase = true)) &&
                value.length in 12..2048 && value.none { it.isWhitespace() }
        }
    }
}
