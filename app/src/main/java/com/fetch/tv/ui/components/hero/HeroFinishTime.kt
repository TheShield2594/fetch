package com.fetch.tv.ui.components.hero

import androidx.compose.runtime.staticCompositionLocalOf
import com.fetch.tv.data.local.KidsRules
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The active kids profile's rules, for "ends after bedtime" on the Home hero; null on other
 * profiles. Provided by Home.
 */
internal val LocalHeroKidsRules = staticCompositionLocalOf<KidsRules?> { null }

/**
 * What the hero says after the time left on a Continue Watching item (#971): "done by 10:32 PM"
 * in the device's 12/24 h format, or [afterBedtimeText] when a kids profile's bedtime starts
 * before then. Worked out once from [nowMs], not ticking. Null when the time left is unknown.
 */
internal fun heroFinishText(
    remainingMs: Long?,
    nowMs: Long,
    zone: ZoneId,
    locale: Locale,
    is24Hour: Boolean,
    kidsRules: KidsRules?,
    doneByTemplate: String,
    afterBedtimeText: String
): String? {
    if (remainingMs == null || remainingMs <= 0L) return null
    val now = Instant.ofEpochMilli(nowMs).atZone(zone)
    if (kidsRules != null && endsAfterBedtime(kidsRules, now, remainingMs)) return afterBedtimeText
    // The device's 12/24 h setting decides, not the locale's habit.
    val pattern = if (is24Hour) "HH:mm" else "h:mm a"
    val finish = now.plusNanos(remainingMs * 1_000_000L)
    return doneByTemplate.format(DateTimeFormatter.ofPattern(pattern, locale).format(finish))
}

/**
 * True when the next bedtime starts before what is left ends, or it is bedtime already when the
 * title ends. Compared as instants on [now]'s zone, so a clock change in between is counted. A
 * window whose start and end are equal is no bedtime, as [KidsRules.isBedtime] has it.
 */
internal fun endsAfterBedtime(rules: KidsRules, now: ZonedDateTime, remainingMs: Long): Boolean {
    val start = rules.bedtimeStartMinute ?: return false
    if (!rules.hasBedtime || start == rules.bedtimeEndMinute) return false
    val finish = now.plusNanos(remainingMs * 1_000_000L)
    var bedtime = now.toLocalDate().atTime(LocalTime.of(start / 60, start % 60)).atZone(now.zone)
    if (!bedtime.isAfter(now)) bedtime = bedtime.plusDays(1)
    if (bedtime.isBefore(finish)) return true
    return rules.isBedtime(finish.hour * 60 + finish.minute)
}
