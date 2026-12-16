package com.fetch.tv.data.mediaserver.client

import com.fetch.tv.core.util.currentTimeMillis
import com.fetch.tv.core.util.parseIsoInstantMillis
import com.fetch.tv.core.util.toWebUrlOrNull
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

internal val serverJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
    isLenient = true
    encodeDefaults = true
}

/** An answer to a server request; [url] is where it came from after any redirect the transport followed. */
internal class ServerResponse(val code: Int, val body: String, val url: String)

/**
 * Sends one request. Throws [ServerAuthException] on 401 and [ServerException] on any other
 * failure; messages never contain the URL (it may hold a token). A redirect is not followed by
 * this call (the transport follows only those within the request's origin): it fails as its status.
 */
internal suspend fun HttpTransport.send(
    service: String,
    method: String,
    url: String,
    headers: Map<String, String>,
    body: String? = null
): ServerResponse {
    if (url.toWebUrlOrNull() == null) throw ServerException("That $service address isn't valid")
    val response = try {
        execute(HttpRequest(method, url, mapOf("Accept" to "application/json") + headers, body))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        throw ServerException("Couldn't reach the $service server")
    }
    if (response.code == 401) throw ServerAuthException("$service rejected the sign-in")
    if (!response.isSuccessful) throw ServerException("$service request failed (HTTP ${response.code})", response.code)
    return ServerResponse(response.code, response.body, response.url ?: url)
}

/**
 * An anonymous GET that follows up to five redirects to any address (a server moved to HTTPS or
 * behind a proxy), for finding where a server answers. Never used with a token.
 */
internal suspend fun HttpTransport.probe(service: String, url: String, headers: Map<String, String>): ServerResponse {
    var current = url
    repeat(MAX_REDIRECTS + 1) {
        val parsed = current.toWebUrlOrNull() ?: throw ServerException("That $service address isn't valid")
        val response = try {
            execute(HttpRequest("GET", current, mapOf("Accept" to "application/json") + headers))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw ServerException("Couldn't reach the $service server")
        }
        val location = response.header("Location")?.trim()?.takeIf { it.isNotEmpty() }
        if (response.code in REDIRECTS && location != null) {
            // Against the address that answered: the transport may have moved it to HTTPS already.
            val base = response.url?.toWebUrlOrNull() ?: parsed
            current = base.resolve(location)?.toString() ?: throw ServerException("Couldn't reach the $service server")
            return@repeat
        }
        if (response.code == 401) throw ServerAuthException("$service rejected the sign-in")
        if (!response.isSuccessful) throw ServerException("$service request failed (HTTP ${response.code})", response.code)
        return ServerResponse(response.code, response.body, response.url ?: current)
    }
    throw ServerException("Couldn't reach the $service server")
}

private const val MAX_REDIRECTS = 5
private val REDIRECTS = setOf(301, 302, 303, 307, 308)

/** [baseUrl] plus [path] (already encoded, starting with '/') and the non-null [query] values. */
internal fun buildUrl(baseUrl: String, path: String, query: Map<String, String?> = emptyMap()): String {
    require(path.startsWith('/'))
    val base = baseUrl.toWebUrlOrNull() ?: throw ServerException("That server address isn't valid")
    val root = base.rebuild(encodedPath = base.encodedPath.trimEnd('/') + path, clearQuery = true, clearFragment = true).toString()
    val pairs = query.entries.mapNotNull { (key, value) -> value?.let { queryComponent(key) + "=" + queryComponent(it) } }
    return if (pairs.isEmpty()) root else root + "?" + pairs.joinToString("&")
}

/** [value] encoded as one URL path segment, as OkHttp's `addPathSegment` does. */
internal fun pathSegment(value: String): String = percentEncode(value, PATH_SEGMENT_KEEP_OUT)

/** [value] encoded as a query name or value, as OkHttp's `addQueryParameter` does (`+` as `%2B`, space as `%20`). */
internal fun queryComponent(value: String): String = percentEncode(value, QUERY_COMPONENT_KEEP_OUT)

private const val PATH_SEGMENT_KEEP_OUT = " \"<>^`{}|/\\?#%"
private const val QUERY_COMPONENT_KEEP_OUT = " !\"#$&'(),/:;<=>?@[]\\^`{|}~+%"
private const val HEX = "0123456789ABCDEF"

private fun percentEncode(value: String, keepOut: String): String = buildString {
    for (byte in value.encodeToByteArray()) {
        val b = byte.toInt() and 0xFF
        val c = b.toChar()
        if (b < 0x20 || b >= 0x7F || c in keepOut) {
            append('%').append(HEX[b shr 4]).append(HEX[b and 0x0F])
        } else {
            append(c)
        }
    }
}

/** Drops characters a header value may not hold (quotes, line breaks, non-ASCII). */
internal fun String.headerValue(): String = filter { it in ' '..'~' && it != '"' }

internal fun parseInstantMs(value: String?): Long? = value?.takeIf { it.isNotBlank() }?.let(::parseIsoInstantMillis)

internal fun String?.imdbOrNull(): String? = this?.trim()?.takeIf { it.startsWith("tt") && it.length > 2 }

/** A server item's or the host's name from a base URL, for an account a server didn't name. */
internal fun hostOf(address: String): String = address.toWebUrlOrNull()?.host.orEmpty()

internal suspend fun bestEffort(block: suspend () -> Unit): Boolean = try {
    block()
    true
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    false
}

/**
 * IMDb id → item ids for whole libraries, built from paged listings and kept for a few minutes.
 * The fallback when a server cannot look a title up directly.
 */
internal class ImdbIndex(private val ttlMs: Long = 10 * 60_000L, private val now: () -> Long = ::currentTimeMillis) {
    private val mutex = Mutex()
    private val cache = HashMap<String, Pair<Long, Map<String, List<String>>>>()

    /** Item ids for [imdb] in the library [key]; [page] returns (imdb, itemId) pairs from [start]. */
    suspend fun lookup(key: String, imdb: String, page: suspend (start: Int, size: Int) -> List<Pair<String?, String>>): List<String> {
        val time = now()
        val cached = mutex.withLock { cache[key]?.takeIf { time - it.first < ttlMs } }
        val entry = cached ?: (time to build(page)).also { built -> mutex.withLock { cache[key] = built } }
        return entry.second[imdb].orEmpty()
    }

    private suspend fun build(page: suspend (start: Int, size: Int) -> List<Pair<String?, String>>): Map<String, List<String>> {
        val entries = mutableListOf<Pair<String?, String>>()
        while (entries.size < MAX_ITEMS) {
            val items = page(entries.size, PAGE_SIZE)
            entries += items
            if (items.size < PAGE_SIZE) break
        }
        return entries.mapNotNull { (imdb, id) -> imdb?.let { it to id } }.groupBy({ it.first }, { it.second })
    }

    private companion object {
        const val PAGE_SIZE = 500
        const val MAX_ITEMS = 50_000
    }
}
