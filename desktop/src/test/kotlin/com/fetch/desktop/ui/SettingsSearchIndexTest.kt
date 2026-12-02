package com.fetch.desktop.ui

import com.fetch.desktop.SettingsPage
import com.fetch.desktop.TrackingService
import com.fetch.desktop.data.ExperiencePolicy
import com.fetch.desktop.skip.SegmentType
import com.fetch.desktop.youtube.label
import com.fetch.tv.data.youtube.SponsorBlockCategory
import com.fetch.tv.domain.model.ExperienceMode
import com.fetch.tv.domain.settings.SettingsCatalog
import com.fetch.tv.domain.settings.SettingsPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsSearchIndexTest {

    /** Every page sub-page is reachable from a page the rail lists. */
    private fun railPages(mode: ExperienceMode) =
        SettingsPage.entries.filter { it.parent == null && it !in ExperiencePolicy.hiddenPages(mode) }

    @Test
    fun `every settings page is indexed`() {
        val indexed = settingsSearchIndex.map { it.page }.toSet()
        // A hub (Metadata) lists its pages and has no rows of its own.
        val missing = SettingsPage.entries.filter { it !in indexed && !it.id.isHub }
        assertTrue("pages with nothing in the search index: $missing", missing.isEmpty())
    }

    @Test
    fun `every settings page is reachable in the mode that shows it`() {
        for (mode in ExperienceMode.entries) {
            val rail = railPages(mode)
            SettingsPage.entries.filter { ExperiencePolicy.isVisible(it, mode) }.forEach { page ->
                assertTrue("$page isn't reachable from the rail in $mode", page.railPage in rail)
            }
            // A page the mode hides opens one it shows instead.
            SettingsPage.entries.filterNot { ExperiencePolicy.isVisible(it, mode) }.forEach { page ->
                assertTrue("$page has no stand-in in $mode", ExperiencePolicy.isVisible(ExperiencePolicy.substitute(page, mode), mode))
            }
        }
    }

    @Test
    fun `every page Essential or Advanced shows can be found by search`() {
        for (mode in ExperienceMode.entries) {
            val found = SettingsSearch.visibleEntries(mode).map { it.page }.toSet()
            val visible = SettingsPage.entries.filter { ExperiencePolicy.isVisible(it, mode) && !it.id.isHub }
            assertEquals("$mode pages search can't find", emptyList<SettingsPage>(), visible.filter { it !in found })
        }
    }

    /**
     * The composables that show a title search can light up ([settingsRowHighlighted]): rows,
     * the helpers that make one from their first argument, sections and page headers.
     */
    private val titled = listOf(
        "SettingsRow", "SettingsToggle", "SettingsChoice", "SettingsSegmented", "SettingsStepper", "TextRow", "TextListRow",
        "ConnectedAccountRow", "SettingsSection", "PageHeader", "SubPageHeader", "SettingsHeader"
    )

    /**
     * The UI's sources, without search's own files: the index names every title, so with it in
     * the scan every title would be found.
     */
    private val sources: String by lazy {
        File("src/main/kotlin").walkTopDown()
            .filter { it.extension == "kt" && it.name != "SettingsSearchIndex.kt" && it.name != "SettingsSearchUi.kt" }
            .joinToString("\n") { it.readText() }
    }

    /** The literal titles [names] are called with, `Name("Title"`, `Name(tr("Title")` or `Name(if (…) "A" else "B"`. */
    private fun titlesPassedTo(names: List<String>): Set<String> {
        val fn = names.joinToString("|")
        val lit = "(?:tr\\()?\"((?:[^\"\\\\]|\\\\.)*)\""
        val plain = Regex("\\b(?:$fn)\\(\\s*(?:title\\s*=\\s*)?$lit")
        val either = Regex("\\b(?:$fn)\\(\\s*(?:title\\s*=\\s*)?if \\((?:[^()]|\\([^()]*\\))*\\)\\s*$lit\\)?\\s*else\\s*$lit")
        val found = plain.findAll(sources).map { it.groupValues[1] } +
            either.findAll(sources).flatMap { sequenceOf(it.groupValues[1], it.groupValues[2]) }
        return found.map { it.replace("\\\"", "\"").replace("\\$", "$") }.toSet()
    }

    /** Titles of rows built from a list rather than written out: the index builds these from the same list. */
    private val builtTitles: Set<String> =
        SegmentType.autoSkippable.map { autoSkipTitle(it).first }.toSet() +
            TrackingService.entries.map { it.label } +
            SponsorBlockCategory.entries.map { c -> c.label.replaceFirstChar { it.titlecase() } }

    private fun staleTitles(index: List<SettingsSearchEntry>): List<String> {
        val shown = titlesPassedTo(titled) + builtTitles
        return index.map { it.title }.distinct().filter { it !in shown }
    }

    @Test
    fun `the row helpers the check reads are still the ones the pages use`() {
        val missing = titled.filter { !Regex("fun (?:<[^>]+>\\s*)?$it\\(").containsMatchIn(sources) }
        assertTrue("no longer declared: $missing", missing.isEmpty())
    }

    @Test
    fun `every indexed title is a row, section or header the app shows`() {
        val stale = staleTitles(settingsSearchIndex)
        assertTrue("index titles no row, section or header shows: $stale", stale.isEmpty())
    }

    @Test
    fun `the title check catches a stale entry`() {
        // The old names of renamed rows, a row that never was, and buttons (which can't light up).
        val stale = listOf("Addon timeout", "Skip intro", "Server address", "Install", "Add Jellyfin", "No such setting")
        val found = staleTitles(stale.map { SettingsSearchEntry(it, SettingsPage.PLAYER) })
        assertEquals(stale, found)
    }

    @Test
    fun `every indexed section is a section the app shows`() {
        val sections = titlesPassedTo(listOf("SettingsSection"))
        val stale = settingsSearchIndex.mapNotNull { it.section }.distinct().filter { it !in sections }
        assertTrue("index sections no page shows: $stale", stale.isEmpty())
    }

    @Test
    fun `search matches titles first, then keywords`() {
        val results = SettingsSearch.search("amoled", ExperienceMode.ADVANCED)
        assertEquals("AMOLED Mode", results.first().title)
        assertTrue(results.any { it.title == "Pure Black Surfaces" })
        // Every word has to match somewhere.
        assertEquals("Audio passthrough", SettingsSearch.search("receiver dolby", ExperienceMode.ADVANCED).single().title)
        assertTrue(SettingsSearch.search("   ", ExperienceMode.ADVANCED).isEmpty())
    }

    @Test
    fun `essential search keeps to what essential shows`() {
        val essential = SettingsSearch.search("subtitle", ExperienceMode.ESSENTIAL)
        assertTrue(essential.isNotEmpty())
        assertTrue(essential.all { it.page == SettingsPage.PLAYBACK_BASICS })
        assertTrue(SettingsSearch.search("amoled", ExperienceMode.ESSENTIAL).isEmpty())
        assertTrue(SettingsSearch.search("increase contrast", ExperienceMode.ESSENTIAL).any { it.page == SettingsPage.APPEARANCE })
        assertFalse(SettingsSearch.search("subtitle", ExperienceMode.ADVANCED).any { it.page == SettingsPage.PLAYBACK_BASICS })
    }

    @Test
    fun `hidden pages leave search`() {
        val hidden = setOf(SettingsPage.YOUTUBE)
        assertTrue(SettingsSearch.search("dearrow", ExperienceMode.ADVANCED, hidden).none { it.page == SettingsPage.YOUTUBE })
        assertTrue(SettingsSearch.search("dearrow", ExperienceMode.ADVANCED).any { it.page == SettingsPage.YOUTUBE })
    }

    @Test
    fun `essential search leaves out hub rows for hidden pages`() {
        val essential = SettingsSearch.visibleEntries(ExperienceMode.ESSENTIAL)
        assertTrue(essential.none { it.title == "Home folders" || it.title == "Filter rows" })
        assertTrue(essential.any { it.title == "Home catalogs" && it.page == SettingsPage.HOME })
        val advanced = SettingsSearch.visibleEntries(ExperienceMode.ADVANCED)
        assertTrue(advanced.any { it.title == "Home folders" && it.page == SettingsPage.HOME })
    }

    // --- The shared catalogue (#899) ---

    @Test
    fun `the desktop's pages are the catalogue's desktop pages, in its order`() {
        assertEquals(SettingsCatalog.pages(SettingsPlatform.DESKTOP), SettingsPage.entries.map { it.id })
        assertEquals(
            SettingsCatalog.railPages(SettingsPlatform.DESKTOP),
            SettingsPage.entries.filter { it.parent == null }.map { it.id }
        )
    }

    @Test
    fun `every desktop row of the catalogue has a title, and nothing else does`() {
        val rows = SettingsCatalog.rows(SettingsPlatform.DESKTOP)
        assertEquals(rows.map { it.key }.toSet(), desktopSettingsTitles.keys)
        // A section key shows on desktop only where a desktop section has it.
        val sections = rows.mapNotNull { it.section }.filter { it in desktopSettingsSectionTitles }.toSet()
        assertEquals(sections, desktopSettingsSectionTitles.keys)
        assertEquals(rows.size, settingsSearchIndex.size)
    }

    @Test
    fun `changed only knows only rows the catalogue has`() {
        val keys = SettingsCatalog.rows(SettingsPlatform.DESKTOP).map { it.key }.toSet()
        assertEquals(emptySet<String>(), desktopSettingsChanges.keys - keys)
    }

    @Test
    fun `every row a settings page shows is in the catalogue`() {
        // Rows, toggles and choices with a literal title, on the files that draw Settings pages.
        val pageSources = File("src/main/kotlin/com/fetch/desktop/ui").listFiles().orEmpty()
            .filter { it.name in settingsPageFiles }
            .joinToString("\n") { it.readText() }
        val shown = titlesIn(pageSources, listOf("SettingsRow", "SettingsToggle", "SettingsChoice", "SettingsSegmented", "SettingsStepper", "TextRow", "ConnectedAccountRow"))
        val indexed = settingsSearchIndex.map { it.title }.toSet()
        assertEquals("rows Settings shows that search can't find", emptySet<String>(), shown - indexed - notSearchable)
    }

    /** The files that draw only Settings pages. */
    private val settingsPageFiles = setOf(
        "SettingsPlaybackPages.kt", "SettingsStreamSelectionPage.kt", "SettingsSourcesPages.kt", "SettingsHomePages.kt",
        "SettingsAboutPage.kt", "YouTubeSettingsPage.kt", "AutoPlaySettingsUi.kt", "LayoutExtrasSettings.kt",
        "PlayerExtrasSettings.kt", "TrackingOptionsUi.kt", "ThemeSettingsUi.kt", "ExperienceSettingsUi.kt"
    )

    /**
     * Rows that open a page search finds by its own name (Metadata's), and rows that report a state or
     * offer an action rather than hold a setting (About's version, player and update rows, YouTube's
     * sign-in states).
     */
    private val notSearchable = setOf(
        "TMDB", "MDBList", "Version %1\$s", "Player", "Install Fetch %1\$s with apt", "Download Fetch %1\$s",
        "Install Fetch \${update.version} with apt", "Download Fetch \${update.version}", "yt-dlp isn't installed",
        "Not on this profile", "Couldn't load your channels", "Rename"
    )

    private fun titlesIn(source: String, names: List<String>): Set<String> {
        val fn = names.joinToString("|")
        val lit = "(?:tr\\()?\"((?:[^\"\\\\]|\\\\.)*)\""
        return Regex("\\b(?:$fn)\\(\\s*(?:title\\s*=\\s*)?$lit").findAll(source)
            .map { it.groupValues[1].replace("\\\"", "\"").replace("\\$", "$") }
            .toSet()
    }
}
