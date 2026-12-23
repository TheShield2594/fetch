package com.fetch.desktop.ui

import androidx.compose.ui.semantics.Role
import com.fetch.desktop.i18n.tr
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.AppState
import com.fetch.desktop.Screen
import com.fetch.desktop.SettingsPage
import kotlinx.coroutines.delay

/**
 * Settings search's state: what's typed, whether only changed settings are listed, the row a
 * result opened (lit up and focused on its page), and Ctrl+F's requests to focus the field. One
 * window, so one of each.
 */
object SettingsSearchState {
    var query by mutableStateOf("")

    /** "Changed only" (#899, as on TV): list only rows that differ from their default. */
    var changedOnly by mutableStateOf(false)

    /** Whether results show in place of the page: something is typed, or Changed only is on. */
    val showingResults: Boolean get() = query.isNotBlank() || changedOnly
    var highlight by mutableStateOf<Pair<SettingsPage, String>?>(null)
    var focusRequests by mutableIntStateOf(0)
        private set

    /** Whether the search field has keyboard focus, for Down to go into the results. */
    var fieldFocused by mutableStateOf(false)
        internal set

    /** The first search result's row, focused by Down from the field. */
    val firstResult = FocusRequester()

    /** Opens the first search result (Enter in the field); null while there is none. */
    internal var openFirst: (() -> Unit)? = null

    /** Ctrl+F while in Settings. */
    fun requestFocus() {
        focusRequests++
    }

    fun open(state: AppState, entry: SettingsSearchEntry) {
        query = ""
        changedOnly = false
        highlight = entry.page to entry.title
        state.navigate(Screen.Settings(entry.page))
    }
}

/**
 * The title of the row, section or page header to light up on the page showing, if search
 * opened it.
 */
val LocalSettingsHighlight = compositionLocalOf<String?> { null }

/**
 * Whether [title] is what search opened. Rows pass their English title; a sub-page header passes
 * its title already translated, so that counts too.
 */
@Composable
internal fun settingsRowHighlighted(title: String): Boolean {
    val wanted = LocalSettingsHighlight.current ?: return false
    return wanted.equals(title, ignoreCase = true) || tr(wanted).equals(title, ignoreCase = true)
}

/**
 * Scrolls a highlighted row into view, gives it keyboard focus (#899: the row itself, or a
 * section's first row, as on TV) and tints it with the accent, fading after a moment. Must come
 * before the row's own focus target in the modifier chain, which it does in every row helper.
 */
internal fun Modifier.settingsHighlight(on: Boolean): Modifier = if (!on) this else composed {
    val requester = remember { BringIntoViewRequester() }
    val focus = remember { FocusRequester() }
    var lit by remember { mutableStateOf(true) }
    val alpha by animateFloatAsState(if (lit) 0.22f else 0f, tween(600))
    LaunchedEffect(Unit) {
        delay(120)
        runCatching { requester.bringIntoView() }
        // A header or a row without a control of its own has nothing to take focus: the request
        // goes to the first thing inside it that can, or nowhere.
        runCatching { focus.requestFocus() }
        delay(2_200)
        lit = false
    }
    bringIntoViewRequester(requester).focusRequester(focus).background(FetchPalette.Accent.copy(alpha = alpha))
}

/** The search field at the top of the Settings rail. Escape clears it. */
@Composable
internal fun SettingsSearchField(modifier: Modifier = Modifier) {
    val focus = remember { FocusRequester() }
    val requests = SettingsSearchState.focusRequests
    LaunchedEffect(requests) { if (requests > 0) runCatching { focus.requestFocus() } }
    val query = SettingsSearchState.query
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(FetchPalette.Background)
            .border(1.dp, if (query.isNotEmpty()) FetchPalette.AccentText else FetchPalette.ControlOutline, RoundedCornerShape(10.dp))
            .fetchFocusRing(SettingsSearchState.fieldFocused, RoundedCornerShape(10.dp))
            .heightIn(min = 40.dp)
            .padding(horizontal = 10.dp)
    ) {
        Icon(FetchIcons.Search, contentDescription = null, tint = FetchPalette.TextMuted, modifier = Modifier.size(18.dp))
        BasicTextField(
            value = query,
            onValueChange = { SettingsSearchState.query = it.take(80) },
            singleLine = true,
            textStyle = TextStyle(color = FetchPalette.TextPrimary, fontSize = 14.sp, fontFamily = fontFamilyFor(FetchPalette.Font)),
            cursorBrush = SolidColor(FetchPalette.Accent),
            decorationBox = { field ->
                Box {
                    if (query.isEmpty()) Text(tr("Search settings"), maxLines = 1, color = FetchPalette.TextMuted, fontSize = 14.sp)
                    field()
                }
            },
            modifier = Modifier.named(tr("Search settings")).weight(1f).focusRequester(focus)
                .onFocusChanged { SettingsSearchState.fieldFocused = it.isFocused }
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when {
                        event.key == Key.Escape && SettingsSearchState.query.isNotEmpty() -> {
                            SettingsSearchState.query = ""
                            true
                        }
                        // Enter opens the first result, without a trip to the mouse.
                        (event.key == Key.Enter || event.key == Key.NumPadEnter) && SettingsSearchState.query.isNotBlank() ->
                            SettingsSearchState.openFirst?.let { it(); true } ?: false
                        else -> false
                    }
                }
        )
    }
}

/** "Changed only", under the search field: lists the settings that differ from their default. */
@Composable
internal fun SettingsChangedOnlyToggle(modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val on = SettingsSearchState.changedOnly
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .fetchFocusRing(interaction, RoundedCornerShape(10.dp))
            .hoverable(interaction)
            .onOff(on)
            .clickable(interactionSource = interaction, indication = null, role = Role.Checkbox) { SettingsSearchState.changedOnly = !on }
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(tr("Changed only"), color = if (on) FetchPalette.TextPrimary else FetchPalette.TextSecondary, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Box(
            Modifier.size(16.dp).clip(RoundedCornerShape(4.dp))
                .background(if (on) FetchPalette.Accent else Color.Transparent)
                .border(1.dp, if (on) FetchPalette.AccentText else FetchPalette.ControlOutline, RoundedCornerShape(4.dp))
        )
    }
}

/** Search results in place of the page: each opens its page with the row lit up and focused. */
@Composable
internal fun SettingsSearchResults(state: AppState, results: List<SettingsSearchEntry>) {
    val query = SettingsSearchState.query.trim()
    val empty = when {
        results.isNotEmpty() -> null
        query.isEmpty() -> "No setting differs from its default."
        else -> "No settings match “$query”."
    }
    PageHeader(if (SettingsSearchState.changedOnly) "Changed settings" else "Search", subtitle = empty)
    androidx.compose.runtime.DisposableEffect(results.firstOrNull()) {
        SettingsSearchState.openFirst = results.firstOrNull()?.let { first -> { SettingsSearchState.open(state, first) } }
        onDispose { SettingsSearchState.openFirst = null }
    }
    if (results.isEmpty()) return
    SettingsSection(null) {
        results.forEachIndexed { index, entry ->
            SearchResultRow(
                entry,
                onClick = { SettingsSearchState.open(state, entry) },
                modifier = if (index == 0) Modifier.focusRequester(SettingsSearchState.firstResult) else Modifier
            )
        }
    }
}

@Composable
private fun SearchResultRow(entry: SettingsSearchEntry, onClick: () -> Unit, modifier: Modifier = Modifier) {
    // Not a SettingsRow, so a result never lights up as a search target itself.
    val where = listOfNotNull(entry.page.railPage.group, entry.page.railPage.label, entry.page.label.takeIf { entry.page.parent != null }, entry.section)
        .distinct()
        .joinToString(" › ") { tr(it) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(if (hovered) FetchPalette.TextPrimary.copy(alpha = 0.05f) else Color.Transparent)
            .fetchFocusRing(interaction, RoundedCornerShape(12.dp))
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(tr(entry.title), color = FetchPalette.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(where, color = FetchPalette.TextMuted, fontSize = 13.sp)
        }
        Icon(FetchIcons.ChevronRight, contentDescription = null, tint = FetchPalette.TextMuted)
    }
}
