package com.fetch.tv.data.remote.api

import com.fetch.tv.data.remote.dto.addonJson
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Converter
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/** The Retrofit converter for [AddonApi]: addon responses read with [addonJson]. */
fun addonConverterFactory(): Converter.Factory = addonJson.asConverterFactory("application/json".toMediaType())
