package com.fetch.tv.ui.screens.settings

import com.fetch.tv.R
import com.fetch.tv.domain.settings.SettingsCatalog
import com.fetch.tv.domain.settings.SettingsGroup
import com.fetch.tv.domain.settings.SettingsPlatform
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The TV follows the shared settings catalogue (#899): its pages, their names and its rows' titles. */
class SettingsCatalogTitlesTest {

    private val stringNames = R.string::class.java.fields.associate { it.getInt(null) to it.name }

    /** The English of every string, from the default resources. */
    private val english: Map<String, String> by lazy {
        File("src/main/res/values").listFiles { f -> f.extension == "xml" }.orEmpty()
            .flatMap { file -> STRING.findAll(file.readText()).map { it.groupValues[1] to it.groupValues[2] } }
            .toMap()
    }

    @Test
    fun `the TV's pages are the catalogue's TV pages, in its order`() {
        // A hub has no page of its own: the TV lists its pages instead.
        assertEquals(
            SettingsCatalog.pages(SettingsPlatform.TV).filterNot { it.isHub },
            SettingsCategory.entries.mapNotNull { it.page }
        )
    }

    @Test
    fun `every page and heading is called what the catalogue calls it`() {
        val problems = mutableListOf<String>()
        SettingsCatalog.pages(SettingsPlatform.TV).forEach { page ->
            val id = tvSettingsPageTitles[page]
            val name = id?.let { stringNames[it] }?.let(english::get)
            if (!name.equals(page.englishName, ignoreCase = true)) {
                problems += "$page is \"$name\" on TV, \"${page.englishName}\" in the catalogue"
            }
        }
        SettingsGroup.entries.forEach { group ->
            val name = tvSettingsGroupTitles[group]?.let { stringNames[it] }?.let(english::get)
            if (!name.equals(group.englishName, ignoreCase = true)) {
                problems += "$group is \"$name\" on TV, \"${group.englishName}\" in the catalogue"
            }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun `a playback page is headed by its catalogue name`() {
        SettingsCategory.entries.forEach { category ->
            val playbackPage = category.playbackPage ?: return@forEach
            assertEquals("$category", tvSettingsPageTitles[category.page], playbackPage.title)
        }
    }

    @Test
    fun `every TV row and section has a title, named by its key, and nothing else does`() {
        val rows = SettingsCatalog.rows(SettingsPlatform.TV)
        val sections = rows.mapNotNull { it.section }.filter { it in english }
        assertEquals(
            (rows.map { it.key } + sections).toSet(),
            tvSettingsTitles.keys
        )
        tvSettingsTitles.forEach { (key, id) -> assertEquals(key, stringNames[id]) }
    }

    private companion object {
        val STRING = Regex("""<string name="([A-Za-z0-9_]+)"[^>]*>([^<]*)</string>""")
    }
}
