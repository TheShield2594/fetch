package com.fetch.tv.ui.screens.settings

/**
 * How many steps one Left or Right moves a slider while the key is held (#901). A press moves one
 * step; holding speeds up to 5 and then 20, so a slider with a thousand steps crosses in seconds.
 * [repeatCount] is the key event's repeat count: 0 for the press, then one more per repeat.
 */
internal fun sliderStepMultiplier(repeatCount: Int): Int = when {
    repeatCount < SLIDER_FAST_AFTER_REPEATS -> 1
    repeatCount < SLIDER_FASTEST_AFTER_REPEATS -> 5
    else -> 20
}

/** Repeats, about 50 ms apart on most remotes, before a held key moves 5 steps, then 20. */
internal const val SLIDER_FAST_AFTER_REPEATS = 8
internal const val SLIDER_FASTEST_AFTER_REPEATS = 24

/** [value] moved [steps] steps of [step] (negative for down), kept in [minValue]..[maxValue]. */
internal fun sliderSteppedValue(value: Int, step: Int, steps: Int, minValue: Int, maxValue: Int): Int =
    (value.toLong() + step.toLong() * steps).coerceIn(minValue.toLong(), maxValue.toLong()).toInt()

/**
 * The values OK offers on a slider, so a far value is a pick away instead of hundreds of presses.
 * Sizes double from [minValue] ([geometric]); other ranges are split into about [count] equal parts.
 * Every value is on the step grid, except [maxValue], which is always offered.
 */
internal fun sliderPresets(
    minValue: Int,
    maxValue: Int,
    step: Int,
    geometric: Boolean,
    count: Int = 8
): List<Int> {
    if (maxValue <= minValue) return listOf(minValue)
    val safeStep = step.coerceAtLeast(1)
    fun snap(raw: Long): Int {
        val steps = ((raw - minValue) + safeStep / 2) / safeStep
        return (minValue + steps * safeStep).coerceIn(minValue.toLong(), maxValue.toLong()).toInt()
    }
    val values = sortedSetOf(minValue, maxValue)
    if (geometric) {
        // Doubling from 0 would never move, so a range that starts at or below 0 starts from one step.
        var raw = maxOf(minValue.toLong(), safeStep.toLong())
        while (raw < maxValue) {
            values += snap(raw)
            raw *= 2
        }
    } else {
        val parts = count.coerceAtLeast(1)
        for (i in 1 until parts) {
            values += snap(minValue + (maxValue - minValue).toLong() * i / parts)
        }
    }
    return values.toList()
}
