package com.fetch.tv.kit

import com.fetch.tv.domain.livetv.LiveChannel
import com.fetch.tv.domain.livetv.LiveProgramme
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A live-TV addon and the XMLTV guide set for it (null when none), for Settings › Live TV. */
class LiveTvGuideAddonSummary(val baseUrl: String, val name: String, val guideUrl: String?)

/** A finished recording on one of the profile's servers; [id] plays it from that server. */
class LiveRecordingSummary(val id: String, val name: String, val image: String?, val overview: String?, val sourceLabel: String)

/** An addon catalog of live channels, for Live TV's source menu. */
class LiveTvSourceSummary(
    val key: String,
    val label: String,
    /** The catalog's genres (a category or a country) to narrow it by; empty when it has none. */
    val genres: List<String>,
    /** It can't be listed without a genre, so there's no "All". */
    val genreRequired: Boolean
)

/** A channel in Live TV. [videoId] and [type] are what its sources are asked for with. */
class LiveChannelSummary(
    val key: String,
    val videoId: String,
    val type: String,
    val name: String,
    val logo: String?,
    val overview: String?
)

/** A source's channels; [genreWidened] when the genre asked for had none, so every channel is listed. */
class LiveChannelList(val channels: List<LiveChannelSummary>, val genreWidened: Boolean)

/** A programme on a channel, in epoch milliseconds. */
class LiveProgrammeSummary(val title: String, val startMs: Long, val endMs: Long, val overview: String?)

internal fun LiveChannel.toSummary() = LiveChannelSummary(key, videoId, type, name, logo, description)

internal fun LiveProgramme.toSummary() = LiveProgrammeSummary(title, startMs, endMs, description)

/**
 * A profile's Live TV choices, as the Android TV keeps them for each profile on the device:
 * whether the tab shows (off until turned on), its favourite channels, and the genre last picked
 * for each source.
 */
@Serializable
internal data class LiveTvPrefs(
    val enabled: Boolean = false,
    val favourites: List<String> = emptyList(),
    /** The genre each favourite was listed under, so Favourites reads that genre of a source that needs one. */
    val favouriteGenres: Map<String, String> = emptyMap(),
    val genres: Map<String, String> = emptyMap(),
    /** The XMLTV guide address set for each live addon, by the addon's base URL, as on the Android TV. */
    val xmltvUrls: Map<String, String> = emptyMap()
) {
    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun decode(text: String?): LiveTvPrefs =
            text?.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() } ?: LiveTvPrefs()
    }
}
