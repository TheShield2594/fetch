package com.fetch.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerAspectScaleUtilsTest {

    private val view = 16f / 9f
    private val scope = 2.4f // wider than the view: letterboxed
    private val academy = 4f / 3f // narrower than the view: pillarboxed

    private fun assertScale(expectedX: Float, expectedY: Float, actual: AspectScale) {
        assertEquals("scaleX", expectedX, actual.scaleX, 1e-4f)
        assertEquals("scaleY", expectedY, actual.scaleY, 1e-4f)
    }

    private fun identity(actual: AspectScale) = assertScale(1f, 1f, actual)

    @Test
    fun `original never scales`() {
        identity(resolveAspectScale(AspectMode.ORIGINAL, view, scope))
        identity(resolveAspectScale(AspectMode.ORIGINAL, view, academy))
    }

    @Test
    fun `full screen crops a wide film to fill the height`() {
        val s = scope / view
        assertScale(s, s, resolveAspectScale(AspectMode.FULL_SCREEN, view, scope))
    }

    @Test
    fun `full screen crops a narrow film to fill the width`() {
        val s = view / academy
        assertScale(s, s, resolveAspectScale(AspectMode.FULL_SCREEN, view, academy))
    }

    @Test
    fun `stretch fills the view by scaling one axis only`() {
        assertScale(1f, scope / view, resolveAspectScale(AspectMode.STRETCH, view, scope))
        assertScale(view / academy, 1f, resolveAspectScale(AspectMode.STRETCH, view, academy))
    }

    @Test
    fun `a film matching the view needs no scaling in any fill mode`() {
        for (mode in listOf(
            AspectMode.FULL_SCREEN,
            AspectMode.STRETCH,
            AspectMode.VERTICAL_STRETCH,
            AspectMode.HORIZONTAL_STRETCH
        )) {
            identity(resolveAspectScale(mode, view, view))
        }
    }

    @Test
    fun `zoom modes use fixed factors whatever the film`() {
        assertScale(1.15f, 1.15f, resolveAspectScale(AspectMode.SLIGHT_ZOOM, view, null))
        assertScale(1.33f, 1.33f, resolveAspectScale(AspectMode.CINEMA_ZOOM, view, academy))
    }

    @Test
    fun `fit height zooms only a film wider than the view`() {
        val s = scope / view
        assertScale(s, s, resolveAspectScale(AspectMode.VERTICAL_STRETCH, view, scope))
        identity(resolveAspectScale(AspectMode.VERTICAL_STRETCH, view, academy))
    }

    @Test
    fun `fit width zooms only a film narrower than the view`() {
        val s = view / academy
        assertScale(s, s, resolveAspectScale(AspectMode.HORIZONTAL_STRETCH, view, academy))
        identity(resolveAspectScale(AspectMode.HORIZONTAL_STRETCH, view, scope))
    }

    @Test
    fun `modes that need the film aspect do nothing without one`() {
        for (mode in AspectMode.values().filter(::aspectModeNeedsVideoAspect)) {
            identity(resolveAspectScale(mode, view, null))
            identity(resolveAspectScale(mode, view, 0f))
            identity(resolveAspectScale(mode, view, -1f))
        }
    }

    @Test
    fun `an unmeasured view never scales`() {
        for (mode in AspectMode.values()) {
            identity(resolveAspectScale(mode, 0f, scope))
            identity(resolveAspectScale(mode, -1f, scope))
        }
    }

    @Test
    fun `only fill modes need the film aspect`() {
        assertTrue(aspectModeNeedsVideoAspect(AspectMode.FULL_SCREEN))
        assertTrue(aspectModeNeedsVideoAspect(AspectMode.STRETCH))
        assertTrue(aspectModeNeedsVideoAspect(AspectMode.VERTICAL_STRETCH))
        assertTrue(aspectModeNeedsVideoAspect(AspectMode.HORIZONTAL_STRETCH))
        assertFalse(aspectModeNeedsVideoAspect(AspectMode.ORIGINAL))
        assertFalse(aspectModeNeedsVideoAspect(AspectMode.SLIGHT_ZOOM))
        assertFalse(aspectModeNeedsVideoAspect(AspectMode.CINEMA_ZOOM))
    }

    @Test
    fun `view aspect is width over height and zero when unmeasured`() {
        assertEquals(16f / 9f, readViewAspectRatio(1920, 1080), 1e-6f)
        assertEquals(0f, readViewAspectRatio(0, 1080), 0f)
        assertEquals(0f, readViewAspectRatio(1920, 0), 0f)
        assertEquals(0f, readViewAspectRatio(-1, 1080), 0f)
    }

    @Test
    fun `tunneled playback always renders the original aspect on the exo surface`() {
        for (mode in AspectMode.values()) {
            assertEquals(AspectMode.ORIGINAL, aspectModeAppliedToExoSurface(tunnelingEnabled = true, aspectMode = mode))
            assertEquals(mode, aspectModeAppliedToExoSurface(tunnelingEnabled = false, aspectMode = mode))
        }
    }
}
