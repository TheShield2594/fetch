package com.fetch.tv.kit

import com.fetch.tv.core.livetv.LiveSportsProgram
import com.fetch.tv.core.livetv.LiveTvReminder
import com.fetch.tv.core.sync.LiveTvChanges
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
    /** Its own channel number ("101"), when its source gives one; [FetchKit.liveChannelNumbers] has what to show. */
    val number: String?,
    val logo: String?,
    val overview: String?
)

/** A source's channels; [genreWidened] when the genre asked for had none, so every channel is listed. */
class LiveChannelList(val channels: List<LiveChannelSummary>, val genreWidened: Boolean)

/** A programme on a channel, in epoch milliseconds. */
class LiveProgrammeSummary(val title: String, val startMs: Long, val endMs: Long, val overview: String?, val image: String?)

/** A game being played now on one of the profile's channels, for Home's Live now row. */
class LiveSportsSummary(
    /** One for each game: its channel and when it started. */
    val key: String,
    val channel: LiveChannelSummary,
    val title: String,
    /** The league's short name ("NFL"); null when it isn't one Fetch knows. */
    val league: String?,
    val startMs: Long,
    val endMs: Long,
    /** The programme's picture; null when the guide has none (the card shows the channel's logo). */
    val image: String?
)

internal fun LiveChannel.toSummary() = LiveChannelSummary(key, videoId, type, name, number, logo, description)

/** The channel [LiveChannel.toSummary] was made of, for what the shared lineup works out from a list of them. */
internal fun LiveChannelSummary.toChannel() = LiveChannel(
    sourceKey = key.removeSuffix("|$videoId"), videoId = videoId, type = type, name = name, number = number, logo = logo, description = overview
)

internal fun LiveProgramme.toSummary() = LiveProgrammeSummary(title, startMs, endMs, description, image)

internal fun LiveSportsProgram.toSummary() =
    LiveSportsSummary(key, channel.toSummary(), program.title, league?.shortName, program.startMs, program.endMs, program.image)

/** Home's Live now row: the [games], and the leagues it can be narrowed to (empty with fewer than two) with the one picked. */
class LiveNowSummary(val games: List<LiveSportsSummary>, val leagues: List<String>, val league: String?)

/** What a search of the guide found, and where the time shown goes to show it; null to stay. */
class LiveGuideFound(val channels: List<LiveChannelSummary>, val windowStart: LiveGuideTime?)

/** A time in the guide, in epoch milliseconds. */
class LiveGuideTime(val ms: Long)

/** A programme with a reminder that is on now; [key] answers it ([FetchKit.answerLiveTvReminder]). */
class LiveReminderSummary(val key: String, val title: String, val channelName: String, val startMs: Long, val endMs: Long)

/** The channel this Apple TV last played, enough to play it before its source is listed again. */
@Serializable
internal data class LiveLastChannel(
    val sourceKey: String,
    val videoId: String,
    val type: String,
    val name: String,
    val number: String? = null,
    val logo: String? = null
) {
    val channel: LiveChannel get() = LiveChannel(sourceKey, videoId, type, name, number, logo)

    companion object {
        fun of(channel: LiveChannel) = with(channel) { LiveLastChannel(sourceKey, videoId, type, name, number, logo) }
    }
}

/**
 * What this Apple TV keeps of a profile's Live TV: the synced choices made here that its website
 * doesn't have yet ([changes]; all of them while there is no website), and, as on the Android TV,
 * what is about this TV only: the last channel and source, the reminders, the offer's answer.
 */
@Serializable
internal data class LiveTvPrefs(
    val changes: LiveTvChanges = LiveTvChanges(),
    /** The genre each favourite was listed under, so Favourites reads that genre of a source that needs one. */
    val favouriteGenres: Map<String, String> = emptyMap(),
    val lastChannel: LiveLastChannel? = null,
    val lastSource: String? = null,
    /** [LiveTvReminder]s, encoded as it does. */
    val reminders: String? = null,
    val offered: Boolean = false,
    // What earlier builds kept here only: read as changes made here ([decode]).
    private val enabled: Boolean = false,
    private val favourites: List<String> = emptyList(),
    private val genres: Map<String, String> = emptyMap(),
    private val xmltvUrls: Map<String, String> = emptyMap()
) {
    fun encode(): String = json.encodeToString(serializer(), this)

    private fun moved(): LiveTvPrefs {
        if (!enabled && favourites.isEmpty() && genres.isEmpty() && xmltvUrls.isEmpty()) return this
        val older = LiveTvChanges(
            enabled = true.takeIf { enabled }, favourites = favourites.associateWith { true }, xmltvUrls = xmltvUrls, genres = genres
        )
        return copy(changes = older, enabled = false, favourites = emptyList(), genres = emptyMap(), xmltvUrls = emptyMap())
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(text: String?): LiveTvPrefs = (
            text?.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() } ?: LiveTvPrefs()
            ).moved()
    }
}
