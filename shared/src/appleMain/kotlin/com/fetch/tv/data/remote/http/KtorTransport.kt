package com.fetch.tv.data.remote.http

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.utils.io.charsets.Charsets
import kotlinx.coroutines.CancellationException

/**
 * [HttpTransport] on Ktor's Darwin engine (NSURLSession). Any status is an answer, as on OkHttp.
 * Redirects are followed here, within the request's origin only ([HttpRedirects]).
 */
class KtorTransport(private val client: HttpClient = defaultHttpClient()) : HttpTransport {
    override suspend fun execute(request: HttpRequest): HttpResponse {
        var current = request
        repeat(HttpRedirects.MAX) {
            val response = once(current)
            val next = HttpRedirects.next(current, response) ?: return response
            current = next
        }
        return once(current)
    }

    private suspend fun once(request: HttpRequest): HttpResponse =
        client.prepareRequest(request.url) {
            method = HttpMethod.parse(request.method)
            request.headers.forEach { (name, value) -> header(name, value) }
            val body = request.body ?: if (request.method in BODY_METHODS) "" else null
            if (body != null) setBody(TextContent(body, ContentType.parse(request.contentType)))
        }.execute { response ->
            // The status and headers are in before the body is read, so a body that fails to
            // arrive still leaves an error's answer (a 401's challenge, a 412) to act on; only a
            // success needs its body.
            val headers = response.headers.names().associateWith { name -> response.headers.getAll(name).orEmpty().joinToString(", ") }
            val status = response.status.value
            val body = try {
                response.bodyAsText(Charsets.UTF_8)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (status in 200..299) throw e
                ""
            }
            HttpResponse(status, body, headers, request.url)
        }

    companion object {
        private val BODY_METHODS = setOf("POST", "PUT", "PATCH")

        /** 15 s to connect and 30 s between reads, as on the JVM. Redirects are [KtorTransport]'s. */
        fun defaultHttpClient(): HttpClient = HttpClient(Darwin) {
            expectSuccess = false
            followRedirects = false
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000
                socketTimeoutMillis = 30_000
            }
        }
    }
}
