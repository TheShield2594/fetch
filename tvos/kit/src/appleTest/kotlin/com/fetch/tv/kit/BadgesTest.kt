package com.fetch.tv.kit

import com.fetch.tv.core.streams.StreamBadgeFilter
import com.fetch.tv.core.streams.StreamBadgeImport
import com.fetch.tv.core.streams.StreamBadgeMatcher
import com.fetch.tv.core.streams.StreamBadgePlacement
import com.fetch.tv.core.streams.StreamBadgeRules
import com.fetch.tv.core.streams.StreamBadgeSettings
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.StreamBadge
import com.fetch.tv.domain.model.StreamBehaviorHints
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BadgesTest {

    private fun stream(title: String, size: Long? = null, badges: List<StreamBadge> = emptyList()) = Stream(
        name = "Addon", title = title, description = null, url = "https://cdn.example/f.mkv", ytId = null, infoHash = null,
        fileIdx = null, externalUrl = null,
        behaviorHints = size?.let { StreamBehaviorHints(notWebReady = null, bingeGroup = null, countryWhitelist = null, proxyHeaders = null, videoSize = it) },
        addonName = "Addon", addonLogo = "https://addon.example/logo.png", badges = badges
    )

    private val rules = StreamBadgeRules(
        imports = listOf(
            StreamBadgeImport(
                sourceUrl = "https://example.com/badges.json",
                filters = listOf(
                    StreamBadgeFilter(id = "dv", name = "Dolby Vision", pattern = "\\bDV\\b", imageURL = "https://example.com/dv.png", tagColor = "#102030", tagStyle = "filled", borderColor = "#80FFFFFF"),
                    StreamBadgeFilter(id = "remux", name = "Remux", pattern = "(?i)remux", imageURL = "https://example.com/remux.png", tagColor = "#102030", tagStyle = "outline"),
                    StreamBadgeFilter(id = "text", name = "Text only", pattern = "(?i)remux")
                )
            )
        )
    )

    @Test
    fun `a source gets the image badges its release name matches`() {
        val filters = BadgeMatcher().filtersFor(rules)
        val summary = stream("Film.2024.2160p.BluRay.REMUX.DV.HEVC", size = 12L * 1024 * 1024 * 1024).toSummary(filters)
        assertEquals(listOf("Dolby Vision", "Remux"), summary.badges.map { it.name })
        assertEquals("FF102030", summary.badges[0].fillColor)
        assertEquals("80FFFFFF", summary.badges[0].borderColor)
        assertNull(summary.badges[1].fillColor)
        assertEquals("SIZE 12.0 GB", summary.sizeBadge)
        assertEquals("https://addon.example/logo.png", summary.addonLogo)
    }

    @Test
    fun `the addon's own badges come first and each badge shows once`() {
        val filters = BadgeMatcher().filtersFor(rules)
        val own = StreamBadge(name = "Dolby Vision", imageURL = "https://example.com/dv.png", tagColor = "#102030", tagStyle = "filled", borderColor = "#80FFFFFF")
        val other = StreamBadge(name = "Addon pick", imageURL = "https://addon.example/pick.png")
        val summary = stream("Film.2024.DV", badges = listOf(other, own)).toSummary(filters)
        assertEquals(listOf("Addon pick", "Dolby Vision"), summary.badges.map { it.name })
    }

    @Test
    fun `no packs - no badges and no size without one`() {
        val summary = stream("Film.2024.REMUX.DV").toSummary()
        assertTrue(summary.badges.isEmpty())
        assertNull(summary.sizeBadge)
    }

    @Test
    fun `the packs compile once until they change`() {
        val matcher = BadgeMatcher()
        val first = matcher.filtersFor(rules)
        assertSame(first, matcher.filtersFor(rules.copy()))
        val changed = matcher.filtersFor(StreamBadgeRules())
        assertTrue(changed.isEmpty())
        assertEquals(StreamBadgeMatcher.compile(rules).size, matcher.filtersFor(rules).size)
    }

    @Test
    fun `badge colours read as on the Android TV app`() {
        assertEquals("FFAABBCC", badgeColor("#aabbcc"))
        assertEquals("80AABBCC", badgeColor(" 80aabbcc "))
        assertNull(badgeColor(""))
        assertNull(badgeColor("#abc"))
        assertNull(badgeColor("#GGGGGG"))
    }

    @Test
    fun `the display switches carry over`() {
        val display = StreamBadgeSettings(showFileSizeBadges = false, showAddonLogo = false, badgePlacement = StreamBadgePlacement.TOP).toDisplay()
        assertEquals(false, display.showFileSize)
        assertEquals(false, display.showAddonLogo)
        assertEquals(true, display.badgesOnTop)
    }
}
