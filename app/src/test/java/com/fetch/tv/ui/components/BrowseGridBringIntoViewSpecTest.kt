package com.fetch.tv.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalFoundationApi::class)
class BrowseGridBringIntoViewSpecTest {
    private val gridHeight = 600
    private val padding = 16f

    /** Stands in for the app-wide rule; its answer is easy to spot. */
    private val base = object : BringIntoViewSpec {
        override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 999f
    }

    private val spec = browseGridBringIntoViewSpec(base, padding) { gridHeight }

    @Test
    fun `a card fully in view below the top padding stays put`() {
        assertEquals(0f, spec.calculateScrollDistance(offset = 200f, size = 240f, containerSize = 600f))
        assertEquals(0f, spec.calculateScrollDistance(offset = padding, size = 240f, containerSize = 600f))
    }

    @Test
    fun `a card in view but tucked under the top padding is moved back down to it`() {
        // A first-row card with the grid a few pixels from its top: scrolling up by those pixels
        // reaches the grid's top, so the header opens again.
        assertEquals(-10f, spec.calculateScrollDistance(offset = 6f, size = 240f, containerSize = 600f))
        assertEquals(-padding, spec.calculateScrollDistance(offset = 0f, size = 240f, containerSize = 600f))
    }

    @Test
    fun `a card partly out of view keeps the app's rule`() {
        assertEquals(999f, spec.calculateScrollDistance(offset = -20f, size = 240f, containerSize = 600f))
        assertEquals(999f, spec.calculateScrollDistance(offset = 500f, size = 240f, containerSize = 600f))
    }

    @Test
    fun `rows wider than the grid is tall keep the app's rule`() {
        assertEquals(999f, spec.calculateScrollDistance(offset = 6f, size = 240f, containerSize = 1800f))
    }
}
