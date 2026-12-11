package com.fetch.tv.data.repository

import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.tmdb.TmdbService
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.repository.MetaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** Episode title, still and runtime used to fill in a Continue Watching row. */
data class ProgressEpisodeMetadata(
    val title: String?,
    val thumbnail: String?,
    val runtimeMs: Long = 0L
)

/** Title, artwork and runtime used to fill in a Continue Watching row. */
data class ProgressContentMetadata(
    val name: String?,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    val episodes: Map<Pair<Int, Int>, ProgressEpisodeMetadata>,
    val runtimeMs: Long = 0L
)

/**
 * The one way Continue Watching rows get their title and artwork, whether the row came from
 * Trakt ([TraktProgressService]) or was watched locally ([WatchProgressRepositoryImpl]), so the
 * same title shows the same artwork either way.
 *
 * Lookup order: the primary addon, then every other addon, then TMDB for whatever the addons left
 * out (artwork, or a movie's runtime). Custom posters are applied later in the Continue Watching
 * pipeline, on top of what this returns.
 *
 * Results are kept per profile (each profile has its own addons) for [CACHE_TTL_MS], and at most
 * [MAX_CONCURRENT_LOOKUPS] lookups run at once however many rows ask, so hydrating a long list
 * can't fan out into dozens of addon and TMDB requests. A lookup runs in the caller's coroutine and
 * stops when it is cancelled.
 */
@Singleton
class ProgressMetadataHydrator @Inject constructor(
    private val metaRepository: MetaRepository,
    private val tmdbService: TmdbService
) {
    private data class CacheKey(val profileId: Int, val contentType: String, val contentId: String)
    private data class CacheEntry(val metadata: ProgressContentMetadata, val expiresAtMs: Long)

    private val cache = object : LinkedHashMap<CacheKey, CacheEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, CacheEntry>): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val lookupPermits = Semaphore(MAX_CONCURRENT_LOOKUPS)

    /** Metadata for [contentId], or null when neither an addon nor TMDB knows it. */
    suspend fun metadataFor(
        contentId: String,
        contentType: String,
        profileId: Int
    ): ProgressContentMetadata? {
        if (contentId.isBlank()) return null
        val key = CacheKey(profileId, contentType.lowercase(), contentId)
        cached(key)?.let { return it }
        val metadata = lookupPermits.withPermit {
            // Another row for the same title may have filled the cache while this one waited.
            cached(key) ?: lookup(contentId, contentType)
        } ?: return null
        synchronized(cache) {
            cache[key] = CacheEntry(metadata, System.currentTimeMillis() + CACHE_TTL_MS)
        }
        return metadata
    }

    /** Drops every cached result, for example when the active profile's addons change. */
    fun clear() {
        synchronized(cache) { cache.clear() }
    }

    private fun cached(key: CacheKey): ProgressContentMetadata? = synchronized(cache) {
        val entry = cache[key] ?: return@synchronized null
        if (entry.expiresAtMs <= System.currentTimeMillis()) {
            cache.remove(key)
            null
        } else {
            entry.metadata
        }
    }

    private suspend fun lookup(contentId: String, contentType: String): ProgressContentMetadata? {
        val (meta, type) = addonMeta(contentId, contentType) ?: (null to null)
        val addonPoster = meta?.poster
        val addonBackdrop = meta?.backdropUrl
        val addonRuntimeMs = parseRuntimeToMs(meta?.runtime)

        // TMDB fills what the addons left out: artwork, or a movie's runtime (Trakt never stores
        // playback duration, so runtime is the only way to show a progress bar for those movies).
        val isMovie = (type ?: contentType.lowercase()) == "movie"
        val needsTmdb = contentId.startsWith("tt") &&
            ((addonPoster == null && addonBackdrop == null) || (isMovie && addonRuntimeMs == 0L))
        val tmdbImages = if (needsTmdb) tmdbService.fetchImdbImages(contentId, contentType) else null

        if (meta == null && tmdbImages == null) return null

        val episodes = meta?.videos.orEmpty()
            .mapNotNull { video ->
                val season = video.season ?: return@mapNotNull null
                val episode = video.episode ?: return@mapNotNull null
                (season to episode) to ProgressEpisodeMetadata(
                    title = video.title,
                    thumbnail = video.thumbnail,
                    runtimeMs = (video.runtime ?: 0).toLong() * 60_000L
                )
            }
            .toMap()

        return ProgressContentMetadata(
            name = meta?.name,
            poster = addonPoster ?: tmdbImages?.posterUrl,
            backdrop = addonBackdrop ?: tmdbImages?.backdropUrl,
            logo = meta?.logo,
            episodes = episodes,
            runtimeMs = addonRuntimeMs.takeIf { it > 0 }
                ?: tmdbImages?.runtimeMinutes?.let { it.toLong() * 60_000L }
                ?: 0L
        )
    }

    /** The first addon meta found, with the type it was found under. */
    private suspend fun addonMeta(contentId: String, contentType: String): Pair<Meta, String>? {
        for (type in typeCandidates(contentType)) {
            for (candidateId in idCandidates(contentId)) {
                firstSuccess { metaRepository.getMetaFromPrimaryAddon(type = type, id = candidateId) }
                    ?.let { return it to type }
                firstSuccess { metaRepository.getMetaFromAllAddons(type = type, id = candidateId) }
                    ?.let { return it to type }
            }
        }
        return null
    }

    private suspend fun firstSuccess(request: () -> Flow<NetworkResult<Meta>>): Meta? {
        val result = try {
            withTimeoutOrNull(ADDON_TIMEOUT_MS) {
                request()
                    .dropWhile { it is NetworkResult.Loading }
                    .firstOrNull()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        return (result as? NetworkResult.Success)?.data
    }

    private fun typeCandidates(contentType: String): List<String> = buildList {
        val normalized = contentType.lowercase()
        if (normalized.isNotBlank()) add(normalized)
        if (normalized in listOf("series", "tv")) {
            add("series")
            add("tv")
        } else {
            add("movie")
        }
    }.distinct()

    private fun idCandidates(contentId: String): List<String> = buildList {
        add(contentId)
        if (contentId.startsWith("tmdb:")) add(contentId.substringAfter(':'))
        if (contentId.startsWith("trakt:")) add(contentId.substringAfter(':'))
    }.distinct()

    private fun parseRuntimeToMs(raw: String?): Long {
        val minutes = raw?.trim()?.toLongOrNull() ?: return 0L
        return minutes * 60_000L
    }

    private companion object {
        const val ADDON_TIMEOUT_MS = 3_500L
        const val MAX_CONCURRENT_LOOKUPS = 4
        const val MAX_CACHE_ENTRIES = 200
        const val CACHE_TTL_MS = 30L * 60L * 1000L
    }
}
