package com.fetch.desktop.ui

import com.fetch.desktop.SettingsPage
import com.fetch.desktop.data.ExperiencePolicy
import com.fetch.desktop.i18n.tr
import com.fetch.tv.domain.model.ExperienceMode
import com.fetch.tv.domain.settings.SettingsCatalog
import com.fetch.tv.domain.settings.SettingsPlatform
import com.fetch.tv.domain.settings.SettingsSearchCandidate
import com.fetch.tv.domain.settings.SettingsSearchMatcher

/**
 * One setting search can find: the row's [title] as its page shows it (so the row can be
 * highlighted and focused), the [page] it's on and words people might type instead. [essential]
 * marks the rows Essential mode keeps on the pages it shows only in part
 * ([ExperiencePolicy.reducedPages]). [opens] is the sub-page a row leads to (Home's rows); the
 * entry is left out wherever that page is hidden, as its row is. [key] is the row's key in the
 * shared catalogue.
 */
data class SettingsSearchEntry(
    val title: String,
    val page: SettingsPage,
    val keywords: List<String> = emptyList(),
    val section: String? = null,
    val essential: Boolean = false,
    val opens: SettingsPage? = null,
    val key: String = title
)

/**
 * Every desktop setting by page, from the shared settings catalogue (#899), so its keywords and
 * pages are the TV's too. A title is a row's title, a section's title or a page's header, as its
 * page shows it ([desktopSettingsTitles]): each of these lights up and takes focus when search
 * opens it. SettingsSearchIndexTest checks every desktop row of the catalogue has a title and
 * every title is one a row, section or header really shows.
 */
val settingsSearchIndex: List<SettingsSearchEntry> = SettingsCatalog.rows(SettingsPlatform.DESKTOP).map { row ->
    SettingsSearchEntry(
        title = desktopSettingsTitles.getValue(row.key),
        page = SettingsPage.of(row.page),
        keywords = row.keywords,
        section = row.section?.let(desktopSettingsSectionTitles::get),
        essential = SettingsPlatform.DESKTOP in row.essentialOn,
        opens = row.opens?.let(SettingsPage::of),
        key = row.key
    )
}

/**
 * Settings search, as on TV: the shared matcher (#899), where every word must appear, ignoring case
 * and accents, in the title, its page, section or keywords.
 */
object SettingsSearch {
    /**
     * The entries [query] finds among those [visible], best first: titles that start with the
     * query, then titles that contain it, then keyword and page matches. With [changedOnly], only
     * the [isChanged] ones, and then a blank query lists every changed one.
     */
    fun search(
        query: String,
        mode: ExperienceMode?,
        hidden: Set<SettingsPage> = emptySet(),
        index: List<SettingsSearchEntry> = settingsSearchIndex,
        changedOnly: Boolean = false,
        isChanged: (SettingsSearchEntry) -> Boolean = { false }
    ): List<SettingsSearchEntry> {
        val candidates = visibleEntries(mode, hidden, index).map { entry ->
            // The English and, in another language, the translated text both count.
            val places = listOfNotNull(entry.page.label, entry.page.railPage.label, entry.section)
            SettingsSearchCandidate(
                value = entry,
                titles = listOf(entry.title, tr(entry.title)).distinct(),
                places = (places + places.map(::tr)).distinct(),
                keywords = entry.keywords
            )
        }
        return SettingsSearchMatcher.results(query, candidates, changedOnly, isChanged, limit = Int.MAX_VALUE)
    }

    /**
     * What search looks through in [mode]: entries on pages the rail shows (not [hidden] ones). In Essential, pages it shows only in part keep their
     * [SettingsSearchEntry.essential] rows, as the TV's essential search.
     */
    fun visibleEntries(
        mode: ExperienceMode?,
        hidden: Set<SettingsPage> = emptySet(),
        index: List<SettingsSearchEntry> = settingsSearchIndex
    ): List<SettingsSearchEntry> = index.filter { entry ->
        ExperiencePolicy.isVisible(entry.page, mode) && entry.page !in hidden && entry.page.railPage !in hidden &&
            entry.opens.let { it == null || (ExperiencePolicy.isVisible(it, mode) && it !in hidden) } &&
            (mode != ExperienceMode.ESSENTIAL || entry.page.railPage !in ExperiencePolicy.reducedPages || entry.essential)
    }
}
