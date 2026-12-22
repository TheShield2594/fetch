package com.fetch.tv.ui.screens.settings

import com.fetch.tv.R
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Keeps the shared settings catalogue true to the TV (#899): every `title = stringResource(...)` on
 * a page's files, every section title in the Layout model, and each headed playback section's own
 * title must be a TV row of that page in the catalogue ([settingsSearchIndex] is its TV rows), and
 * the catalogue must have no TV row the page doesn't show.
 */
class SettingsSearchIndexTest {

    private val screens = File("src/main/java/com/fetch/tv/ui/screens")

    private val pageFiles: Map<SettingsCategory, List<String>> = mapOf(
        SettingsCategory.PROFILES to listOf("settings/ProfileSettingsContent.kt"),
        SettingsCategory.PLAYBACK to listOf(
            "settings/EssentialPlaybackSettingsContent.kt",
            "settings/PlaybackSubtitleSettings.kt#SubtitleModeRow"
        ),
        // Several sections share a file, so each page lists the composables that draw its sections.
        SettingsCategory.PLAYBACK_PLAYER to listOf(
            "settings/PlaybackPlayerSettings.kt#PlaybackPlayerSection,PlayerPreferenceDialog,InternalPlayerEngineDialog," +
                "PlaybackPlayerInterfaceSection",
            "settings/PlaybackBufferNetworkSettings.kt"
        ),
        SettingsCategory.PLAYBACK_STREAMS to listOf(
            "settings/PlaybackAutoPlaySettings.kt#PlaybackStreamSelectionSection,AutoPlaySettingsDialogs," +
                "StreamAutoPlayModeDialog,StreamReuseLastLinkCacheDurationDialog,StreamAutoPlayProviderSelectionDialog," +
                "StreamRegexDialog",
            "settings/PlaybackStreamRankingSettings.kt"
        ),
        SettingsCategory.PLAYBACK_UP_NEXT to listOf(
            "settings/PlaybackAutoPlaySettings.kt#PlaybackUpNextSection,NextEpisodeThresholdModeDialog"
        ),
        SettingsCategory.PLAYBACK_AUDIO to listOf("settings/PlaybackAudioSettings.kt"),
        SettingsCategory.PLAYBACK_SUBTITLES to listOf("settings/PlaybackSubtitleSettings.kt"),
        SettingsCategory.PLAYBACK_VIDEO to listOf("settings/PlaybackVideoSettings.kt"),
        SettingsCategory.PLAYBACK_SKIP to listOf(
            "settings/PlaybackPlayerSettings.kt#PlaybackSkipSegmentsSection,AutoSkipToggle",
            "settings/SkipMarkerSettings.kt"
        ),
        SettingsCategory.ANIME_SKIP to listOf("settings/AnimeSkipSettingsScreen.kt"),
        SettingsCategory.ADDONS to listOf("settings/HomeAndAddonsSettingsContent.kt#AddonsSettingsContent"),
        SettingsCategory.CUSTOMISE_HOME to listOf(
            "settings/HomeAndAddonsSettingsContent.kt#CustomiseHomeSettingsContent"
        ),
        SettingsCategory.MEDIA_SERVERS to listOf(
            "settings/ContentDiscoverySettingsContent.kt",
            "settings/MediaServersSettingsScreen.kt",
            "settings/MediaServerSettingsScreen.kt"
        ),
        SettingsCategory.LIVE_TV to listOf("settings/LiveTvSettingsScreen.kt"),
        SettingsCategory.TMDB to listOf("settings/TmdbSettingsScreen.kt"),
        SettingsCategory.MDBLIST to listOf("settings/MDBListSettingsScreen.kt"),
        SettingsCategory.APPEARANCE to listOf(
            "settings/ThemeSettingsScreen.kt",
            "settings/AmbientModeSettings.kt",
            "settings/AppIconPicker.kt",
            "settings/CustomThemeEditor.kt"
        ),
        SettingsCategory.LAYOUT to listOf(
            "settings/LayoutSettingsScreen.kt",
            "settings/LayoutCardSettings.kt",
            "settings/LayoutDetailSettings.kt",
            "settings/LayoutHomeSettings.kt",
            "settings/LayoutSettingsModel.kt"
        ),
        SettingsCategory.ACCOUNT to listOf(
            "account/AccountSettingsContent.kt",
            "account/SyncBackendSection.kt#SyncBackendRow",
            "account/FetchWebsiteSection.kt"
        ),
        SettingsCategory.TRACKING to listOf("settings/TrackingSettingsScreen.kt"),
        SettingsCategory.YOUTUBE to listOf("settings/YouTubeSettingsScreen.kt"),
        SettingsCategory.CHECK_EVERYTHING to listOf("settings/CheckEverythingContent.kt"),
        SettingsCategory.PHONE to listOf("phone/PhoneHubSettingsContent.kt"),
        SettingsCategory.ADVANCED to listOf("settings/AdvancedSettingsScreen.kt"),
        SettingsCategory.ABOUT to listOf("settings/AboutScreen.kt", "settings/UpdateChannelSettings.kt")
    )

    @Test
    fun `the index holds exactly the titles each page shows`() {
        val problems = mutableListOf<String>()
        val stringIds = R.string::class.java.fields.associate { it.getInt(null) to it.name }
        pageFiles.forEach { (category, files) ->
            // A playback page is headed by its title, and each of its sections by the section's
            // when it has more than one.
            val headings = category.playbackPage
                ?.let { page -> listOf(page.title) + page.sections.filter { page.headsSections }.map { it.title } }
                .orEmpty()
                .map { stringIds.getValue(it) }
            val expected = files.flatMap { titleIds(source(it)) }.toSet() + headings
            val indexed = settingsSearchIndex[category].orEmpty().mapNotNull { stringIds[it] }.toSet()
            (expected - indexed).forEach { problems += "$category is missing R.string.$it" }
            (indexed - expected).forEach { problems += "$category lists R.string.$it, which none of its files show" }
        }
        if (problems.isNotEmpty()) {
            fail("The shared settings catalogue's TV rows are out of date:\n" + problems.joinToString("\n"))
        }
    }

    /** Sections drawn in place of the rest of their page, in Essential mode. */
    private val alternativeSections = mapOf(
        SettingsCategory.LAYOUT to "settings/LayoutHomeSettings.kt#LayoutEssentialSection"
    )

    /** Rows written twice in one function, in branches that never draw together. */
    private val exclusiveRows = mapOf(
        // One for a secondary profile, the other in the primary profile's group.
        SettingsCategory.PROFILES to setOf("stats_title")
    )

    /**
     * Search and the "changed" index find a row by its title, so two rows on one page with the same
     * title make one of them unreachable (#886). Counts each `Settings…Row(` call's own title.
     */
    @Test
    fun `no page has two rows with the same title`() {
        val problems = mutableListOf<String>()
        pageFiles.forEach { (category, files) ->
            // A section drawn instead of the rest of the page is checked on its own.
            val alternative = alternativeSections[category]
            val sources = files.map { source(it) }
            val groups = if (alternative == null) {
                listOf(sources)
            } else {
                val alternativeText = source(alternative)
                listOf(sources.map { it.replace(alternativeText, "") }, listOf(alternativeText))
            }
            groups.forEach { group ->
                val titles = group.flatMap { rowTitleIds(it) }
                titles.groupingBy { it }.eachCount()
                    .filterValues { it > 1 }.keys
                    .filterNot { it in exclusiveRows[category].orEmpty() }
                    .forEach { problems += "$category has ${titles.count { t -> t == it }} rows titled R.string.$it" }
            }
        }
        if (problems.isNotEmpty()) fail(problems.joinToString("\n"))
    }

    @Test
    fun `every page in the rail can be searched, and only those`() {
        val searchable = SettingsCategory.entries.toSet() - setOf(SettingsCategory.SEARCH, SettingsCategory.DEBUG)
        assertEquals(searchable, settingsSearchIndex.keys)
        assertEquals(searchable, pageFiles.keys)
    }

    /**
     * The text of [path], or with `file#A,B` only that of the top-level functions A and B in it: from
     * each one's declaration up to the next top-level declaration.
     */
    private fun source(path: String): String {
        val file = path.substringBefore('#')
        val text = File(screens, file).readText()
        val functions = path.substringAfter('#', "").split(',').filter { it.isNotEmpty() }
        if (functions.isEmpty()) return text
        val declarations = TOP_LEVEL.findAll(text).map { it.range.first }.toList() + text.length
        return functions.joinToString("\n") { name ->
            val start = Regex("""(?m)^(?:internal |private )?fun $name\(""").find(text)?.range?.first
                ?: error("$file has no top-level fun $name")
            text.substring(start, declarations.first { it > start })
        }
    }

    /** The string ids in each `title = stringResource(...)` call, and the first id of each enum entry. */
    private fun titleIds(source: String): List<String> {
        val ids = mutableListOf<String>()
        Regex("""\btitle\s*=\s*stringResource\(""").findAll(source).forEach { match ->
            var depth = 1
            var end = match.range.last + 1
            while (depth > 0) {
                when (source[end]) {
                    '(' -> depth++
                    ')' -> depth--
                }
                end++
            }
            ids += STRING_ID.findAll(source.substring(match.range.last + 1, end)).map { it.groupValues[1] }
        }
        ids += ENUM_TITLE.findAll(source).map { it.groupValues[1] }
        return ids
    }

    /** The title id of each `Settings…Row(` call whose `title = stringResource(R.string.…)` is its own. */
    private fun rowTitleIds(source: String): List<String> =
        ROW_CALL.findAll(source).mapNotNull { match ->
            var depth = 1
            var end = match.range.last + 1
            val start = end
            while (depth > 0 && end < source.length) {
                when (source[end]) {
                    '(' -> depth++
                    ')' -> depth--
                }
                end++
            }
            // Only the call's own arguments: skip anything nested in a lambda or inner call.
            val args = source.substring(start, end)
            OWN_TITLE.find(args)?.groupValues?.get(1)
        }.toList()

    private companion object {
        val ROW_CALL = Regex("""(?<![A-Za-z])Settings[A-Za-z]*Row\(""")
        val OWN_TITLE = Regex("""^\s*(?:[^()]*?,\s*)?title\s*=\s*stringResource\(R\.string\.([A-Za-z0-9_]+)\)""")
        val STRING_ID = Regex("""R\.string\.([A-Za-z0-9_]+)""")
        val ENUM_TITLE = Regex("""(?m)^\s*[A-Z_]+\(\s*R\.string\.([A-Za-z0-9_]+)""")
        val TOP_LEVEL = Regex("""(?m)^(?:@Composable\n)?(?:internal |private )?(?:fun|val|object|class|enum) """)
    }
}
