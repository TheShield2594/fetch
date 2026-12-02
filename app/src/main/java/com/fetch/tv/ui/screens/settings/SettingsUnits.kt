package com.fetch.tv.ui.screens.settings

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.fetch.tv.R
import java.text.NumberFormat
import java.util.Locale

/**
 * Values with a unit, as settings rows show them (#888): the unit comes from a string resource
 * and the number is formatted for the app's language, so neither is fixed to English. Plain
 * functions rather than composables, so slider preset lists (formatValue) can use them too.
 */
internal class SettingsUnits(private val resources: Resources, private val locale: Locale) {
    private val integers: NumberFormat = NumberFormat.getIntegerInstance(locale)
    private val oneDecimal: NumberFormat = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = 1
    }

    /** A whole number, with the locale's digit grouping. */
    fun number(value: Int): String = integers.format(value)

    /** At most one decimal place, none for a whole number: "2", "1.5" (or "1,5"). */
    fun decimal(value: Double): String = oneDecimal.format(value)

    fun seconds(value: Int): String = resources.getString(R.string.unit_seconds, number(value))

    fun minutes(value: Double): String = resources.getString(R.string.unit_minutes, decimal(value))

    fun megabytes(value: Int): String = resources.getString(R.string.unit_size_mb, number(value))

    fun kilobytes(value: Int): String = resources.getString(R.string.unit_size_kb, number(value))

    /** A size given in KB, in whole MB when it is a whole number of them. */
    fun sizeFromKb(kb: Int): String = chunkSizeInWholeMb(kb)?.let(::megabytes) ?: kilobytes(kb)

    fun megabitsPerSecond(value: Double): String =
        resources.getString(R.string.playback_details_bitrate, decimal(value))

    /** [value] out of 100, with the locale's percent sign and its placement: "98.5%", "98,5 %". */
    fun percent(value: Double): String = NumberFormat.getPercentInstance(locale).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = 1
    }.format(value / 100.0)
}

@Composable
internal fun rememberSettingsUnits(): SettingsUnits {
    val resources = LocalContext.current.resources
    val locale = LocalConfiguration.current.locales[0]
    return remember(resources, locale) { SettingsUnits(resources, locale) }
}

/** [kb] in whole MB, or null when it is not a whole number of MB. */
internal fun chunkSizeInWholeMb(kb: Int): Int? = if (kb >= 1024 && kb % 1024 == 0) kb / 1024 else null
