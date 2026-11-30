package com.fetch.desktop.player.mpris

import org.junit.Assume.assumeTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * The service on a real session bus, as the desktop sees it through `gdbus` (#762). Skipped
 * without one; `dbus-run-session -- ./gradlew :desktop:test --tests '*MprisBusTest*'` runs it.
 */
class MprisBusTest {
    @Volatile private var position = 0.0

    private fun gdbus(vararg args: String): String {
        val process = ProcessBuilder(listOf("gdbus", "call", "--session") + args).redirectErrorStream(true).start()
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            // Reading would wait for an end of output that never comes.
            process.destroyForcibly()
            process.inputStream.close()
            throw AssertionError("gdbus ${args.joinToString(" ")} timed out")
        }
        return process.inputStream.bufferedReader().readText().trim()
    }

    private fun mpris(method: String, vararg args: String) =
        gdbus("--dest", MprisModel.BUS_NAME, "--object-path", MprisModel.OBJECT_PATH, "--method", method, *args)

    private fun nameOwned(): Boolean = gdbus(
        "--dest", "org.freedesktop.DBus", "--object-path", "/org/freedesktop/DBus",
        "--method", "org.freedesktop.DBus.NameHasOwner", MprisModel.BUS_NAME
    ).contains("true")

    private fun waitFor(what: String, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!condition()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for $what")
            Thread.sleep(50)
        }
    }

    @Test
    fun `exports the player on the session bus, takes its calls and goes when playback ends`() {
        assumeTrue(!System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank())
        assumeTrue(System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, "gdbus").canExecute() })

        val calls = Collections.synchronizedList(mutableListOf<String>())
        position = 42.0
        val handle = Mpris.open(object : MprisControls {
            override fun positionSec() = position
            override fun playPause() { calls += "playPause" }
            override fun play() { calls += "play" }
            override fun pause() { calls += "pause" }
            override fun stop() { calls += "stop" }
            override fun seekBy(seconds: Double) { calls += "seekBy $seconds" }
            override fun seekTo(seconds: Double) { calls += "seekTo $seconds" }
            override fun next() { calls += "next" }
            override fun setVolume(value: Double) { calls += "volume $value" }
        })
        val now = NowPlaying(
            trackKey = "tt0903747:1:2#1", title = "S1 E2 · Cat's in the Bag", artist = "Breaking Bad", album = "Breaking Bad",
            artUrl = "https://example.com/poster.jpg", durationSec = 2880.0, canGoNext = true
        )
        handle.update(now)
        try {
            waitFor("the bus name") { nameOwned() }

            val all = mpris("org.freedesktop.DBus.Properties.GetAll", MprisModel.PLAYER_INTERFACE)
            assertTrue(all, "'PlaybackStatus': <'Playing'>" in all)
            // gdbus prints the middle dot as "?" outside a UTF-8 locale.
            assertTrue(all, Regex("""'xesam:title': <"S1 E2 . Cat's in the Bag">""").containsMatchIn(all))
            assertTrue(all, "'mpris:length': <int64 2880000000>" in all)
            assertTrue(all, "'mpris:trackid': <objectpath '${MprisModel.trackId(now.trackKey)}'>" in all)
            assertTrue(all, "'xesam:artist': <['Breaking Bad']>" in all)
            assertTrue(all, "'mpris:artUrl': <'https://example.com/poster.jpg'>" in all)
            assertTrue(all, "'Position': <int64 42000000>" in all)
            assertTrue(all, "'CanGoNext': <true>" in all)
            assertTrue(all, "'CanSeek': <true>" in all)

            val identity = mpris("org.freedesktop.DBus.Properties.Get", MprisModel.ROOT_INTERFACE, "Identity")
            assertEquals("(<'Fetch'>,)", identity)
            val desktopEntry = mpris("org.freedesktop.DBus.Properties.Get", MprisModel.ROOT_INTERFACE, "DesktopEntry")
            assertEquals("(<'fetch'>,)", desktopEntry)

            val introspection = mpris("org.freedesktop.DBus.Introspectable.Introspect")
            assertTrue(introspection, "org.mpris.MediaPlayer2.Player" in introspection)
            assertTrue(introspection, "PlayPause" in introspection)

            mpris("${MprisModel.PLAYER_INTERFACE}.PlayPause")
            mpris("${MprisModel.PLAYER_INTERFACE}.Seek", "5000000")
            mpris("${MprisModel.PLAYER_INTERFACE}.SetPosition", MprisModel.trackId(now.trackKey), "10000000")
            // Another track's id is ignored, as the spec says.
            mpris("${MprisModel.PLAYER_INTERFACE}.SetPosition", "/com/fetch/track/other", "20000000")
            mpris("${MprisModel.PLAYER_INTERFACE}.Next")
            mpris("org.freedesktop.DBus.Properties.Set", MprisModel.PLAYER_INTERFACE, "Volume", "<0.5>")
            waitFor("the calls") { calls.size >= 5 }
            assertEquals(listOf("playPause", "seekBy 5.0", "seekTo 10.0", "next", "volume 0.5"), calls.toList())

            // The signals, as the desktop hears them.
            val monitor = ProcessBuilder("gdbus", "monitor", "--session", "--dest", MprisModel.BUS_NAME).redirectErrorStream(true).start()
            val heard = StringBuffer()
            val reader = Thread { runCatching { monitor.inputStream.bufferedReader().forEachLine { heard.append(it).append('\n') } } }.apply { isDaemon = true; start() }
            try {
                // A tick (once a second) reads the position before it jumps.
                Thread.sleep(1_500)
                // A jump in the position while playing is a seek.
                position = 600.0
                waitFor("Seeked") { "Seeked" in heard }
                assertTrue(heard.toString(), "Seeked (int64 600000000,)" in heard)
                handle.update(now.copy(paused = true))
                waitFor("PropertiesChanged") { "PropertiesChanged" in heard }
                assertTrue(heard.toString(), "'PlaybackStatus': <'Paused'>" in heard)
                assertTrue("only what changed is sent", "xesam:title" !in heard.toString().substringAfter("PropertiesChanged"))
                // A small seek while paused, landing a little after it was asked (as mpv's do):
                // Seeked comes once the player is there, with where it landed.
                heard.setLength(0)
                mpris("${MprisModel.PLAYER_INTERFACE}.SetPosition", MprisModel.trackId(now.trackKey), "601000000")
                Thread { Thread.sleep(1_200); position = 601.0 }.start()
                waitFor("Seeked for the small seek") { "Seeked" in heard }
                assertTrue(heard.toString(), "Seeked (int64 601000000,)" in heard)
                // A fifth of a second, landing late: reported where it landed, not where it was.
                heard.setLength(0)
                mpris("${MprisModel.PLAYER_INTERFACE}.SetPosition", MprisModel.trackId(now.trackKey), "601200000")
                Thread { Thread.sleep(1_200); position = 601.2 }.start()
                waitFor("Seeked for the 0.2 s seek") { "Seeked" in heard }
                assertTrue(heard.toString(), "Seeked (int64 601200000,)" in heard)
            } finally {
                monitor.destroy()
                reader.join(1_000)
            }
            assertTrue("'Paused'" in mpris("org.freedesktop.DBus.Properties.Get", MprisModel.PLAYER_INTERFACE, "PlaybackStatus"))
        } finally {
            handle.close()
        }
        waitFor("the name to go") { !nameOwned() }
    }
}
