package com.fetch.tv.ui.screens.settings

import com.fetch.tv.core.player.LastPlaybackDiagnostics
import com.fetch.tv.data.local.LayoutResetGroup
import com.fetch.tv.data.local.PlayerSettingsGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The #900 and #902 helpers: masking, Layout and, page resets and the diagnostics report. */
class SettingsConsistencyTest {

    @Test
    fun `a secret shows only its last four characters`() {
        assertEquals("Not set", maskedSecret("  ", "Not set"))
        assertEquals("••••", maskedSecret("abcd", "Not set"))
        assertEquals("••••••6789", maskedSecret("key-123456789", "Not set"))
    }

    @Test
    fun `every playback section with tuned values has a reset, and buffer keeps its own`() {
        PlaybackSection.entries.forEach { section ->
            val expected = section != PlaybackSection.PLAYER && section != PlaybackSection.BUFFER_NETWORK
            assertEquals("$section", expected, section.resetGroup != null)
        }
        assertEquals(
            PlayerSettingsGroup.entries.toSet(),
            PlaybackSection.entries.mapNotNull { it.resetGroup }.toSet()
        )
    }

    @Test
    fun `every Layout page has one reset, its own or a group's`() {
        val own = setOf(LayoutSection.POSTER_CARD, LayoutSection.CUSTOM_POSTERS, LayoutSection.STREAMS)
        LayoutSection.entries.forEach { section ->
            assertEquals("$section", section !in own, section.resetGroup != null)
        }
        assertEquals(LayoutResetGroup.entries.toSet(), LayoutSection.entries.mapNotNull { it.resetGroup }.toSet())
    }

    @Test
    fun `the diagnostics report names the build and device and leaves out the stream address`() {
        val report = diagnosticsReport(
            LastPlaybackDiagnostics(
                timestampMs = 1L,
                host = "debrid.example",
                streamUrl = "https://debrid.example/play?token=secret",
                videoResolution = "3840x2160",
                videoCodec = "HEVC",
                result = "Played"
            ),
            updateChannel = "stable",
            versionName = "1.9.7",
            versionCode = 197,
            device = "Google Chromecast",
            androidRelease = "14",
            sdk = 34
        )
        assertTrue(report.startsWith("Fetch 1.9.7 (197, stable)\nGoogle Chromecast, Android 14 (API 34)"))
        assertTrue(report.contains("Last playback: Played"))
        assertTrue(report.contains("Video: 3840x2160 HEVC"))
        assertFalse(report.contains("secret"))
        assertFalse(report.contains("debrid.example"))
    }

    @Test
    fun `no playback yet says so`() {
        val report = diagnosticsReport(LastPlaybackDiagnostics(), "beta", "1.0.0", 1, "TV", "12", 31)
        assertTrue(report.endsWith("Last playback: none"))
    }
}
