package com.fetch.tv.core.server

import com.fetch.tv.core.deeplink.DeepLinkParser
import com.fetch.tv.domain.deeplink.AppDeepLink
import java.net.URI

/** A title the phone named, before any lookup. */
sealed interface PhoneTitleRef {
    /**
     * A content id Fetch opens as it is (`tt0133093`, `tmdb:603`, or an addon's own id). [type] is
     * `movie` or `series`, or null when the input didn't say (an IMDb id or link names both kinds).
     */
    data class Id(val id: String, val type: String?) : PhoneTitleRef

    /** A Trakt page (`trakt.tv/movies/the-matrix-1999`): only Trakt knows which title the slug is. */
    data class TraktSlug(val slug: String, val type: String) : PhoneTitleRef
}

/**
 * Reads what the phone pasted or picked: an id (IMDb, Cinemeta, TMDB, or an addon's id with its
 * type), an IMDb, Trakt or TMDB page, a Stremio web detail page, or a `fetch://` link.
 */
object PhoneTitleLinks {
    private const val MAX_INPUT_LENGTH = 2048
    private const val MAX_ID_LENGTH = 200

    private val IMDB_ID = Regex("^(?:imdb:)?(tt\\d{5,10})$", RegexOption.IGNORE_CASE)
    private val TMDB_ID = Regex("^tmdb:(\\d{1,10})$", RegexOption.IGNORE_CASE)
    private val DIGITS = Regex("^\\d{1,10}$")
    // Addon ids are short and plain ("kitsu:123", "mal:5114"); anything else isn't one.
    private val ADDON_ID = Regex("^[A-Za-z0-9][A-Za-z0-9_.:-]*$")
    private val STREMIO_DETAIL = Regex("(?:^|[/#])detail/([a-z]+)/([^/?#]+)", RegexOption.IGNORE_CASE)
    private val LEADING_DIGITS = Regex("^(\\d{1,10})(?:-|$)")

    /** `movie` or `series` for the words sites and addons use, or null for anything else. */
    fun normalizeType(value: String?): String? = when (value?.trim()?.lowercase()) {
        "movie", "movies", "film", "films" -> "movie"
        "series", "show", "shows", "tv", "tvshow", "tvshows" -> "series"
        else -> null
    }

    /**
     * [input] as a title, with [type] (`movie`/`series`, from a search result) used when the input
     * itself doesn't say. Null when it isn't something that names a title.
     */
    fun parse(input: String, type: String? = null): PhoneTitleRef? {
        val text = input.trim()
        if (text.isEmpty() || text.length > MAX_INPUT_LENGTH) return null
        val givenType = normalizeType(type)

        IMDB_ID.matchEntire(text)?.let { return PhoneTitleRef.Id(it.groupValues[1].lowercase(), givenType) }
        TMDB_ID.matchEntire(text)?.let { return PhoneTitleRef.Id("tmdb:${it.groupValues[1]}", givenType) }
        // A bare number is a TMDB id; which kind of title it is has to come with it.
        if (DIGITS.matches(text)) return PhoneTitleRef.Id("tmdb:$text", givenType)

        val scheme = text.substringBefore("://", "").lowercase()
        when (scheme) {
            "fetch" -> return (DeepLinkParser.parse(text) as? AppDeepLink.Meta)?.let { PhoneTitleRef.Id(it.id, it.type) }
            "stremio" -> return stremioDetail(text)
            "http", "https" -> return parseWebPage(text)
            "" -> Unit
            else -> return null
        }
        // A link pasted without its scheme ("imdb.com/title/tt0133093").
        if (text.contains('/') && text.substringBefore('/').contains('.')) return parseWebPage("https://$text")

        // A search result's own id, which only opens with the type the result came with.
        if (givenType != null && text.length <= MAX_ID_LENGTH && ADDON_ID.matches(text)) {
            return PhoneTitleRef.Id(text, givenType)
        }
        return null
    }

    private fun parseWebPage(url: String): PhoneTitleRef? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotBlank() }.map(::decode)
        return when {
            host == "imdb.com" || host.endsWith(".imdb.com") -> {
                // `/title/tt…/`, also behind a language prefix (`/de/title/tt…`).
                val index = segments.indexOf("title")
                segments.getOrNull(index + 1)?.takeIf { index >= 0 }
                    ?.let { IMDB_ID.matchEntire(it) }
                    ?.let { PhoneTitleRef.Id(it.groupValues[1].lowercase(), null) }
            }
            host == "trakt.tv" || host.endsWith(".trakt.tv") -> {
                // `/movies/<slug>` or `/shows/<slug>[/seasons/1/…]`; a user's list isn't a title.
                val type = normalizeType(segments.getOrNull(0)) ?: return null
                val slug = segments.getOrNull(1)?.takeIf { it.length <= MAX_ID_LENGTH && ADDON_ID.matches(it) } ?: return null
                PhoneTitleRef.TraktSlug(slug, type)
            }
            host == "themoviedb.org" || host.endsWith(".themoviedb.org") -> {
                // `/movie/603-the-matrix` or `/tv/1396-breaking-bad/season/1`.
                val index = segments.indexOfFirst { it == "movie" || it == "tv" }
                if (index < 0) return null
                val type = normalizeType(segments[index]) ?: return null
                val id = segments.getOrNull(index + 1)?.let { LEADING_DIGITS.find(it)?.groupValues?.get(1) } ?: return null
                PhoneTitleRef.Id("tmdb:$id", type)
            }
            host == "web.stremio.com" || host == "app.strem.io" || host == "stremio.com" -> stremioDetail(url)
            else -> null
        }
    }

    /** `web.stremio.com/#/detail/movie/tt0133093` or `stremio:///detail/series/tt0903747`. */
    private fun stremioDetail(url: String): PhoneTitleRef? {
        val match = STREMIO_DETAIL.find(url) ?: return null
        val type = normalizeType(match.groupValues[1]) ?: return null
        val id = decode(match.groupValues[2]).trim()
        if (id.isEmpty() || id.length > MAX_ID_LENGTH || !ADDON_ID.matches(id)) return null
        return PhoneTitleRef.Id(IMDB_ID.matchEntire(id)?.groupValues?.get(1)?.lowercase() ?: id, type)
    }

    private fun decode(value: String): String =
        runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
