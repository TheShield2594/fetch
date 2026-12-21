package com.fetch.tv.data.stremio

import com.fetch.tv.core.tracking.StremioApiException
import com.fetch.tv.core.tracking.StremioLibraryItem
import com.fetch.tv.core.tracking.parseStremioLibrary
import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** A Stremio link code, and the page on stremio.com where a phone approves it. */
data class StremioLinkCode(val code: String, val link: String)

/** A Stremio answer that wasn't a success, or had no result where one was due. */
class StremioHttpException(message: String) : Exception(message)

/**
 * The few Stremio account calls the one-off history import needs, as the Android TV's
 * `StremioAccountApi` makes them, on [HttpTransport]. Sign-in uses Stremio's link flow (a short
 * code approved on stremio.com from a phone), so no password is typed on the TV and accounts made
 * with Google, Facebook or Apple work too. The auth key is held for the import only, and the
 * session is signed out afterwards ([logout]).
 */
class StremioAccountClient(
    private val http: HttpTransport,
    private val api: String = API,
    private val linkApi: String = LINK_API
) {
    suspend fun createLinkCode(): StremioLinkCode {
        val result = resultOf(get("$linkApi/api/v2/create?type=Create"))
        val code = result.text("code")
        val link = result.text("link")
        if (code.isEmpty() || link.isEmpty()) throw StremioHttpException("Stremio returned no link code")
        return StremioLinkCode(code, link)
    }

    /** The auth key once the code has been approved, or null while it is still waiting. */
    suspend fun readLinkCode(code: String): String? {
        val body = Json.parseToJsonElement(get("$linkApi/api/v2/read?type=Read&code=${formUrlEncode(code)}")) as? JsonObject
            ?: throw StremioHttpException("Stremio returned no object")
        // Stremio answers "invalid or expired" until the code is approved.
        if (body.containsKey("error")) return null
        return (body["result"] as? JsonObject)?.text("authKey")?.takeIf(String::isNotEmpty)
    }

    suspend fun library(authKey: String): List<StremioLibraryItem> = parseStremioLibrary(
        post(
            "datastoreGet",
            buildJsonObject {
                put("authKey", authKey)
                put("collection", "libraryItem")
                put("ids", JsonArray(emptyList()))
                put("all", true)
            }
        )
    )

    /**
     * Signs the session out. Stremio answers a refusal as a 200 with an `error` object, as its
     * other calls; that, or a result saying `success: false`, throws, so the caller can tell the
     * sign-out wasn't confirmed.
     */
    suspend fun logout(authKey: String) {
        val body = post("logout", buildJsonObject {
            put("type", "Logout")
            put("authKey", authKey)
        })
        val json = Json.parseToJsonElement(body) as? JsonObject ?: throw StremioHttpException("Stremio returned no object")
        (json["error"] as? JsonObject)?.let { error ->
            throw StremioApiException((error["code"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0, error.text("message"))
        }
        val success = ((json["result"] as? JsonObject)?.get("success") as? JsonPrimitive)?.booleanOrNull
        if (success == false) throw StremioHttpException("Stremio didn't sign the session out")
    }

    private fun resultOf(body: String): JsonObject {
        val json = Json.parseToJsonElement(body) as? JsonObject ?: throw StremioHttpException("Stremio returned no object")
        (json["error"] as? JsonObject)?.let { error ->
            throw StremioApiException((error["code"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0, error.text("message"))
        }
        return json["result"] as? JsonObject ?: throw StremioHttpException("Stremio returned no result")
    }

    // Stremio answers its own errors (bad key, code not approved yet) as a 200 with an `error`
    // object, which the callers read. Any other status is a failure, whatever its body.
    private suspend fun get(url: String): String = execute(HttpRequest("GET", url, mapOf("Cache-Control" to "no-cache")))

    private suspend fun post(method: String, body: JsonObject): String =
        execute(HttpRequest("POST", "$api/api/$method", body = body.toString()))

    private suspend fun execute(request: HttpRequest): String {
        val response = http.execute(request)
        if (!response.isSuccessful) throw StremioHttpException("Stremio HTTP ${response.code}")
        return response.body
    }

    private fun JsonObject.text(name: String): String = (this[name] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    companion object {
        const val API = "https://api.strem.io"
        const val LINK_API = "https://link.stremio.com"

        /** How often the import asks whether the code was approved, as the Android TV. */
        const val LINK_POLL_MS = 3_000L

        /** How long a code is waited on before it's given up, as the Android TV. */
        const val LINK_TIMEOUT_MS = 10L * 60_000L

        /** Failed reads in a row before waiting stops, as the Android TV. */
        const val LINK_MAX_FAILURES = 5

        /** Episode lists fetched at once, and how long each may take, as the Android TV. */
        const val META_CONCURRENCY = 4
        const val META_TIMEOUT_MS = 20_000L
    }
}
