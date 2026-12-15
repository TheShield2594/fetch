package com.fetch.tv.data.remote.addon

/** One HTTP answer: its status code and its body as text. */
class AddonHttpResponse(val code: Int, val body: String)

/**
 * How [AddonClient] makes its GET requests. Android and desktop use OkHttp (jvmMain), as they
 * always have; tvOS uses Ktor's Darwin engine (appleMain). It is an interface, and not Ktor in
 * commonMain, so the JVM apps keep OkHttp 4: every Ktor OkHttp engine since 3.3 needs OkHttp 5.
 *
 * Throws on a failed connection; any status code, 4xx and 5xx included, is an answer.
 */
fun interface AddonTransport {
    suspend fun get(url: String): AddonHttpResponse
}
