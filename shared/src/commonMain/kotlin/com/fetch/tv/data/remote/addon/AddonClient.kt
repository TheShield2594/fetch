package com.fetch.tv.data.remote.addon

import com.fetch.tv.core.addon.AddonUrls
import com.fetch.tv.core.addon.normalizeAddonInstallUrl
import com.fetch.tv.core.streams.supportsResource
import com.fetch.tv.core.util.currentTimeMillis
import com.fetch.tv.data.mapper.toDomain
import com.fetch.tv.data.mapper.toDomainOrNull
import com.fetch.tv.data.remote.dto.AddonManifestDto
import com.fetch.tv.data.remote.dto.CatalogResponseDto
import com.fetch.tv.data.remote.dto.MetaResponseDto
import com.fetch.tv.data.remote.dto.StreamResponseDto
import com.fetch.tv.data.remote.dto.SubtitleResponseDto
import com.fetch.tv.data.remote.dto.addonJson
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.Stream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.DeserializationStrategy

/** One addon's answer to a stream request: its streams, or why it gave none. */
data class AddonStreamResult(val addon: Addon, val streams: List<Stream>, val error: String? = null)

/** One addon subtitle: its language, link and the addon that offered it. */
data class SourcedSubtitle(val language: String, val url: String, val addon: String)

/**
 * Talks to Stremio addons with the DTOs and mappers the TV app uses. The desktop app and the
 * Apple TV app use it; the Android app keeps its own repositories.
 */
class AddonClient(private val transport: AddonTransport) {

    /** Told how each request went (Addons › Addon health), as on TV. */
    var health: AddonRequestObserver? = null

    /** Runs [block] for [addon], recording how it went; an empty answer counts as [AddonRequestOutcome.EMPTY]. */
    private suspend fun <T> tracked(
        addon: Addon,
        kind: AddonRequestKind,
        isEmpty: (T) -> Boolean = { false },
        block: suspend () -> T
    ): T {
        val observer = health ?: return block()
        val start = currentTimeMillis()
        try {
            val result = block()
            val outcome = if (isEmpty(result)) AddonRequestOutcome.EMPTY else AddonRequestOutcome.SUCCESS
            observer.onRequest(addon.displayName, kind, outcome, currentTimeMillis() - start, null)
            return result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            observer.onRequest(addon.displayName, kind, AddonRequestOutcome.ERROR, currentTimeMillis() - start, e.message ?: e::class.simpleName)
            throw e
        }
    }

    /** Normalizes [input], fetches its manifest and returns the addon, or throws with a readable message. */
    suspend fun fetchAddon(input: String): Addon {
        val baseUrl = normalizeAddonInstallUrl(input)
            ?: throw IllegalArgumentException("That isn't an addon link. It should start with https:// or stremio://")
        val manifest = get(AddonUrls.manifest(baseUrl), AddonManifestDto.serializer())
        return manifest.toDomain(baseUrl)
    }

    /** One page of a catalog; [extra] carries filters such as a genre, [skip] pages through it. */
    suspend fun catalog(
        addon: Addon,
        catalog: CatalogDescriptor,
        skip: Int = 0,
        extra: Map<String, String> = emptyMap()
    ): List<MetaPreview> {
        val url = AddonUrls.catalog(addon.baseUrl, catalog.apiType, catalog.id, skip = skip, extraArgs = extra)
        val response = tracked(addon, AddonRequestKind.CATALOG) { get(url, CatalogResponseDto.serializer()) }
        return response.metas.mapNotNull { it?.toDomainOrNull(catalog.apiType, addon.baseUrl) }
    }

    /** Runs [query] against a catalog that takes the "search" extra. */
    suspend fun search(addon: Addon, catalog: CatalogDescriptor, query: String): List<MetaPreview> {
        val url = AddonUrls.catalog(addon.baseUrl, catalog.apiType, catalog.id, extraArgs = mapOf("search" to query))
        val response = tracked(addon, AddonRequestKind.CATALOG) { get(url, CatalogResponseDto.serializer()) }
        return response.metas.mapNotNull { it?.toDomainOrNull(catalog.apiType, addon.baseUrl) }
    }

    /**
     * Subtitles for [videoId] from every addon that serves them, as (language, url) pairs. A slow
     * or broken addon just adds nothing.
     */
    suspend fun subtitles(addons: List<Addon>, type: String, videoId: String, timeoutMs: Long = 8_000): List<Pair<String, String>> =
        subtitlesBySource(addons, type, videoId, timeoutMs).map { it.language to it.url }

    /** As [subtitles], with the name of the addon each came from (the player groups them by it). */
    suspend fun subtitlesBySource(addons: List<Addon>, type: String, videoId: String, timeoutMs: Long = 8_000): List<SourcedSubtitle> =
        coroutineScope {
            addons.filter { it.enabled && it.supportsResource("subtitles", type, videoId) }.map { addon ->
                async {
                    try {
                        val (path, query) = AddonUrls.split(addon.baseUrl)
                        val url = "$path/subtitles/${AddonUrls.encode(type)}/${AddonUrls.encode(videoId)}.json$query"
                        withTimeoutOrNull(timeoutMs) { get(url, SubtitleResponseDto.serializer()) }?.subtitles.orEmpty()
                            .mapNotNull { s ->
                                val link = s.url?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
                                SourcedSubtitle((s.lang ?: s.language ?: "").lowercase(), link, addon.displayName)
                            }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }

    /** The first addon that serves metadata for [id] answers; null when none does. */
    suspend fun meta(addons: List<Addon>, type: String, id: String): Meta? {
        for (addon in addons.filter { it.enabled && it.supportsResource("meta", type, id) }) {
            try {
                val meta = tracked(addon, AddonRequestKind.META) { get(AddonUrls.meta(addon.baseUrl, type, id), MetaResponseDto.serializer()) }.meta
                if (meta != null) return meta.toDomain()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Try the next addon.
            }
        }
        return null
    }

    /** Asks every addon that serves streams for [videoId] at once; slow addons are cut off at [timeoutMs]. */
    suspend fun streams(
        addons: List<Addon>,
        type: String,
        videoId: String,
        timeoutMs: Long = STREAM_TIMEOUT_MS
    ): List<AddonStreamResult> = coroutineScope {
        streamAddons(addons, type, videoId)
            .map { addon ->
                async {
                    val start = currentTimeMillis()
                    fun note(outcome: AddonRequestOutcome, error: String? = null) =
                        health?.onRequest(addon.displayName, AddonRequestKind.STREAM, outcome, currentTimeMillis() - start, error)
                    try {
                        val response = withTimeoutOrNull(timeoutMs) {
                            get(AddonUrls.stream(addon.baseUrl, type, videoId), StreamResponseDto.serializer())
                        } ?: return@async AddonStreamResult(addon, emptyList(), "Timed out").also {
                            note(AddonRequestOutcome.TIMEOUT, "Timed out")
                        }
                        val streams = response.streams.orEmpty().map { it.toDomain(addon.displayName, addon.logo) }
                        note(if (streams.isEmpty()) AddonRequestOutcome.EMPTY else AddonRequestOutcome.SUCCESS)
                        AddonStreamResult(addon, streams)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        note(AddonRequestOutcome.ERROR, e.message ?: "Request failed")
                        AddonStreamResult(addon, emptyList(), e.message ?: "Request failed")
                    }
                }
            }
            .awaitAll()
    }

    /** The addons [streams] asks for [videoId], in addon order. */
    fun streamAddons(addons: List<Addon>, type: String, videoId: String): List<Addon> =
        addons.filter { it.enabled && it.supportsResource("stream", type, videoId) }

    /**
     * The same requests as [streams], each answer emitted as it comes (the TV's fetching panel),
     * so sources can be shown and ranked before the slowest addon has answered.
     */
    fun streamsAsAnswered(
        addons: List<Addon>,
        type: String,
        videoId: String,
        timeoutMs: Long = STREAM_TIMEOUT_MS
    ): Flow<AddonStreamResult> = channelFlow {
        streamAddons(addons, type, videoId).forEach { addon ->
            launch {
                val result = try {
                    val response = withTimeoutOrNull(timeoutMs) {
                        get(AddonUrls.stream(addon.baseUrl, type, videoId), StreamResponseDto.serializer())
                    }
                    if (response == null) AddonStreamResult(addon, emptyList(), "Timed out")
                    else AddonStreamResult(addon, response.streams.orEmpty().map { it.toDomain(addon.displayName, addon.logo) })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AddonStreamResult(addon, emptyList(), e.message ?: "Request failed")
                }
                send(result)
            }
        }
    }

    /**
     * GETs [url] and reads it with [addonJson], as Retrofit's converter did: a non-2xx status
     * throws "HTTP <code>", and so does a 204 or 205, which has no body to read.
     */
    private suspend fun <T> get(url: String, deserializer: DeserializationStrategy<T>): T {
        val response = transport.get(url)
        if (response.code !in 200..299) throw IllegalStateException("HTTP ${response.code}")
        if (response.code == 204 || response.code == 205) throw IllegalStateException("Empty response")
        return addonJson.decodeFromString(deserializer, response.body)
    }

    companion object {
        const val STREAM_TIMEOUT_MS = 20_000L
    }
}
