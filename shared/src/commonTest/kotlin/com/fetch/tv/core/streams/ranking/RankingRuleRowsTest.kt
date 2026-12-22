package com.fetch.tv.core.streams.ranking

import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RankingRuleRowsTest {
    private fun rows(rules: StreamRankingRules) = RankingRuleRows.sections(rules).flatMap { it.rows }.associateBy { it.id }

    @Test
    fun `setting every row to what it says changes nothing`() {
        val rules = StreamRankingRules(
            preferredResolution = StreamResolution.SD_576, preferredCodecs = listOf(VideoCodec.VP9, VideoCodec.AV1), preferHdr = false,
            maxSizeGb = 33.5, minSizeGb = 0.5, excludedDolbyVisionProfiles = setOf(5), preferredAudio = listOf(AudioFormat.AAC, AudioFormat.TRUEHD),
            preferredLanguages = listOf(StreamLanguage.MULTI, StreamLanguage.LATINO), requiredLanguages = setOf(StreamLanguage.ENGLISH),
            excludedSources = setOf(ReleaseSource.CAM), preferredReleaseGroups = listOf("FLUX", "NTb"), maxResults = 7
        )
        for (row in rows(rules).values) {
            assertEquals(rules, RankingRuleRows.with(rules, row.id, row.values), row.id)
            // What's set is always one of the choices offered.
            if (row.options.isNotEmpty()) assertTrue(row.options.map { it.value }.containsAll(row.values), row.id)
        }
    }

    @Test
    fun `every row changes its own rule and is saved as the apps read it`() {
        val changed = mapOf(
            "preferredResolution" to listOf("FHD_1080"), "preferredCodecs" to listOf("AV1", "HEVC"), "maxSizeGb" to listOf("25.0"),
            "preferredLanguages" to listOf("FRENCH", "ENGLISH"), "excludedKeywords" to listOf("HC, KORSUB\nhc"), "maxPerResolution" to listOf("5"),
            "excludeDolbyVision5" to listOf("true"), "preferOwnLibrary" to listOf("false")
        )
        val rules = changed.entries.fold(StreamRankingRules()) { rules, (id, values) -> RankingRuleRows.with(rules, id, values) }
        val expected = StreamRankingRules(
            preferredResolution = StreamResolution.FHD_1080, preferredCodecs = listOf(VideoCodec.AV1, VideoCodec.HEVC), maxSizeGb = 25.0,
            preferredLanguages = listOf(StreamLanguage.FRENCH, StreamLanguage.ENGLISH), excludedKeywords = listOf("HC", "KORSUB"),
            maxPerResolution = 5, excludedDolbyVisionProfiles = setOf(5), preferOwnLibrary = false
        )
        assertEquals(expected, rules)
        assertEquals(expected, SyncedRankingRules.from(SyncedRankingRules.with(JsonObject(emptyMap()), rules)))
        assertEquals(null, RankingRuleRows.with(rules, "maxSizeGb", listOf("")).maxSizeGb)
        assertEquals(rules, RankingRuleRows.with(rules, "maxResolution", listOf("8K")))
    }

    @Test
    fun `a wider rule covers a narrower one`() {
        val rows = rows(StreamRankingRules(excludeDolbyVision = true, excludeHdr = true))
        assertTrue(rows.getValue("excludeDolbyVision5").on)
        assertFalse(rows.getValue("excludeDolbyVision5").available)
        assertFalse(rows.getValue("preferHdr").available)
    }

    @Test
    fun `rules that contradict each other are said`() {
        assertTrue(RankingRuleRows.conflicts(StreamRankingRules()).isEmpty())
        assertEquals(3, RankingRuleRows.conflicts(
            StreamRankingRules(maxResolution = StreamResolution.HD_720, minSizeGb = 10.0, preferredMaxSizeGb = 15.0, maxSizeGb = 5.0)
        ).size)
    }
}
