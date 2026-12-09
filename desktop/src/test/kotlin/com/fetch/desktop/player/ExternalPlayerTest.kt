package com.fetch.desktop.player

import com.fetch.tv.domain.model.ProxyHeaders
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.StreamBehaviorHints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalPlayerTest {

    private fun stream(
        url: String? = null,
        ytId: String? = null,
        infoHash: String? = null,
        headers: Map<String, String>? = null
    ) = Stream(
        name = "Addon",
        title = "Movie.2024.2160p.WEB-DL",
        description = null,
        url = url,
        ytId = ytId,
        infoHash = infoHash,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = headers?.let {
            StreamBehaviorHints(
                notWebReady = null,
                bingeGroup = null,
                countryWhitelist = null,
                proxyHeaders = ProxyHeaders(request = it, response = null)
            )
        },
        addonName = "Addon",
        addonLogo = null
    )

    @Test
    fun `mpv gets the title, one option per header, and the url after --`() {
        val command = ExternalPlayer.command(
            stream(url = "https://cdn.example/a.mkv", headers = mapOf("Referer" to "https://x.example", "Cookie" to "a=1, b=2")),
            title = "Movie",
            mpv = ExternalPlayer.Mpv.at("/usr/bin/mpv")
        )
        assertEquals(
            listOf(
                "/usr/bin/mpv",
                "--force-window=immediate",
                "--force-media-title=Movie",
                "--http-header-fields-append=Referer: https://x.example",
                "--http-header-fields-append=Cookie: a=1, b=2",
                "--",
                "https://cdn.example/a.mkv"
            ),
            command
        )
    }

    @Test
    fun `without mpv a stream link isn't handed to the browser`() {
        assertNull(ExternalPlayer.command(stream(url = "https://cdn.example/a.mkv"), title = "Movie", mpv = null))
    }

    @Test
    fun `without mpv a youtube page opens in the browser`() {
        val command = ExternalPlayer.command(stream(ytId = "abc123"), title = "Trailer", mpv = null)
        assertEquals(listOf("xdg-open", "https://www.youtube.com/watch?v=abc123"), command)
    }

    @Test
    fun `without mpv playing a link fails with the link to copy`() {
        val result = ExternalPlayer.playUrl("https://cdn.example/a.mkv", "Movie", mpv = null)
        assertTrue(result is ExternalPlayer.Result.Failed)
        result as ExternalPlayer.Result.Failed
        assertTrue(result.missingMpv)
        assertEquals("https://cdn.example/a.mkv", result.link)
    }

    @Test
    fun `youtube pages are recognised by host`() {
        assertTrue(ExternalPlayer.isYouTubePage("https://www.youtube.com/watch?v=x"))
        assertTrue(ExternalPlayer.isYouTubePage("https://youtu.be/x"))
        assertFalse(ExternalPlayer.isYouTubePage("https://cdn.example/youtube.com/a.mkv"))
        assertFalse(ExternalPlayer.isYouTubePage("https://notyoutube.com/watch"))
    }

    @Test
    fun `flatpak mpv runs through flatpak with the socket's folder opened to it`() {
        val socket = java.io.File("/run/user/1000/fetch-mpv/fetch-mpv-1.sock")
        val command = ExternalPlayer.command(
            stream(url = "https://cdn.example/a.mkv"),
            title = "Movie",
            mpv = ExternalPlayer.Mpv.flatpak("/usr/bin/flatpak"),
            ipcSocket = socket
        )!!
        val filesystem = ExternalPlayer.flatpakFilesystem(socket.parentFile)
        assertEquals(listOf("/usr/bin/flatpak", "run", "--filesystem=$filesystem", "io.mpv.Mpv", "--force-window=immediate"), command.take(5))
        assertTrue("--input-ipc-server=${socket.absolutePath}" in command)
    }

    @Test
    fun `flatpak mpv is never let into a folder that isn't Fetch's own`() {
        val socket = java.io.File("/run/user/1000/fetch-mpv-1.sock")
        val command = ExternalPlayer.command(
            stream(url = "https://cdn.example/a.mkv"),
            title = "Movie",
            mpv = ExternalPlayer.Mpv.flatpak("/usr/bin/flatpak"),
            ipcSocket = socket
        )!!
        assertFalse(command.any { it.startsWith("--filesystem") })
        assertEquals(listOf("/usr/bin/flatpak", "run", "io.mpv.Mpv"), command.take(3))
    }

    @Test
    fun `flatpak filesystem names the runtime folder as xdg-run`() {
        assertEquals("xdg-run/fetch-mpv", ExternalPlayer.flatpakFilesystem(java.io.File("/run/user/1000/fetch-mpv"), "/run/user/1000"))
        assertEquals("/tmp", ExternalPlayer.flatpakFilesystem(java.io.File("/tmp"), "/run/user/1000"))
        assertEquals("/tmp", ExternalPlayer.flatpakFilesystem(java.io.File("/tmp"), null))
    }

    @Test
    fun `youtube ids play through their watch page`() {
        val command = ExternalPlayer.command(stream(ytId = "abc123"), title = "Trailer", mpv = ExternalPlayer.Mpv.at("mpv"))
        assertEquals("https://www.youtube.com/watch?v=abc123", command?.last())
    }

    @Test
    fun `torrent-only streams are not playable`() {
        val torrent = stream(infoHash = "0123456789abcdef0123456789abcdef01234567")
        assertFalse(ExternalPlayer.canPlay(torrent))
        assertNull(ExternalPlayer.command(torrent, title = "Movie", mpv = ExternalPlayer.Mpv.at("mpv")))
        assertTrue(ExternalPlayer.canPlay(stream(url = "https://cdn.example/a.mkv")))
    }

    @Test
    fun `the link and headers stay off mpv's command line, in files only this user can read`() {
        val dir = java.nio.file.Files.createTempDirectory("fetch-private").toFile()
        val s = stream(url = "https://debrid.example/secret-token/a.mkv", headers = mapOf("Authorization" to "Bearer abc, def", "Referer" to "https://x"))
        val launch = ExternalPlayer.PrivateLaunch.create(s, dir)
        org.junit.Assume.assumeTrue("needs POSIX file permissions", launch != null)
        launch!!
        val command = ExternalPlayer.command(s, title = "Movie", mpv = ExternalPlayer.Mpv.at("mpv"), privateLaunch = launch)!!
        assertFalse(command.any { "secret-token" in it || "Bearer" in it || "Referer" in it })
        assertTrue("--include=${launch.config!!.absolutePath}" in command)
        assertEquals("--playlist=${launch.playlist.absolutePath}", command.last())
        assertEquals("#EXTM3U\nhttps://debrid.example/secret-token/a.mkv\n", launch.playlist.readText())
        // Each header length-prefixed, so its commas and quotes stay part of the value.
        assertEquals(
            "http-header-fields-append=%30%Authorization: Bearer abc, def\nhttp-header-fields-append=%18%Referer: https://x\n",
            launch.config!!.readText()
        )
        listOf(launch.config!!, launch.playlist).forEach { file ->
            assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(file.toPath())))
        }
        launch.delete()
        assertFalse(launch.playlist.exists())
        assertFalse(launch.config!!.exists())
    }

    @Test
    fun `without headers there's no config, and a line break falls back to the command line`() {
        val dir = java.nio.file.Files.createTempDirectory("fetch-private").toFile()
        val plain = ExternalPlayer.PrivateLaunch.create(stream(url = "https://cdn.example/a.mkv"), dir)
        org.junit.Assume.assumeTrue("needs POSIX file permissions", plain != null)
        assertNull(plain!!.config)
        plain.delete()
        assertNull(ExternalPlayer.PrivateLaunch.create(stream(url = "https://cdn.example/a.mkv", headers = mapOf("X" to "a\nb")), dir))
        assertNull(ExternalPlayer.PrivateLaunch.create(stream(infoHash = "abc"), dir))
    }

    @Test
    fun `YouTube pages need yt-dlp, direct links don't`() {
        assertTrue(YtDlp.needs("https://www.youtube.com/watch?v=abc"))
        assertTrue(YtDlp.needs("https://youtu.be/abc"))
        assertTrue(YtDlp.needs("https://m.youtube.com/watch?v=abc"))
        assertFalse(YtDlp.needs("https://notyoutube.com/watch?v=abc"))
        assertFalse(YtDlp.needs("https://cdn.example/a.mkv"))
        assertFalse(YtDlp.needs(null))
        assertEquals(YtDlp.MISSING_MESSAGE, YtDlp.missingFor("https://youtu.be/abc") { false })
        assertNull(YtDlp.missingFor("https://youtu.be/abc") { true })
        assertNull(YtDlp.find(path = ""))
    }
}
