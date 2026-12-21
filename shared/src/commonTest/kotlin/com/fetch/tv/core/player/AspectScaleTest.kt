package com.fetch.tv.core.player

import com.fetch.tv.core.player.AspectScale.Mode
import com.fetch.tv.core.player.AspectScale.Scale
import kotlin.test.Test
import kotlin.test.assertEquals

class AspectScaleTest {
    private val tv = 16.0 / 9.0
    private val scope = 2.39

    @Test
    fun originalAndUnknownSizesLeaveTheVideoAlone() {
        assertEquals(Scale(1.0, 1.0), AspectScale.of(Mode.ORIGINAL, tv, scope))
        assertEquals(Scale(1.0, 1.0), AspectScale.of(Mode.FULL_SCREEN, tv, null))
        assertEquals(Scale(1.0, 1.0), AspectScale.of(Mode.STRETCH, 0.0, scope))
    }

    @Test
    fun cropFillsTheScreenKeepingTheShape() {
        val crop = AspectScale.of(Mode.FULL_SCREEN, tv, scope)
        assertEquals(scope / tv, crop.x, 1e-9)
        assertEquals(crop.x, crop.y)
        val square = AspectScale.of(Mode.FULL_SCREEN, tv, 4.0 / 3.0)
        assertEquals(tv / (4.0 / 3.0), square.x, 1e-9)
    }

    @Test
    fun stretchFillsTheScreenOneWay() {
        assertEquals(Scale(1.0, scope / tv), AspectScale.of(Mode.STRETCH, tv, scope))
        assertEquals(Scale(tv / (4.0 / 3.0), 1.0), AspectScale.of(Mode.STRETCH, tv, 4.0 / 3.0))
    }

    @Test
    fun zoomsAreFixedAndFitsOnlyGrowTheirSide() {
        assertEquals(Scale(1.15, 1.15), AspectScale.of(Mode.SLIGHT_ZOOM, tv, null))
        assertEquals(Scale(1.33, 1.33), AspectScale.of(Mode.CINEMA_ZOOM, tv, null))
        assertEquals(Scale(1.0, 1.0), AspectScale.of(Mode.VERTICAL_STRETCH, tv, 4.0 / 3.0))
        assertEquals(scope / tv, AspectScale.of(Mode.VERTICAL_STRETCH, tv, scope).x, 1e-9)
        assertEquals(Scale(1.0, 1.0), AspectScale.of(Mode.HORIZONTAL_STRETCH, tv, scope))
        assertEquals(tv / (4.0 / 3.0), AspectScale.of(Mode.HORIZONTAL_STRETCH, tv, 4.0 / 3.0).y, 1e-9)
    }
}
