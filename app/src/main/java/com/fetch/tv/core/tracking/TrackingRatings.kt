package com.fetch.tv.core.tracking

import javax.inject.Inject
import javax.inject.Singleton

/** Trakt and Simkl both rate on a 1 to 10 scale. */
const val TRACKING_RATING_MIN = 1
const val TRACKING_RATING_MAX = 10

/** What a tracker did with a rating (#652). */
enum class TrackingRatingWriteOutcome {
    /** The tracker has it. */
    SAVED,

    /** Offline, rate-limited or the tracker is down: worth sending again later. */
    RETRY_LATER,

    /** The tracker refused it (unknown title, bad request): sending it again won't help. */
    REJECTED
}

/** Rates titles on one tracker. A null rating removes the user's rating. */
interface TrackingRatingWriter {
    val providerId: TrackingProviderId

    suspend fun setRating(profileId: Int, media: TrackingMediaReference, rating: Int?): TrackingRatingWriteOutcome

    /** The user's rating of [media] on this tracker, or null when they haven't rated it or it can't be read. */
    suspend fun currentRating(profileId: Int, media: TrackingMediaReference): Int?
}

@Singleton
class TrackingRatingWriterRegistry @Inject constructor(
    writers: Set<@JvmSuppressWildcards TrackingRatingWriter>
) {
    private val writersById = writers.associateBy(TrackingRatingWriter::providerId)

    init {
        require(writersById.size == writers.size)
    }

    fun writers(): List<TrackingRatingWriter> = writersById.values.sortedBy { it.providerId.ordinal }

    fun writer(id: TrackingProviderId): TrackingRatingWriter? = writersById[id]
}

/** The title a rating is about: the show or movie itself, never one episode. */
fun TrackingMediaReference.forRating(): TrackingMediaReference = copy(episode = null)

/** Whether a tracker could find [this] title: it needs an id, a title alone is too loose to rate. */
val TrackingMediaReference.isRatable: Boolean
    get() = ids.hasAny

fun Int?.isValidTrackingRating(): Boolean = this == null || this in TRACKING_RATING_MIN..TRACKING_RATING_MAX

/**
 * The title a rating from the Detail page or a poster menu is about: its ids from the catalog id
 * ("tt…", "tmdb:…"), the IMDb id the addon gave, and [extraIds] (a media-server title's own
 * provider ids), with no episode.
 */
fun ratingMediaReference(
    contentType: String,
    contentId: String,
    title: String?,
    releaseInfo: String?,
    imdbId: String? = null,
    extraIds: TrackingExternalIds? = null
): TrackingMediaReference {
    val base = buildTrackingMediaReference(
        contentType = contentType,
        parentMetaId = contentId,
        title = title,
        releaseInfo = releaseInfo
    )
    val ids = base.ids
        .mergeMissing(parseTrackingExternalIds(imdbId))
        .mergeMissing(extraIds ?: TrackingExternalIds())
    // A media-server id ("srv1:…") isn't a catalog id a tracker knows: keep it out of the reference.
    return base.copy(ids = ids, catalog = base.catalog?.takeIf { ids.hasAny }).forRating()
}
