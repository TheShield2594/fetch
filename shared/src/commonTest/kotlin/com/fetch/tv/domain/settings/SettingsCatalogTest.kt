package com.fetch.tv.domain.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsCatalogTest {

    @Test
    fun `the rail follows the issue's page list on both apps`() {
        assertEquals(
            listOf(
                "Profiles", "Playback basics", "Player", "Streams", "Up Next", "Audio", "Subtitles", "Video",
                "Skip segments", "Addons", "Media servers", "Metadata", "Home", "Layout", "Appearance", "Account",
                "Tracking", "YouTube", "Advanced", "About"
            ),
            SettingsCatalog.railPages(SettingsPlatform.DESKTOP).map { it.englishName }
        )
        // The TV has three pages more: Live TV, and under System Check everything and Configure from phone.
        assertEquals(
            SettingsCatalog.railPages(SettingsPlatform.DESKTOP),
            SettingsCatalog.railPages(SettingsPlatform.TV) -
                setOf(SettingsPageId.LIVE_TV, SettingsPageId.CHECK_EVERYTHING, SettingsPageId.PHONE)
        )
    }

    @Test
    fun `groups are contiguous and in heading order`() {
        val groups = SettingsPageId.entries.map { it.group }
        assertEquals(SettingsGroup.entries, groups.distinct())
        groups.distinct().forEach { group ->
            val indices = groups.indices.filter { groups[it] == group }
            assertEquals((indices.first()..indices.last()).toList(), indices, "$group is split")
        }
    }

    @Test
    fun `a child page sits in its parent's group - after it - on the platforms its parent is on`() {
        SettingsPageId.entries.filter { it.parent != null }.forEach { page ->
            val parent = page.parent!!
            assertEquals(parent.group, page.group, "$page")
            assertTrue(page.ordinal > parent.ordinal, "$page comes before $parent")
            assertTrue(parent.platforms.containsAll(page.platforms), "$page is on a platform $parent isn't")
            assertEquals(null, parent.parent, "$page is two levels down")
        }
    }

    @Test
    fun `a hub has no rows and lists at least two pages on each platform it is on`() {
        SettingsPageId.entries.filter { it.isHub }.forEach { hub ->
            assertTrue(SettingsCatalog.rows.none { it.page == hub }, "$hub has rows")
            hub.platforms.forEach { platform ->
                assertTrue(SettingsCatalog.childPages(hub, platform).size >= 2, "$hub on $platform")
            }
        }
    }

    @Test
    fun `every row is on a page its platforms have - and once per page and platform`() {
        val problems = mutableListOf<String>()
        SettingsCatalog.rows.forEach { row ->
            if (row.platforms.isEmpty()) problems += "$row is on no platform"
            (row.platforms - row.page.platforms).forEach { problems += "$row is on $it, which has no ${row.page}" }
            (row.essentialOn - row.platforms).forEach { problems += "$row is essential on $it, which doesn't show it" }
            row.opens?.let { opens ->
                if (opens.parent != row.page) problems += "$row opens $opens, which isn't opened from ${row.page}"
            }
        }
        SettingsPlatform.entries.forEach { platform ->
            SettingsCatalog.rows(platform).groupBy { it.page to it.key }.filterValues { it.size > 1 }.keys
                .forEach { problems += "$it is listed twice on $platform" }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun `every searchable page but a hub has rows on each platform it is on - and only those`() {
        SettingsPlatform.entries.forEach { platform ->
            val pages = SettingsCatalog.pages(platform)
            val empty = pages.filter { it.searchable && !it.isHub && SettingsCatalog.rows(platform, it).isEmpty() }
            assertEquals(emptyList<SettingsPageId>(), empty, "$platform pages without rows")
            val unsearchable = pages.filter { !it.searchable && SettingsCatalog.rows(platform, it).isNotEmpty() }
            assertEquals(emptyList<SettingsPageId>(), unsearchable, "$platform pages search leaves out, with rows")
        }
    }

    @Test
    fun `keywords are lowercase and not repeated`() {
        SettingsCatalog.rows.forEach { row ->
            assertEquals(row.keywords.distinct(), row.keywords, "$row")
            row.keywords.forEach { assertEquals(it.lowercase(), it, "$row: $it") }
        }
    }

    @Test
    fun `the words the issue names find the same rows on both apps`() {
        fun keysFor(word: String, platform: SettingsPlatform) = SettingsCatalog.rows(platform)
            .filter { row -> word in row.key || row.keywords.any { word in it } }
            .map { it.page }
            .toSet()
        listOf("passthrough", "dolby", "binge").forEach { word ->
            val tv = keysFor(word, SettingsPlatform.TV)
            val desktop = keysFor(word, SettingsPlatform.DESKTOP)
            assertTrue(tv.isNotEmpty(), "$word finds nothing on TV")
            assertTrue(desktop.isNotEmpty(), "$word finds nothing on desktop")
        }
        // A setting both apps have is one row with one set of keywords.
        val binge = SettingsCatalog.rows.single { it.page == SettingsPageId.UP_NEXT && it.key == "autoplay_next_episode" }
        assertEquals(SettingsPlatform.entries.toSet(), binge.platforms)
        assertTrue("binge" in binge.keywords)
    }

    @Test
    fun `essential reduces a page only where the page has rows marked for it`() {
        SettingsPlatform.entries.forEach { platform ->
            SettingsCatalog.pages(platform).filter { it.isReducedInEssential(platform) }.forEach { page ->
                val kept = SettingsCatalog.essentialRows(platform, page)
                assertTrue(kept.isNotEmpty(), "$page on $platform keeps nothing in Essential")
                assertTrue(kept.size < SettingsCatalog.rows(platform, page).size)
            }
        }
        assertFalse(SettingsPageId.PLAYER.isReducedInEssential(SettingsPlatform.TV))
        assertEquals(
            SettingsCatalog.rows(SettingsPlatform.TV, SettingsPageId.PLAYER),
            SettingsCatalog.essentialRows(SettingsPlatform.TV, SettingsPageId.PLAYER)
        )
    }
}
