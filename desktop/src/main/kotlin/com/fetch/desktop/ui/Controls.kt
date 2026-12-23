package com.fetch.desktop.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape

/** One choice in a [FilterDropdown]. */
data class DropdownOption<T>(val value: T, val label: String)

/**
 * A pill showing "Label: Value ▾" that opens a menu of [options], like the TV app's filter and
 * picker rows.
 */
@Composable
fun <T> FilterDropdown(
    label: String,
    selected: T,
    options: List<DropdownOption<T>>,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Select",
    /** Off for labels that mustn't be translated, such as each language in its own name. */
    translateOptions: Boolean = true,
    /**
     * Whether the menu is open, for a row that opens it itself ([SettingsChoice]): the row is
     * then the one keyboard stop, and the pill inside it isn't a second.
     */
    openState: MutableState<Boolean>? = null
) {
    val shownLabel = tr(label)
    val optionLabel: (DropdownOption<T>) -> String = { if (translateOptions) tr(it.label) else it.label }
    val ownOpen = remember { mutableStateOf(false) }
    var open by openState ?: ownOpen
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val current = options.firstOrNull { it.value == selected }?.let(optionLabel) ?: tr(placeholder)
    Box(modifier) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(if (hovered || open) FetchPalette.TextPrimary.copy(alpha = 0.18f) else FetchPalette.TextPrimary.copy(alpha = 0.08f))
                .border(1.dp, if (open) FetchPalette.TextPrimary else Color.Transparent, RoundedCornerShape(50))
                .fetchFocusRing(interaction, RoundedCornerShape(50))
                .hoverable(interaction)
                .focusProperties { canFocus = openState == null }
                .clickable(interactionSource = interaction, indication = null, role = Role.Button) { open = true }
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(start = 16.dp, end = 10.dp, top = 9.dp, bottom = 9.dp)
        ) {
            if (shownLabel.isNotEmpty()) Text("$shownLabel:", color = FetchPalette.TextMuted, fontSize = 14.sp)
            Text(current, color = FetchPalette.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Icon(FetchIcons.ArrowDown, contentDescription = null, tint = FetchPalette.TextSecondary, modifier = Modifier.size(18.dp))
        }
        // One per option, so the menu can open on the current value and typing can jump to one.
        val items = remember(options.size) { List(options.size) { FocusRequester() } }
        val labels = options.map(optionLabel)
        var typed by remember { mutableStateOf("") }
        var typedAt by remember { mutableStateOf(0L) }
        var at by remember { mutableStateOf(-1) }
        LaunchedEffect(open) {
            if (!open) return@LaunchedEffect
            typed = ""
            at = options.indexOfFirst { it.value == selected }
            // Once the menu is laid out: a long list (years) opens at the value it has.
            withFrameNanos { }
            items.getOrNull(at)?.let { runCatching { it.requestFocus() } }
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = FetchPalette.SurfaceRaised,
            modifier = Modifier.heightIn(max = 420.dp).onPreviewKeyEvent { event ->
                // Type-ahead: letters and digits jump to the first option that starts with them.
                val char = event.utf16CodePoint.takeIf { event.isPlainKeyDown() && it > 0 }?.toChar()
                if (char == null || !char.isLetterOrDigit()) return@onPreviewKeyEvent false
                val now = System.currentTimeMillis()
                typed = if (now - typedAt > 900) char.toString() else typed + char
                typedAt = now
                typeAheadMatch(labels, typed, at)?.let { index ->
                    at = index
                    runCatching { items[index].requestFocus() }
                }
                true
            }
        ) {
            options.forEachIndexed { index, option ->
                val isSelected = option.value == selected
                FetchMenuItem(
                    selected = isSelected,
                    modifier = Modifier.focusRequester(items[index]).onFocusChanged { if (it.isFocused) at = index },
                    text = {
                        Text(
                            optionLabel(option),
                            color = if (isSelected) FetchPalette.AccentText else FetchPalette.TextPrimary,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    },
                    onClick = {
                        open = false
                        onSelect(option.value)
                    }
                )
            }
        }
    }
}

/**
 * One choice in a dropdown menu, with the keyboard's ring; Material's own is a faint tint.
 * [selected] says whether it is the current one; null for an action.
 */
@Composable
fun FetchMenuItem(text: @Composable () -> Unit, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean? = null) {
    val interaction = remember { MutableInteractionSource() }
    DropdownMenuItem(text = text, onClick = onClick, interactionSource = interaction, modifier = modifier.choice(selected).then(if (selected == null) Modifier.semantics { role = Role.Button } else Modifier).fetchFocusRing(interaction))
}

/** A page heading with an optional line under it, as at the top of Library and Discover. */
@Composable
fun PageHeader(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    SettingsPreviewHeaderReport(title, subtitle)
    // A settings page's header lights up when search opened the page by it.
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier.settingsHighlight(settingsRowHighlighted(title))) {
        Text(tr(title), style = MaterialTheme.typography.headlineLarge, color = FetchPalette.TextPrimary)
        if (subtitle != null) Text(tr(subtitle), color = FetchPalette.TextSecondary)
    }
}

/**
 * A grid of posters that fills the width, with a scrollbar. [header] sits above the posters and
 * spans the whole width; [footer] below them.
 */
@Composable
fun PosterGrid(
    items: List<MetaPreview>,
    state: LazyGridState,
    onOpen: (MetaPreview) -> Unit,
    modifier: Modifier = Modifier,
    showLabels: Boolean = true,
    header: (LazyGridScope.() -> Unit)? = null,
    footer: (LazyGridScope.() -> Unit)? = null
) {
    RestoreScroll(state)
    val style = LocalCardStyle.current
    val shape = style.shapeFor(items.groupingBy { it.posterShape }.eachCount().maxByOrNull { it.value }?.key ?: PosterShape.POSTER)
    Box(modifier) {
        LazyVerticalGrid(
            state = state,
            columns = GridCells.Adaptive(style.size(shape).width),
            contentPadding = PaddingValues(start = PageGutter, end = PageGutter, top = 40.dp, bottom = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            header?.invoke(this)
            items(items, key = { "${it.apiType}:${it.id}" }) { item ->
                PosterCard(item, onClick = { onOpen(item) }, shape = shape, showLabels = showLabels, fillWidth = true)
            }
            footer?.invoke(this)
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(state),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 6.dp, horizontal = 4.dp)
        )
    }
}

/** A grid item that spans every column. */
fun LazyGridScope.fullWidthItem(key: Any, content: @Composable () -> Unit) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }
}

// --- Settings rows ---

/** A titled block of settings rows. */
@Composable
fun SettingsSection(title: String?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    // The section search opened by its title scrolls into view and lights up, as a row does.
    val highlighted = title != null && settingsRowHighlighted(title)
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth()
            .then(if (highlighted) Modifier.clip(RoundedCornerShape(14.dp)) else Modifier)
            .settingsHighlight(highlighted)
    ) {
        if (title != null) {
            Text(tr(title).uppercase(), style = OverlineStyle, color = FetchPalette.TextMuted, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(FetchPalette.Surface)
        ) { content() }
    }
}

/** One row: a title, an optional description and a control on the right. */
@Composable
fun SettingsRow(
    title: String,
    description: String? = null,
    onClick: (() -> Unit)? = null,
    /** Keys for the focused row, before Settings' own arrows: a choice row's Left and Right. True when used. */
    onKey: ((KeyEvent) -> Boolean)? = null,
    /** The description is an error (a failed check), shown in the error colour. */
    descriptionIsError: Boolean = false,
    /** For an on/off row, whether it is on: the preview panel tells its default from it (#898). */
    previewChecked: Boolean? = null,
    /**
     * For a row that picks a value, the value as shown (translated): a screen reader reads it with
     * the title and says it when it changes. Not as a combo box, which Orca reads out twice.
     */
    value: String? = null,
    trailing: @Composable () -> Unit = {}
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    // The preview panel beside the page shows the row under the pointer or with keyboard focus.
    SettingsPreviewReport(title, description, previewChecked, active = hovered || focused)
    // The row Settings search jumped to scrolls into view and lights up for a moment.
    val highlighted = settingsRowHighlighted(title)
    if (value != null) AnnounceChanges(value, enabled = focused)
    AnnounceChanges(if (descriptionIsError) description?.let { tr(it) } else null)
    val said = listOfNotNull(tr(title), value, description?.let { tr(it) }).joinToString(", ")
    SettingsRowLayout(
        modifier = Modifier
            .fillMaxWidth()
            .settingsHighlight(highlighted)
            .background(if (hovered && onClick != null) FetchPalette.TextPrimary.copy(alpha = 0.05f) else Color.Transparent)
            .fetchFocusRing(interaction, RoundedCornerShape(12.dp))
            .hoverable(interaction)
            .then(if (onKey != null) Modifier.onKeyEvent(onKey) else Modifier)
            .then(
                when {
                    previewChecked != null -> Modifier.onOff(previewChecked, Role.Switch)
                    value != null -> Modifier.semantics(mergeDescendants = true) {
                        contentDescription = said
                        role = Role.Button
                    }
                    else -> Modifier
                }
            )
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
                        .pointerHoverIcon(PointerIcon.Hand)
                } else if (onKey != null) {
                    // A stepper: a keyboard stop for its arrows, with nothing to click.
                    Modifier.focusable(interactionSource = interaction)
                } else Modifier
            )
            .padding(horizontal = 20.dp, vertical = 14.dp),
        trailing = { CompositionLocalProvider(LocalSettingName provides tr(title), content = trailing) }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(tr(title), color = FetchPalette.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            if (description != null) {
                Text(
                    tr(description),
                    color = if (descriptionIsError) FetchPalette.Error else FetchPalette.TextMuted,
                    fontSize = 13.sp,
                    // The panel beside the page shows it in full.
                    maxLines = settingsDescriptionMaxLines(),
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * [label] with [trailing] at its right, or under it when that would leave the label a sliver:
 * large text, or a narrow window (#1754).
 */
@Composable
private fun SettingsRowLayout(modifier: Modifier, trailing: @Composable () -> Unit, label: @Composable () -> Unit) {
    val least = LabelLeastWidth.withText()
    Layout(
        content = {
            Box { label() }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) { trailing() }
        },
        modifier = modifier
    ) { (text, control), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val controlPlaced = control.measure(loose)
        val gap = if (controlPlaced.width > 0) 16.dp.roundToPx() else 0
        val left = constraints.maxWidth - controlPlaced.width - gap
        val under = gap > 0 && left < minOf(least.roundToPx(), text.maxIntrinsicWidth(Constraints.Infinity))
        val width = if (under) constraints.maxWidth else left
        val textPlaced = text.measure(Constraints(minWidth = width, maxWidth = width))
        if (under) {
            val between = 10.dp.roundToPx()
            layout(constraints.maxWidth, textPlaced.height + between + controlPlaced.height) {
                textPlaced.placeRelative(0, 0)
                controlPlaced.placeRelative(0, textPlaced.height + between)
            }
        } else {
            val height = maxOf(textPlaced.height, controlPlaced.height)
            layout(constraints.maxWidth, height) {
                textPlaced.placeRelative(0, (height - textPlaced.height) / 2)
                controlPlaced.placeRelative(constraints.maxWidth - controlPlaced.width, (height - controlPlaced.height) / 2)
            }
        }
    }
}

/** What a setting's title and description get before its control goes under them. */
private val LabelLeastWidth = 180.dp

@Composable
fun SettingsToggle(title: String, description: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
    SettingsRow(title, description, onClick = { onChange(!checked) }, previewChecked = checked) {
        Switch(
            checked = checked,
            // The row is the control: one keyboard stop, and one switch to a screen reader.
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = FetchPalette.OnAccent,
                checkedTrackColor = FetchPalette.Accent,
                uncheckedThumbColor = FetchPalette.TextSecondary,
                uncheckedTrackColor = FetchPalette.SurfaceHigh,
                uncheckedBorderColor = FetchPalette.Outline
            )
        )
    }
}

/** A row whose value is picked from a menu. */
@Composable
fun <T> SettingsChoice(
    title: String,
    description: String? = null,
    selected: T,
    options: List<DropdownOption<T>>,
    translateOptions: Boolean = true,
    onSelect: (T) -> Unit
) {
    // The row is the keyboard stop: Enter opens the menu, Left and Right step through the values
    // as on the TV app. At either end the arrow is left alone, so Left goes on to the rail.
    val open = remember { mutableStateOf(false) }
    SettingsRow(
        title,
        description,
        onClick = { open.value = true },
        onKey = stepKey(options, selected, onSelect),
        value = options.firstOrNull { it.value == selected }?.let { if (translateOptions) tr(it.label) else it.label } ?: tr("Select")
    ) {
        FilterDropdown(label = "", selected = selected, options = options, onSelect = onSelect, translateOptions = translateOptions, openState = open)
    }
}

/** Toggle chips for picking several values; [ordered] numbers them in the order picked. */
@Composable
fun <T> ChipPicker(
    options: List<DropdownOption<T>>,
    selected: List<T>,
    onChange: (List<T>) -> Unit,
    ordered: Boolean = false
) {
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp).padding(bottom = 12.dp)
    ) {
        options.forEach { option ->
            val index = selected.indexOf(option.value)
            val on = index >= 0
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            Text(
                if (on && ordered) "${index + 1}. ${tr(option.label)}" else tr(option.label),
                fontSize = 14.sp,
                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                color = if (on) FetchPalette.OnAccent else FetchPalette.TextPrimary,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        when {
                            on -> FetchPalette.Accent
                            hovered -> FetchPalette.TextPrimary.copy(alpha = 0.16f)
                            else -> FetchPalette.TextPrimary.copy(alpha = 0.07f)
                        }
                    )
                    .fetchFocusRing(interaction, RoundedCornerShape(50))
                    .hoverable(interaction)
                    .onOff(on)
                    .clickable(interactionSource = interaction, indication = null, role = Role.Checkbox) {
                        onChange(if (on) selected - option.value else selected + option.value)
                    }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            )
        }
    }
}
