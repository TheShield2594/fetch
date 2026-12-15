package com.fetch.tv.core.util

import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.MetaPreview
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.time.Clock
import kotlin.time.Instant

private val YEAR_REGEX = Regex("""\b(19|20)\d{2}\b""")

/**
 * True when the item hasn't come out yet at [now]: by its `released` date, else its
 * `releaseInfo` date, else a bare year in `releaseInfo` later than [today]'s. A zoneless
 * timestamp is read in [zone]. The TV and desktop apps call the java.time face in
 * ReleaseInfoUtils.kt.
 */
fun MetaPreview.isUnreleased(
    today: LocalDate,
    now: Instant = Clock.System.now(),
    zone: TimeZone = TimeZone.currentSystemDefault()
): Boolean {
    released?.trim()?.takeIf { it.isNotEmpty() }?.let { rawReleased ->
        isReleaseAired(rawReleased, now, zone)?.let { hasAired ->
            return !hasAired
        }
    }

    val info = releaseInfo ?: return false
    isReleaseAired(info.trim(), now, zone)?.let { hasAired ->
        return !hasAired
    }
    val yearStr = YEAR_REGEX.find(info)?.value ?: return false
    val year = yearStr.toIntOrNull() ?: return false
    return year > today.year
}

/** The row without its [isUnreleased] items; the same row when there are none. */
fun CatalogRow.filterReleasedItems(
    today: LocalDate,
    now: Instant = Clock.System.now(),
    zone: TimeZone = TimeZone.currentSystemDefault()
): CatalogRow {
    val filtered = items.filterNot { it.isUnreleased(today, now, zone) }
    return if (filtered.size == items.size) this else copy(items = filtered)
}

/**
 * True when the item carries no release information at all. Only meaningful for
 * sources where dates are authoritative (e.g. TMDB, where a movie without a
 * release_date is unannounced); addon metadata often legitimately omits dates.
 */
fun MetaPreview.hasNoReleaseInfo(): Boolean =
    released.isNullOrBlank() && releaseInfo.isNullOrBlank()
