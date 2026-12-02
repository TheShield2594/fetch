package com.fetch.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.screens.account.InputField
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.domain.settings.SettingsCatalogRow
import com.fetch.tv.domain.settings.SettingsGroup
import com.fetch.tv.domain.settings.SettingsSearchCandidate
import com.fetch.tv.domain.settings.SettingsSearchMatcher

/** One setting that can be searched for: its title, which is also its row's key, and the page that has it. */
internal data class SettingsSearchEntry(val category: SettingsCategory, val title: String)

/**
 * Settings search's results (#899): the query is typed in the field at the top of the rail, and a
 * result opens the page that has it, focused on that setting. Titles, page and section names and
 * the catalogue's keywords all match, through the matcher the desktop app uses too. Only pages
 * the rail shows are searched.
 */
@Composable
internal fun SettingsSearchContent(
    visibleCategories: List<SettingsCategory>,
    index: Map<SettingsCategory, List<SettingsCatalogRow>>,
    query: String,
    changedOnly: Boolean,
    onChangedOnlyChange: (Boolean) -> Unit,
    changedSettings: Set<SettingsSearchKey>,
    pageTitle: @Composable (SettingsCategory) -> String,
    groupTitle: @Composable (SettingsGroup) -> String,
    onOpen: (SettingsSearchEntry) -> Unit,
    initialFocusRequester: FocusRequester?
) {
    val resources = LocalResources.current
    // Page and category names, resolved once per page rather than once per result.
    val pageNames = visibleCategories.associateWith { pageTitle(it) }
    val groupNames = SettingsGroup.entries.associateWith { groupTitle(it) }
    val candidates = remember(visibleCategories, index, resources, pageNames) {
        visibleCategories.flatMap { category ->
            index[category].orEmpty().map { row ->
                val title = resources.getString(tvSettingsTitles.getValue(row.key))
                val section = row.section?.let { tvSettingsTitles[it] }?.let(resources::getString)
                SettingsSearchCandidate(
                    value = SettingsSearchEntry(category, title),
                    titles = listOf(title),
                    places = listOfNotNull(pageNames[category], section),
                    keywords = row.keywords
                )
            }
        }
    }
    val changedEntries = remember(changedSettings, resources) {
        changedSettings.mapTo(HashSet()) { key -> SettingsSearchEntry(key.category, resources.getString(key.title)) }
    }
    val results = remember(query, candidates, changedOnly, changedEntries) {
        SettingsSearchMatcher.results(query, candidates, changedOnly, isChanged = { it in changedEntries })
    }
    val paths = visibleCategories.mapNotNull { category ->
        val group = category.group ?: return@mapNotNull null
        category to stringResource(R.string.settings_search_path, groupNames.getValue(group), pageNames.getValue(category))
    }.toMap()

    val note = when {
        query.isBlank() && !changedOnly -> stringResource(R.string.settings_search_prompt)
        results.isEmpty() && query.isBlank() -> stringResource(R.string.settings_search_changed_empty)
        results.isEmpty() -> stringResource(R.string.settings_search_empty, query.trim())
        else -> null
    }
    SettingsLazyPage(
        title = stringResource(R.string.settings_search_title),
        subtitle = stringResource(R.string.settings_search_subtitle),
        state = note?.let { SettingsPageState.Empty(it) } ?: SettingsPageState.Content,
        pinnedContent = {
            SettingsToggleRow(
                title = stringResource(R.string.settings_search_changed_only),
                subtitle = stringResource(R.string.settings_search_changed_only_sub),
                checked = changedOnly,
                onToggle = { onChangedOnlyChange(!changedOnly) },
                modifier = if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester) else Modifier
            )
        }
    ) {
        items(results, key = { "${it.category}:${it.title}" }) { result ->
            SettingsActionRow(
                title = result.title,
                subtitle = paths[result.category],
                onClick = { onOpen(result) }
            )
        }
    }
}

/**
 * The search field at the top of the rail (#899), in place of a Search page in it: focusing it
 * shows the results in the pane, and typing narrows them. [onEditingChange] says whether the text
 * itself has focus, so the rail leaves its arrows to the text while it does.
 */
@Composable
internal fun SettingsRailSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onFocused: () -> Unit,
    onEditingChange: (Boolean) -> Unit,
    onImeAction: () -> Unit,
    focusRequester: FocusRequester?,
    modifier: Modifier = Modifier
) {
    InputField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = stringResource(R.string.settings_search_hint),
        onImeAction = onImeAction,
        modifier = modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { state ->
                if (state.hasFocus) onFocused()
                onEditingChange(state.hasFocus && !state.isFocused)
            }
    )
}
