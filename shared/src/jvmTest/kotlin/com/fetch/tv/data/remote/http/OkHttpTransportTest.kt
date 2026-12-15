package com.fetch.tv.data.remote.http

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OkHttpTransportTest {

    private val sent = mutableListOf<Pair<Request, String?>>()

    private fun answering(code: Int, body: String, vararg headers: Pair<String, String>) = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val request = chain.request()
        val text = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }
        sent += request to text
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }).build()

    @Test
    fun `sends the method, headers and JSON body`() = runBlocking {
        val transport = OkHttpTransport(answering(200, "{}"))
        transport.execute(HttpRequest("PUT", "https://api.test/playback", mapOf("Authorization" to "Bearer t", "If-Match" to "\"3\""), "{\"a\":1}"))
        val (request, body) = sent.single()
        assertEquals("PUT", request.method)
        assertEquals("Bearer t", request.header("Authorization"))
        assertEquals("\"3\"", request.header("If-Match"))
        assertEquals("{\"a\":1}", body)
        assertTrue(request.body!!.contentType().toString().startsWith("application/json"))
    }

    @Test
    fun `a POST without a body sends an empty one, a GET and a DELETE send none`() = runBlocking {
        val transport = OkHttpTransport(answering(204, ""))
        transport.execute(HttpRequest("POST", "https://api.test/a"))
        transport.execute(HttpRequest.get("https://api.test/b"))
        transport.execute(HttpRequest("DELETE", "https://api.test/c"))
        assertEquals("", sent[0].second)
        assertNull(sent[1].first.body)
        assertNull(sent[2].first.body)
    }

    @Test
    fun `an error status is an answer, with its headers read whatever their case`() = runBlocking {
        val answer = OkHttpTransport(answering(401, "{\"error\":\"no\"}", "WWW-Authenticate" to "Bearer realm=\"api\"")).execute(HttpRequest.get("https://api.test/devices/me"))
        assertEquals(401, answer.code)
        assertEquals(false, answer.isSuccessful)
        assertEquals("{\"error\":\"no\"}", answer.body)
        assertEquals("Bearer realm=\"api\"", answer.header("www-authenticate"))
        assertNull(answer.header("Retry-After"))
    }

    /** A body that fails part way, as when the connection drops while it is read. */
    private fun brokenBody(code: Int, vararg headers: Pair<String, String>) = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val source = object : okio.Source {
            override fun read(sink: Buffer, byteCount: Long): Long = throw java.io.IOException("connection reset")
            override fun timeout() = okio.Timeout.NONE
            override fun close() {}
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .body(source.buffer().asResponseBody("application/json".toMediaType(), -1)).build()
    }).build()

    @Test
    fun `an error whose body can't be read still answers with its status and headers`() = runBlocking {
        val answer = OkHttpTransport(brokenBody(401, "WWW-Authenticate" to "Bearer")).execute(HttpRequest.get("https://api.test/devices/me"))
        assertEquals(401, answer.code)
        assertEquals("", answer.body)
        assertEquals("Bearer", answer.header("WWW-Authenticate"))
    }

    @Test
    fun `a success whose body can't be read is a failure`() {
        val failure = runCatching { runBlocking { OkHttpTransport(brokenBody(200)).execute(HttpRequest.get("https://api.test/devices/me")) } }
        assertTrue(failure.exceptionOrNull() is java.io.IOException)
    }
}
