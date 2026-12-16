package com.fetch.tv.data.remote.api

import com.fetch.tv.data.remote.dto.trakt.TraktTokenResponseDto
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Retrofit
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TraktConverterFactoryTest {
    private val retrofit = Retrofit.Builder().baseUrl("https://api.trakt.tv/").build()
    private val reader = traktConverterFactory()
        .responseBodyConverter(TraktTokenResponseDto::class.java, emptyArray(), retrofit)!!

    @Test
    fun `an answer that isn't JSON fails as a network error`() {
        assertFailsWith<IOException> { reader.convert("<html>busy</html>".toResponseBody()) }
    }

    @Test
    fun `an answer missing a field fails as a network error`() {
        assertFailsWith<IOException> { reader.convert("{}".toResponseBody()) }
    }

    @Test
    fun `a token answer still reads`() {
        val body = """{"access_token":"a","refresh_token":"r","expires_in":7776000,"created_at":1700000000,"token_type":"bearer","scope":"public"}"""
        val token = reader.convert(body.toResponseBody()) as TraktTokenResponseDto
        assertEquals("a", token.accessToken)
    }
}
