package com.fetch.tv.core.deeplink

import com.fetch.tv.core.util.UriParts
import com.fetch.tv.core.util.formUrlDecode
import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.core.util.parseUri
import com.fetch.tv.domain.deeplink.AppDeepLink

object DeepLinkParser {
    private const val MAX_SEARCH_QUERY_LENGTH = 200

    /** The link [parse] reads as a search for [query]. */
    fun searchUrl(query: String): String =
        "fetch://search?q=" + formUrlEncode(query).replace("+", "%20")

    /** The link [parse] reads as the Detail page of [id], a [type] ("movie" or "series") title. */
    fun metaUrl(type: String, id: String): String =
        "fetch://meta?type=" + formUrlEncode(type).replace("+", "%20") +
            "&id=" + formUrlEncode(id).replace("+", "%20")

    fun parse(url: String): AppDeepLink? {
        val parsedUrl = parseUri(url.trim()) ?: return null
        val scheme = parsedUrl.scheme?.lowercase().orEmpty()
        if (scheme == "stremio") {
            val host = parsedUrl.host?.lowercase().orEmpty()
            return if (looksLikeAddonHost(host)) {
                customSchemeToHttpsUrl(url, scheme)?.let(AppDeepLink::AddonInstall)
            } else {
                null
            }
        }
        if (scheme != "fetch") return null

        val host = parsedUrl.host?.lowercase().orEmpty()
        val pathSegments = parsedUrl.rawPath
            ?.split("/")
            .orEmpty()
            .mapNotNull { segment -> decode(segment).trim().takeIf(String::isNotBlank) }

        return when (host) {
            "meta" -> parseMetaFromParameters(parsedUrl) ?: parseMetaFromPath(pathSegments)
            "detail", "details", "open", "watch" -> parseMetaFromPath(pathSegments)
            "movie", "movies", "series", "show", "shows", "tv" -> {
                val type = normalizeMediaType(host)
                val id = pathSegments.firstOrNull()?.let(::normalizeId).orEmpty()
                if (type.isBlank() || id.isBlank()) null else AppDeepLink.Meta(type = type, id = id)
            }
            "imdb", "tmdb" -> parseProviderMetaDeepLink(host, pathSegments, parsedUrl)
            "search" -> firstParameter(queryParameters(parsedUrl), "q", "query")
                ?.take(MAX_SEARCH_QUERY_LENGTH)
                ?.let(AppDeepLink::Search)
            "auth" -> null
            else -> {
                if (looksLikeAddonHost(host)) {
                    customSchemeToHttpsUrl(url, scheme)?.let(AppDeepLink::AddonInstall)
                } else {
                    null
                }
            }
        }
    }

    private fun parseMetaFromParameters(parsedUrl: UriParts): AppDeepLink.Meta? {
        val parameters = queryParameters(parsedUrl)
        val type = firstParameter(parameters, "type", "mediaType", "media_type")
            ?.let(::normalizeMediaType)
            .orEmpty()
        val id = firstParameter(parameters, "id", "imdb", "imdbId", "imdb_id")
            ?.let(::normalizeId)
            ?: firstParameter(parameters, "tmdb", "tmdbId", "tmdb_id")
                ?.let { "tmdb:${it.removePrefix("tmdb:").trim()}" }
            ?: ""
        val addon = firstParameter(parameters, "addon")
            ?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }
        return if (type.isBlank() || id.isBlank()) null else AppDeepLink.Meta(type = type, id = id, addonBaseUrl = addon)
    }

    private fun parseMetaFromPath(pathSegments: List<String>): AppDeepLink.Meta? {
        if (pathSegments.size < 2) return null
        val type = normalizeMediaType(pathSegments[0])
        val id = normalizeId(pathSegments[1])
        return if (type.isBlank() || id.isBlank()) null else AppDeepLink.Meta(type = type, id = id)
    }

    private fun parseProviderMetaDeepLink(
        provider: String,
        pathSegments: List<String>,
        parsedUrl: UriParts
    ): AppDeepLink.Meta? {
        val first = pathSegments.firstOrNull().orEmpty()
        val second = pathSegments.getOrNull(1).orEmpty()
        val firstAsType = normalizeMediaType(first)
        val queryType = firstParameter(queryParameters(parsedUrl), "type", "mediaType", "media_type")
            ?.let(::normalizeMediaType)
            .orEmpty()
        val type = firstAsType.ifBlank { queryType }
        val rawId = if (firstAsType.isNotBlank()) second else first
        val id = when (provider) {
            "tmdb" -> rawId.removePrefix("tmdb:").trim().takeIf(String::isNotBlank)?.let { "tmdb:$it" }
            else -> normalizeId(rawId).takeIf(String::isNotBlank)
        }.orEmpty()
        return if (type.isBlank() || id.isBlank()) null else AppDeepLink.Meta(type = type, id = id)
    }

    private fun queryParameters(parsedUrl: UriParts): Map<String, String> {
        return parsedUrl.rawQuery
            ?.split("&")
            .orEmpty()
            .mapNotNull { pair ->
                val index = pair.indexOf("=")
                if (index < 0) return@mapNotNull null
                val key = decode(pair.substring(0, index)).trim()
                val value = decode(pair.substring(index + 1)).trim()
                if (key.isBlank() || value.isBlank()) null else key to value
            }
            .toMap()
    }

    private fun firstParameter(parameters: Map<String, String>, vararg keys: String): String? {
        return keys.firstNotNullOfOrNull { key ->
            parameters[key]?.trim()?.takeIf(String::isNotBlank)
        }
    }

    private fun normalizeMediaType(value: String): String {
        return when (value.trim().lowercase()) {
            "movie", "movies", "film", "films" -> "movie"
            "series", "show", "shows", "tv", "tvshow", "tvshows" -> "series"
            else -> ""
        }
    }

    private fun normalizeId(value: String): String {
        return value.trim()
            .removePrefix("imdb:")
            .takeIf(String::isNotBlank)
            .orEmpty()
    }

    private fun looksLikeAddonHost(host: String): Boolean {
        return host.contains('.') ||
            host.equals("localhost", ignoreCase = true) ||
            host.any(Char::isDigit)
    }

    private fun customSchemeToHttpsUrl(url: String, scheme: String): String? {
        val prefix = "$scheme://"
        val rest = url.trim()
            .takeIf { it.startsWith(prefix, ignoreCase = true) }
            ?.substring(prefix.length)
            ?.takeIf { it.isNotBlank() && !it.startsWith("/") }
            ?: return null
        return "https://$rest"
    }

    private fun decode(value: String): String {
        return runCatching { formUrlDecode(value) }.getOrDefault(value)
    }
}
