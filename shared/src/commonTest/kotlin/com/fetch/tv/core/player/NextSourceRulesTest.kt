package com.fetch.tv.core.player

import com.fetch.tv.core.streams.ranking.StreamRanker
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.StreamBehaviorHints
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NextSourceRulesTest {
    private val rules = NextSourceRules(StreamAutoPlaySelection(isPlayable = { it.url != null }))
    private val ranking = StreamRankingRules()

    private fun stream(name: String, addon: String = "Addon", group: String? = null, filename: String? = null, url: String? = "https://cdn.example/$name.mkv") = Stream(
        name = name,
        title = name,
        description = null,
        url = url,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(notWebReady = null, bingeGroup = group, countryWhitelist = null, proxyHeaders = null, filename = filename),
        addonName = addon,
        addonLogo = null
    )

    private fun rank(vararg streams: Stream) = StreamRanker.rank(streams.toList(), ranking, isPlayable = { it.url != null })

    private val e2 = 1 to 2
    private val e3 = 1 to 3

    @Test
    fun `the next episode keeps the group as soon as it shows up - even before every addon answered`() {
        val group = RememberedBingeGroup("torrentio|720p", "Show.S01E02.720p.mkv")
        val ranked = rank(
            stream("2160p", group = "other|2160p"),
            stream("720p wrong file", group = "torrentio|720p", filename = "Show.S01E09.720p.mkv"),
            stream("720p", group = "torrentio|720p", filename = "Show.S01E03.720p.mkv"),
        )
        val decision = rules.nextEpisode(ranked, group, null, e2, e3, PlayerExtrasSettings(), ranking, finished = false)
        assertEquals(NextSourceRules.Decision.Play(ranked.first { it.stream.name == "720p" }.stream, NextSourceRules.DecidedBy.SAME_GROUP), decision)
    }

    @Test
    fun `without the group and with fallback off - nothing plays once every addon has answered`() {
        val group = RememberedBingeGroup("torrentio|720p")
        val ranked = rank(stream("1080p", group = "other"))
        val off = PlayerExtrasSettings(nextEpisodeFallback = false)
        assertEquals(NextSourceRules.Decision.Wait, rules.nextEpisode(ranked, group, null, e2, e3, off, ranking, finished = false))
        assertEquals(NextSourceRules.Decision.Nothing(onlySameGroup = true), rules.nextEpisode(ranked, group, null, e2, e3, off, ranking, finished = true))
    }

    @Test
    fun `with the group preference off - the best match plays`() {
        val group = RememberedBingeGroup("torrentio|720p")
        val ranked = rank(stream("720p", group = "torrentio|720p"), stream("2160p", group = "other"))
        val decision = rules.nextEpisode(ranked, group, null, e2, e3, PlayerExtrasSettings(preferBingeGroup = false), ranking, finished = true)
        assertEquals(NextSourceRules.Decision.Play(ranked.first { it.isEligible }.stream, NextSourceRules.DecidedBy.BEST_MATCH), decision)
    }

    @Test
    fun `the same release by file name comes before the best match`() {
        val ranked = rank(stream("2160p"), stream("720p", filename = "Show.S01E03.720p.WEB.mkv"))
        val decision = rules.nextEpisode(ranked, null, "Show.S01E02.720p.WEB.mkv", e2, e3, PlayerExtrasSettings(), ranking, finished = false)
        assertEquals(NextSourceRules.Decision.Play(ranked.first { it.stream.name == "720p" }.stream, NextSourceRules.DecidedBy.SAME_RELEASE), decision)
    }

    @Test
    fun `start early plays a good enough best match without waiting - and waits without it`() {
        val ranked = rank(stream("Movie.2160p.WEB-DL"))
        val early = rules.nextEpisode(ranked, null, null, e2, e3, PlayerExtrasSettings(startEarly = true), ranking, finished = false)
        assertEquals(NextSourceRules.Decision.Play(ranked.first().stream, NextSourceRules.DecidedBy.BEST_MATCH), early)
        assertEquals(NextSourceRules.Decision.Wait, rules.nextEpisode(ranked, null, null, e2, e3, PlayerExtrasSettings(startEarly = false), ranking, finished = false))
        // Below the preferred quality it waits for the rest.
        val low = rank(stream("Movie.480p.WEB-DL"))
        assertEquals(NextSourceRules.Decision.Wait, rules.nextEpisode(low, null, null, e2, e3, PlayerExtrasSettings(startEarly = true), ranking, finished = false))
    }

    @Test
    fun `nothing playable is nothing`() {
        val ranked = rank(stream("torrent", url = null))
        assertEquals(NextSourceRules.Decision.Nothing(onlySameGroup = false), rules.nextEpisode(ranked, null, null, e2, e3, PlayerExtrasSettings(), ranking, finished = true))
    }

    @Test
    fun `a remembered group is used for Play only with reuse and the group preference on`() {
        val remembered = RememberedBingeGroup("torrentio|720p", "Show.S01E02.720p.mkv")
        val ranked = rank(stream("2160p"), stream("720p", group = "torrentio|720p", filename = "Show.S01E05.720p.mkv"))
        val reuse = PlayerExtrasSettings(reuseBingeGroup = true)
        assertEquals("720p", rules.rememberedGroup(ranked, remembered, 1 to 5, reuse)?.name)
        assertNull(rules.rememberedGroup(ranked, remembered, 1 to 5, PlayerExtrasSettings()))
        assertNull(rules.rememberedGroup(ranked, remembered, 1 to 5, reuse.copy(preferBingeGroup = false)))
        assertNull(rules.rememberedGroup(ranked, null, 1 to 5, reuse))
    }
}
