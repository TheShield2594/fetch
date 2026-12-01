package com.fetch.tv.ui.components.hero

import androidx.compose.runtime.staticCompositionLocalOf
import com.fetch.tv.data.local.KidsRules
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The active kids profile's rules, for "ends after bedtime" on the Home hero; null on other
 * profiles. Provided by Home.
 */
internal val LocalHeroKidsRules = staticCompositionLocalOf<KidsRules?> { null }

private const val MINUTES_PER_DAY = 24 * 60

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
    val finish = now.plusNanos(remainingMs * 1_000_000L)
    if (kidsRules != null && endsAfterBedtime(kidsRules, now.hour * 60 + now.minute, remainingMs)) {
        return afterBedtimeText
    }
    val formatter = if (is24Hour) {
        DateTimeFormatter.ofPattern("HH:mm", locale)
    } else {
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
    }
    return doneByTemplate.format(formatter.format(finish))
}

/**
 * True when bedtime starts between [nowMinute] and the end of what is left, or it is bedtime
 * already when the title ends.
 */
internal fun endsAfterBedtime(rules: KidsRules, nowMinute: Int, remainingMs: Long): Boolean {
    val start = rules.bedtimeStartMinute ?: return false
    if (!rules.hasBedtime) return false
    val remainingMinutes = (remainingMs + 59_999L) / 60_000L
    val untilBedtime = ((start - nowMinute) % MINUTES_PER_DAY + MINUTES_PER_DAY) % MINUTES_PER_DAY
    val finishMinute = ((nowMinute + remainingMinutes) % MINUTES_PER_DAY).toInt()
    return (untilBedtime in 1..remainingMinutes) || rules.isBedtime(finishMinute)
}
