package com.fetch.tv.kit

import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.core.streams.ranking.StreamResolution
import com.fetch.tv.domain.model.Stream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SourcesTest {

    private fun stream(addon: String, title: String, url: String? = "https://cdn.example/$title.mkv", infoHash: String? = null) =
        Stream(
            name = addon, title = title, description = null, url = url, ytId = null, infoHash = infoHash,
            fileIdx = null, externalUrl = null, behaviorHints = null, addonName = addon, addonLogo = null
        ).toSummary()

    @Test
    fun `sources from every addon come back best first with their chips`() {
        val answers = listOf(
            AddonStreams("One", listOf(stream("One", "Film.2024.720p.WEB-DL.x264-GRP")), null),
            AddonStreams("Two", listOf(stream("Two", "Film.2024.2160p.BluRay.HEVC.DV.HDR10.TrueHD.Atmos-GRP")), null)
        )
        val ranked = rankSources(answers, StreamRankingRules())
        assertEquals("Two", ranked.best!!.addonName)
        assertEquals(listOf("Two", "One"), ranked.sources.map { it.source.addonName })
        assertEquals("4K", ranked.best!!.chips.first())
        assertNull(ranked.sources.first().ruledOut)
    }

    @Test
    fun `the spec line keeps the sound - the codec and source are left out as on the Android TV`() {
        val summary = stream("One", "Film.2024.2160p.BluRay.HEVC.DV.HDR10.TrueHD.Atmos-GRP")
        assertTrue(summary.chips.size > 4)
        assertEquals(summary.chips.first(), summary.specLabels.first())
        assertTrue(summary.specLabels.last().startsWith("TrueHD"), summary.specLabels.toString())
        assertTrue(summary.specLabels.none { it == "HEVC" || it == "BluRay" || it == "Cached" }, summary.specLabels.toString())
    }

    @Test
    fun `a source the rules rule out stays listed with why - links Fetch cannot open go last`() {
        val answers = listOf(
            AddonStreams("Torrents", listOf(stream("Torrents", "Film.2024.1080p.WEB-DL", url = null, infoHash = "abc")), null),
            AddonStreams("Big", listOf(stream("Big", "Film.2024.2160p.WEB-DL.HEVC")), null),
            AddonStreams("Small", listOf(stream("Small", "Film.2024.1080p.WEB-DL.x264")), null)
        )
        val ranked = rankSources(answers, StreamRankingRules(maxResolution = StreamResolution.FHD_1080))
        assertEquals("Small", ranked.best!!.addonName)
        assertEquals(listOf("Small", "Big", "Torrents"), ranked.sources.map { it.source.addonName })
        assertEquals("Above your maximum resolution", ranked.sources[1].ruledOut)
        assertNull(ranked.sources[2].ruledOut)
    }

    @Test
    fun `the same stream from two addons is listed twice`() {
        val same = stream("Mirror", "Film.2024.1080p.WEB-DL")
        val ranked = rankSources(listOf(AddonStreams("Mirror", listOf(same, same), null)), StreamRankingRules())
        assertEquals(2, ranked.sources.size)
    }

    @Test
    fun `a link Fetch cannot open does not use up the results limit`() {
        val title = "Film.2024.1080p.WEB-DL.x264"
        val answers = listOf(
            AddonStreams("Both", listOf(stream("Both", title, url = null, infoHash = "abc"), stream("Both", title)), null)
        )
        val ranked = rankSources(answers, StreamRankingRules(maxResults = 1, maxPerResolution = 1, maxPerSource = 1))
        assertEquals("https://cdn.example/$title.mkv", ranked.best!!.url)
        assertNull(ranked.sources.first().ruledOut)
        assertNull(ranked.sources.last().source.url)
    }
}
