package com.fetch.desktop.player

import com.fetch.desktop.AddonSubtitle
import com.fetch.desktop.PlayerSession
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.desktop.player.embedded.EmbeddedMpv
import com.fetch.desktop.player.embedded.LibMpv
import com.fetch.desktop.player.embedded.MpvTrack
import com.fetch.tv.core.player.RememberedTracks
import com.fetch.tv.data.mediaserver.client.ServerSubtitle
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.swing.SwingUtilities

class TrackMemoryTest {
    @get:Rule val folder = TemporaryFolder()

    private fun audio(id: String, lang: String?, title: String? = null, codec: String = "aac", channels: String = "stereo") =
        MpvTrack(id, "audio", title, lang, codec, external = false, selected = false, channels = channels)

    private fun sub(id: String, lang: String?, title: String? = null, forced: Boolean = false, url: String? = null) =
        MpvTrack(id, "sub", title, lang, "subrip", external = url != null, selected = false, forced = forced, externalFilename = url)

    // --- Finding a pick again ---

    @Test
    fun `audio is found again by language, then name, then kind, channels and codec`() {
        val japanese = RememberedTracks().withAudio(audio("2", "jpn", codec = "eac3", channels = "5.1(side)"))
        assertEquals("3", japanese.audioIn(listOf(audio("1", "eng"), audio("2", "ja"), audio("3", "ja", codec = "ac3", channels = "5.1")))?.id)
        val commentary = audio("1", "ja", title = "Director's commentary", codec = "eac3", channels = "5.1")
        assertEquals("commentary isn't what was picked", "2", japanese.audioIn(listOf(commentary, audio("2", "ja")))?.id)
        assertNull("no Japanese here: the preferred languages decide", japanese.audioIn(listOf(audio("1", "eng"))))
        val latin = RememberedTracks().withAudio(audio("1", "spa", title = "Latin American"))
        assertEquals("2", latin.audioIn(listOf(audio("1", "spa", title = "European"), audio("2", "spa", title = "Latin American", codec = "ac3")))?.id)
    }

    @Test
    fun `the file's subtitles keep forced and full apart, and leave addon ones out`() {
        val full = RememberedTracks().withSubtitle(sub("2", "eng"), url = null, language = null)
        val tracks = listOf(sub("1", "eng", forced = true), sub("2", "eng", url = "https://a.test/1.srt"), sub("3", "eng"))
        assertEquals("3", full.subtitleIn(tracks)?.id)
        assertNull(full.subtitleIn(tracks.take(2)))
    }

    @Test
    fun `an addon's subtitle is the same link, else the first in its language`() {
        val picked = RememberedTracks().withSubtitle(sub("4", null, url = "https://a.test/e1.srt"), "https://a.test/e1.srt", "spa")
        val next = listOf(AddonSubtitle("eng", "https://a.test/e2.en.srt", "A"), AddonSubtitle("es", "https://a.test/e2.srt", "A"))
        assertEquals("https://a.test/e2.srt", picked.addonSubtitleIn(next)?.url)
        val same = next + AddonSubtitle("spa", "https://a.test/e1.srt", "A")
        assertEquals("https://a.test/e1.srt", picked.addonSubtitleIn(same)?.url)
        assertNull(picked.addonSubtitleIn(next.take(1)))
    }

    @Test
    fun `a media server's subtitle is found by what the server says of it`() {
        val server = listOf(ServerSubtitle("http://s.test/2?token=x", "eng", null, forced = true, default = false), ServerSubtitle("http://s.test/3?token=x", "eng", null, forced = false, default = false))
        val tracks = listOf(sub("1", "fre"), sub("2", null, url = server[0].url), sub("3", null, url = server[1].url))
        val picked = RememberedTracks().withSubtitle(RememberedTracks.SUBTITLE_FILE, language = "en")
        assertEquals("3", picked.subtitleIn(tracks, server)?.id)
        assertNull("an address alone says nothing", picked.subtitleIn(tracks))
    }

    // --- Through mpv ---

    /** An episode with audio and subtitles in these languages, in this order. */
    private fun episode(name: String, audio: List<String>, subtitles: List<String>): File? {
        // Not beside the clip under its name, or mpv would load it as well.
        val srt = folder.newFile("lines-for-$name.srt").apply { writeText("1\n00:00:00,000 --> 00:00:03,000\nHello\n") }
        val file = File(folder.root, "$name.mkv")
        val command = mutableListOf(
            "ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc=duration=60:size=160x90:rate=10",
            "-f", "lavfi", "-i", "sine=duration=60", "-i", srt.absolutePath, "-map", "0:v"
        )
        audio.forEachIndexed { i, lang -> command += listOf("-map", "1:a", "-metadata:s:a:$i", "language=$lang") }
        subtitles.forEachIndexed { i, lang -> command += listOf("-map", "2:s", "-metadata:s:s:$i", "language=$lang") }
        val ok = runCatching { ProcessBuilder(command + file.absolutePath).start().waitFor() == 0 }.getOrDefault(false)
        return file.takeIf { ok && it.length() > 0 }
    }

    /** An episode of [show]: what's remembered is by show, so which one doesn't matter. */
    private fun target(show: String) = PlaybackTarget(show, "series", show, poster = null, backdrop = null, logo = null, video = null)

    @Test
    fun `picks in one episode are on in the next, per show, and after a restart`() = runBlocking {
        assumeTrue("libmpv not installed", LibMpv.available)
        val first = episode("e1", audio = listOf("eng", "jpn"), subtitles = listOf("ita", "fre"))
        val second = episode("e2", audio = listOf("jpn", "eng"), subtitles = listOf("spa", "fre", "ita"))
        assumeTrue("ffmpeg not installed", first != null && second != null)
        EmbeddedMpv.create(preferGpu = false).use { mpv ->
            val session = PlayerSession(mpv)
            fun flush() = SwingUtilities.invokeAndWait {}
            fun on(type: String) = mpv.tracks.firstOrNull { it.type == type && it.selected }?.lang
            suspend fun expect(audio: String, subtitle: String?) {
                withTimeoutOrNull(5_000) { while (on("audio") != audio || on("sub") != subtitle) { delay(20); flush() } }
                assertEquals(audio to subtitle, on("audio") to on("sub"))
            }
            suspend fun play(
                memory: TrackMemory, file: File, target: PlaybackTarget, addons: List<AddonSubtitle> = emptyList(),
                server: List<ServerSubtitle> = emptyList(), asItOpens: () -> Unit = {}, whileAsking: () -> Unit = {}
            ) {
                session.target = target
                session.addonSubtitles = null
                session.serverSubtitles = server
                mpv.load(file.absolutePath, "Test", null, listOf("--ao=null", "--hwdec=no", "--alang=eng", "--slang=ita") + server.map { "--sub-file=${it.url}" }, emptyMap(), freshTracks = true)
                val flusher = Thread { runCatching { while (!Thread.interrupted()) { Thread.sleep(10); flush() } } }.apply { isDaemon = true; start() }
                var opened = false
                memory.restore(session, target.contentId, current = { if (mpv.fileOpened && !opened) { opened = true; asItOpens() }; true }) { whileAsking(); session.addonSubtitles = addons }
                withTimeout(10_000) { while (!mpv.fileOpened) delay(20) }
                flusher.interrupt()
                flusher.join()
            }
            val file = trackMemoryFile(folder.root)
            var trailer = false
            val memory = TrackMemory(file, trailerPlaying = { trailer })
            play(memory, first!!, target("show"))
            expect("eng", "ita")
            memory.pickAudio(session, mpv.tracks.first { it.type == "audio" && it.lang == "jpn" })
            memory.pickSubtitle(session, mpv.tracks.first { it.type == "sub" && it.lang == "fre" })
            expect("jpn", "fre")

            play(TrackMemory(file), second!!, target("show"))
            expect("jpn", "fre")
            play(memory, second, target("another"))
            expect("eng", "ita")

            // Off stays off, for that show only.
            memory.subtitlesOff(session)
            expect("eng", null)
            play(memory, first, target("another"))
            expect("eng", null)
            play(memory, first, target("show"))
            expect("jpn", "fre")

            // An addon's subtitle comes back in its language from the next episode's.
            val german = folder.newFile("e3.de.srt").apply { writeText("1\n00:00:00,000 --> 00:00:03,000\nHallo\n") }
            memory.pickAddonSubtitle(session, AddonSubtitle("ger", german.absolutePath, "A"), added = null, label = "German")
            expect("jpn", "ger")
            val next = folder.newFile("e4.de.srt").apply { writeText("1\n00:00:00,000 --> 00:00:03,000\nTschüss\n") }
            play(memory, second, target("show"), addons = listOf(AddonSubtitle("eng", "/nowhere.srt", "A"), AddonSubtitle("de", next.absolutePath, "A")))
            expect("jpn", "de")
            // None in that language this time: the preferences decide.
            play(memory, second, target("show"))
            expect("jpn", "ita")
            // Audio picked while the addons are asked leaves the subtitle to come.
            play(memory, second, target("show"), addons = listOf(AddonSubtitle("de", next.absolutePath, "A"))) {
                memory.pickAudio(session, mpv.tracks.first { it.type == "audio" && it.lang == "eng" })
            }
            expect("eng", "de")

            // Picked as the file opens, before what's remembered is put on: the pick stands.
            memory.subtitlesOff(session)
            play(memory, second, target("show"), asItOpens = {
                memory.pickAudio(session, mpv.tracks.first { it.type == "audio" && it.lang == "jpn" })
                memory.pickSubtitle(session, mpv.tracks.first { it.type == "sub" && it.lang == "spa" })
            })
            expect("jpn", "spa")

            // A channel's and a trailer's picks aren't the title's.
            val before = memory["show"]
            session.channel = com.fetch.tv.domain.livetv.LiveChannel("addon", "ch1", "tv", "One")
            memory.subtitlesOff(session)
            session.channel = null
            trailer = true
            memory.subtitlesOff(session)
            trailer = false
            assertEquals(before, memory["show"])

            // A media server's own subtitle file, which mpv is given without a language.
            fun fromServer(name: String) = ServerSubtitle(
                folder.newFile(name).apply { writeText("1\n00:00:00,000 --> 00:00:03,000\nHej\n") }.absolutePath, "swe", null, forced = false, default = false
            )
            suspend fun expectFile(url: String) {
                withTimeoutOrNull(5_000) { while (mpv.tracks.none { it.selected && it.externalFilename == url }) { delay(20); flush() } }
                assertEquals(url, mpv.tracks.firstOrNull { it.type == "sub" && it.selected }?.externalFilename)
            }
            val one = fromServer("s1.srt")
            play(memory, first, target("served"), server = listOf(one))
            withTimeout(5_000) { while (mpv.tracks.none { it.externalFilename == one.url }) { delay(20); flush() } }
            memory.pickSubtitle(session, mpv.tracks.first { it.externalFilename == one.url })
            expectFile(one.url)
            assertNull("the address can carry the server's sign-in", memory["served"]?.subtitleUrl)
            val two = fromServer("s2.srt")
            play(memory, second, target("served"), server = listOf(two))
            expectFile(two.url)
        }
    }
}
