package com.fetch.tv.core.util

import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.MetaPreview
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinTimeZone
import java.time.Clock
import java.time.LocalDate
import kotlin.time.toKotlinInstant

/*
 * The java.time face of ReleaseInfo.kt, for the TV and desktop apps. The rules live there.
 */

/** [isUnreleased] at [clock]'s instant, reading a zoneless timestamp in [clock]'s zone. */
fun MetaPreview.isUnreleased(
    today: LocalDate,
    clock: Clock = Clock.systemDefaultZone()
): Boolean = isUnreleased(today.toKotlinLocalDate(), clock.instant().toKotlinInstant(), clock.zone.toKotlinTimeZone())

/** [filterReleasedItems] at [clock]'s instant (read once for the row), in [clock]'s zone. */
fun CatalogRow.filterReleasedItems(
    today: LocalDate,
    clock: Clock = Clock.systemDefaultZone()
): CatalogRow =
    filterReleasedItems(today.toKotlinLocalDate(), clock.instant().toKotlinInstant(), clock.zone.toKotlinTimeZone())
