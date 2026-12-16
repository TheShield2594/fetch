package com.fetch.tv.kit

import com.fetch.tv.data.mediaserver.client.ServerAccount

/** A Jellyfin, Emby or Plex server the open profile is signed in to, for Settings › Media servers. */
class MediaServerSummary(
    val id: String,
    /** "Jellyfin", "Emby" or "Plex". */
    val kind: String,
    /** The server's name. */
    val name: String,
    val address: String,
    val userName: String,
    /** Off: kept, but neither its files nor its rows show. */
    val enabled: Boolean,
    val libraries: List<MediaServerLibrary>
) {
    /** How its sources are labelled: "Jellyfin · Den". */
    val label: String get() = "$kind · $name"
}

/** One of a server's movie or TV libraries; only [selected] ones are searched and shown. */
class MediaServerLibrary(
    val id: String,
    val name: String,
    /** "movie" or "series". */
    val type: String,
    val selected: Boolean
)

/** A plex.tv code to enter at [url] (plex.tv/link) within [expiresInSeconds]. */
class PlexCode(val code: String, val url: String, val expiresInSeconds: Int)

internal fun ServerAccount.toSummary() = MediaServerSummary(
    id = id,
    kind = kind.label,
    name = name,
    address = address,
    userName = userName,
    enabled = enabled,
    libraries = libraries.map { MediaServerLibrary(it.id, it.name, it.type, it.selected) }
)

