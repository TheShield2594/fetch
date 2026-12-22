package com.fetch.tv.core.sync

import com.fetch.tv.core.livetv.LiveSports
import com.fetch.tv.core.livetv.SportsLeague
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * A profile's Live TV choices as its devices sync them (`live_tv_settings`, #1691), read as the
 * Android TV's `LiveTvSettingsDataStore` does. What a TV last watched, its reminders and the
 * one-time offer stay on that TV and aren't here.
 */
data class SyncedLiveTv(
    val enabled: Boolean = TvSyncDefaults.LiveTvSettings.LIVE_TV_ENABLED,
    /** It was turned on or off by someone: the one-time offer isn't made then. */
    val enabledChosen: Boolean = false,
    /** Favourite channels, by `LiveChannel.key`. */
    val favourites: Set<String> = emptySet(),
    /** Favourite teams, as typed and in that order. */
    val teams: List<String> = emptyList(),
    /** The league Home's Live now is narrowed to; null for all. */
    val league: SportsLeague? = null,
    val startOnLastChannel: Boolean = TvSyncDefaults.LiveTvSettings.LIVE_TV_START_ON_LAST_CHANNEL,
    /** XMLTV guide addresses, by the addon's base URL. */
    val xmltvUrls: Map<String, String> = emptyMap(),
    /** The genre last picked for each source. */
    val genres: Map<String, String> = emptyMap()
) {
    companion object {
        const val FEATURE = "live_tv_settings"
        internal const val ENABLED = "live_tv_enabled"
        internal const val FAVOURITES = "live_tv_favourites"
        internal const val TEAMS = "live_tv_favourite_teams"
        internal const val LEAGUE = "live_tv_league"
        internal const val START_ON_LAST = "live_tv_start_on_last_channel"
        internal const val XMLTV = "xmltv_urls"
        internal const val GENRE_PREFIX = "live_tv_genre:"

        fun from(settings: JsonObject?): SyncedLiveTv {
            val feature = featureOf(settings)
            fun value(key: String): JsonElement? = (feature[key] as? JsonObject)?.get("value")
            fun string(key: String): String? = (value(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            fun flag(key: String): Boolean? = (value(key) as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
            val defaults = SyncedLiveTv()
            return SyncedLiveTv(
                enabled = flag(ENABLED) ?: defaults.enabled,
                enabledChosen = flag(ENABLED) != null,
                favourites = strings(value(FAVOURITES)),
                teams = LiveSports.teamsOf(string(TEAMS).orEmpty()),
                league = string(LEAGUE)?.let { name -> SportsLeague.entries.firstOrNull { it.name == name } },
                startOnLastChannel = flag(START_ON_LAST) ?: defaults.startOnLastChannel,
                xmltvUrls = urls(string(XMLTV)),
                genres = feature.keys.filter { it.startsWith(GENRE_PREFIX) }
                    .mapNotNull { key -> string(key)?.takeIf { it.isNotBlank() }?.let { key.removePrefix(GENRE_PREFIX) to it } }
                    .toMap()
            )
        }

        internal fun featureOf(settings: JsonObject?): JsonObject =
            (settings?.get("features") as? JsonObject)?.get(FEATURE) as? JsonObject ?: JsonObject(emptyMap())

        internal fun strings(value: JsonElement?): Set<String> = (value as? JsonArray).orEmpty()
            .mapNotNullTo(LinkedHashSet()) { (it as? JsonPrimitive)?.takeIf { text -> text.isString }?.contentOrNull }

        internal fun urls(raw: String?): Map<String, String> {
            val read = raw?.let { text -> runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() }.orEmpty()
            return read.mapNotNull { (key, url) -> (url as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.let { key to it } }.toMap()
        }
    }
}

/**
 * Live TV choices made on a device before its website has them: they count at once
 * (`SyncedLiveTv.from(changes.applyTo(settings))`) and are applied to the website's settings as
 * they are then, one favourite, guide or genre at a time, so a choice made on another device
 * meanwhile stays.
 */
@Serializable
data class LiveTvChanges(
    val enabled: Boolean? = null,
    val startOnLastChannel: Boolean? = null,
    /** The teams as typed; blank removes them. */
    val teams: String? = null,
    /** A [SportsLeague] name; blank for all. */
    val league: String? = null,
    /** Channels made a favourite (true) or no longer one, by key. */
    val favourites: Map<String, Boolean> = emptyMap(),
    /** Guide addresses set, by the addon's base URL; blank removes one. */
    val xmltvUrls: Map<String, String> = emptyMap(),
    /** Genres picked, by source; blank for all. */
    val genres: Map<String, String> = emptyMap()
) {
    val isEmpty: Boolean get() = this == LiveTvChanges()

    /** What is still to send once [sent] was: a choice changed again meanwhile stays. */
    fun after(sent: LiveTvChanges): LiveTvChanges = LiveTvChanges(
        enabled = enabled.takeIf { it != sent.enabled },
        startOnLastChannel = startOnLastChannel.takeIf { it != sent.startOnLastChannel },
        teams = teams.takeIf { it != sent.teams },
        league = league.takeIf { it != sent.league },
        favourites = favourites.filter { (key, on) -> sent.favourites[key] != on },
        xmltvUrls = xmltvUrls.filter { (key, url) -> sent.xmltvUrls[key] != url },
        genres = genres.filter { (key, genre) -> sent.genres[key] != genre }
    )

    fun applyTo(settings: JsonObject): JsonObject {
        if (isEmpty) return settings
        val feature = SyncedLiveTv.featureOf(settings).toMutableMap()
        fun put(key: String, type: String, value: JsonElement?) {
            if (value == null) feature.remove(key) else feature[key] = JsonObject(mapOf("type" to JsonPrimitive(type), "value" to value))
        }
        enabled?.let { put(SyncedLiveTv.ENABLED, "boolean", JsonPrimitive(it)) }
        startOnLastChannel?.let { put(SyncedLiveTv.START_ON_LAST, "boolean", JsonPrimitive(it)) }
        teams?.let { text ->
            val named = LiveSports.teamsOf(text)
            put(SyncedLiveTv.TEAMS, "string", named.takeIf { it.isNotEmpty() }?.let { JsonPrimitive(it.joinToString(", ")) })
        }
        league?.let { put(SyncedLiveTv.LEAGUE, "string", it.takeIf(String::isNotBlank)?.let(::JsonPrimitive)) }
        if (favourites.isNotEmpty()) {
            val current = SyncedLiveTv.strings((feature[SyncedLiveTv.FAVOURITES] as? JsonObject)?.get("value"))
            val kept = current.filterNot { favourites[it] == false } + favourites.filterValues { it }.keys.filterNot { it in current }
            put(SyncedLiveTv.FAVOURITES, "string_set", JsonArray(kept.map(::JsonPrimitive)))
        }
        if (xmltvUrls.isNotEmpty()) {
            val stored = ((feature[SyncedLiveTv.XMLTV] as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull
            val urls = SyncedLiveTv.urls(stored) + xmltvUrls.mapValues { it.value.trim() }
            put(SyncedLiveTv.XMLTV, "string", JsonPrimitive(JsonObject(urls.filterValues { it.isNotEmpty() }.mapValues { JsonPrimitive(it.value) }).toString()))
        }
        genres.forEach { (source, genre) ->
            put(SyncedLiveTv.GENRE_PREFIX + source, "string", genre.takeIf(String::isNotBlank)?.let(::JsonPrimitive))
        }
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(settings + ("features" to JsonObject(features + (SyncedLiveTv.FEATURE to JsonObject(feature)))))
    }
}
