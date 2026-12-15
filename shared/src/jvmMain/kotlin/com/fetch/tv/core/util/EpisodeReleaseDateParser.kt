package com.fetch.tv.core.util

import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinTimeZone
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant

/*
 * The java.time face of EpisodeReleaseDates.kt, for the TV and desktop apps. The rules live there.
 */

/** [releaseLocalDate] in java.time. */
fun parseEpisodeReleaseLocalDate(
    raw: String?,
    zoneId: ZoneId = ZoneId.systemDefault()
): LocalDate? = releaseLocalDate(raw, zoneId.toKotlinTimeZone())?.toJavaLocalDate()

/** [isReleaseAired] at [clock]'s instant, reading a zoneless timestamp in [clock]'s zone. */
fun isEpisodeReleaseAired(
    raw: String?,
    clock: Clock = Clock.systemDefaultZone()
): Boolean? = isReleaseAired(raw, clock.instant().toKotlinInstant(), clock.zone.toKotlinTimeZone())

/** [releaseInstant] in java.time. */
fun parseEpisodeReleaseInstant(
    raw: String?,
    zoneId: ZoneId = ZoneId.systemDefault()
): Instant? = releaseInstant(raw, zoneId.toKotlinTimeZone())?.toJavaInstant()
