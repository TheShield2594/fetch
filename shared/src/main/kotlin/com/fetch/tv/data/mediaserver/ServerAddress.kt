package com.fetch.tv.data.mediaserver

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Address and version rules for Jellyfin, Emby and Plex, shared by the TV and desktop apps so a
// server typed on one is read the same on the other.

/**
 * A typed server address as a base URL: `http://` when no scheme is given, no trailing slash,
 * and without a pasted `/web` page or [apiPath] (Emby's `/emby`). Null when it is not a URL.
 */
fun normalizeServerAddress(input: String, apiPath: String = ""): String? {
    var value = input.trim().trimEnd('/')
    if (value.isEmpty()) return null
    if (!value.contains("://")) value = "http://$value"
    val url = value.toHttpUrlOrNull() ?: return null
    if (url.host.isBlank() || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    val path = url.encodedPath.trimEnd('/')
        .removeSuffix("/web/index.html")
        .removeSuffix("/web")
        .trimEnd('/')
        .let { if (apiPath.isNotEmpty() && it.endsWith(apiPath, ignoreCase = true)) it.dropLast(apiPath.length) else it }
    return url.newBuilder()
        .encodedPath(path.ifEmpty { "/" })
        .query(null)
        .fragment(null)
        .build()
        .toString()
        .trimEnd('/')
}

/** True when a dotted [version] ("10.9.11", "1.40.2.8395-c67dce28e") is at least [minimum]. */
fun isAtLeastVersion(version: String?, minimum: String): Boolean {
    val actual = version?.split('.')?.map { it.takeWhile(Char::isDigit).toIntOrNull() } ?: return false
    if (actual.firstOrNull() == null) return false
    for ((index, required) in minimum.split('.').map(String::toInt).withIndex()) {
        val part = actual.getOrNull(index) ?: 0
        if (part != required) return part > required
    }
    return true
}
