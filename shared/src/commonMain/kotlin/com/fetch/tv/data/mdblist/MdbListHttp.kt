package com.fetch.tv.data.mdblist

import com.fetch.tv.core.util.currentTimeMillis
import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.core.util.parseHttpDateMillis
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.concurrent.Volatile

/**
 * How a request to MDBList is signed: an API key (the `apikey` query parameter, as the TV's
 * ratings use) or an OAuth access token from the device sign-in (the TV's account).
 */
sealed interface MdbListAuth {
    data class ApiKey(val key: String) : MdbListAuth {
        override fun toString(): String = "ApiKey()"
    }

    data class Bearer(val accessToken: String) : MdbListAuth {
        override fun toString(): String = "Bearer()"
    }
}

/** A failed MDBList request. [retryAtEpochMs] is set when MDBList's rate limit was hit. */
class MdbListException(
    val status: Int? = null,
    val code: String? = null,
    val retryAtEpochMs: Long? = null,
    message: String = "MDBList request failed" + (status?.let { " (HTTP $it)" } ?: "")
) : Exception(message) {
    val unauthorized: Boolean get() = status == 401 || status == 403
}

class MdbListResponse(val status: Int, val body: String, private val response: HttpResponse? = null) {
    /** The header [name], whatever its case. */
    fun header(name: String): String? = response?.header(name)

    /** The `error` field of an error body (`authorization_pending`, `invalid_grant`, …). */
    fun errorCode(): String? = runCatching {
        ((Json.parseToJsonElement(body) as? JsonObject)?.get("error") as? JsonPrimitive)?.contentOrNull
    }.getOrNull()?.takeIf { code -> code.length in 1..64 && code.all { it in 'a'..'z' || it == '_' } }
}

/**
 * MDBList's REST API (api.mdblist.com), as the TV's `MdbListHttpClient`, for the desktop and the
 * Apple TV: JSON in and out, the `User-Agent` Fetch sends, and its rate limit honoured. Once
 * MDBList answers 429, or says no requests remain, every request fails fast until the limit
 * resets instead of spending more.
 */
class MdbListHttp(
    private val transport: HttpTransport,
    baseUrl: String = DEFAULT_BASE_URL,
    private val appVersion: String,
    private val clock: () -> Long = ::currentTimeMillis
) {
    private val base = baseUrl.trimEnd('/')

    @Volatile
    private var blockedUntil = 0L

    /** When the rate limit lets requests through again, or null when it isn't blocking. */
    val rateLimitedUntil: Long? get() = blockedUntil.takeIf { it > clock() }

    suspend fun get(path: String, auth: MdbListAuth?, query: Map<String, String> = emptyMap()): MdbListResponse =
        execute("GET", path, query, null, HttpRequest.JSON, auth)

    suspend fun post(path: String, body: JsonElement, auth: MdbListAuth?, query: Map<String, String> = emptyMap()): MdbListResponse =
        execute("POST", path, query, body.toString(), HttpRequest.JSON, auth)

    suspend fun put(path: String, body: JsonElement, auth: MdbListAuth?): MdbListResponse =
        execute("PUT", path, emptyMap(), body.toString(), HttpRequest.JSON, auth)

    suspend fun delete(path: String, auth: MdbListAuth?): MdbListResponse =
        execute("DELETE", path, emptyMap(), null, HttpRequest.JSON, auth)

    /** A form POST (the OAuth endpoints). Any status is returned: the caller reads the error. */
    suspend fun postForm(path: String, fields: Map<String, String>): MdbListResponse =
        execute("POST", path, emptyMap(), encode(fields), FORM, null, anyStatus = true)

    private suspend fun execute(
        method: String,
        path: String,
        query: Map<String, String>,
        body: String?,
        contentType: String,
        auth: MdbListAuth?,
        anyStatus: Boolean = false
    ): MdbListResponse {
        require(path.startsWith('/') && !path.startsWith("//") && '?' !in path) { "Invalid MDBList path" }
        rateLimitedUntil?.let { throw MdbListException(429, "rate_limited", it, RATE_LIMITED) }
        val params = if (auth is MdbListAuth.ApiKey) query + ("apikey" to auth.key) else query
        val url = base + path + if (params.isEmpty()) "" else "?" + encode(params)
        val headers = buildMap {
            put("Accept", "application/json")
            put("User-Agent", "Fetch/$appVersion")
            if (auth is MdbListAuth.Bearer) put("Authorization", "Bearer ${auth.accessToken}")
        }
        val answer = transport.execute(HttpRequest(method, url, headers, body, contentType))
        val response = MdbListResponse(answer.code, answer.body, answer)
        noteRateLimit(response)
        if (response.status == 429) throw MdbListException(429, "rate_limited", blockedUntil, RATE_LIMITED)
        if (!anyStatus && response.status !in 200..299) throw MdbListException(response.status, response.errorCode())
        return response
    }

    private fun noteRateLimit(response: MdbListResponse) {
        val remaining = response.header("X-RateLimit-Remaining")?.trim()?.toLongOrNull()
        if (response.status != 429 && remaining != 0L) return
        val now = clock()
        val reset = response.header("X-RateLimit-Reset")?.trim()?.toLongOrNull()
            ?.takeIf { it in 1..Long.MAX_VALUE / 1000 }?.times(1000)
        val retryAt = response.header("Retry-After")?.let { mdbListRetryAfterMs(it, now) }
        blockedUntil = maxOf(now + 1_000L, retryAt ?: reset ?: (now + 60_000L))
    }

    private fun encode(fields: Map<String, String>) =
        fields.entries.joinToString("&") { (k, v) -> formUrlEncode(k) + "=" + formUrlEncode(v) }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.mdblist.com"
        private const val FORM = "application/x-www-form-urlencoded"
        private const val RATE_LIMITED = "MDBList's request limit was reached; try again later"
    }
}

/** A `Retry-After` header (seconds, or an HTTP date) as an epoch time. */
fun mdbListRetryAfterMs(value: String, now: Long): Long? {
    value.trim().toLongOrNull()?.let { seconds ->
        return seconds.takeIf { it in 0..(Long.MAX_VALUE - now) / 1000 }?.let { now + it * 1000 }
    }
    return parseHttpDateMillis(value.trim())
}
