package com.fetch.tv.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SliderStepsTest {

    @Test
    fun `a press moves one step and holding speeds up`() {
        assertEquals(1, sliderStepMultiplier(0))
        assertEquals(1, sliderStepMultiplier(SLIDER_FAST_AFTER_REPEATS - 1))
        assertEquals(5, sliderStepMultiplier(SLIDER_FAST_AFTER_REPEATS))
        assertEquals(20, sliderStepMultiplier(SLIDER_FASTEST_AFTER_REPEATS))
        assertEquals(20, sliderStepMultiplier(10_000))
    }

    @Test
    fun `stepping stays in range`() {
        assertEquals(65_536, sliderSteppedValue(65_500, 50, 20, 100, 65_536))
        assertEquals(100, sliderSteppedValue(150, 50, -20, 100, 65_536))
        assertEquals(250, sliderSteppedValue(100, 50, 3, 100, 65_536))
    }

    @Test
    fun `size presets double from the minimum and end at the maximum`() {
        val presets = sliderPresets(minValue = 100, maxValue = 65_536, step = 50, geometric = true)
        assertEquals(100, presets.first())
        assertEquals(65_536, presets.last())
        assertTrue(presets.size in 8..12)
        assertEquals(presets.sorted(), presets)
        presets.dropLast(1).forEach { assertEquals(0, (it - 100) % 50) }
    }

    @Test
    fun `a range from zero or below still gets presets`() {
        val presets = sliderPresets(minValue = -20, maxValue = 50, step = 1, geometric = false)
        assertEquals(-20, presets.first())
        assertEquals(50, presets.last())
        assertTrue(presets.size >= 8)
    }

    @Test
    fun `an empty range offers only its value`() {
        assertEquals(listOf(5), sliderPresets(minValue = 5, maxValue = 5, step = 1, geometric = true))
    }
}
