package com.fetch.tv.updater

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.fetch.tv.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.updateDataStore: DataStore<Preferences> by preferencesDataStore(name = "update_settings")

@Singleton
class UpdatePreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val dataStore = context.updateDataStore

    private val ignoredTagKey = stringPreferencesKey("ignored_release_tag")
    private val updateBannerEnabledKey = booleanPreferencesKey("update_banner_enabled")
    private val updateChannelKey = stringPreferencesKey("update_channel")
    private val installedNotesVersionKey = stringPreferencesKey("installed_notes_version")
    private val installedNotesKey = stringPreferencesKey("installed_notes")
    private val whatsNewSeenVersionKey = stringPreferencesKey("whats_new_seen_version")

    /** The version whose "What's new" card was last dismissed; null if none ever was. */
    suspend fun whatsNewSeenVersion(): String? = dataStore.data.first()[whatsNewSeenVersionKey]

    suspend fun setWhatsNewSeen(versionName: String) {
        dataStore.edit { prefs -> prefs[whatsNewSeenVersionKey] = versionName }
    }

    /** The installed version's release notes, kept once fetched; null until then or after an update. */
    suspend fun installedNotes(versionName: String): String? =
        dataStore.data.first().let { prefs ->
            prefs[installedNotesKey]?.takeIf { prefs[installedNotesVersionKey] == versionName }
        }

    suspend fun setInstalledNotes(versionName: String, notes: String) {
        dataStore.edit { prefs ->
            prefs[installedNotesVersionKey] = versionName
            prefs[installedNotesKey] = notes
        }
    }

    val ignoredTag: Flow<String?> = dataStore.data.map { prefs ->
        prefs[ignoredTagKey]
    }

    val updateBannerEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[updateBannerEnabledKey] ?: true
    }

    val updateChannel: Flow<UpdateChannel> = dataStore.data.map { prefs ->
        UpdateChannel.fromStoredValue(prefs[updateChannelKey])
            ?: UpdateChannel.defaultForVersion(BuildConfig.VERSION_NAME)
    }

    suspend fun getOrInitializeUpdateChannel(): UpdateChannel {
        val defaultChannel = UpdateChannel.defaultForVersion(BuildConfig.VERSION_NAME)
        var resolvedChannel = defaultChannel
        dataStore.edit { prefs ->
            resolvedChannel = UpdateChannel.fromStoredValue(prefs[updateChannelKey])
                ?: defaultChannel
            prefs[updateChannelKey] = resolvedChannel.storedValue
        }
        return resolvedChannel
    }

    suspend fun setIgnoredTag(tag: String?) {
        dataStore.edit { prefs ->
            if (tag == null) prefs.remove(ignoredTagKey) else prefs[ignoredTagKey] = tag
        }
    }

    suspend fun setUpdateBannerEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[updateBannerEnabledKey] = enabled
        }
    }

    suspend fun setUpdateChannel(channel: UpdateChannel) {
        dataStore.edit { prefs ->
            prefs[updateChannelKey] = channel.storedValue
            prefs.remove(ignoredTagKey)
        }
    }
}
