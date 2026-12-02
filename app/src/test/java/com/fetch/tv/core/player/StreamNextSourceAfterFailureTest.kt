package com.fetch.tv.core.player

import com.fetch.tv.core.streams.ranking.DeviceDecodeCapabilities
import com.fetch.tv.data.local.StreamAutoPlayMode
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.StreamBehaviorHints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamNextSourceAfterFailureTest {

    private val sd = stream("AddonA", "https://a/sd.mkv", "480p")
    private val uhd = stream("AddonB", "https://b/uhd.mkv", "2160p")
    private val hd = stream("AddonB", "https://b/hd.mkv", "1080p")
    private val all = listOf(sd, uhd, hd)

    private fun next(
        mode: StreamAutoPlayMode,
        failed: Set<Stream>,
        streams: List<Stream> = all,
        selectedAddons: Set<String> = emptySet(),
        regex: String = ""
    ): Stream? = StreamAutoPlaySelector.nextAfterFailure(
        streams = streams,
        mode = mode,
        installedAddonNames = setOf("AddonA", "AddonB"),
        selectedAddons = selectedAddons,
        failed = { it in failed },
        regexPattern = regex,
        device = DeviceDecodeCapabilities.Permissive
    )

    @Test
    fun `best match moves to the next best stream`() {
        assertEquals(hd, next(StreamAutoPlayMode.BEST_MATCH, failed = setOf(uhd)))
        assertEquals(sd, next(StreamAutoPlayMode.BEST_MATCH, failed = setOf(uhd, hd)))
    }

    @Test
    fun `other modes follow the addons' order`() {
        assertEquals(uhd, next(StreamAutoPlayMode.FIRST_STREAM, failed = setOf(sd)))
        assertEquals(hd, next(StreamAutoPlayMode.MANUAL, failed = setOf(sd, uhd)))
    }

    @Test
    fun `nothing left once every stream has failed`() {
        assertNull(next(StreamAutoPlayMode.BEST_MATCH, failed = all.toSet()))
    }

    @Test
    fun `skips streams the player can't open`() {
        val web = stream("AddonA", url = null, name = "2160p", externalUrl = "https://example.com/watch")
        assertEquals(hd, next(StreamAutoPlayMode.BEST_MATCH, failed = setOf(uhd), streams = listOf(web) + all))
    }

    @Test
    fun `keeps to the addons allowed for autoplay`() {
        assertEquals(
            hd,
            next(StreamAutoPlayMode.FIRST_STREAM, failed = setOf(uhd), selectedAddons = setOf("AddonB"))
        )
        assertNull(next(StreamAutoPlayMode.FIRST_STREAM, failed = setOf(uhd, hd), selectedAddons = setOf("AddonB")))
    }

    @Test
    fun `regex match keeps to streams its pattern allows`() {
        assertEquals(hd, next(StreamAutoPlayMode.REGEX_MATCH, failed = setOf(uhd), regex = "2160p|1080p"))
        assertNull(next(StreamAutoPlayMode.REGEX_MATCH, failed = setOf(uhd, hd), regex = "2160p|1080p"))
        assertEquals(sd, next(StreamAutoPlayMode.REGEX_MATCH, failed = setOf(uhd), regex = "^(?!.*(1080p)).*$"))
    }

    @Test
    fun `a host that keeps failing is passed over for another host`() {
        // Best match ranks host A's three files first; host A is down.
        val a1 = stream("AddonA", "https://cdn-a.example/1.mkv", "2160p")
        val a2 = stream("AddonA", "https://cdn-a.example/2.mkv", "2160p")
        val a3 = stream("AddonA", "https://cdn-a.example/3.mkv", "1080p")
        val b = stream("AddonB", "https://cdn-b.example/1.mkv", "720p")
        val streams = listOf(a1, a2, a3, b)
        val hosts = SourceHostFailures()
        val tried = mutableSetOf<Stream>()
        val attempts = mutableListOf<Stream>()
        repeat(3) {
            val pick = StreamAutoPlaySelector.nextAfterFailure(
                streams = streams,
                mode = StreamAutoPlayMode.BEST_MATCH,
                installedAddonNames = setOf("AddonA", "AddonB"),
                selectedAddons = emptySet(),
                failed = { it in tried },
                passOver = { hosts.isHostExhausted(it) },
                device = DeviceDecodeCapabilities.Permissive
            )!!
            attempts += pick
            // Each pick fails to start, except host B's.
            if (pick != b) {
                tried += pick
                hosts.record(pick.url, pick.url!!, pick.addonName)
            }
        }
        assertEquals(listOf(a1, a2, b), attempts)
    }

    @Test
    fun `passed-over streams are still tried when nothing else is left`() {
        val a1 = stream("AddonA", "https://cdn-a.example/1.mkv", "2160p")
        val a2 = stream("AddonA", "https://cdn-a.example/2.mkv", "1080p")
        val a3 = stream("AddonA", "https://cdn-a.example/3.mkv", "720p")
        assertEquals(
            a3,
            StreamAutoPlaySelector.nextAfterFailure(
                streams = listOf(a1, a2, a3),
                mode = StreamAutoPlayMode.BEST_MATCH,
                installedAddonNames = setOf("AddonA"),
                selectedAddons = emptySet(),
                failed = { it == a1 || it == a2 },
                passOver = { true },
                device = DeviceDecodeCapabilities.Permissive
            )
        )
    }

    private fun stream(addonName: String, url: String?, name: String, externalUrl: String? = null): Stream = Stream(
        name = name,
        title = null,
        description = null,
        url = url,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = externalUrl,
        behaviorHints = StreamBehaviorHints(
            notWebReady = null,
            bingeGroup = null,
            countryWhitelist = null,
            proxyHeaders = null
        ),
        addonName = addonName,
        addonLogo = null
    )
}
