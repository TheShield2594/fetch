package com.fetch.tv.core.livetv

import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.domain.livetv.LiveTvAddons
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.AddonResource
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.repository.MetaRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Instant

/** Guide data for addon channels (#684): an XMLTV file set for the addon, else the channel's meta. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class AddonGuideSourceTest {
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    private var now = ms("2026-12-02T18:30:00Z")
    private val from = ms("2026-12-02T18:00:00Z")
    private val to = ms("2026-12-02T21:00:00Z")

    private fun addon(withMeta: Boolean = true) = Addon(
        id = "iptv",
        name = "IPTV",
        version = "1.0.0",
        description = null,
        logo = null,
        baseUrl = "https://iptv.example",
        catalogs = emptyList(),
        types = emptyList(),
        rawTypes = listOf("tv"),
        resources = if (withMeta) listOf(AddonResource("meta", listOf("tv"), null)) else listOf(AddonResource("stream", listOf("tv"), null))
    )

    private fun channel(id: String, name: String, tvgId: String? = id.substringAfterLast(':')) =
        LiveTvChannel(sourceKey = "addon:iptv", videoId = id, type = "tv", name = name, tvgId = tvgId)

    private fun video(title: String, released: String?, runtime: Int? = null) =
        Video(id = title, title = title, released = released, thumbnail = null, season = null, episode = null, overview = null, runtime = runtime)

    private val guideXml = """
        <tv>
          <channel id="bbc1.uk"><display-name>BBC One</display-name></channel>
          <programme start="20261202180000 +0000" stop="20261202190000 +0000" channel="bbc1.uk"><title>The News</title></programme>
          <programme start="20261202190000 +0000" stop="20261202200000 +0000" channel="bbc1.uk"><title>EastEnders</title><sub-title>Part 2</sub-title></programme>
          <programme start="20261203180000 +0000" stop="20261203190000 +0000" channel="bbc1.uk"><title>Tomorrow</title></programme>
        </tv>
    """.trimIndent()

    private val downloads = mutableListOf<String>()
    private var failDownload = false
    private var urls = mapOf("https://iptv.example" to "https://epg.example/guide.xml")

    private val metaVideos = listOf(
        video("Morning", "2026-12-02T17:00:00.000Z"),
        video("Film", "2026-12-02T18:00:00.000Z", runtime = 120),
        video("Late show", "2026-12-02T20:00:00.000Z"),
        video("Archive", null)
    )
    private var metaFails = false
    private val metaRepository = mockk<MetaRepository> {
        every { getMeta(any(), any(), any()) } answers {
            if (metaFails) return@answers kotlinx.coroutines.flow.flow { throw IOException("meta down") }
            val meta = mockk<Meta> { every { videos } returns metaVideos }
            flowOf(NetworkResult.Loading, NetworkResult.Success(meta))
        }
    }

    private val source = AddonGuideSource(
        metaRepository = metaRepository,
        xmltvUrls = { urls },
        download = { url ->
            downloads += url
            if (failDownload) throw IOException("down")
            guideXml.byteInputStream()
        },
        clock = { now }
    )

    @Test
    fun `an xmltv guide is matched by tvg-id or name and read once`() = runTest {
        val channels = listOf(channel("iptv:bbc1.uk", "Something"), channel("iptv:77", "BBC One"), channel("iptv:9", "Unknown"))
        val programs = source.programs(addon(withMeta = false), channels, from, to)

        assertEquals(listOf("The News", "EastEnders: Part 2"), programs.filter { it.channelKey == channels[0].key }.map { it.title })
        assertEquals(2, programs.count { it.channelKey == channels[1].key })
        assertTrue(programs.none { it.channelKey == channels[2].key })
        // Tomorrow's programme is outside the window asked for.
        assertTrue(programs.none { it.title == "Tomorrow" })

        // Moving the window or asking for other rows uses the cached file.
        source.programs(addon(withMeta = false), channels.take(1), to, to + 3 * 3_600_000L)
        assertEquals(1, downloads.size)
        verify(exactly = 0) { metaRepository.getMeta(any(), any(), any()) }
    }

    @Test
    fun `the guide is read again after it expires or is cleared`() = runTest {
        val channels = listOf(channel("iptv:bbc1.uk", "BBC One"))
        source.programs(addon(), channels, from, to)
        source.clearGuides()
        source.programs(addon(), channels, from, to)
        assertEquals(2, downloads.size)
        now += 7 * 3_600_000L
        source.programs(addon(), channels, now, now + 3_600_000L)
        assertEquals(3, downloads.size)
    }

    @Test
    fun `a guide that can't be read falls back to the meta and isn't retried on every scroll`() = runTest {
        failDownload = true
        val channels = listOf(channel("iptv:bbc1.uk", "BBC One"))
        val programs = source.programs(addon(), channels, from, to)
        assertEquals(listOf("Film", "Late show"), programs.map { it.title })
        source.programs(addon(), channels, from, to)
        assertEquals(1, downloads.size)
        now += 6 * 60_000L
        source.programs(addon(), channels, from, to)
        assertEquals(2, downloads.size)
    }

    @Test
    fun `a failed guide download waits out its retry time even when scrolling far ahead`() = runTest {
        failDownload = true
        val channels = listOf(channel("iptv:bbc1.uk", "BBC One"))
        source.programs(addon(), channels, from, to)
        // Past the 26 hours a read would have covered: still the remembered failure, not a refetch.
        val farAhead = now + 30 * 60 * 60 * 1000L
        source.programs(addon(), channels, farAhead, farAhead + 3 * 60 * 60 * 1000L)
        assertEquals(1, downloads.size)
    }

    @Test
    fun `a failed meta request isn't cached as an empty guide`() = runTest {
        urls = emptyMap()
        metaFails = true
        val channels = listOf(channel("iptv:1", "One"))
        assertTrue(source.programs(addon(), channels, from, to).isEmpty())

        metaFails = false
        val programs = source.programs(addon(), channels, from, to)
        assertEquals(listOf("Film", "Late show"), programs.map { it.title })
        verify(exactly = 2) { metaRepository.getMeta("https://iptv.example", "tv", "iptv:1") }
    }

    @Test
    fun `without a guide, programmes come from the channel's meta and are cached`() = runTest {
        urls = emptyMap()
        val channels = listOf(channel("iptv:1", "One"))
        val programs = source.programs(addon(), channels, from, to)
        assertEquals(listOf("Film", "Late show"), programs.map { it.title })
        source.programs(addon(), channels, from, to)
        verify(exactly = 1) { metaRepository.getMeta("https://iptv.example", "tv", "iptv:1") }
        assertTrue(downloads.isEmpty())
    }

    @Test
    fun `an addon that serves no meta has no guide without xmltv`() = runTest {
        urls = emptyMap()
        assertTrue(source.programs(addon(withMeta = false), listOf(channel("iptv:1", "One")), from, to).isEmpty())
        verify(exactly = 0) { metaRepository.getMeta(any(), any(), any()) }
    }

    @Test
    fun `programmes from videos run for their runtime, else until the next`() {
        val programs = LiveTvAddons.programmesFromVideos("k", metaVideos.reversed())
        assertEquals(listOf("Morning", "Film", "Late show"), programs.map { it.title })
        assertEquals(ms("2026-12-02T18:00:00Z"), programs[0].endMs)
        assertEquals(ms("2026-12-02T20:00:00Z"), programs[1].endMs)
        // The last runs half an hour when nothing says how long.
        assertEquals(ms("2026-12-02T20:30:00Z"), programs[2].endMs)
        assertTrue(LiveTvAddons.programmesFromVideos("k", listOf(video("x", "not a date"))).isEmpty())
    }

    @Test
    fun `meta support follows the addon's resources`() {
        assertTrue(LiveTvAddons.servesMeta(addon(), "tv"))
        assertTrue(LiveTvAddons.servesMeta(addon().copy(resources = listOf(AddonResource("meta", emptyList(), null))), "TV"))
        assertFalse(LiveTvAddons.servesMeta(addon(withMeta = false), "tv"))
        assertFalse(LiveTvAddons.servesMeta(addon(), "movie"))
    }

    @Test
    fun `programmes to watch again come from up to a day back, others only from the window`() = runTest {
        val again = """
            <tv><channel id="bbc1.uk"><display-name>BBC One</display-name></channel>
              <programme start="20261202080000 +0000" stop="20261202090000 +0000" channel="bbc1.uk" catchup-id="https://iptv/breakfast.m3u8"><title>Breakfast</title></programme>
              <programme start="20261202090000 +0000" stop="20261202100000 +0000" channel="bbc1.uk"><title>Gone</title></programme>
              <programme start="20261130080000 +0000" stop="20261130090000 +0000" channel="bbc1.uk" catchup-id="https://iptv/old.m3u8"><title>Too old</title></programme>
              <programme start="20261202180000 +0000" stop="20261202190000 +0000" channel="bbc1.uk"><title>The News</title></programme>
            </tv>
        """.trimIndent()
        val source = AddonGuideSource(metaRepository, xmltvUrls = { urls }, download = { again.byteInputStream() }, clock = { now })
        val programs = source.programs(addon(withMeta = false), listOf(channel("iptv:bbc1.uk", "BBC One")), from, to)
        assertEquals(listOf("Breakfast" to "https://iptv/breakfast.m3u8", "The News" to null), programs.map { it.title to it.catchUpUrl })
    }
}
