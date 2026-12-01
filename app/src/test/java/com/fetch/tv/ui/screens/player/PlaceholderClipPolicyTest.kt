package com.fetch.tv.ui.screens.player

import com.fetch.tv.ui.screens.player.PlaceholderClipPolicy.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceholderClipPolicyTest {

    private val movieRuntimeMs = 120 * 60_000L

    @Test
    fun `known stand-in paths are placeholders whatever their length`() {
        listOf(
            "https://addon.example/static/downloading.mp4",
            "https://addon.example/static/no_matching_file.mp4",
            "https://addon.example/static/403.mp4",
            "https://addon.example/static/404.mp4?token=abc",
            "https://addon.example/videos/failed.mkv",
            "https://addon.example/videos/not-cached.mp4",
            "https://addon.example/videos/NOT_CACHED.MP4",
            "https://addon.example/static/not%20cached.mp4",
            "https://addon.example/static/no%20matching%20file.mp4",
        ).forEach { url ->
            assertTrue(url, PlaceholderClipPolicy.hasPlaceholderName(url))
            assertEquals(url, Verdict.PLACEHOLDER, PlaceholderClipPolicy.classify(url, durationMs = 0L, runtimeMs = null))
        }
    }

    @Test
    fun `ordinary file names are not placeholders by name`() {
        listOf(
            "https://debrid.example/dl/abc123/Movie.2024.2160p.mkv",
            "https://debrid.example/dl/403/Movie.mkv",
            "https://debrid.example/downloading/Movie.mp4",
            "https://debrid.example/static/403",
            "https://debrid.example/dl/abc/Not%20Cached%20Movie%202024.mkv",
            "",
            null,
        ).forEach { url -> assertFalse(url.toString(), PlaceholderClipPolicy.hasPlaceholderName(url)) }
    }

    @Test
    fun `a short clip against a feature-length runtime is a placeholder`() {
        val verdict = PlaceholderClipPolicy.classify(
            url = "https://debrid.example/dl/abc/stream.mp4",
            durationMs = 30_000L,
            runtimeMs = movieRuntimeMs
        )
        assertEquals(Verdict.PLACEHOLDER, verdict)
    }

    @Test
    fun `a short special that runs its own length is real`() {
        // A four-minute special whose runtime says four minutes.
        val verdict = PlaceholderClipPolicy.classify(
            url = "https://debrid.example/dl/abc/special.mkv",
            durationMs = 4 * 60_000L,
            runtimeMs = 4 * 60_000L
        )
        assertEquals(Verdict.REAL, verdict)
    }

    @Test
    fun `a clip just over a third of the runtime is real`() {
        val verdict = PlaceholderClipPolicy.classify(
            url = "https://debrid.example/dl/abc/short.mkv",
            durationMs = 4 * 60_000L,
            runtimeMs = 11 * 60_000L
        )
        assertEquals(Verdict.REAL, verdict)
    }

    @Test
    fun `anything over five minutes is real`() {
        val verdict = PlaceholderClipPolicy.classify(
            url = "https://debrid.example/dl/abc/episode.mkv",
            durationMs = 6 * 60_000L,
            runtimeMs = movieRuntimeMs
        )
        assertEquals(Verdict.REAL, verdict)
    }

    @Test
    fun `with the runtime unknown the length test is skipped`() {
        val verdict = PlaceholderClipPolicy.classify(
            url = "https://debrid.example/dl/abc/stream.mp4",
            durationMs = 30_000L,
            runtimeMs = null
        )
        assertEquals(Verdict.REAL, verdict)
    }

    @Test
    fun `an unknown duration is undecided`() {
        val verdict = PlaceholderClipPolicy.classify(
            url = "https://debrid.example/dl/abc/stream.mp4",
            durationMs = 0L,
            runtimeMs = movieRuntimeMs
        )
        assertEquals(Verdict.UNKNOWN, verdict)
    }
}
