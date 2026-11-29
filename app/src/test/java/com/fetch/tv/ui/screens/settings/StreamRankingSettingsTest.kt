package com.fetch.tv.ui.screens.settings

import com.fetch.tv.core.streams.ranking.StreamLanguage
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.core.streams.ranking.StreamResolution
import com.fetch.tv.core.streams.ranking.VideoCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamRankingSettingsTest {
    private val languages = StreamLanguage.entries.toList()

    @Test
    fun `an ordered dialog saves languages in the order picked`() {
        val first = languages[3]
        val second = languages[0]
        // Enum order would put `second` first; the ranker reads list position.
        assertEquals(listOf(first, second), multiChoiceResult(languages, listOf(first, second), ordered = true))
    }

    @Test
    fun `an unordered dialog still saves in option order`() {
        val first = languages[3]
        val second = languages[0]
        assertEquals(listOf(second, first), multiChoiceResult(languages, listOf(first, second), ordered = false))
    }

    @Test
    fun `a stored value off the choice list is offered`() {
        val choices = listOf(StreamResolution.FHD_1080, StreamResolution.HD_720)
        assertEquals(choices + StreamResolution.SD_576, choices.withStored(StreamResolution.SD_576))
        assertEquals(choices, choices.withStored(StreamResolution.HD_720))
        assertEquals(listOf(null, 5.0, 12.5), listOf<Double?>(null, 5.0).withStored(12.5))
    }

    @Test
    fun `stored codecs off the list are kept as options`() {
        val choices = listOf(VideoCodec.HEVC, VideoCodec.AV1)
        assertEquals(
            listOf(VideoCodec.HEVC, VideoCodec.AV1, VideoCodec.VP9),
            rankingChoicesWithStored(choices, listOf(VideoCodec.VP9, VideoCodec.HEVC))
        )
    }

    @Test
    fun `contradictory min and max pairs are reported`() {
        val rules = StreamRankingRules(
            preferredResolution = StreamResolution.UHD_2160,
            maxResolution = StreamResolution.FHD_1080,
            minSizeGb = 10.0,
            maxSizeGb = 5.0,
            preferredMaxSizeGb = 15.0
        )
        assertEquals(
            listOf(RankingConflict.QUALITY, RankingConflict.MIN_SIZE, RankingConflict.PREFERRED_SIZE),
            rankingConflicts(rules)
        )
    }

    @Test
    fun `consistent rules report nothing`() {
        assertTrue(rankingConflicts(StreamRankingRules()).isEmpty())
        assertTrue(
            rankingConflicts(
                StreamRankingRules(maxResolution = StreamResolution.UNKNOWN, minSizeGb = 1.0, maxSizeGb = 5.0)
            ).isEmpty()
        )
    }
}
