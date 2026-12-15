package com.fetch.tv.data.remote.http

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.utils.io.charsets.Charsets

/** [HttpTransport] on Ktor's Darwin engine (NSURLSession). Any status is an answer, as on OkHttp. */
class KtorTransport(private val client: HttpClient = defaultHttpClient()) : HttpTransport {
    override suspend fun execute(request: HttpRequest): HttpResponse {
        val response = client.request(request.url) {
            method = HttpMethod.parse(request.method)
            request.headers.forEach { (name, value) -> header(name, value) }
            val body = request.body ?: if (request.method in BODY_METHODS) "" else null
            if (body != null) setBody(TextContent(body, ContentType.parse(request.contentType)))
        }
        val headers = response.headers.names().associateWith { name -> response.headers.getAll(name).orEmpty().joinToString(", ") }
        return HttpResponse(response.status.value, response.bodyAsText(Charsets.UTF_8), headers)
    }

    companion object {
        private val BODY_METHODS = setOf("POST", "PUT", "PATCH")

        /** 15 s to connect and 30 s between reads, as on the JVM. */
        fun defaultHttpClient(): HttpClient = HttpClient(Darwin) {
            expectSuccess = false
            followRedirects = true
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000
                socketTimeoutMillis = 30_000
            }
        }
    }
}
