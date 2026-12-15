package com.fetch.tv.core.util

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

actual fun String.toWebUrlOrNull(): WebUrl? = toHttpUrlOrNull()?.let(::OkHttpWebUrl)

private class OkHttpWebUrl(private val url: HttpUrl) : WebUrl {
    override val scheme: String get() = url.scheme
    override val username: String get() = url.username
    override val password: String get() = url.password
    override val host: String get() = url.host
    override val port: Int get() = url.port
    override val encodedPath: String get() = url.encodedPath
    override val encodedPathSegments: List<String> get() = url.encodedPathSegments

    override fun resolve(link: String): WebUrl? = url.resolve(link)?.let(::OkHttpWebUrl)

    override fun rebuild(encodedPath: String?, port: Int?, clearQuery: Boolean, clearFragment: Boolean): WebUrl {
        val builder = url.newBuilder()
        if (port != null) builder.port(port)
        if (encodedPath != null) builder.encodedPath(encodedPath)
        if (clearQuery) builder.query(null)
        if (clearFragment) builder.fragment(null)
        return OkHttpWebUrl(builder.build())
    }

    override fun toString(): String = url.toString()
}
