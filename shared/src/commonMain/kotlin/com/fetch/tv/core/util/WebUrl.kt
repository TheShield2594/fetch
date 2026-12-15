package com.fetch.tv.core.util

/**
 * An http or https URL, read and written by OkHttp's rules (its `HttpUrl`): the scheme and host
 * lowercased, the default port dropped, characters escaped where OkHttp escapes them.
 */
interface WebUrl {
    val scheme: String

    /** Decoded; empty when there is none. */
    val username: String

    /** Decoded; empty when there is none. */
    val password: String

    /** Without brackets for an IPv6 address. */
    val host: String
    val port: Int

    /** Starts with `/`. */
    val encodedPath: String
    val encodedPathSegments: List<String>

    /** [link] resolved against this URL, or null when the result isn't an http(s) URL. */
    fun resolve(link: String): WebUrl?

    /**
     * This URL with the given parts changed: `newBuilder()`, then `port`, `encodedPath` (which
     * must start with `/`), `query(null)` and `fragment(null)` as asked, then `build()`.
     * Throws IllegalArgumentException for a port outside 1..65535 or a path without `/`.
     */
    fun rebuild(
        encodedPath: String? = null,
        port: Int? = null,
        clearQuery: Boolean = false,
        clearFragment: Boolean = false
    ): WebUrl
}

/** [this] as an http or https URL, as OkHttp's `toHttpUrlOrNull()` reads it; null when it isn't one. */
expect fun String.toWebUrlOrNull(): WebUrl?
