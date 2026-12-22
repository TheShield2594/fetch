package com.fetch.tv.ui.screens.settings

import com.fetch.tv.domain.settings.SettingsCatalog
import com.fetch.tv.domain.settings.SettingsGroup
import com.fetch.tv.domain.settings.SettingsPageId
import com.fetch.tv.domain.settings.SettingsPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCatalogTest {

    @Test
    fun `primary profile in advanced debug build sees every category in group order`() {
        val categories = visibleSettingsCategories(
            isPrimaryProfile = true,
            isEssentialMode = false,
            isDebugBuild = true
        )

        assertEquals(
            listOf(
                SettingsCategory.SEARCH,
                SettingsCategory.PROFILES,
                SettingsCategory.PLAYBACK_PLAYER,
                SettingsCategory.PLAYBACK_STREAMS,
                SettingsCategory.PLAYBACK_UP_NEXT,
                SettingsCategory.PLAYBACK_AUDIO,
                SettingsCategory.PLAYBACK_SUBTITLES,
                SettingsCategory.PLAYBACK_VIDEO,
                SettingsCategory.PLAYBACK_SKIP,
                SettingsCategory.ANIME_SKIP,
                SettingsCategory.ADDONS,
                SettingsCategory.MEDIA_SERVERS,
                SettingsCategory.LIVE_TV,
                SettingsCategory.TMDB,
                SettingsCategory.MDBLIST,
                SettingsCategory.CUSTOMISE_HOME,
                SettingsCategory.LAYOUT,
                SettingsCategory.APPEARANCE,
                SettingsCategory.ACCOUNT,
                SettingsCategory.TRACKING,
                SettingsCategory.CHECK_EVERYTHING,
                SettingsCategory.PHONE,
                SettingsCategory.ADVANCED,
                SettingsCategory.DEBUG,
                SettingsCategory.ABOUT
            ),
            categories
        )
    }

    @Test
    fun `secondary profile does not see account but keeps profiles for its stats`() {
        val categories = visibleSettingsCategories(
            isPrimaryProfile = false,
            isEssentialMode = false,
            isDebugBuild = false
        )

        assertFalse(SettingsCategory.ACCOUNT in categories)
        assertEquals(
            listOf(SettingsCategory.SEARCH, SettingsCategory.PROFILES, SettingsCategory.PLAYBACK_PLAYER),
            categories.take(3)
        )
    }

    @Test
    fun `debug is hidden in release builds and in essential mode`() {
        assertFalse(SettingsCategory.DEBUG in visibleSettingsCategories(true, isEssentialMode = false, isDebugBuild = false))
        assertFalse(SettingsCategory.DEBUG in visibleSettingsCategories(true, isEssentialMode = true, isDebugBuild = true))
    }

    @Test
    fun `about is the last regular category`() {
        allCombinations().forEach { categories ->
            val withoutDebug = categories - SettingsCategory.DEBUG
            assertEquals(SettingsCategory.ABOUT, withoutDebug.last())
        }
    }

    @Test
    fun `each group is contiguous in every configuration`() {
        allCombinations().forEach { categories ->
            val groupRuns = categories.mapNotNull { it.group }.fold(mutableListOf<SettingsGroup>()) { runs, group ->
                if (runs.lastOrNull() != group) runs.add(group)
                runs
            }
            assertEquals(groupRuns.distinct(), groupRuns)
        }
    }

    @Test
    fun `there are six categories, in the design's order`() {
        assertEquals(
            listOf(
                SettingsGroup.PEOPLE,
                SettingsGroup.PLAYBACK,
                SettingsGroup.SOURCES,
                SettingsGroup.HOME,
                SettingsGroup.ACCOUNTS,
                SettingsGroup.SYSTEM
            ),
            SettingsCategory.entries.mapNotNull { it.group }.distinct()
        )
    }

    @Test
    fun `search leads the rail in every configuration`() {
        allCombinations().forEach { categories ->
            assertEquals(SettingsCategory.SEARCH, categories.first())
        }
    }

    @Test
    fun `headings are placed only where the category changes`() {
        val categories = visibleSettingsCategories(
            isPrimaryProfile = true,
            isEssentialMode = false,
            isDebugBuild = true
        )
        val headingBefore = categories.indices.filter { categories.startsNewGroup(it) }.map { categories[it] }

        assertEquals(
            listOf(
                SettingsCategory.PROFILES,
                SettingsCategory.PLAYBACK_PLAYER,
                SettingsCategory.ADDONS,
                SettingsCategory.CUSTOMISE_HOME,
                SettingsCategory.ACCOUNT,
                SettingsCategory.CHECK_EVERYTHING
            ),
            headingBefore
        )
        assertFalse(categories.startsNewGroup(0))
    }

    @Test
    fun `secondary profile rail starts with the profiles heading after search`() {
        val categories = visibleSettingsCategories(
            isPrimaryProfile = false,
            isEssentialMode = true,
            isDebugBuild = false
        )
        assertFalse(categories.startsNewGroup(0))
        assertTrue(categories.startsNewGroup(categories.indexOf(SettingsCategory.PROFILES)))
        assertTrue(categories.startsNewGroup(categories.indexOf(SettingsCategory.PLAYBACK)))
        assertTrue(categories.startsNewGroup(categories.indexOf(SettingsCategory.TRACKING)))
    }


    @Test
    fun `youtube sits after tracking only in builds that have it`() {
        val withYouTube = visibleSettingsCategories(true, isEssentialMode = false, isDebugBuild = false, isYouTubeAvailable = true)
        val withoutYouTube = visibleSettingsCategories(true, isEssentialMode = false, isDebugBuild = false, isYouTubeAvailable = false)

        assertEquals(withYouTube.indexOf(SettingsCategory.TRACKING) + 1, withYouTube.indexOf(SettingsCategory.YOUTUBE))
        assertFalse(withYouTube.startsNewGroup(withYouTube.indexOf(SettingsCategory.YOUTUBE)))
        assertFalse(SettingsCategory.YOUTUBE in withoutYouTube)
    }

    @Test
    fun `advanced mode has the seven playback pages, essential mode one`() {
        val advanced = visibleSettingsCategories(true, isEssentialMode = false, isDebugBuild = false)
        val essential = visibleSettingsCategories(true, isEssentialMode = true, isDebugBuild = false)

        assertEquals(
            PlaybackPage.entries,
            advanced.filter { it.group == SettingsGroup.PLAYBACK }.mapNotNull { it.playbackPage }
        )
        assertFalse(SettingsCategory.PLAYBACK in advanced)
        assertEquals(
            listOf(SettingsCategory.PLAYBACK),
            essential.filter { it.group == SettingsGroup.PLAYBACK }
        )
    }

    @Test
    fun `a playback page is listed while the player settings show any of its sections`() {
        val categories = visibleSettingsCategories(
            isPrimaryProfile = true,
            isEssentialMode = false,
            isDebugBuild = false,
            playbackSections = listOf(PlaybackSection.BUFFER_NETWORK, PlaybackSection.AUDIO)
        )

        assertEquals(
            listOf(PlaybackPage.PLAYER, PlaybackPage.AUDIO),
            categories.mapNotNull { it.playbackPage }
        )
        // Hiding Buffer & network alone leaves every page.
        assertEquals(
            PlaybackPage.entries,
            visibleSettingsCategories(
                isPrimaryProfile = true,
                isEssentialMode = false,
                isDebugBuild = false,
                playbackSections = PlaybackSection.entries - PlaybackSection.BUFFER_NETWORK
            ).mapNotNull { it.playbackPage }
        )
    }

    @Test
    fun `every playback section is on exactly one page, and every page has one rail category`() {
        assertEquals(
            PlaybackSection.entries.sorted(),
            PlaybackPage.entries.flatMap { it.sections }.sorted()
        )
        assertEquals(
            PlaybackPage.entries,
            SettingsCategory.entries.mapNotNull { it.playbackPage }
        )
    }

    @Test
    fun `advanced mode's rail is the catalogue's page list, with search leading it`() {
        val rail = visibleSettingsCategories(
            isPrimaryProfile = true,
            isEssentialMode = false,
            isDebugBuild = true,
            isYouTubeAvailable = true
        ).settingsRailEntries()

        // #899 replaced the 14-entry cap of #896 with the page list both apps share.
        assertEquals(
            listOf(
                SettingsCategory.SEARCH,
                SettingsCategory.PROFILES,
                SettingsCategory.PLAYBACK_PLAYER,
                SettingsCategory.PLAYBACK_STREAMS,
                SettingsCategory.PLAYBACK_UP_NEXT,
                SettingsCategory.PLAYBACK_AUDIO,
                SettingsCategory.PLAYBACK_SUBTITLES,
                SettingsCategory.PLAYBACK_VIDEO,
                SettingsCategory.PLAYBACK_SKIP,
                SettingsCategory.ADDONS,
                SettingsCategory.MEDIA_SERVERS,
                SettingsCategory.LIVE_TV,
                SettingsCategory.TMDB,
                SettingsCategory.CUSTOMISE_HOME,
                SettingsCategory.LAYOUT,
                SettingsCategory.APPEARANCE,
                SettingsCategory.ACCOUNT,
                SettingsCategory.TRACKING,
                SettingsCategory.YOUTUBE,
                SettingsCategory.CHECK_EVERYTHING,
                SettingsCategory.PHONE,
                SettingsCategory.ADVANCED,
                SettingsCategory.ABOUT
            ),
            rail
        )
        assertEquals(
            SettingsCatalog.railPages(SettingsPlatform.TV) - SettingsPageId.PLAYBACK_BASICS,
            rail.mapNotNull { entry -> entry.hub ?: entry.page }
        )
    }

    @Test
    fun `essential mode's rail is shorter`() {
        val rail = visibleSettingsCategories(
            isPrimaryProfile = true,
            isEssentialMode = true,
            isDebugBuild = true,
            isYouTubeAvailable = true
        ).settingsRailEntries()

        assertEquals(
            listOf(
                SettingsCategory.SEARCH,
                SettingsCategory.PROFILES,
                SettingsCategory.PLAYBACK,
                SettingsCategory.ADDONS,
                SettingsCategory.MEDIA_SERVERS,
                SettingsCategory.LIVE_TV,
                SettingsCategory.TMDB,
                SettingsCategory.LAYOUT,
                SettingsCategory.APPEARANCE,
                SettingsCategory.ACCOUNT,
                SettingsCategory.TRACKING,
                SettingsCategory.CHECK_EVERYTHING,
                SettingsCategory.PHONE,
                SettingsCategory.ADVANCED,
                SettingsCategory.ABOUT
            ),
            rail
        )
    }

    @Test
    fun `metadata shares one rail entry, its first visible page, and lists its pages`() {
        val advanced = visibleSettingsCategories(true, isEssentialMode = false, isDebugBuild = true, isYouTubeAvailable = true)

        assertEquals(listOf(SettingsCategory.TMDB, SettingsCategory.MDBLIST), advanced.hubPagesOf(SettingsCategory.TMDB))
        assertEquals(SettingsCategory.TMDB, advanced.railEntryFor(SettingsCategory.MDBLIST))
        assertEquals(SettingsPageId.METADATA, SettingsCategory.MDBLIST.hub)
        // A page outside any hub has no hub page.
        assertEquals(emptyList<SettingsCategory>(), advanced.hubPagesOf(SettingsCategory.APPEARANCE))
        assertEquals(emptyList<SettingsCategory>(), advanced.hubPagesOf(SettingsCategory.TRACKING))
        // Every visible page is reachable from exactly one rail entry.
        allCombinations().forEach { pages ->
            val rail = pages.settingsRailEntries()
            pages.forEach { page -> assertTrue("$page", pages.railEntryFor(page) in rail) }
        }
    }

    @Test
    fun `a hub with one visible page opens that page instead of a list`() {
        val only = listOf(SettingsCategory.SEARCH, SettingsCategory.MDBLIST)
        assertEquals(emptyList<SettingsCategory>(), only.hubPagesOf(SettingsCategory.MDBLIST))
        assertEquals(emptyList<SettingsCategory>(), only.drillInPathTo(SettingsCategory.MDBLIST))
    }

    @Test
    fun `anime skip and debug are opened from their parent pages, not the rail`() {
        val advanced = visibleSettingsCategories(true, isEssentialMode = false, isDebugBuild = true, isYouTubeAvailable = true)
        val rail = advanced.settingsRailEntries()

        assertFalse(SettingsCategory.ANIME_SKIP in rail)
        assertFalse(SettingsCategory.DEBUG in rail)
        assertEquals(SettingsCategory.PLAYBACK_SKIP, advanced.railEntryFor(SettingsCategory.ANIME_SKIP))
        assertEquals(SettingsCategory.ADVANCED, advanced.railEntryFor(SettingsCategory.DEBUG))
        assertEquals(listOf(SettingsCategory.ANIME_SKIP), advanced.childPagesOf(SettingsCategory.PLAYBACK_SKIP))
        assertEquals(listOf(SettingsCategory.DEBUG), advanced.childPagesOf(SettingsCategory.ADVANCED))
    }

    @Test
    fun `rail headings follow the entries`() {
        val rail = visibleSettingsCategories(true, isEssentialMode = false, isDebugBuild = true, isYouTubeAvailable = true)
            .settingsRailEntries()
        assertEquals(
            listOf(
                SettingsCategory.PROFILES,
                SettingsCategory.PLAYBACK_PLAYER,
                SettingsCategory.ADDONS,
                SettingsCategory.CUSTOMISE_HOME,
                SettingsCategory.ACCOUNT,
                SettingsCategory.CHECK_EVERYTHING
            ),
            rail.indices.filter { rail.startsNewGroup(it) }.map { rail[it] }
        )
    }

    private fun allCombinations(): List<List<SettingsCategory>> =
        listOf(true, false).flatMap { primary ->
            listOf(true, false).flatMap { essential ->
                listOf(true, false).flatMap { debug ->
                    listOf(true, false).map { youTube ->
                        visibleSettingsCategories(primary, essential, debug, isYouTubeAvailable = youTube)
                    }
                }
            }
        }

    @Test
    fun `essential mode leaves YouTube and Anime-Skip to advanced mode`() {
        val essential = visibleSettingsCategories(true, isEssentialMode = true, isDebugBuild = false, isYouTubeAvailable = true)
        val advanced = visibleSettingsCategories(true, isEssentialMode = false, isDebugBuild = false, isYouTubeAvailable = true)

        assertFalse(SettingsCategory.YOUTUBE in essential)
        assertFalse(SettingsCategory.ANIME_SKIP in essential)
        assertTrue(SettingsCategory.YOUTUBE in advanced)
        assertTrue(SettingsCategory.ANIME_SKIP in advanced)
    }
}
