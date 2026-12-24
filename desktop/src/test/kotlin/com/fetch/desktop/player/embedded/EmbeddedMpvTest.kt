package com.fetch.desktop.player.embedded

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.swing.SwingUtilities

/**
 * Plays a generated clip through the real libmpv. Skipped where libmpv or ffmpeg isn't
 * installed, so CI without them still passes.
 */
class EmbeddedMpvTest {

    private fun clip(seconds: Int): File? {
        val file = Files.createTempDirectory("mpv-embedded").resolve("clip.mp4").toFile()
        val ok = runCatching {
            ProcessBuilder(
                "ffmpeg", "-loglevel", "error", "-y",
                "-f", "lavfi", "-i", "testsrc=duration=$seconds:size=320x180:rate=10",
                "-f", "lavfi", "-i", "sine=duration=$seconds",
                "-shortest", file.absolutePath
            ).start().waitFor() == 0
        }.getOrDefault(false)
        return file.takeIf { ok && it.length() > 0 }
    }

    /**
     * GPU tests accept a CPU-only OpenGL driver (Mesa's llvmpipe on CI and here), which the app
     * itself refuses, and use the bilinear scaler: with mpv's default lanczos, llvmpipe sometimes
     * draws every frame black, which isn't what these tests are about.
     */
    private fun gpuPlayer() = EmbeddedMpv.create(preferGpu = true, allowSoftwareGl = true)
    private val gpuOptions = listOf("--ao=null", "--hwdec=no", "--scale=bilinear", "--cscale=bilinear")

    /** Waits until the UI thread has run everything posted so far. */
    private fun flushUi() = SwingUtilities.invokeAndWait {}

    @Test
    fun `plays a file into frames, seeks, and reports the end`() = runBlocking {
        assumeTrue("libmpv not installed", LibMpv.available)
        val file = clip(6)
        assumeTrue("ffmpeg not installed", file != null)
        EmbeddedMpv.create(preferGpu = false).use { player ->
            player.setViewSize(640, 360)
            player.load(file!!.absolutePath, "Test", start = "1", options = listOf("--ao=null", "--hwdec=no"), headers = emptyMap())
            val ending = async { player.follow(intervalMs = 0) {} }
            withTimeout(15_000) {
                while (player.frame() == null || player.position < 1.5) {
                    kotlinx.coroutines.delay(100)
                    flushUi()
                }
            }
            val frame = player.frame()
            assertNotNull(frame)
            assertEquals("rendered at the video's size", 320, frame!!.width)
            assertTrue("started from --start", player.position >= 1.0)
            assertTrue(player.duration > 5.0)
            player.seekTo(5.5)
            val end = withTimeout(15_000) { ending.await() }
            assertTrue("a file played to its end reports it, for Up Next", end.reachedEnd)
        }
    }

    /** A clip with an audio track per language, in this order. */
    private fun clipIn(vararg languages: String): File? {
        val file = Files.createTempDirectory("mpv-tracks").resolve("clip.mkv").toFile()
        val command = mutableListOf("ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc=duration=4:size=160x90:rate=10", "-f", "lavfi", "-i", "sine=duration=4", "-map", "0:v")
        languages.forEachIndexed { i, language -> command += listOf("-map", "1:a", "-metadata:s:a:$i", "language=$language") }
        val ok = runCatching { ProcessBuilder(command + file.absolutePath).start().waitFor() == 0 }.getOrDefault(false)
        return file.takeIf { ok && it.length() > 0 }
    }

    @Test
    fun `a track picked in one file doesn't pick the next file's by its number`() = runBlocking {
        assumeTrue("libmpv not installed", LibMpv.available)
        val first = clipIn("eng", "jpn")
        val second = clipIn("jpn", "eng", "fre")
        assumeTrue("ffmpeg not installed", first != null && second != null)
        EmbeddedMpv.create(preferGpu = false).use { player ->
            suspend fun open(file: File) {
                player.load(file.absolutePath, "Test", start = null, options = listOf("--ao=null", "--hwdec=no", "--alang=jpn"), headers = emptyMap(), freshTracks = true)
                withTimeout(15_000) { while (!player.fileOpened) { kotlinx.coroutines.delay(20); flushUi() } }
            }
            suspend fun selected(language: String) = withTimeout(5_000) {
                while (player.tracks.firstOrNull { it.type == "audio" && it.selected }?.lang != language) { kotlinx.coroutines.delay(20); flushUi() }
            }
            open(first!!)
            assertEquals("the tracks are this file's as soon as it opens", listOf("eng", "jpn"), player.tracks.filter { it.type == "audio" }.map { it.lang })
            selected("jpn")
            player.selectAudio("1")
            selected("eng")
            player.selectAudio("2")
            selected("jpn")
            player.selectSubtitle(null)
            open(second!!)
            assertEquals(listOf("jpn", "eng", "fre"), player.tracks.filter { it.type == "audio" }.map { it.lang })
            selected("jpn")
            assertEquals("auto", player.property("options/sid"))
        }
    }

    @Test
    fun `calls made after the player closed do nothing, and closing twice is fine (#753)`() = runBlocking {
        assumeTrue("libmpv not installed", LibMpv.available)
        val player = EmbeddedMpv.create(preferGpu = false)
        player.close()
        // Each of these used to reach libmpv with a freed handle and take the JVM down.
        player.showText("Marked the intro")
        player.setProperty("secondary-sid", "no")
        player.seekTo(10.0)
        player.stop()
        assertEquals(emptyList<String>(), player.load("/nowhere.mkv", "Gone", null, listOf("--no-such-option"), emptyMap()))
        player.close()
        assertTrue(player.awaitFollowsEnded(1_000))
    }

    @Test
    fun `closing waits for the file's follow, which a stop ends (#753)`() = runBlocking {
        assumeTrue("libmpv not installed", LibMpv.available)
        val file = clip(6)
        assumeTrue("ffmpeg not installed", file != null)
        val player = EmbeddedMpv.create(preferGpu = false)
        try {
            player.load(file!!.absolutePath, "Test", start = null, options = listOf("--ao=null", "--hwdec=no"), headers = emptyMap())
            val ending = async { player.follow(intervalMs = 0) {} }
            withTimeout(15_000) { while (player.position < 0.5) { kotlinx.coroutines.delay(50); flushUi() } }
            assertFalse("still following while it plays", player.awaitFollowsEnded(200))
            player.stop()
            assertTrue(player.awaitFollowsEnded(10_000))
            assertFalse(ending.await().reachedEnd)
        } finally {
            player.close()
        }
    }

    @Test
    fun `extra options - no- prefixes work, startup-only ones are applied, unknown ones are named (#761)`() = runBlocking {
        assumeTrue("libmpv not installed", LibMpv.available)
        val file = clip(4)
        assumeTrue("ffmpeg not installed", file != null)
        // A value mpv took before it started doesn't excuse a second, bad value for the same option.
        val extra = listOf("--no-audio", "--no-such-option=1", "--vo=null", "--demuxer-max-bytes=20MiB", "--volume=35", "--volume=bad")
        EmbeddedMpv.create(preferGpu = false, startupOptions = extra).use { player ->
            val refused = player.load(file!!.absolutePath, "Test", null, listOf("--ao=null", "--hwdec=no") + extra, emptyMap())
            // The picture still goes to Fetch's window, and the option that would move it is named.
            assertEquals(setOf("--no-such-option=1", "--vo=null", "--volume=bad"), refused.toSet())
            withTimeout(15_000) { while (player.frame() == null) { kotlinx.coroutines.delay(50); flushUi() } }
            assertEquals("no", player.property("aid"))
        }
    }

    @Test
    fun `a player opens at the volume and mute it is given (#760)`() = runBlocking {
        assumeTrue("libmpv not installed", LibMpv.available)
        EmbeddedMpv.create(preferGpu = false).use { player ->
            player.restoreVolume(35.0, muted = true)
            assertEquals(35.0, player.volume, 0.0)
            assertTrue(player.muted)
            assertEquals(35.0, player.property("volume")!!.toDouble(), 0.01)
            assertEquals("yes", player.property("mute"))
        }
    }

    /** A clip that's red on top and blue below, to check colours and that nothing is upside down. */
    private fun splitClip(): File? {
        val file = Files.createTempDirectory("mpv-embedded").resolve("split.mp4").toFile()
        val ok = runCatching {
            ProcessBuilder(
                "ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi",
                "-i", "color=c=blue:s=320x180:d=4,drawbox=x=0:y=0:w=320:h=90:color=red:t=fill",
                "-pix_fmt", "yuv420p", file.absolutePath
            ).start().waitFor() == 0
        }.getOrDefault(false)
        return file.takeIf { ok && it.length() > 0 }
    }

    private fun checkSplitFrame(preferGpu: Boolean) = runBlocking {
        assumeTrue("libmpv not installed", LibMpv.available)
        val file = splitClip()
        assumeTrue("ffmpeg not installed", file != null)
        (if (preferGpu) gpuPlayer() else EmbeddedMpv.create(preferGpu = false)).use { player ->
            if (preferGpu) assumeTrue("no OpenGL here", player.usingGpu)
            player.setViewSize(640, 360)
            player.load(file!!.absolutePath, "Split", start = null, options = if (preferGpu) gpuOptions else listOf("--ao=null", "--hwdec=no"), headers = emptyMap())
            // mpv may show a black frame before the first decoded one.
            withTimeout(15_000) {
                while (player.frame()?.let { (it.getColor(it.width / 2, it.height / 4) and 0xFFFFFF) > 0x202020 } != true) {
                    kotlinx.coroutines.delay(100)
                    flushUi()
                }
            }
            val frame = player.frame()!!
            if (preferGpu) assertEquals("the GPU scales up to the window", 640, frame.width)
            val top = frame.getColor(frame.width / 2, frame.height / 4)
            val bottom = frame.getColor(frame.width / 2, frame.height * 3 / 4)
            fun red(c: Int) = (c shr 16) and 0xFF
            fun blue(c: Int) = c and 0xFF
            assertTrue("top is red: ${Integer.toHexString(top)}", red(top) > 200 && blue(top) < 60)
            assertTrue("bottom is blue: ${Integer.toHexString(bottom)}", blue(bottom) > 200 && red(bottom) < 60)
        }
    }

    @Test
    fun `the GPU renderer draws the picture the right way up and in the right colours`() = checkSplitFrame(preferGpu = true)

    @Test
    fun `the software renderer does too`() = checkSplitFrame(preferGpu = false)

    @Test
    fun `a GPU player opened while another closes still draws`() = runBlocking {
        assumeTrue("libmpv not installed", LibMpv.available)
        val file = splitClip()
        assumeTrue("ffmpeg not installed", file != null)
        // Up Next: the next episode's player starts before the last one has finished closing.
        val first = gpuPlayer()
        assumeTrue("no OpenGL here", first.usingGpu.also { if (!it) first.close() })
        first.load(file!!.absolutePath, "First", start = null, options = gpuOptions, headers = emptyMap())
        gpuPlayer().use { second ->
            first.close()
            second.setViewSize(320, 180)
            second.load(file.absolutePath, "Second", start = null, options = gpuOptions, headers = emptyMap())
            withTimeout(15_000) {
                while (second.frame()?.let { (it.getColor(it.width / 2, it.height / 4) shr 16 and 0xFF) > 200 } != true) {
                    kotlinx.coroutines.delay(100)
                    flushUi()
                }
            }
        }
    }

    @Test
    fun `seeking while paused on the GPU shows the new picture`() = runBlocking {
        assumeTrue("libmpv not installed", LibMpv.available)
        val file = clip(8)
        assumeTrue("ffmpeg not installed", file != null)
        gpuPlayer().use { player ->
            assumeTrue("no OpenGL here", player.usingGpu)
            player.setViewSize(320, 180)
            player.load(file!!.absolutePath, "Clip", start = null, options = gpuOptions, headers = emptyMap())
            withTimeout(15_000) {
                while (player.position < 1.0) {
                    kotlinx.coroutines.delay(100)
                    flushUi()
                }
            }
            player.togglePause()
            withTimeout(5_000) { while (!player.paused) { kotlinx.coroutines.delay(50); flushUi() } }
            kotlinx.coroutines.delay(500)
            flushUi()
            fun signature(): Long { val f = player.frame()!!; var h = 0L; for (x in 0 until f.width step 7) for (y in 0 until f.height step 7) h = h * 31 + f.getColor(x, y); return h }
            val before = signature()
            val version = player.frameVersion
            player.seekTo(6.0)
            withTimeout(10_000) {
                while (player.frameVersion == version || signature() == before) {
                    kotlinx.coroutines.delay(100)
                    flushUi()
                }
            }
            assertTrue("still paused", player.paused)
        }
    }

    @Test
    fun `CPU-only OpenGL drivers are recognised, so the app draws in software there`() {
        assertTrue(GlRenderer.isSoftware("llvmpipe (LLVM 20.1.2, 256 bits)"))
        assertTrue(GlRenderer.isSoftware("softpipe"))
        assertTrue(GlRenderer.isSoftware("Google SwiftShader"))
        assertTrue(!GlRenderer.isSoftware("AMD Radeon RX 6600 (radeonsi, navi23, LLVM 17.0.6, DRM 3.54)"))
        assertTrue(!GlRenderer.isSoftware("NVIDIA GeForce RTX 3060/PCIe/SSE2"))
        assertTrue(!GlRenderer.isSoftware("Mesa Intel(R) UHD Graphics 620 (KBL GT2)"))
    }

    @Test
    fun `the app falls back to software drawing on a CPU-only OpenGL driver`() {
        assumeTrue("libmpv not installed", LibMpv.available)
        EmbeddedMpv.create(preferGpu = true).use { player ->
            val probe = GlRenderer.create(allowSoftware = true)
            val software = probe?.let { GlRenderer.isSoftware(it.rendererName).also { _ -> it.close() } }
            assumeTrue("no software OpenGL here", software == true)
            assertTrue("drawing in software", !player.usingGpu)
        }
    }
}
