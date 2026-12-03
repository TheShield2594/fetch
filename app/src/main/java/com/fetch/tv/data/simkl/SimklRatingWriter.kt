package com.fetch.tv.data.simkl

import android.util.Log
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.tracking.TrackingMediaReference
import com.fetch.tv.core.tracking.TrackingProviderId
import com.fetch.tv.core.tracking.TrackingRatingWriteOutcome
import com.fetch.tv.core.tracking.TrackingRatingWriter
import com.fetch.tv.core.tracking.forRating
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * Ratings on Simkl through `/sync/ratings` and `/sync/ratings/remove` (#652). The current rating is
 * the `user_rating` Simkl already sends with the library, overridden by what was written since.
 */
@Singleton
class SimklRatingWriter internal constructor(
    private val client: SimklApiClient,
    private val activeProfileId: () -> Int,
    private val libraryRating: suspend (TrackingMediaReference) -> Int?,
    private val clock: () -> Long
) : TrackingRatingWriter {
    @Inject
    constructor(
        client: SimklApiClient,
        syncRepository: SimklSyncRepository,
        profileManager: ProfileManager
    ) : this(
        client,
        { profileManager.activeProfileId.value },
        { media ->
            syncRepository.ensureLoaded()
            syncRepository.state.value.snapshot.entries.firstOrNull { entry ->
                entry.media?.toTrackingExternalIds()?.sharesIdentityWith(media.ids) == true
            }?.userRating
        },
        System::currentTimeMillis
    )

    override val providerId = TrackingProviderId.SIMKL

    // Ratings written in this session, by profile and title; null marks a removal.
    private val written = ConcurrentHashMap<String, Int>()
    private val removed = ConcurrentHashMap.newKeySet<String>()

    override suspend fun setRating(
        profileId: Int,
        media: TrackingMediaReference,
        rating: Int?
    ): TrackingRatingWriteOutcome {
        // Simkl requests go out with the active profile's account; another profile's rating waits.
        if (profileId != activeProfileId()) return TrackingRatingWriteOutcome.RETRY_LATER
        val title = media.forRating()
        if (!title.ids.hasAny) return TrackingRatingWriteOutcome.REJECTED
        val request = if (rating == null) {
            SimklApiRequest(
                method = SimklHttpMethod.POST,
                path = "/sync/ratings/remove",
                body = buildSimklRatingRemovalBody(title),
                retryPolicy = SimklRetryPolicy.SYNC_WRITE
            )
        } else {
            SimklApiRequest(
                method = SimklHttpMethod.POST,
                path = "/sync/ratings",
                body = buildSimklRatingBody(title, rating, clock()),
                retryPolicy = SimklRetryPolicy.SYNC_WRITE
            )
        }
        val outcome = try {
            client.execute(request)
            TrackingRatingWriteOutcome.SAVED
        } catch (error: CancellationException) {
            throw error
        } catch (error: SimklApiException) {
            Log.w(TAG, "Simkl rating request failed (${error.status})")
            simklRatingFailureOutcome(error.status)
        } catch (error: Exception) {
            Log.w(TAG, "Simkl rating request failed", error)
            TrackingRatingWriteOutcome.RETRY_LATER
        }
        if (outcome == TrackingRatingWriteOutcome.SAVED) {
            val key = "$profileId:${title.stableKey}"
            if (rating == null) {
                written.remove(key)
                removed += key
            } else {
                removed -= key
                written[key] = rating
            }
        }
        return outcome
    }

    override suspend fun currentRating(profileId: Int, media: TrackingMediaReference): Int? {
        val title = media.forRating()
        val key = "$profileId:${title.stableKey}"
        written[key]?.let { return it }
        if (key in removed || profileId != activeProfileId()) return null
        return try {
            libraryRating(title)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Reading the Simkl rating failed", error)
            null
        }
    }

    private companion object {
        const val TAG = "SimklRatingWriter"
    }
}

/** No status (offline), 429 and 5xx are worth another try; any other refusal is final. */
internal fun simklRatingFailureOutcome(status: Int?): TrackingRatingWriteOutcome = when {
    status == null || status == 429 || status >= 500 -> TrackingRatingWriteOutcome.RETRY_LATER
    else -> TrackingRatingWriteOutcome.REJECTED
}
