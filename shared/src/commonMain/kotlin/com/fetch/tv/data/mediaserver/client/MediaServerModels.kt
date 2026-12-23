package com.fetch.tv.data.mediaserver.client

import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.data.mediaserver.ServerPlaybackTarget
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.StreamBehaviorHints
import com.fetch.tv.core.util.formatFixed
import kotlinx.serialization.Serializable

// Jellyfin, Emby and Plex as the desktop and Apple TV apps sign in to them (the Android TV app
// has its own, richer, `ServerProvider`s). Accounts are kept by each app: the desktop in
// servers.json, the Apple TV in the Keychain.

/** The kinds of media server Fetch can sign in to. */
@Serializable
enum class ServerKind(val label: String) { JELLYFIN("Jellyfin"), EMBY("Emby"), PLEX("Plex") }

/** A movie or TV library on a server; only [selected] ones are searched and shown. */
@Serializable
data class ServerLib(
    val id: String,
    val name: String,
    /** "movie" or "series". */
    val type: String,
    val selected: Boolean = true
)

/** One signed-in server user. [token] is a secret and never appears in [toString]. */
@Serializable
data class ServerAccount(
    /** A random UUID: the stable local id. */
    val id: String,
    val kind: ServerKind,
    /** The server's name. */
    val name: String,
    /** Base URL without a trailing slash (and without Emby's `/emby` prefix). */
    val address: String,
    val serverId: String,
    val userId: String,
    val userName: String,
    val token: String,
    val libraries: List<ServerLib> = emptyList(),
    val enabled: Boolean = true
) {
    override fun toString(): String =
        "ServerAccount(id=$id, kind=$kind, name=$name, address=$address, userName=$userName, libraries=${libraries.size}, enabled=$enabled)"
}

/** One version of a title on a server, playable directly by mpv. */
data class ServerStream(
    val accountId: String,
    val itemId: String,
    val mediaSourceId: String?,
    /** Direct-play URL with the token included. */
    val url: String,
    val fileName: String?,
    val sizeBytes: Long?,
    val width: Int?,
    val height: Int?,
    val videoCodec: String?,
    val audioCodec: String?,
    val audioChannels: Int?,
    val bitrate: Long?,
    val durationMs: Long?,
    val resumePositionMs: Long?,
    /** The server's external subtitle files for this version (embedded tracks are in the file itself). */
    val subtitles: List<ServerSubtitle> = emptyList(),
    /** A Live TV channel's opened stream, closed when playback stops; null for anything else. */
    val liveStreamId: String? = null,
    /** The playback session the server opened [liveStreamId] in. */
    val playSessionId: String? = null,
    /** This version's place among the title's, as Plex asks for a transcode of it. */
    val mediaIndex: Int = 0
) {
    override fun toString(): String = "ServerStream(accountId=$accountId, itemId=$itemId, mediaSourceId=$mediaSourceId)"
}

/** An external subtitle file of a [ServerStream]; [url] includes the token. */
data class ServerSubtitle(
    val url: String,
    /** The language code as the server gives it ("eng", "en"), when known. */
    val language: String?,
    val title: String?,
    val forced: Boolean,
    val default: Boolean
) {
    override fun toString(): String = "ServerSubtitle(language=$language, title=$title, forced=$forced, default=$default)"
}

/** One page of a library listing; [total] is the library's item count as the server reports it. */
data class ServerPageResult(val items: List<MetaPreview>, val total: Int)

/** Orders a library listing. */
enum class ServerSort(val label: String) {
    ADDED("Recently added"),
    TITLE("Title A–Z"),
    YEAR("Newest"),
}

/** A server's continue-watching entry, keyed by IMDb id (the series id for an episode). */
data class ServerResume(
    val imdbId: String,
    /** "movie" or "series". */
    val type: String,
    val name: String,
    val season: Int?,
    val episode: Int?,
    val episodeTitle: String?,
    val positionMs: Long,
    val durationMs: Long,
    val lastPlayedEpochMs: Long,
    val poster: String?,
    val backdrop: String?
)

/** A server request failed; [status] is the HTTP status when there was one. */
open class ServerException(message: String, val status: Int? = null) : Exception(message)

/** The server rejected the credentials or token (HTTP 401): sign in again. */
class ServerAuthException(message: String) : ServerException(message, 401)

/**
 * This stream as an addon-style [Stream] labelled [label]. The title line spells out resolution,
 * codecs, channels and size in the tokens StreamTitleParser understands ("2160p HEVC TrueHD 7.1").
 */
fun ServerStream.toStream(label: String): Stream {
    val quality = listOfNotNull(
        resolutionLabel(width, height),
        videoCodecLabel(videoCodec),
        audioCodecLabel(audioCodec),
        channelsLabel(audioChannels)
    ).joinToString(" ")
    val title = listOfNotNull(quality.ifBlank { null }, sizeBytes?.takeIf { it > 0 }?.let(::sizeLabel))
        .joinToString(" • ")
        .ifBlank { null }
    return Stream(
        name = label,
        title = title,
        description = fileName,
        url = url,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(
            notWebReady = null,
            bingeGroup = null,
            countryWhitelist = null,
            proxyHeaders = null,
            videoSize = sizeBytes?.takeIf { it > 0 },
            filename = fileName
        ),
        addonName = label,
        addonLogo = null,
        serverTarget = ServerPlaybackTarget(ServerItemRef(accountId, itemId), mediaSourceId)
    )
}

internal fun resolutionLabel(width: Int?, height: Int?): String? {
    val w = width ?: 0
    val h = height ?: 0
    return when {
        w >= 3200 || h >= 2000 -> "2160p"
        w >= 2200 || h >= 1300 -> "1440p"
        w >= 1800 || h >= 1000 -> "1080p"
        w >= 1200 || h >= 700 -> "720p"
        h > 0 -> "${h}p"
        else -> null
    }
}

private fun videoCodecLabel(codec: String?): String? = when (val c = codec?.lowercase()?.trim()) {
    null, "" -> null
    "hevc", "h265", "x265" -> "HEVC"
    "h264", "avc", "x264" -> "H264"
    "av1" -> "AV1"
    "vp9" -> "VP9"
    "vc1" -> "VC1"
    "mpeg2video", "mpeg2" -> "MPEG2"
    else -> c.uppercase()
}

private fun audioCodecLabel(codec: String?): String? = when (val c = codec?.lowercase()?.trim()) {
    null, "" -> null
    "truehd" -> "TrueHD"
    "eac3" -> "EAC3"
    "ac3" -> "AC3"
    "dca", "dts" -> "DTS"
    "dts-hd ma", "dtshd" -> "DTS-HD MA"
    "aac" -> "AAC"
    "flac" -> "FLAC"
    "opus" -> "Opus"
    "mp3" -> "MP3"
    else -> c.uppercase()
}

private fun channelsLabel(channels: Int?): String? = when (channels) {
    null, 0 -> null
    1 -> "1.0"
    2 -> "2.0"
    3 -> "2.1"
    6 -> "5.1"
    7 -> "6.1"
    8 -> "7.1"
    else -> "${channels}ch"
}

private fun sizeLabel(bytes: Long): String {
    val gb = bytes / 1_073_741_824.0
    return if (gb >= 1) "${formatFixed(gb, 1)} GB" else "${formatFixed(bytes / 1_048_576.0, 0)} MB"
}

/** How a filter row's library page is narrowed, as the TV's `WatchedFilter`. */
enum class ServerRowWatched(val label: String) { ANY("Any"), UNWATCHED("Unwatched"), WATCHED("Watched") }

/** How a filter row's library page is sorted, as the TV's `FilterRowSort`. */
enum class ServerRowSort(val label: String) {
    DATE_ADDED("Date added"),
    TITLE("Title"),
    RELEASE_DATE("Release date"),
    RATING("Rating"),
    RANDOM("Random")
}

/** A filter row's filters over a server library (the TV's `FilterRowFilters`), applied by the server. */
@Serializable
data class ServerRowFilters(
    val genre: String? = null,
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val watched: ServerRowWatched = ServerRowWatched.ANY,
    val minRating: Double? = null,
    val sort: ServerRowSort = ServerRowSort.DATE_ADDED,
    val descending: Boolean = true
)

/**
 * Who is asking, as a server lists it among its devices: [product] ("Fetch Desktop"),
 * [version], a [deviceId] that stays the same for this installation, the [deviceName] and the
 * [platform] ("Linux", "tvOS").
 */
class ServerClientInfo(
    val product: String,
    val version: String,
    val deviceId: String,
    val deviceName: String,
    val platform: String
)

/** A Live TV channel on a media server. [itemId] is the server's own id; it plays like any other item. */
data class ServerLiveChannel(
    val itemId: String,
    val name: String,
    val number: String? = null,
    val logo: String? = null,
    val currentProgram: ServerLiveProgram? = null
)

/** A finished Live TV recording, which plays as the server's item [itemId]. */
data class ServerRecording(
    val itemId: String,
    val name: String,
    val image: String? = null,
    val overview: String? = null
)

/** One programme in a server's guide, in epoch milliseconds. */
data class ServerLiveProgram(
    val channelItemId: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val overview: String? = null,
    val episodeTitle: String? = null,
    /** The guide's genres, with "Sports" added when the server flags it as sports (Live Now). */
    val genres: List<String> = emptyList(),
    /** The server says it's a repeat. */
    val isRepeat: Boolean = false,
    /** A picture of the programme, wide when the server has one (#1676). */
    val image: String? = null,
    /** What the server's DVR knows it by (#1690); null when it can't be recorded. */
    val recordId: String? = null,
    /** An episode, whose series the DVR can record too. */
    val inSeries: Boolean = false
)

/**
 * What a server's DVR will record of a programme (#1690): the ids to cancel it by, null for what
 * isn't set. Both can be set, when a series rule picked this airing.
 */
data class ServerLiveSchedule(val recordingId: String? = null, val seriesId: String? = null)
