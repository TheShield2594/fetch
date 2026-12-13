package com.fetch.tv.data.repository

import android.util.Log
import com.fetch.tv.core.tracking.TrackingMediaKind
import com.fetch.tv.core.tracking.TrackingMediaReference
import com.fetch.tv.core.tracking.TrackingProviderId
import com.fetch.tv.core.tracking.TrackingRatingWriteOutcome
import com.fetch.tv.core.tracking.TrackingRatingWriter
import com.fetch.tv.core.tracking.forRating
import com.fetch.tv.data.remote.api.TraktApi
import com.fetch.tv.data.remote.dto.trakt.TraktIdsDto
import com.fetch.tv.data.remote.dto.trakt.TraktListItemsMutationResponseDto
import com.fetch.tv.data.remote.dto.trakt.TraktRatedItemDto
import com.fetch.tv.data.remote.dto.trakt.TraktRatingItemDto
import com.fetch.tv.data.remote.dto.trakt.TraktRatingsRequestDto
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import retrofit2.Response

/** Ratings on Trakt through `sync/ratings` (#652). */
@Singleton
class TraktRatingWriter internal constructor(
    private val traktApi: TraktApi,
    private val authorized: TraktAuthorizedCaller,
    private val clock: () -> Long
) : TrackingRatingWriter {
    @Inject
    constructor(traktApi: TraktApi, authService: TraktAuthService) : this(
        traktApi,
        object : TraktAuthorizedCaller {
            override suspend fun <T> call(profileId: Int, block: suspend (String) -> Response<T>): Response<T>? =
                authService.executeAuthorizedRequest(profileId, block)
        },
        System::currentTimeMillis
    )

    override val providerId = TrackingProviderId.TRAKT

    // The user's ratings by profile and type, read once and kept up to date by our own writes.
    private val ratingsCache = ConcurrentHashMap<String, CachedRatings>()

    override suspend fun setRating(
        profileId: Int,
        media: TrackingMediaReference,
        rating: Int?
    ): TrackingRatingWriteOutcome {
        val body = buildTraktRatingsBody(media, rating, Instant.ofEpochMilli(clock()).toString())
            ?: return TrackingRatingWriteOutcome.REJECTED
        val response = try {
            authorized.call(profileId) { header ->
                if (rating == null) traktApi.removeRatings(header, body) else traktApi.addRatings(header, body)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Trakt rating request failed", error)
            null
        }
        val outcome = traktRatingOutcome(response, removing = rating == null)
        if (outcome == TrackingRatingWriteOutcome.SAVED) {
            ratingsCache[cacheKey(profileId, media)]?.let { cached ->
                cached.put(media.forRating(), rating)
            }
        }
        return outcome
    }

    override suspend fun currentRating(profileId: Int, media: TrackingMediaReference): Int? {
        val key = cacheKey(profileId, media)
        val cached = ratingsCache[key]?.takeIf { clock() - it.loadedAtMs < CACHE_TTL_MS }
            ?: loadRatings(profileId, media.kind)?.also { ratingsCache[key] = it }
            ?: return null
        return cached.find(media.forRating())
    }

    private suspend fun loadRatings(profileId: Int, kind: TrackingMediaKind): CachedRatings? {
        val response = try {
            authorized.call(profileId) { header -> traktApi.getRatings(header, kind.traktRatingType()) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Reading Trakt ratings failed", error)
            null
        }
        if (response == null || !response.isSuccessful) return null
        return CachedRatings(clock(), response.body().orEmpty())
    }

    private fun cacheKey(profileId: Int, media: TrackingMediaReference) = "$profileId:${media.kind.traktRatingType()}"

    /** Ratings read from Trakt, plus the ones written since, which win. */
    private class CachedRatings(val loadedAtMs: Long, rows: List<TraktRatedItemDto>) {
        private val rows = rows.mapNotNull { row ->
            val ids = (row.movie?.ids ?: row.show?.ids) ?: return@mapNotNull null
            ids to row.rating
        }
        private val written = ConcurrentHashMap<String, Int>()
        private val removed = ConcurrentHashMap.newKeySet<String>()

        fun put(media: TrackingMediaReference, rating: Int?) {
            if (rating == null) {
                written.remove(media.stableKey)
                removed += media.stableKey
            } else {
                removed -= media.stableKey
                written[media.stableKey] = rating
            }
        }

        fun find(media: TrackingMediaReference): Int? {
            written[media.stableKey]?.let { return it }
            if (media.stableKey in removed) return null
            return rows.firstOrNull { (ids, _) -> ids.matches(media) }?.second
        }
    }

    private companion object {
        const val TAG = "TraktRatingWriter"
        const val CACHE_TTL_MS = 10 * 60 * 1000L
    }
}

/** A Trakt request made with one profile's token; null when it couldn't be sent. */
internal interface TraktAuthorizedCaller {
    suspend fun <T> call(profileId: Int, block: suspend (String) -> Response<T>): Response<T>?
}

private fun TrackingMediaKind.traktRatingType(): String = if (this == TrackingMediaKind.MOVIE) "movies" else "shows"

private fun TraktIdsDto.matches(media: TrackingMediaReference): Boolean {
    val ids = media.ids
    val trakt = trakt
    val tmdb = tmdb
    val tvdb = tvdb
    return (trakt != null && ids.trakt == trakt.toLong()) ||
        (!imdb.isNullOrBlank() && ids.imdb.equals(imdb, ignoreCase = true)) ||
        (tmdb != null && ids.tmdb == tmdb.toLong()) ||
        (tvdb != null && ids.tvdb == tvdb.toString())
}

/**
 * The `sync/ratings` body for one title: under "movies" or "shows" by its kind, rated [rating] at
 * [ratedAt], or with no rating for a removal. Null when the title has no id Trakt can look up.
 */
internal fun buildTraktRatingsBody(
    media: TrackingMediaReference,
    rating: Int?,
    ratedAt: String?
): TraktRatingsRequestDto? {
    val ids = TraktIdsDto(
        trakt = media.ids.trakt?.takeIf { it in 1..Int.MAX_VALUE }?.toInt(),
        imdb = media.ids.imdb?.trim()?.takeIf(String::isNotEmpty),
        tmdb = media.ids.tmdb?.takeIf { it in 1..Int.MAX_VALUE }?.toInt(),
        tvdb = media.ids.tvdb?.trim()?.toIntOrNull()
    )
    if (ids.trakt == null && ids.imdb == null && ids.tmdb == null && ids.tvdb == null) return null
    val item = TraktRatingItemDto(
        title = media.title?.trim()?.takeIf(String::isNotEmpty),
        year = media.year,
        ids = ids,
        rating = rating,
        ratedAt = ratedAt.takeIf { rating != null }
    )
    return if (media.kind == TrackingMediaKind.MOVIE) {
        TraktRatingsRequestDto(movies = listOf(item))
    } else {
        TraktRatingsRequestDto(shows = listOf(item))
    }
}

/** Trakt's answer as an outcome: saved unless it found nothing, worth retrying on 429 and 5xx. */
internal fun traktRatingOutcome(response: Response<*>?, removing: Boolean): TrackingRatingWriteOutcome {
    if (response == null) return TrackingRatingWriteOutcome.RETRY_LATER
    val code = response.code()
    if (!response.isSuccessful) {
        return if (code == 429 || code >= 500) TrackingRatingWriteOutcome.RETRY_LATER else TrackingRatingWriteOutcome.REJECTED
    }
    val body = response.body() as? TraktListItemsMutationResponseDto ?: return TrackingRatingWriteOutcome.SAVED
    val counts = if (removing) body.deleted else body.added
    val changed = (counts?.movies ?: 0) + (counts?.shows ?: 0)
    val notFound = body.notFound?.let { it.movies.orEmpty().size + it.shows.orEmpty().size } ?: 0
    return if (changed == 0 && notFound > 0) TrackingRatingWriteOutcome.REJECTED else TrackingRatingWriteOutcome.SAVED
}
