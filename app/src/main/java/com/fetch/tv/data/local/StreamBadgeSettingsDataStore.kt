package com.fetch.tv.data.local

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.streams.StreamBadgeFilter
import com.fetch.tv.core.streams.StreamBadgeGroup
import com.fetch.tv.core.streams.StreamBadgeImport
import com.fetch.tv.core.streams.StreamBadgePlacement
import com.fetch.tv.core.streams.StreamBadgeRules
import com.fetch.tv.core.streams.StreamBadgeSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StreamBadgeSettingsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    companion object {
        const val FEATURE = "stream_badge_settings"
        private const val LEGACY_DEBRID_FEATURE = "debrid_settings"
    }

    private fun store(profileId: Int) =
        factory.get(profileId, FEATURE)

    private fun legacyDebridStore(profileId: Int) =
        factory.get(profileId, LEGACY_DEBRID_FEATURE)

    private val streamBadgeRulesKey = stringPreferencesKey("stream_badge_rules")
    private val showFileSizeBadgesKey = booleanPreferencesKey("show_file_size_badges")
    private val showAddonLogoKey = booleanPreferencesKey("show_addon_logo")
    private val streamBadgePlacementKey = stringPreferencesKey("stream_badge_placement")
    private val legacyDebridStreamBadgeRulesKey = stringPreferencesKey("debrid_stream_badge_rules")

    val settings: Flow<StreamBadgeSettings> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.onStart { migrateProfile(pid) }
    }.map(::readSettings)

    /** What the settings are before the profile changes any: [readSettings] on empty preferences. */
    val defaultSettings: StreamBadgeSettings by lazy { readSettings(emptyPreferences()) }

    private fun readSettings(prefs: Preferences): StreamBadgeSettings =
        StreamBadgeSettings(
            rules = parseStreamBadgeRules(prefs[streamBadgeRulesKey]) ?: StreamBadgeRules(),
            showFileSizeBadges = prefs[showFileSizeBadgesKey] ?: true,
            showAddonLogo = prefs[showAddonLogoKey] ?: true,
            badgePlacement = prefs[streamBadgePlacementKey].toStreamBadgePlacement()
        )

    suspend fun setShowFileSizeBadges(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[showFileSizeBadgesKey] = enabled }
    }

    suspend fun setShowAddonLogo(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[showAddonLogoKey] = enabled }
    }

    suspend fun setStreamBadgePlacement(placement: StreamBadgePlacement) {
        store(profileManager.currentProfileId()).edit { it[streamBadgePlacementKey] = placement.name }
    }

    /**
     * Layout › Streams' "Reset to default" (#900): size badges, addon logo and placement. The badge
     * rules imported from a phone are a list the user built, not a tuned value, so they stay.
     */
    suspend fun resetDisplayToDefaults() {
        store(profileManager.currentProfileId()).edit { prefs ->
            listOf(showFileSizeBadgesKey, showAddonLogoKey, streamBadgePlacementKey).forEach { prefs.remove(it) }
        }
    }

    suspend fun setSettings(settings: StreamBadgeSettings) {
        store(profileManager.currentProfileId()).edit {
            val normalized = settings.rules.normalized()
            if (normalized.hasImport) {
                it[streamBadgeRulesKey] = json.encodeToString(normalized)
            } else {
                it.remove(streamBadgeRulesKey)
            }
            it[showFileSizeBadgesKey] = settings.showFileSizeBadges
            it[showAddonLogoKey] = settings.showAddonLogo
            it[streamBadgePlacementKey] = settings.badgePlacement.name
        }
    }

    private suspend fun migrateProfile(profileId: Int) {
        val currentPrefs = store(profileId).data.first()
        if (currentPrefs[streamBadgeRulesKey] != null) return
        val legacyPrefs = legacyDebridStore(profileId).data.first()
        val legacyRules = parseStreamBadgeRules(legacyPrefs[legacyDebridStreamBadgeRulesKey]) ?: return
        store(profileId).edit {
            if (it[streamBadgeRulesKey] == null) {
                it[streamBadgeRulesKey] = json.encodeToString(legacyRules.normalized())
            }
        }
        legacyDebridStore(profileId).edit { it.remove(legacyDebridStreamBadgeRulesKey) }
    }

    private fun parseStreamBadgeRules(value: String?): StreamBadgeRules? {
        if (value.isNullOrBlank()) return null
        val decodedRules = try {
            json.decodeFromString<StreamBadgeRules>(value).normalized()
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        if (decodedRules?.hasImport == true) return decodedRules

        val legacyRules = try {
            json.decodeFromString<LegacyStreamBadgeRules>(value)
                .toBadgeRules()
                .normalized()
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        return legacyRules?.takeIf { it.hasImport } ?: decodedRules
    }

    private fun String?.toStreamBadgePlacement(): StreamBadgePlacement =
        StreamBadgePlacement.entries.firstOrNull { placement ->
            placement.name.equals(this, ignoreCase = true)
        } ?: StreamBadgePlacement.BOTTOM
}

@Serializable
private data class LegacyStreamBadgeRules(
    val sourceUrl: String = "",
    val filters: List<StreamBadgeFilter> = emptyList(),
    val groups: List<StreamBadgeGroup> = emptyList()
) {
    fun toBadgeRules(): StreamBadgeRules =
        StreamBadgeRules(
            imports = listOf(
                StreamBadgeImport(
                    sourceUrl = sourceUrl.ifBlank { "Local badge rules" },
                    filters = filters,
                    groups = groups
                )
            )
        )
}
