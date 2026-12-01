package com.fetch.tv.ui.screens.player

import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.StreamAutoPlayMode
import com.fetch.tv.domain.model.AddonStreams
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.StreamBehaviorHints
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The next episode's pick, shared by [playNextEpisode] and the pre-resolve during the last
 * minutes (#944), so both pick the same source from the same answers.
 */
class NextEpisodeStreamSelectionTest {

    private val group = "torrentio|1080p|WEB"
    private val nextFilename = "Show.S01E02.1080p.WEB.mkv"

    private fun inputs(settings: PlayerSettings = PlayerSettings(streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM)) =
        NextEpisodeSelectionInputs.from(
            settings = settings,
            installedAddonOrder = listOf("Torrentio", "Comet"),
            preferredServerNames = emptySet(),
            bingeGroup = group,
            nextFilename = nextFilename,
            infoHash = null,
        )!!

    @Test
    fun `manual mode without next-episode autoplay opens the picker`() {
        val manual = PlayerSettings(
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL,
            streamAutoPlayNextEpisodeEnabled = false,
            streamAutoPlayPreferBingeGroupForNextEpisode = false,
        )
        assertTrue(NextEpisodeSelectionInputs.showsPicker(manual))
        assertNull(
            NextEpisodeSelectionInputs.from(manual, listOf("Torrentio"), emptySet(), group, nextFilename, null)
        )
    }

    @Test
    fun `manual mode with next-episode autoplay picks the first stream from any addon`() {
        val manual = PlayerSettings(
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL,
            streamAutoPlayNextEpisodeEnabled = true,
            streamAutoPlayNextEpisodeFallbackEnabled = true,
            streamAutoPlayRegex = "2160p",
            streamAutoPlaySelectedAddons = setOf("Comet"),
        )
        assertFalse(NextEpisodeSelectionInputs.showsPicker(manual))
        val inputs = inputs(manual)
        assertEquals(StreamAutoPlayMode.FIRST_STREAM, inputs.mode)
        assertEquals("", inputs.regex)
        assertEquals(emptySet<String>(), inputs.selectedAddons)
        assertFalse(inputs.bingeGroupOnly)
    }

    @Test
    fun `manual mode with only the binge-group preference picks inside the group only`() {
        val manual = PlayerSettings(
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL,
            streamAutoPlayNextEpisodeEnabled = false,
            streamAutoPlayPreferBingeGroupForNextEpisode = true,
        )
        assertTrue(inputs(manual).bingeGroupOnly)
    }

    @Test
    fun `a binge-group match is taken as soon as it arrives`() = runTest {
        val other = stream("Comet", "https://example.com/other.mkv", bingeGroup = "comet|720p")
        val sameGroup = stream("Torrentio", "https://example.com/e2.mkv", bingeGroup = group)
        val results = flow {
            emit(NetworkResult.Success(listOf(addon("Comet", other), addon("Torrentio", sameGroup))))
            // Other addons still searching: the match must not wait for them.
            awaitCancellation()
        }

        val resolution = resolveNextEpisodeStream(results, inputs())

        assertEquals(sameGroup, resolution.stream)
        assertEquals(0L, currentTime)
        assertNull(resolution.lastError)
    }

    @Test
    fun `after the timeout the same release by file name beats the regular pick`() = runTest {
        val first = stream("Comet", "https://example.com/first.mkv", bingeGroup = "comet|720p")
        val sameRelease = stream(
            "Torrentio",
            "https://example.com/e2.mkv",
            bingeGroup = "torrentio|1080p|OTHER",
            filename = nextFilename
        )
        val results = flow {
            emit(NetworkResult.Success(listOf(addon("Comet", first), addon("Torrentio", sameRelease))))
            awaitCancellation()
        }

        val resolution = resolveNextEpisodeStream(
            results,
            inputs(PlayerSettings(streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM, streamAutoPlayTimeoutSeconds = 5))
        )

        assertEquals(sameRelease, resolution.stream)
        assertEquals(5_000L, currentTime)
    }

    @Test
    fun `once every addon answered the regular pick is taken without waiting out the timeout`() = runTest {
        val first = stream("Torrentio", "https://example.com/first.mkv", bingeGroup = "torrentio|720p")
        val second = stream("Comet", "https://example.com/second.mkv")
        val results = flow {
            emit(NetworkResult.Success(listOf(addon("Comet", second))))
            delay(1_000L)
            emit(NetworkResult.Success(listOf(addon("Comet", second), addon("Torrentio", first))))
        }

        val resolution = resolveNextEpisodeStream(
            results,
            inputs(PlayerSettings(streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM, streamAutoPlayTimeoutSeconds = 30))
        )

        // First stream in installed addon order, Torrentio before Comet.
        assertEquals(first, resolution.stream)
        assertEquals(1_000L, currentTime)
    }

    @Test
    fun `no answer at all yields nothing and the last error`() = runTest {
        val results = flow<NetworkResult<List<AddonStreams>>> {
            emit(NetworkResult.Error("offline"))
        }

        val resolution = resolveNextEpisodeStream(results, inputs())

        assertNull(resolution.stream)
        assertEquals(NetworkResult.Error("offline"), resolution.lastError)
    }

    @Test
    fun `an unlimited timeout still stops at the hard ceiling`() = runTest {
        val results = flow<NetworkResult<List<AddonStreams>>> { awaitCancellation() }

        val resolution = resolveNextEpisodeStream(
            results,
            inputs(
                PlayerSettings(
                    streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM,
                    streamAutoPlayTimeoutSeconds = PlayerSettings.STREAM_AUTOPLAY_TIMEOUT_UNLIMITED
                )
            ),
            hardTimeoutMs = 2_000L
        )

        assertNull(resolution.stream)
        assertEquals(2_000L, currentTime)
    }

    private fun stream(
        addonName: String,
        url: String,
        bingeGroup: String? = null,
        filename: String? = null,
    ) = Stream(
        name = addonName,
        title = null,
        description = null,
        url = url,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(
            notWebReady = null,
            bingeGroup = bingeGroup,
            countryWhitelist = null,
            proxyHeaders = null,
            filename = filename,
        ),
        addonName = addonName,
        addonLogo = null
    )

    private fun addon(name: String, vararg streams: Stream) =
        AddonStreams(addonName = name, addonLogo = null, streams = streams.toList())
}
