package com.fetch.tv.core.livetv

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.data.local.ProfileDataStoreFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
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
 * Also the XMLTV guide address set for each live-TV addon (#684), by the addon's base URL, and
 * the profile's favourite channels and last genre filter per source (#751), and its programme
 * reminders (#1680).
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvSettingsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    private val enabledKey = booleanPreferencesKey("live_tv_enabled")
    private val xmltvKey = stringPreferencesKey("xmltv_urls")

    private val preferences = profileManager.activeProfileId.flatMapLatest(::preferencesOf)

    private fun preferencesOf(profileId: Int) = factory.get(profileId, FEATURE).data
        .catch { error -> if (error is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw error }

    val enabled: Flow<Boolean> = preferences.map { it[enabledKey] ?: DEFAULT_ENABLED }

    private val offeredKey = booleanPreferencesKey(OFFERED_KEY)

    /**
     * Whether [profileId] may still be offered Live TV (#1681): it never turned it on or off
     * itself, and hasn't answered the offer.
     */
    fun offerPending(profileId: Int): Flow<Boolean> =
        preferencesOf(profileId).map { it[enabledKey] == null && it[offeredKey] != true }

    /** The offer was answered, whatever the answer: it isn't made to [profileId] again. [turnOn] also turns Live TV on for it. */
    suspend fun answerOffer(profileId: Int, turnOn: Boolean) {
        factory.get(profileId, FEATURE).edit {
            it[offeredKey] = true
            if (turnOn) it[enabledKey] = true
        }
    }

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

    private val favouritesKey = stringSetPreferencesKey("live_tv_favourites")

    /** This profile's favourite channels (#751), by [com.fetch.tv.core.livetv.LiveTvChannel.key]. */
    val favourites: Flow<Set<String>> = preferences.map { it[favouritesKey].orEmpty() }

    /** Adds [channelKey] to the favourites, or takes it out, from what is stored when this runs. */
    suspend fun toggleFavourite(channelKey: String) {
        factory.get(profileManager.activeProfileId.value, FEATURE).edit { prefs ->
            val current = prefs[favouritesKey].orEmpty()
            prefs[favouritesKey] = if (channelKey in current) current - channelKey else current + channelKey
        }
    }

    private val remindersKey = stringPreferencesKey(REMINDERS_KEY)

    /** This profile's programme reminders (#1680), earliest first; ones already past may be among them. */
    val reminders: Flow<List<LiveTvReminder>> = preferences.map { LiveTvReminder.decode(it[remindersKey]) }

    /** Sets [reminder], or takes it out when it is set, from what is stored when this runs. */
    suspend fun toggleReminder(reminder: LiveTvReminder, nowMs: Long = System.currentTimeMillis()) =
        editReminders { LiveTvReminder.toggled(it, reminder, nowMs) }

    /** Takes out the reminder with [key], and any whose programme is over. */
    suspend fun removeReminder(key: String, nowMs: Long = System.currentTimeMillis()) =
        editReminders { list -> LiveTvReminder.upcoming(list, nowMs).filterNot { it.key == key } }

    private suspend fun editReminders(edit: (List<LiveTvReminder>) -> List<LiveTvReminder>) {
        factory.get(profileManager.activeProfileId.value, FEATURE).edit { prefs ->
            val edited = edit(LiveTvReminder.decode(prefs[remindersKey]))
            if (edited.isEmpty()) prefs.remove(remindersKey) else prefs[remindersKey] = LiveTvReminder.encode(edited)
        }
    }

    private val lastChannelKey = stringPreferencesKey(LAST_CHANNEL_KEY)

    /** The channel this profile last watched on this TV (#1688); null when there is none yet. */
    val lastChannel: Flow<LiveTvChannel?> = preferences.map { LiveTvLastChannel.decode(it[lastChannelKey])?.channel }

    suspend fun setLastChannel(channel: LiveTvChannel) {
        factory.get(profileManager.activeProfileId.value, FEATURE).edit {
            it[lastChannelKey] = LiveTvLastChannel.encode(LiveTvLastChannel.of(channel))
        }
    }

    private val startOnLastChannelKey = booleanPreferencesKey("live_tv_start_on_last_channel")

    /** Whether Live TV opens on the last channel, playing, rather than on the guide (#1695). */
    val startOnLastChannel: Flow<Boolean> = preferences.map { it[startOnLastChannelKey] ?: DEFAULT_START_ON_LAST_CHANNEL }

    suspend fun setStartOnLastChannel(on: Boolean) {
        factory.get(profileManager.activeProfileId.value, FEATURE).edit { it[startOnLastChannelKey] = on }
    }

    private val lastSourceKey = stringPreferencesKey(LAST_SOURCE_KEY)

    /** The source last picked in the guide on this TV (#1691); null when there is none yet. */
    suspend fun lastSource(): String? = preferences.first()[lastSourceKey]

    suspend fun setLastSource(sourceKey: String) {
        factory.get(profileManager.activeProfileId.value, FEATURE).edit { it[lastSourceKey] = sourceKey }
    }

    private val teamsKey = stringPreferencesKey("live_tv_favourite_teams")

    /** This profile's favourite teams (#1677), as typed and in that order. */
    val favouriteTeams: Flow<List<String>> = preferences.map { LiveSports.teamsOf(it[teamsKey].orEmpty()) }

    /** Sets the favourite teams from [text], separated by commas or lines; blank removes them. */
    suspend fun setFavouriteTeams(text: String) {
        factory.get(profileManager.activeProfileId.value, FEATURE).edit { prefs ->
            val teams = LiveSports.teamsOf(text)
            if (teams.isEmpty()) prefs.remove(teamsKey) else prefs[teamsKey] = teams.joinToString(", ")
        }
    }

    private val leagueKey = stringPreferencesKey("live_tv_league")

    /** The league Home's Live Now is narrowed to (#1678); null is all of them. */
    val league: Flow<SportsLeague?> =
        preferences.map { prefs -> prefs[leagueKey]?.let { name -> SportsLeague.entries.firstOrNull { it.name == name } } }

    suspend fun setLeague(league: SportsLeague?) {
        factory.get(profileManager.activeProfileId.value, FEATURE).edit { prefs ->
            if (league == null) prefs.remove(leagueKey) else prefs[leagueKey] = league.name
        }
    }

    private fun genreKey(sourceKey: String) = stringPreferencesKey("live_tv_genre:$sourceKey")

    /** The genre filter last picked for [sourceKey] (#751); null for All, or none picked yet. */
    suspend fun genre(sourceKey: String): String? = preferences.first()[genreKey(sourceKey)]?.takeIf { it.isNotBlank() }

    suspend fun setGenre(sourceKey: String, genre: String?) {
        factory.get(profileManager.activeProfileId.value, FEATURE).edit { prefs ->
            if (genre.isNullOrBlank()) prefs.remove(genreKey(sourceKey)) else prefs[genreKey(sourceKey)] = genre
        }
    }

    companion object {
        const val FEATURE = "live_tv_settings"
        const val DEFAULT_ENABLED = false
        const val DEFAULT_START_ON_LAST_CHANNEL = false

        /** What this TV last watched: about this device, so it stays on it. */
        const val LAST_CHANNEL_KEY = "live_tv_last_channel"
        const val LAST_SOURCE_KEY = "live_tv_last_source"

        /** Reminders pop up on the TV they were set on, and each TV makes its own offer. */
        const val REMINDERS_KEY = "live_tv_reminders"
        const val OFFERED_KEY = "live_tv_offered"

        /** The rest is the profile's, on every TV it syncs to and in its backups (#1691). */
        val KEYS_KEPT_ON_DEVICE = setOf(LAST_CHANNEL_KEY, LAST_SOURCE_KEY, REMINDERS_KEY, OFFERED_KEY)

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
