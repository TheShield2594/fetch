package com.fetch.desktop.ui

import androidx.compose.ui.platform.LocalFocusManager
import com.fetch.desktop.i18n.tr
import com.fetch.desktop.poster.withCustomPosterUrls
import com.fetch.desktop.poster.posterPatternFor
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import com.fetch.desktop.AppState
import com.fetch.desktop.Screen
import com.fetch.desktop.search.SearchState
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.search.SearchTypeFilter
import com.fetch.tv.domain.search.addonTypeDisplayName
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.text.style.TextOverflow

/**
 * Search across every addon catalog that takes a search and every media server signed in to, as on
 * the TV app: the best match, a row per type with each title once, and the people TMDB knows.
 */
@Composable
fun SearchScreen(state: AppState) {
    val focus = remember { FocusRequester() }
    val place = LocalPagePlace.current
    // Not when coming back to a result.
    LaunchedEffect(Unit) { if (place?.wanted == null) focus.requestFocus() }
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val search = state.search
    val query = search.query.trim()

    // The field stays put above whatever is below it, so typing never loses focus when the
    // page switches between Discover and results.
    Column(Modifier.fillMaxSize()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(start = PageGutter, end = PageGutter, top = 40.dp)
        ) {
            SearchField(
                value = search.query,
                onValueChange = search::search,
                onSubmit = { state.rememberSearch() },
                modifier = Modifier.focusRequester(focus)
            )
            // Recent searches, until you type, as on TV.
            val recent = state.settings.recentSearches
            if (query.isEmpty() && recent.isNotEmpty()) {
                RecentSearches(
                    recent,
                    onPick = search::search,
                    onRemove = state::removeRecentSearch,
                    onClear = state::clearRecentSearches
                )
            }
            if (!state.addonsLoading && !search.canSearch) {
                Text(
                    tr("None of your addons can search. Install one with a search catalog, such as Cinemeta, in Settings › Content & Discovery › Addons."),
                    color = FetchPalette.TextMuted
                )
            }
        }
        if (query.length < SearchState.MIN_LENGTH && !state.settings.discoverInSidebar) {
            // Discover's default place on the TV app: inside Search, until you type.
            DiscoverGrid(state, gridState, Modifier.fillMaxSize()) {
                fullWidthItem("discover-title") {
                    Text(tr("Discover"), style = MaterialTheme.typography.headlineSmall, color = Color.White)
                }
            }
            return@Column
        }
        val results = search.results
        // Read here, not only as the list is built: a change just before a layout could leave the list as it was,
        // a blank page where it should say the search failed.
        val searching = search.searching
        val failed = search.failed
        // People are neither movies, shows nor library titles, so a filter leaves them out.
        val people = search.people.takeIf { results.filter == SearchTypeFilter.ALL }.orEmpty()
        val posters = state.settings.layout.posterPatternFor(com.fetch.desktop.poster.CustomPosterScreen.SEARCH)
        val open: (MetaPreview) -> Unit = {
            state.rememberSearch()
            state.navigate(Screen.Detail(it))
        }
        ScrollbarBox(listState, Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = 48.dp),
                verticalArrangement = Arrangement.spacedBy(36.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                // The list holds on to its first item as others arrive. One that is always there keeps
                // results coming in above the spinner on screen; its gap is the space at the top.
                item(key = "start") { Spacer(Modifier.fillMaxWidth()) }
                if (query.length < SearchState.MIN_LENGTH) {
                    item(key = "hint") {
                        EmptyState(
                            title = "Find a movie, show or person",
                            body = "Type a title or a name. Every addon and media server that can search is asked at once.",
                            modifier = Modifier.fillMaxWidth().padding(top = 80.dp)
                        )
                    }
                    return@LazyColumn
                }
                if (results.filters.size > 1) {
                    item(key = "filters") { SearchFilters(results.filters, results.filter, onPick = { search.filter = it }) }
                }
                results.top?.let { top ->
                    item(key = "top") {
                        TopResult(listOf(top).withCustomPosterUrls(posters).first(), results.topSources, onOpen = { open(top) })
                    }
                }
                items(results.rows, key = { "type:${it.catalogId}" }) { row ->
                    MediaRowView(
                        title = searchRowTitle(row.catalogId),
                        subtitle = null,
                        items = row.items.withCustomPosterUrls(posters),
                        loading = false,
                        error = null,
                        onOpen = open,
                        showLabels = state.settings.showPosterLabels
                    )
                }
                if (people.isNotEmpty()) {
                    item(key = "people") {
                        PeopleRow(
                            tr("People"),
                            people.map { hit ->
                                PersonCard(hit.name, hit.knownFor.joinToString(", "), hit.photo) {
                                    state.rememberSearch()
                                    state.openPerson(hit.id, hit.name)
                                }
                            }
                        )
                    }
                }
                when {
                    searching -> item(key = "waiting") {
                        Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = FetchPalette.Accent, modifier = Modifier.size(28.dp))
                        }
                    }
                    results.rows.isNotEmpty() || people.isNotEmpty() -> Unit
                    failed -> item(key = "failed") {
                        EmptyState(
                            title = "Couldn’t search",
                            body = "None of your addons or media servers answered. Check your connection, then try again.",
                            modifier = Modifier.fillMaxWidth().padding(top = 80.dp)
                        )
                    }
                    results.filter != SearchTypeFilter.ALL -> item(key = "filtered") {
                        Text(tr("None of these results are in your library."), color = FetchPalette.TextMuted, modifier = Modifier.padding(horizontal = PageGutter))
                    }
                    else -> item(key = "none") {
                        EmptyState(
                            title = "No results for “$query”",
                            body = "Check the spelling, or try the original title.",
                            modifier = Modifier.fillMaxWidth().padding(top = 80.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SearchFilters(filters: List<SearchTypeFilter>, selected: SearchTypeFilter, onPick: (SearchTypeFilter) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(horizontal = PageGutter).selectableGroup()
    ) {
        filters.forEach { filter ->
            val label = when (filter) {
                SearchTypeFilter.ALL -> tr("All")
                SearchTypeFilter.MOVIES -> tr("Movies")
                SearchTypeFilter.SERIES -> tr("Series")
                SearchTypeFilter.IN_LIBRARY -> tr("In my library")
            }
            ViewChip(label, filter == selected) { onPick(filter) }
        }
    }
}

/** The best match, with a line or two about it and which addons and servers have it. */
@Composable
private fun TopResult(item: MetaPreview, sources: List<String>, onOpen: () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = PageGutter)
    ) {
        PosterCard(item, onClick = onOpen, showLabels = false)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.widthIn(max = 640.dp)) {
            Text(tr("TOP RESULT"), style = OverlineStyle, color = FetchPalette.TextMuted)
            Text(item.name, style = MaterialTheme.typography.headlineSmall, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            item.releaseInfo?.takeIf { it.isNotBlank() }?.let { Text(it, color = FetchPalette.TextSecondary, fontSize = 14.sp) }
            item.description?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = FetchPalette.TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            sourcesLine(sources)?.let { Text(it, color = FetchPalette.TextMuted, fontSize = 13.sp) }
        }
    }
}

/** "From Cinemeta, TMDB and 2 more"; null when no source has a name. */
@Composable
private fun sourcesLine(sources: List<String>): String? {
    if (sources.isEmpty()) return null
    val named = sources.take(NAMED_SOURCES).joinToString(", ")
    val more = sources.size - NAMED_SOURCES
    return if (more > 0) tr("From %1\$s and %2\$d more", named, more) else tr("From %1\$s", named)
}

private const val NAMED_SOURCES = 2

private fun searchRowTitle(typeKey: String): String = when (typeKey) {
    "movie" -> tr("Movies")
    "series" -> tr("Series")
    "other" -> tr("Other")
    else -> addonTypeDisplayName(typeKey)
}

@Composable
private fun SearchField(value: String, onValueChange: (String) -> Unit, onSubmit: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .widthIn(max = 720.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(FetchPalette.Surface)
            .border(1.dp, FetchPalette.ControlOutline, shape)
            .padding(horizontal = 22.dp, vertical = 16.dp)
    ) {
        Icon(FetchIcons.Search, contentDescription = null, tint = FetchPalette.TextSecondary, modifier = Modifier.size(24.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(tr("Search movies and shows"), color = FetchPalette.TextMuted, fontSize = 18.sp)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 18.sp),
                cursorBrush = SolidColor(FetchPalette.Accent),
                modifier = modifier.fieldArrowKeys(LocalFocusManager.current).named(tr("Search movies and shows")).fillMaxWidth().onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) {
                        onSubmit()
                        true
                    } else false
                }
            )
        }
        if (value.isNotEmpty()) {
            CircleIconButton(FetchIcons.Close, "Clear", onClick = { onValueChange("") }, size = 30.dp)
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun RecentSearches(recent: List<String>, onPick: (String) -> Unit, onRemove: (String) -> Unit, onClear: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(tr("RECENT SEARCHES"), style = OverlineStyle, color = FetchPalette.TextMuted)
            if (confirming) {
                Text(tr("Clear all?"), color = FetchPalette.TextSecondary, fontSize = 13.sp)
                SecondaryButton("Clear", onClick = { confirming = false; onClear() })
                SecondaryButton("Keep", onClick = { confirming = false })
            } else {
                Text(
                    tr("Clear"),
                    color = FetchPalette.TextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.fetchClickable(shape = RoundedCornerShape(6.dp)) { confirming = true }.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            recent.forEach { q ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(FetchPalette.Surface)
                        .fetchClickable(shape = RoundedCornerShape(50)) { onPick(q) }
                        .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                ) {
                    Text(q, color = Color.White, fontSize = 14.sp)
                    CircleIconButton(FetchIcons.Close, tr("Remove %1\$s", q), onClick = { onRemove(q) }, size = 24.dp)
                }
            }
        }
    }
}
