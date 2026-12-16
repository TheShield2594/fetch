package com.fetch.tv.data.remote.api

import com.fetch.tv.data.remote.dto.addonJson
import com.fetch.tv.data.remote.dto.trakt.traktJson
import kotlinx.serialization.SerializationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Converter
import retrofit2.Retrofit
import java.io.IOException
import java.lang.reflect.Type
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/** The Retrofit converter for [AddonApi]: addon responses read with [addonJson]. */
fun addonConverterFactory(): Converter.Factory = addonJson.asConverterFactory("application/json".toMediaType())

/**
 * Retrofit's reader and writer for Trakt's DTOs: [traktJson], shared with the desktop and tvOS
 * (plan 026). An answer that isn't the JSON expected fails as an [IOException], as Moshi's did,
 * so the Trakt callers' network-error handling (sign-in polling retries, say) still catches it.
 */
fun traktConverterFactory(): Converter.Factory =
    ParseFailureAsIOException(traktJson.asConverterFactory("application/json".toMediaType()))

private class ParseFailureAsIOException(private val inner: Converter.Factory) : Converter.Factory() {
    override fun responseBodyConverter(
        type: Type,
        annotations: Array<out Annotation>,
        retrofit: Retrofit
    ): Converter<ResponseBody, *>? {
        val converter = inner.responseBodyConverter(type, annotations, retrofit) ?: return null
        return Converter<ResponseBody, Any?> { body ->
            try {
                converter.convert(body)
            } catch (e: SerializationException) {
                throw IOException("Trakt sent an answer that couldn't be read: ${e.message}", e)
            }
        }
    }

    override fun requestBodyConverter(
        type: Type,
        parameterAnnotations: Array<out Annotation>,
        methodAnnotations: Array<out Annotation>,
        retrofit: Retrofit
    ): Converter<*, RequestBody>? = inner.requestBodyConverter(type, parameterAnnotations, methodAnnotations, retrofit)
}
