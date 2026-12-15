package com.fetch.tv.data.remote.addon

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class OkHttpAddonTransportTest {

    private fun answering(code: Int, body: ByteArray, contentType: String) = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("")
            .body(body.toResponseBody(contentType.toMediaType())).build()
    }).build()

    @Test
    fun `an error status is an answer - not a failure`() = runBlocking {
        val answer = OkHttpAddonTransport(answering(503, "busy".toByteArray(), "text/plain")).get("https://addon.test/manifest.json")
        assertEquals(503, answer.code)
        assertEquals("busy", answer.body)
    }

    @Test
    fun `the body is read in its charset - UTF-8 when none is given`() = runBlocking {
        val latin = OkHttpAddonTransport(answering(200, "Pokémon".toByteArray(Charsets.ISO_8859_1), "application/json; charset=iso-8859-1"))
        assertEquals("Pokémon", latin.get("https://addon.test/a.json").body)
        val plain = OkHttpAddonTransport(answering(200, "Pokémon".toByteArray(Charsets.UTF_8), "application/json"))
        assertEquals("Pokémon", plain.get("https://addon.test/a.json").body)
    }

    @Test
    fun `a cancelled request cancels its call`() = runBlocking {
        val cancelled = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            try {
                while (!chain.call().isCanceled()) Thread.sleep(10)
            } finally {
                cancelled.countDown()
            }
            throw java.io.IOException("Canceled")
        }).build()
        assertNull(withTimeoutOrNull(200) { OkHttpAddonTransport(http).get("https://addon.test/a.json") })
        assertTrue(cancelled.await(5, TimeUnit.SECONDS))
    }
}
