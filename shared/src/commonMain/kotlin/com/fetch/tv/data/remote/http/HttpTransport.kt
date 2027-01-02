package com.fetch.tv.data.remote.http

/**
 * One HTTP request. [body] is sent as [contentType] (JSON unless told otherwise); a request that
 * needs a body and has none (a bodiless POST) sends an empty one.
 */
class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val contentType: String = JSON
) {
    override fun toString(): String = "HttpRequest($method $url)"

    companion object {
        const val JSON = "application/json; charset=utf-8"

        fun get(url: String, headers: Map<String, String> = emptyMap()) = HttpRequest("GET", url, headers)
    }
}

/**
 * One HTTP answer: status, body as text (UTF-8 unless the answer names a charset), headers, and
 * [url], the address that answered after any redirect the transport followed (null when unknown).
 */
class HttpResponse(val code: Int, val body: String, headers: Map<String, String> = emptyMap(), val url: String? = null) {
    private val headers = headers.mapKeys { it.key.lowercase() }

    val isSuccessful: Boolean get() = code in 200..299

    /** The header [name], whatever its case; null when the answer had none. */
    fun header(name: String): String? = headers[name.lowercase()]
}

/**
 * How shared code talks HTTP beyond addons: any method, request headers, the status and the
 * response headers. OkHttp on the JVM ([OkHttpTransport]), Ktor's Darwin engine on tvOS
 * (`KtorTransport`), for the same reason as `AddonTransport`: the JVM apps call OkHttp directly.
 *
 * Throws on a failed connection; any status code is an answer. Cancelling the coroutine cancels
 * the request, so a timeout is the caller's `withTimeout`.
 */
fun interface HttpTransport {
    suspend fun execute(request: HttpRequest): HttpResponse
}

/**
 * A transport that can also hand over an answer's body as bytes while it arrives, for files that
 * aren't text or are too large to hold (a gzipped XMLTV guide).
 */
interface ByteTransport {
    /**
     * Reads [url], giving [onBytes] each piece as it comes: a buffer and how many of its bytes
     * count. The buffer is used again for the next piece. Throws when the answer isn't a success
     * or is longer than [maxBytes].
     */
    suspend fun stream(url: String, maxBytes: Long, onBytes: suspend (ByteArray, Int) -> Unit)
}
