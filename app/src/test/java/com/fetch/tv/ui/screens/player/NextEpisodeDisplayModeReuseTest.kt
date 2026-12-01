package com.fetch.tv.ui.screens.player

import com.fetch.tv.core.player.FrameRateUtils.FrameRateDetection
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The next episode keeps the display mode only when both probes and the display agree (#944). */
class NextEpisodeDisplayModeReuseTest {

    private val film1080 = FrameRateDetection(raw = 23.976f, snapped = 23.976f, videoWidth = 1920, videoHeight = 1080)
    private val mode24 = DisplayModeInfo(width = 3840, height = 2160, refreshRate = 23.976f, refreshMatched = true)
    private val active24 = ActiveDisplayMode(width = 3840, height = 2160, refreshRate = 23.976f)

    private fun handoff(
        outgoing: FrameRateDetection = film1080,
        applied: DisplayModeInfo = mode24,
        resolutionMatching: Boolean = false,
    ) = DisplayModeHandoff(
        forUrl = "https://example.com/e2.mkv",
        outgoing = outgoing,
        appliedMode = applied,
        appliedWithResolutionMatching = resolutionMatching,
    )

    private fun canReuse(
        handoff: DisplayModeHandoff? = handoff(),
        next: FrameRateDetection? = film1080,
        resolutionMatching: Boolean = false,
        active: ActiveDisplayMode? = active24,
    ) = NextEpisodeDisplayModeReuse.canReuse(handoff, next, resolutionMatching, active)

    @Test
    fun `same rate and size on the mode that was applied keeps it`() {
        assertTrue(canReuse())
    }

    @Test
    fun `same rate and size with resolution matching kept on keeps it`() {
        assertTrue(canReuse(handoff = handoff(resolutionMatching = true), resolutionMatching = true))
    }

    @Test
    fun `nothing known about either side runs the preflight`() {
        assertFalse(canReuse(handoff = null))
        assertFalse(canReuse(next = null))
        assertFalse(canReuse(active = null))
    }

    @Test
    fun `another frame rate runs the preflight`() {
        assertFalse(canReuse(next = film1080.copy(raw = 25f, snapped = 25f)))
    }

    @Test
    fun `23_976 and 24 are not the same rate`() {
        assertFalse(canReuse(next = film1080.copy(raw = 24f, snapped = 24f)))
    }

    @Test
    fun `the 23_976 bias must agree too`() {
        // Same snapped rate, but only one side sits in the band the preflight biases to 23.976.
        assertFalse(canReuse(next = film1080.copy(raw = 23.94f)))
    }

    @Test
    fun `another size runs the preflight`() {
        assertFalse(canReuse(next = film1080.copy(videoWidth = 3840, videoHeight = 2160)))
    }

    @Test
    fun `an unknown size runs the preflight`() {
        assertFalse(canReuse(next = film1080.copy(videoWidth = null)))
        assertFalse(canReuse(handoff = handoff(outgoing = film1080.copy(videoHeight = null))))
    }

    @Test
    fun `a mode that never matched the rate is not kept`() {
        assertFalse(canReuse(handoff = handoff(applied = mode24.copy(refreshMatched = false))))
    }

    @Test
    fun `a display changed since then runs the preflight`() {
        assertFalse(canReuse(active = active24.copy(refreshRate = 60f)))
        assertFalse(canReuse(active = active24.copy(width = 1920, height = 1080)))
    }

    @Test
    fun `a changed resolution-matching setting runs the preflight`() {
        assertFalse(canReuse(handoff = handoff(resolutionMatching = false), resolutionMatching = true))
        assertFalse(canReuse(handoff = handoff(resolutionMatching = true), resolutionMatching = false))
    }

    @Test
    fun `an unset rate runs the preflight`() {
        val unknown = film1080.copy(raw = 0f, snapped = 0f)
        assertFalse(canReuse(handoff = handoff(outgoing = unknown), next = unknown))
    }
}
