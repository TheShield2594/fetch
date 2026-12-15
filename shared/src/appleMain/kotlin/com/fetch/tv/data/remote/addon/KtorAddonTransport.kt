package com.fetch.tv.data.remote.addon

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.utils.io.charsets.Charsets

/**
 * [AddonTransport] on Ktor's Darwin engine (NSURLSession). Any status is an answer, as on OkHttp,
 * and a body without a charset is read as UTF-8, as OkHttp reads it.
 */
class KtorAddonTransport(private val client: HttpClient) : AddonTransport {
    override suspend fun get(url: String): AddonHttpResponse {
        val response = client.get(url)
        return AddonHttpResponse(response.status.value, response.bodyAsText(Charsets.UTF_8))
    }

    companion object {
        /** The desktop app's addon timeouts: 15 s to connect, 30 s between reads. */
        fun defaultHttpClient(): HttpClient = HttpClient(Darwin) {
            expectSuccess = false
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000
                socketTimeoutMillis = 30_000
            }
        }
    }
}

/** An [AddonClient] on NSURLSession: [httpClient] makes the requests. */
fun AddonClient.Companion.create(httpClient: HttpClient = KtorAddonTransport.defaultHttpClient()): AddonClient =
    AddonClient(KtorAddonTransport(httpClient))
