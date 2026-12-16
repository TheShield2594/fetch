package com.fetch.tv.core.di

import com.fetch.tv.data.local.ProfileJson
import com.fetch.tv.data.remote.api.AddonApi
import com.fetch.tv.data.remote.api.AniSkipApi
import com.fetch.tv.data.remote.api.AnimeSkipApi
import com.fetch.tv.data.remote.api.GitHubReleaseApi
import com.fetch.tv.data.remote.api.ImdbTapframeApi
import com.fetch.tv.data.remote.api.IntroDbApi
import com.fetch.tv.data.remote.api.MDBListApi
import com.fetch.tv.data.remote.api.ParentalGuideApi
import com.fetch.tv.data.remote.api.SeriesGraphApi
import com.fetch.tv.data.remote.api.TmdbApi
import com.fetch.tv.data.remote.api.TraktApi
import com.fetch.tv.data.remote.api.TrailerApi
import com.fetch.tv.data.remote.dto.mdblist.MDBListMediaRequestDto
import com.fetch.tv.data.remote.dto.addonJson
import com.fetch.tv.data.remote.dto.mdblist.MDBListMediaResponseDto
import com.fetch.tv.data.remote.dto.trakt.traktJson
import com.squareup.moshi.Types
import kotlinx.serialization.serializer
import okhttp3.ResponseBody
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Call
import retrofit2.Response
import retrofit2.http.Body
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import kotlin.coroutines.Continuation

/**
 * The app's Moshi has no reflection fallback, so every Kotlin type it reads or writes needs a
 * generated adapter (`@JsonClass(generateAdapter = true)`). Building an adapter builds the
 * adapters of every property type too, so asking for each API type covers the whole tree.
 *
 * [AddonApi] and [TraktApi] are the exceptions: their DTOs are kotlinx.serialization classes
 * shared with tvOS (plan 026), read through `addonConverterFactory()` and
 * `traktConverterFactory()`, so they are checked against [addonJson] and [traktJson].
 */
class MoshiCodegenCoverageTest {

    private val moshi = NetworkModule.provideMoshi()

    private val apis = listOf(
        AniSkipApi::class.java,
        AnimeSkipApi::class.java,
        GitHubReleaseApi::class.java,
        ImdbTapframeApi::class.java,
        IntroDbApi::class.java,
        MDBListApi::class.java,
        ParentalGuideApi::class.java,
        SeriesGraphApi::class.java,
        TmdbApi::class.java,
        TrailerApi::class.java,
    )

    /** Types handed to `moshi.adapter` directly rather than through Retrofit. */
    private val directTypes: List<Type> = listOf(
        MDBListMediaRequestDto::class.java,
        MDBListMediaResponseDto::class.java,
        Types.newParameterizedType(List::class.java, ProfileJson::class.java),
    )

    @Test
    fun everyJsonTypeHasAnAdapterWithoutReflection() {
        val types = apis.flatMap { api -> endpoints(api).flatMap(::jsonTypes) } + directTypes
        val failures = types.distinct().mapNotNull { type ->
            runCatching { moshi.adapter<Any>(type) }.exceptionOrNull()?.let { "$type: ${it.message}" }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun everyAddonJsonTypeHasASerializer() {
        val types = endpoints(AddonApi::class.java).flatMap(::jsonTypes).distinct()
        assertTrue("AddonApi declares no JSON types", types.isNotEmpty())
        val failures = types.mapNotNull { type ->
            runCatching { addonJson.serializersModule.serializer(type) }.exceptionOrNull()?.let { "$type: ${it.message}" }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun everyTraktJsonTypeHasASerializer() {
        val types = endpoints(TraktApi::class.java).flatMap(::jsonTypes).distinct()
        assertTrue("TraktApi declares no JSON types", types.isNotEmpty())
        val failures = types.mapNotNull { type ->
            runCatching { traktJson.serializersModule.serializer(type) }.exceptionOrNull()?.let { "$type: ${it.message}" }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * The interface's Retrofit calls. Default arguments add static `name$default` helpers,
     * whose return type is Object; Retrofit never serves those.
     */
    private fun endpoints(api: Class<*>) =
        api.declaredMethods.filter { java.lang.reflect.Modifier.isAbstract(it.modifiers) }

    private fun jsonTypes(method: java.lang.reflect.Method): List<Type> {
        val params = method.genericParameterTypes
        val bodies = params.indices
            .filter { i -> method.parameterAnnotations[i].any { it is Body } }
            .map { params[it] }
        // A suspend function's result type is the argument of its trailing Continuation.
        val continuation = params.lastOrNull() as? ParameterizedType
        val result = if (continuation?.rawType == Continuation::class.java) {
            lowerBound(continuation.actualTypeArguments[0])
        } else {
            method.genericReturnType
        }
        return (bodies + unwrap(result)).filterNot { it == ResponseBody::class.java || it == Unit::class.java }
    }

    private fun unwrap(type: Type): Type =
        if (type is ParameterizedType && (type.rawType == Response::class.java || type.rawType == Call::class.java)) {
            unwrap(type.actualTypeArguments[0])
        } else {
            type
        }

    private fun lowerBound(type: Type): Type =
        if (type is WildcardType) type.lowerBounds.firstOrNull() ?: type.upperBounds[0] else type
}
