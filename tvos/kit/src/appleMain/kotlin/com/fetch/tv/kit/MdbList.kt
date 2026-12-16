package com.fetch.tv.kit

import com.fetch.tv.domain.model.MDBListRatings
import com.fetch.tv.domain.model.RottenTomatoesStatus

/**
 * One MDBList rating as a title page shows it: [label] ("IMDb") and [text] ("8.1", "93%"), in the
 * profile's order. [status] is Rotten Tomatoes' verdict for its two scores ("Certified Fresh",
 * "Rotten", "Verified Hot"…), else null.
 */
class RatingBadge(val provider: String, val label: String, val text: String, val status: String?)

internal fun MDBListRatings.statusOf(provider: String): String? = when (provider) {
    "tomatoes" -> tomatoesStatus
    "audience" -> audienceStatus
    else -> null
}?.let {
    when (it) {
        RottenTomatoesStatus.CERTIFIED_FRESH -> "Certified Fresh"
        RottenTomatoesStatus.FRESH -> "Fresh"
        RottenTomatoesStatus.ROTTEN -> "Rotten"
        RottenTomatoesStatus.VERIFIED_HOT -> "Verified Hot"
        RottenTomatoesStatus.HOT -> "Hot"
        RottenTomatoesStatus.STALE -> "Stale"
    }
}
