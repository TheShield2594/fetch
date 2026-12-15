package com.fetch.tv.core.util

/** The parts of a URI the apps read, as `java.net.URI` gives them (raw: still escaped). */
data class UriParts(
    val scheme: String?,
    val host: String?,
    val rawPath: String?,
    val rawQuery: String?
)

/** `java.net.URI(text)`'s parts, or null when it isn't a URI by RFC 2396 (as the JDK reads it). */
expect fun parseUri(text: String): UriParts?
