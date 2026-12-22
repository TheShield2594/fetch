package com.fetch.desktop.livetv

import com.fetch.desktop.data.JsonFile
import com.fetch.tv.core.livetv.LiveSports
import com.fetch.tv.core.livetv.LiveTvReminder
import com.fetch.tv.core.livetv.SportsLeague
import kotlinx.serialization.Serializable
import java.io.File

/**
 * The profile's Live TV settings, synced with the TV's `live_tv_settings` (see
 * [com.fetch.desktop.data.LayoutSync]). Null is "never set": it isn't pushed, so a computer that
 * hasn't been asked can't turn off what the TV turned on.
 */
@Serializable
data class LiveTvPrefs(
    /** `live_tv_enabled`: the sidebar entry, which also needs a source with channels. Off until turned on. */
    val enabled: Boolean? = null,
    /** `live_tv_start_on_last_channel`. */
    val startOnLastChannel: Boolean? = null,
    /** `live_tv_favourites`, by channel key. */
    val favourites: Set<String>? = null,
    /** `live_tv_favourite_teams`, as typed. */
    val teams: String? = null,
    /** `live_tv_league`: the league Home's Live now is narrowed to; blank for all. */
    val league: String? = null,
    /** `xmltv_urls`: each live addon's XMLTV guide, by the addon's base URL. */
    val xmltvUrls: Map<String, String>? = null
) {
    val isEnabled: Boolean get() = enabled == true
    val favouriteTeams: List<String> get() = LiveSports.teamsOf(teams.orEmpty())
    val sportsLeague: SportsLeague? get() = SportsLeague.entries.firstOrNull { it.name == league }

    fun withFavouriteToggled(key: String): LiveTvPrefs {
        val now = favourites.orEmpty()
        return copy(favourites = if (key in now) now - key else now + key)
    }

    /** With the guide of the addon at [addonBaseUrl] set to [url], or removed when it is blank. */
    fun withGuide(addonBaseUrl: String, url: String): LiveTvPrefs {
        val now = xmltvUrls.orEmpty()
        val value = url.trim()
        return copy(xmltvUrls = if (value.isEmpty()) now - addonBaseUrl else now + (addonBaseUrl to value))
    }

    companion object {
        /** Whether [url] can be a guide address: an http(s) link, as on the TV. */
        fun isValidGuideUrl(url: String): Boolean {
            val value = url.trim()
            return (value.startsWith("https://", ignoreCase = true) || value.startsWith("http://", ignoreCase = true)) &&
                value.length in 12..2048 && value.none { it.isWhitespace() }
        }
    }
}

/** What Live TV keeps on this computer only, as each TV does: where it was, its reminders, whether it was offered. */
@Serializable
data class LiveTvDevice(
    val lastSource: String? = null,
    val lastChannel: LiveTvReminder? = null,
    val reminders: List<LiveTvReminder> = emptyList(),
    val offered: Boolean = false,
    /** The genre last picked for each source. */
    val genres: Map<String, String> = emptyMap(),
    /** The genre each favourite was listed under, so Favourites reads that genre of a source that needs one. */
    val favouriteGenres: Map<String, String> = emptyMap()
)

fun liveTvDeviceFile(dir: File) = JsonFile(File(dir, "live-tv.json"), LiveTvDevice.serializer()) { LiveTvDevice() }
