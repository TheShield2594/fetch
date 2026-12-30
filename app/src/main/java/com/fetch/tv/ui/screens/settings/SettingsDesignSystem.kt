@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import com.fetch.tv.ui.theme.FetchTheme

import androidx.annotation.RawRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.Border
import kotlinx.coroutines.launch
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardBorder
import androidx.tv.material3.CardColors
import androidx.tv.material3.CardScale
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.components.FocusMarqueeText
import com.fetch.tv.ui.util.contentTextDirection
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import com.fetch.tv.ui.screens.library.destructiveButtonColors
import com.fetch.tv.ui.theme.FetchComponents
import com.fetch.tv.ui.theme.FetchRadii
import com.fetch.tv.ui.theme.FetchSizes
import com.fetch.tv.ui.util.rememberRawSvgPainter

internal val SettingsPillRadius = FetchRadii.tokens.full
internal val SettingsSecondaryCardRadius = FetchComponents.tokens.settings.secondaryCardRadius
internal val SettingsRailItemHeight = FetchComponents.tokens.settings.railItemHeight
internal val SettingsRowMinHeight = FetchSizes.tokens.settings.rowMinHeight

/** Disabled rows stay focusable so the D-pad can stop on them; this dims them instead. */
internal const val SettingsDisabledContentAlpha = 0.4f

/**
 * Lines a row title or value gets before it is cut off. Focus raises the limit, so a long or
 * translated name can be read in full on the row that has focus, while a runaway name still
 * can't grow the row taller than the screen.
 */
internal fun settingsRowTextMaxLines(focused: Boolean): Int = if (focused) 6 else 2

/**
 * Marks a row that holds several options side by side. Without it, moving into the row uses a
 * geometric search and lands on whichever option sits nearest the full width row above, which is
 * the middle one. With it, coming back to the row takes the option last used, and anything else
 * takes [fallbackOption], which callers point at the first option.
 *
 * The fallback has to be named. Left at the default it hands the choice back to the same geometric
 * search, which puts focus in the middle again.
 */
internal fun Modifier.settingsOptionRow(fallbackOption: FocusRequester): Modifier = this
    .focusRestorer(fallbackOption)
    .focusGroup()

internal fun settingsRowShape(): RoundedCornerShape = RoundedCornerShape(SettingsPillRadius)

internal fun settingsTallRowShape(): RoundedCornerShape = RoundedCornerShape(SettingsSecondaryCardRadius)

/**
 * A focused row fills in as well as taking the ring (#897): at ten feet a thin ring on a pill is
 * easy to lose in a long list, a filled row is not. The ring stays, for high contrast.
 */
@Composable
internal fun settingsRowColors(): CardColors = CardDefaults.colors(
    containerColor = FetchTheme.colors.Background,
    focusedContainerColor = FetchTheme.colors.FocusBackground
)

/**
 * A focused row also grows a little (#897), so it lifts off the list as well as filling in. The
 * theme's subtle focus scale, small enough that a full-width row stays inside the pane; none under
 * Reduce motion, where the fill and the ring carry focus on their own.
 */
@Composable
internal fun settingsRowScale(): CardScale = CardDefaults.scale(
    focusedScale = if (FetchTheme.fullMotion) FetchTheme.focus.subtleScale else 1f,
    pressedScale = 1f
)

@Composable
internal fun settingsRowBorder(
    contentAlpha: Float = 1f,
    shape: RoundedCornerShape = settingsRowShape()
): CardBorder = CardDefaults.border(
    focusedBorder = Border(
        border = FetchTheme.focusRing.border(alpha = contentAlpha),
        shape = shape
    )
)

/**
 * Focus ring for the option cards in settings pickers. A selected option already carries the
 * focus fill, so without a ring of its own it looks the same with or without focus.
 */
@Composable
internal fun settingsOptionCardBorder(
    shape: RoundedCornerShape = RoundedCornerShape(FetchRadii.tokens.sm)
): CardBorder = settingsRowBorder(shape = shape)

internal object SettingsTestTags {
    const val ROW_ICON = "settings_row_icon"
}

@Composable
private fun SettingsRowLeadingIcon(
    icon: ImageVector,
    enabled: Boolean,
    focused: Boolean
) {
    val contentAlpha = if (enabled) 1f else SettingsDisabledContentAlpha
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = (if (focused && enabled) FetchTheme.colors.TextPrimary else FetchTheme.colors.TextSecondary)
            .copy(alpha = contentAlpha),
        modifier = Modifier
            .size(FetchTheme.spacing.xl)
            .testTag(SettingsTestTags.ROW_ICON)
    )
}

internal data class SettingsPickerOption<T>(
    val value: T,
    val title: String,
    val description: String? = null,
    val trailing: String? = null,
    val titleFontFamily: FontFamily? = null
)

/**
 * What the rail and the pane sit in. No surface of its own (#897): rows lie flat on the screen's
 * background, set apart by headings and spacing, so a page has at most one surface level (a
 * focused row's fill, or a page's own panel) rather than pills on a card on the background.
 */
@Composable
internal fun SettingsWorkspaceSurface(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier.padding(FetchComponents.tokens.settings.workspacePadding),
        content = content
    )
}

@Composable
internal fun SettingsRailButton(
    title: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocused: () -> Unit = {},
    icon: ImageVector? = null,
    rawIconRes: Int? = null,
    suppressSelectedVisual: Boolean = false
) {
    var isFocused by remember { mutableStateOf(false) }
    val railShape = RoundedCornerShape(SettingsPillRadius)
    val appliedModifier = if (focusRequester != null) {
        modifier.focusRequester(focusRequester)
    } else {
        modifier
    }
    val showSelected = isSelected && !suppressSelectedVisual

    Card(
        onClick = onClick,
        modifier = appliedModifier
            .padding(top = FetchTheme.spacing.xxs, bottom = FetchTheme.spacing.xxs)
            .fillMaxWidth()
            .heightIn(min = SettingsRailItemHeight)
            .onFocusChanged { state ->
                val nowFocused = state.isFocused
                if (isFocused != nowFocused) {
                    isFocused = nowFocused
                    if (nowFocused) onFocused()
                }
            },
        // Selected without focus is a quiet fill with no ring; focus is the row treatment, the
        // focus fill with the ring (#897), so the two no longer look alike.
        colors = CardDefaults.colors(
            containerColor = if (showSelected) FetchTheme.colors.BackgroundCard else FetchTheme.colors.Background,
            focusedContainerColor = FetchTheme.colors.FocusBackground
        ),
        border = CardDefaults.border(
            border = Border.None,
            focusedBorder = Border(
                border = FetchTheme.focusRing.border(),
                shape = railShape
            )
        ),
        shape = CardDefaults.shape(railShape),
        scale = settingsRowScale()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = SettingsRailItemHeight)
                .clearAndSetSemantics {
                    contentDescription = title
                    role = Role.Tab
                    this.selected = isSelected
                },
            contentAlignment = Alignment.CenterStart
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = FetchTheme.spacing.lg),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (rawIconRes != null) {
                        Image(
                            painter = rememberRawSvgPainter(rawIconRes),
                            contentDescription = null,
                            modifier = Modifier.size(FetchTheme.sizes.icons.sm),
                            contentScale = ContentScale.Fit,
                            colorFilter = ColorFilter.tint(
                                if (isSelected || isFocused) FetchTheme.colors.TextPrimary else FetchTheme.colors.TextSecondary
                            )
                        )
                    } else if (icon != null) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (isSelected || isFocused) FetchTheme.colors.TextPrimary else FetchTheme.colors.TextSecondary,
                            modifier = Modifier.size(FetchTheme.sizes.icons.sm)
                        )
                    }

                    if (rawIconRes != null || icon != null) {
                        Spacer(modifier = Modifier.width(FetchTheme.spacing.sm))
                    }

                    FocusMarqueeText(
                        text = title,
                        focused = isFocused,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = if (isSelected || isFocused) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = if (isSelected || isFocused) FetchTheme.colors.TextPrimary else FetchTheme.colors.TextSecondary,
                    )
                }

                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = FetchTheme.colors.TextTertiary,
                    modifier = Modifier.size(FetchTheme.sizes.icons.sm)
                )
            }
        }
    }
}

@Composable
internal fun SettingsGroupCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    /** A live sample in the preview panel for the rows in this group (#898). */
    previewSample: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    if (previewSample != null) {
        SettingsPreviewSample(sample = previewSample) {
            SettingsGroupCard(modifier = modifier, title = title, subtitle = subtitle, content = content)
        }
        return
    }
    Column(
        modifier = modifier
            // A title names the card's rows as a whole, so landing on it lands on its first row.
            .settingsRowTarget(title)
            .fillMaxWidth()
            // Flat on the workspace surface (#897): the title and the spacing group the rows,
            // instead of a bordered card inside a bordered card.
            .padding(vertical = FetchTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
    ) {
        // A group's title is the lower of the two heading levels (#897), so it reads as part of
        // the section above it ([SettingsSectionHeading]) rather than as a second one.
        if (!title.isNullOrBlank()) {
            SettingsSectionLabel(text = title, description = subtitle)
        } else if (!subtitle.isNullOrBlank()) {
            SettingsNote(text = subtitle)
        }
        content()
    }
}

@Composable
internal fun SettingsToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    titleTrailingIcon: ImageVector? = null,
    titleTrailingIconTint: Color = FetchTheme.colors.TextPrimary,
    expandSubtitleOnFocus: Boolean = false
) {
    val contentAlpha = if (enabled) 1f else SettingsDisabledContentAlpha
    var isFocused by remember { mutableStateOf(false) }

    Card(
        onClick = {
            if (enabled) onToggle()
        },
        modifier = modifier
            .settingsRowTarget(title)
            .settingsPreviewSource(title, subtitle, checked = checked)
            .fillMaxWidth()
            .heightIn(min = SettingsRowMinHeight)
            .semantics {
                if (!enabled) disabled()
                role = Role.Switch
                toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
            }
            .onFocusChanged { state -> isFocused = state.isFocused },
        colors = settingsRowColors(),
        border = settingsRowBorder(contentAlpha),
        shape = CardDefaults.shape(settingsRowShape()),
        scale = settingsRowScale()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = FetchTheme.spacing.lg, vertical = FetchTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyLarge,
                        color = FetchTheme.colors.TextPrimary.copy(alpha = contentAlpha),
                        maxLines = settingsRowTextMaxLines(isFocused),
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (titleTrailingIcon != null) {
                        Spacer(modifier = Modifier.width(FetchTheme.spacing.sm))
                        Icon(
                            imageVector = titleTrailingIcon,
                            contentDescription = null,
                            tint = titleTrailingIconTint.copy(alpha = contentAlpha),
                            modifier = Modifier.size(FetchTheme.spacing.lg)
                        )
                    }
                }
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(FetchTheme.spacing.xxs))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = FetchTheme.colors.TextSecondary.copy(alpha = contentAlpha),
                        maxLines = settingsRowSubtitleMaxLines(
                            if (expandSubtitleOnFocus && isFocused) 8 else SETTINGS_ROW_SUBTITLE_MAX_LINES
                        ),
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(FetchTheme.spacing.md))
            SettingsTogglePill(
                checked = checked,
                enabled = enabled
            )
        }
    }
}

@Composable
internal fun SettingsActionRow(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    value: String? = null,
    onClick: () -> Unit,
    onFocused: () -> Unit = {},
    enabled: Boolean = true,
    trailingIcon: ImageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
    titleTrailingIcon: ImageVector? = null,
    titleTrailingIconTint: Color = FetchTheme.colors.TextPrimary,
    leadingIcon: ImageVector? = null,
    @RawRes leadingRawIconRes: Int? = null,
    leadingArtworkSize: Dp = FetchTheme.spacing.xl,
    valueColor: Color = FetchTheme.colors.TextSecondary
) {
    val contentAlpha = if (enabled) 1f else SettingsDisabledContentAlpha
    var isFocused by remember { mutableStateOf(false) }

    Card(
        onClick = { if (enabled) onClick() },
        modifier = modifier
            .settingsRowTarget(title)
            .settingsPreviewSource(title, subtitle, value = value)
            .padding(top = FetchTheme.spacing.xxs, bottom = FetchTheme.spacing.xxs)
            .fillMaxWidth()
            .semantics {
                if (!enabled) disabled()
                role = Role.Button
            }
            .onFocusChanged { state ->
                val nowFocused = state.isFocused
                if (isFocused != nowFocused) {
                    isFocused = nowFocused
                    if (nowFocused) onFocused()
                }
            },
        colors = settingsRowColors(),
        border = settingsRowBorder(contentAlpha),
        shape = CardDefaults.shape(settingsRowShape()),
        scale = settingsRowScale()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = SettingsRowMinHeight)
                .padding(horizontal = FetchTheme.spacing.lg, vertical = FetchTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (leadingRawIconRes != null) {
                Image(
                    painter = rememberRawSvgPainter(leadingRawIconRes, leadingArtworkSize),
                    contentDescription = null,
                    modifier = Modifier
                        .size(leadingArtworkSize)
                        .alpha(contentAlpha),
                    contentScale = ContentScale.Fit
                )
                Spacer(modifier = Modifier.width(FetchTheme.spacing.lg))
            } else if (leadingIcon != null) {
                SettingsRowLeadingIcon(icon = leadingIcon, enabled = enabled, focused = isFocused)
                Spacer(modifier = Modifier.width(FetchTheme.spacing.lg))
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyLarge,
                        color = FetchTheme.colors.TextPrimary.copy(alpha = contentAlpha),
                        maxLines = settingsRowTextMaxLines(isFocused),
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (titleTrailingIcon != null) {
                        Spacer(modifier = Modifier.width(FetchTheme.spacing.sm))
                        Icon(
                            imageVector = titleTrailingIcon,
                            contentDescription = null,
                            tint = titleTrailingIconTint.copy(alpha = contentAlpha),
                            modifier = Modifier.size(FetchTheme.spacing.lg)
                        )
                    }
                }
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(FetchTheme.spacing.xxs))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = FetchTheme.colors.TextSecondary.copy(alpha = contentAlpha),
                        maxLines = settingsRowSubtitleMaxLines(),
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (!value.isNullOrBlank()) {
                Spacer(modifier = Modifier.width(FetchTheme.spacing.md))
                Text(
                    text = value,
                    style = MaterialTheme.typography.labelLarge,
                    color = valueColor.copy(alpha = contentAlpha),
                    maxLines = settingsRowTextMaxLines(isFocused),
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = FetchTheme.sizes.settings.valueMaxWidth)
                )
            }

            Spacer(modifier = Modifier.width(FetchTheme.spacing.md))
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = FetchTheme.colors.TextTertiary.copy(alpha = contentAlpha),
                modifier = Modifier.size(FetchTheme.sizes.icons.sm)
            )
        }
    }
}

@Composable
internal fun <T> SettingsSingleChoiceDialog(
    title: String,
    options: List<SettingsPickerOption<T>>,
    selectedValue: T,
    onOptionSelected: (T) -> Unit,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    width: Dp = 420.dp,
    maxHeight: Dp = 320.dp,
    /**
     * Each option's letter for the letter jump, or null for rows outside the A to Z part. With it,
     * fast-forward / rewind (and page or channel up / down) move to the next or previous letter, so a
     * long list doesn't need a press per row (#901).
     */
    jumpLetters: List<Char?>? = null
) {
    val focusRequester = remember { FocusRequester() }
    val jumpScope = rememberCoroutineScope()
    var currentIndex by remember { mutableIntStateOf(0) }
    val focusedIndex = options.indexOfFirst { it.value == selectedValue }
        .let { if (it >= 0) it else 0 }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = focusedIndex)
    // Keyed by value, not position, so a dialog used as an action list (each pick removes its
    // row, as Hidden from Up Next does) keeps the other rows' identity; focus then moves to the
    // row that took the picked one's place instead of being lost with it (#887).
    val itemKeys = settingsChoiceKeys(options.map { it.value })
    val rowRequesters = remember { mutableMapOf<String, FocusRequester>() }
    fun rowRequester(key: String) = rowRequesters.getOrPut(key) { FocusRequester() }
    var pendingFocusIndex by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(focusedIndex) {
        focusRequester.requestFocusAfterFrames()
    }
    LaunchedEffect(itemKeys) {
        val index = pendingFocusIndex ?: return@LaunchedEffect
        pendingFocusIndex = null
        val key = itemKeys.getOrNull(index.coerceAtMost(itemKeys.lastIndex)) ?: return@LaunchedEffect
        rowRequester(key).requestFocusAfterFrames(frames = 1)
    }

    FetchDialog(
        onDismiss = onDismiss,
        title = title,
        subtitle = subtitle,
        width = width,
        suppressFirstKeyUp = false,
        scrollable = true
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .onPreviewKeyEvent { event ->
                    val letters = jumpLetters ?: return@onPreviewKeyEvent false
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val forward = when (event.key) {
                        Key.MediaFastForward, Key.PageDown, Key.ChannelDown -> true
                        Key.MediaRewind, Key.PageUp, Key.ChannelUp -> false
                        else -> return@onPreviewKeyEvent false
                    }
                    val target = letterJumpTarget(letters, currentIndex, forward) ?: return@onPreviewKeyEvent true
                    val key = itemKeys.getOrNull(target) ?: return@onPreviewKeyEvent true
                    jumpScope.launch {
                        listState.scrollToItem(target)
                        rowRequester(key).requestFocusAfterFrames(frames = 1)
                    }
                    true
                }
        ) {
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
                contentPadding = PaddingValues(vertical = FetchTheme.spacing.xs)
            ) {
                itemsIndexed(
                    items = options,
                    key = { index, _ -> itemKeys[index] }
                ) { index, option ->
                    val isSelected = option.value == selectedValue
                    Card(
                        onClick = {
                            pendingFocusIndex = index
                            onOptionSelected(option.value)
                        },
                        modifier = Modifier
                            .semantics {
                                role = Role.RadioButton
                                selected = isSelected
                            }
                            .fillMaxWidth()
                            .then(if (index == focusedIndex) Modifier.focusRequester(focusRequester) else Modifier)
                            .focusRequester(rowRequester(itemKeys[index]))
                            .onFocusChanged { if (it.isFocused) currentIndex = index },
                        colors = CardDefaults.colors(
                            containerColor = if (isSelected) FetchTheme.colors.FocusBackground else FetchTheme.colors.BackgroundCard,
                            focusedContainerColor = FetchTheme.colors.FocusBackground
                        ),
                        border = settingsOptionCardBorder(),
                        shape = CardDefaults.shape(RoundedCornerShape(FetchTheme.radii.sm)),
                        scale = CardDefaults.scale(focusedScale = 1f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(FetchTheme.spacing.lg),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = option.title,
                                    color = FetchTheme.colors.TextPrimary,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontFamily = option.titleFontFamily
                                )
                                if (!option.description.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(FetchTheme.spacing.xs))
                                    Text(
                                        text = option.description,
                                        color = FetchTheme.colors.TextSecondary,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                            if (!option.trailing.isNullOrBlank()) {
                                Spacer(modifier = Modifier.width(FetchTheme.spacing.md))
                                Text(
                                    text = option.trailing,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FetchTheme.colors.TextSecondary
                                )
                            }
                            if (isSelected) {
                                Spacer(modifier = Modifier.width(FetchTheme.spacing.md))
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null, // The row says it.
                                    tint = FetchTheme.colors.TextPrimary,
                                    modifier = Modifier.size(FetchTheme.sizes.settings.rowIcon)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun <T> SettingsMultiChoiceDialog(
    title: String,
    options: List<SettingsPickerOption<T>>,
    selectedValues: List<T>,
    onValuesSelected: (List<T>) -> Unit,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    width: Dp = 520.dp,
    maxHeight: Dp = 420.dp,
    maxSelections: Int? = null,
    /**
     * The selection is a ranking: Save returns values in the order they were picked (starting
     * from [selectedValues]' order) and each selected row shows its rank, instead of returning
     * them in [options] order.
     */
    ordered: Boolean = false
) {
    val focusRequester = remember { FocusRequester() }
    val selected = remember(selectedValues) { mutableStateListOf<T>().also { it.addAll(selectedValues) } }
    // A pick past [maxSelections] says why it did nothing, instead of being ignored (#888).
    var limitReached by remember { mutableStateOf(false) }
    val firstSelectedIndex = options.indexOfFirst { option -> selectedValues.contains(option.value) }
        .let { if (it >= 0) it else 0 }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = firstSelectedIndex)

    LaunchedEffect(firstSelectedIndex) {
        focusRequester.requestFocusAfterFrames()
    }

    FetchDialog(
        onDismiss = onDismiss,
        title = title,
        subtitle = subtitle,
        width = width,
        suppressFirstKeyUp = false,
        scrollable = true
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight),
            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
            ) {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
                    contentPadding = PaddingValues(vertical = FetchTheme.spacing.xs)
                ) {
                    itemsIndexed(
                        items = options,
                        key = { index, option -> "$index-${option.value}" }
                    ) { index, option ->
                        val isSelected = selected.contains(option.value)
                        Card(
                            onClick = {
                                if (isSelected) {
                                    selected.remove(option.value)
                                    limitReached = false
                                } else if (maxSelections == null || selected.size < maxSelections) {
                                    selected.add(option.value)
                                } else {
                                    limitReached = true
                                }
                            },
                            modifier = Modifier
                                .semantics {
                                    role = Role.Checkbox
                                    toggleableState = ToggleableState(isSelected)
                                }
                                .fillMaxWidth()
                                .then(if (index == firstSelectedIndex) Modifier.focusRequester(focusRequester) else Modifier),
                            colors = CardDefaults.colors(
                                containerColor = if (isSelected) FetchTheme.colors.FocusBackground else FetchTheme.colors.BackgroundCard,
                                focusedContainerColor = FetchTheme.colors.FocusBackground
                            ),
                            border = settingsOptionCardBorder(),
                            shape = CardDefaults.shape(RoundedCornerShape(FetchTheme.radii.sm)),
                            scale = CardDefaults.scale(focusedScale = 1f)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(FetchTheme.spacing.lg),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = option.title,
                                        color = FetchTheme.colors.TextPrimary,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontFamily = option.titleFontFamily
                                    )
                                    if (!option.description.isNullOrBlank()) {
                                        Spacer(modifier = Modifier.height(FetchTheme.spacing.xs))
                                        Text(
                                            text = option.description,
                                            color = FetchTheme.colors.TextSecondary,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                                if (isSelected && ordered) {
                                    val rank = selected.indexOf(option.value) + 1
                                    val rankDescription = stringResource(R.string.cd_selected_rank, rank)
                                    Spacer(modifier = Modifier.width(FetchTheme.spacing.md))
                                    Text(
                                        text = rank.toString(),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = FetchTheme.colors.TextPrimary,
                                        modifier = Modifier.semantics {
                                            contentDescription = rankDescription
                                        }
                                    )
                                } else if (isSelected) {
                                    Spacer(modifier = Modifier.width(FetchTheme.spacing.md))
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null, // The row says it.
                                        tint = FetchTheme.colors.TextPrimary,
                                        modifier = Modifier.size(FetchTheme.sizes.settings.rowIcon)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (limitReached && maxSelections != null) {
                SettingsInputErrorText(
                    pluralStringResource(R.plurals.settings_multi_choice_limit, maxSelections, maxSelections)
                )
            }
            // Cancel, Clear, Save, as the text dialog has; Back is Cancel (#900).
            SettingsDialogActionRow {
                SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
                SettingsDialogActionButton(
                    text = stringResource(R.string.action_clear),
                    onClick = {
                        selected.clear()
                        limitReached = false
                    }
                )
                SettingsDialogActionButton(
                    text = stringResource(R.string.action_save),
                    onClick = { onValuesSelected(multiChoiceResult(options.map { it.value }, selected, ordered)) },
                    primary = true
                )
            }
        }
    }
}

/**
 * Lazy-list keys for choice rows: one per distinct value, so a row keeps its identity when rows
 * before it go away. Values whose text repeats fall back to position keys, which stay unique.
 */
internal fun <T> settingsChoiceKeys(values: List<T>): List<String> {
    val texts = values.map { it.toString() }
    return if (texts.toSet().size == texts.size) {
        texts.map { "v:$it" }
    } else {
        texts.mapIndexed { index, text -> "$index-$text" }
    }
}

/**
 * What a multi-choice dialog saves: in [options] order, or for an [ordered] dialog in the order
 * picked. Before ordered mode, a ranked list such as preferred languages was re-sorted into
 * [options] order on every save (#885).
 */
internal fun <T> multiChoiceResult(options: List<T>, selected: List<T>, ordered: Boolean): List<T> =
    if (ordered) selected.distinct() else options.filter { selected.contains(it) }

/**
 * An input error shown under the field in a settings dialog. It stays until the caller clears it,
 * which callers do when the user edits the field, unlike a toast that is gone in two seconds.
 */
@Composable
internal fun SettingsInputErrorText(message: String?) {
    if (message.isNullOrBlank()) return
    Text(
        text = message,
        color = FetchTheme.colors.Error,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
}

@Composable
internal fun SettingsDialogActionRow(
    horizontalAlignment: Alignment.Horizontal = Alignment.End,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm, horizontalAlignment),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
internal fun SettingsDialogActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    // Remove, Disconnect and the like: drawn in the error tone so they don't pass for Save.
    destructive: Boolean = false
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        colors = if (destructive) {
            destructiveButtonColors()
        } else {
            ButtonDefaults.colors(
                containerColor = if (primary) FetchTheme.colors.FocusBackground else FetchTheme.colors.BackgroundCard,
                contentColor = FetchTheme.colors.TextPrimary
            )
        }
    ) {
        Text(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun SettingsChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    /** Off: dimmed, announced as disabled, and OK does nothing. */
    enabled: Boolean = true
) {
    var isFocused by remember { mutableStateOf(false) }

    Card(
        onClick = { if (enabled) onClick() },
        modifier = modifier
            .alpha(if (enabled) 1f else SettingsDisabledContentAlpha)
            .onFocusChanged { state ->
                val nowFocused = state.isFocused
                if (isFocused != nowFocused) {
                    isFocused = nowFocused
                    if (nowFocused) onFocused()
                }
            }
            .semantics {
                this.selected = selected
                role = Role.RadioButton
                if (!enabled) disabled()
            },
        colors = CardDefaults.colors(
            // Rows lie on the screen background now (#897), so an unpicked chip takes the quiet
            // card fill to still read as a control, and focus fills in as a row does.
            containerColor = if (selected) FetchTheme.colors.FocusRing.copy(alpha = 0.2f) else FetchTheme.colors.BackgroundCard,
            focusedContainerColor = if (selected) FetchTheme.colors.FocusRing.copy(alpha = 0.2f) else FetchTheme.colors.FocusBackground
        ),
        border = CardDefaults.border(
            // The ring means focus and nothing else: the check marks the picked chip, so both
            // states show at once (#1742).
            border = Border.None,
            focusedBorder = Border(
                border = FetchTheme.focusRing.border(),
                shape = RoundedCornerShape(SettingsPillRadius)
            )
        ),
        shape = CardDefaults.shape(RoundedCornerShape(SettingsPillRadius)),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = FetchTheme.spacing.lg, vertical = FetchTheme.spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    // The chip itself already says it is selected.
                    contentDescription = null,
                    tint = FetchTheme.colors.TextPrimary,
                    modifier = Modifier.size(FetchTheme.spacing.lg)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    textDirection = label.contentTextDirection()
                ),
                color = if (selected || isFocused) FetchTheme.colors.TextPrimary else FetchTheme.colors.TextSecondary
            )
        }
    }
}

@Composable
private fun SettingsTogglePill(
    checked: Boolean,
    enabled: Boolean
) {
    val alpha = if (enabled) 1f else 0.35f
    val trackShape = RoundedCornerShape(SettingsPillRadius)
    // On fills the track with the accent and gives the knob the accent's content colour. Off
    // leaves the track unfilled, outlined in the border grey, with a grey knob. So on and off
    // differ by accent against the row fill (at least 4:1 in every built-in theme) and by knob
    // colour, not only by where the knob sits. A grey off fill sat within 1.1:1 of the accent.
    val trackColor = if (checked) FetchTheme.colors.Secondary.copy(alpha = alpha) else Color.Transparent
    val outlineColor = if (checked) Color.Transparent else FetchTheme.colors.Border.copy(alpha = alpha)
    val knobColor = if (checked) {
        FetchTheme.colors.OnSecondary.copy(alpha = alpha)
    } else {
        FetchTheme.colors.TextSecondary.copy(alpha = alpha)
    }
    Box(
        modifier = Modifier
            .width(FetchTheme.sizes.settings.switchWidth)
            .height(FetchTheme.spacing.xl)
            .clip(trackShape)
            .background(trackColor)
            .border(FetchTheme.spacing.xxs, outlineColor, trackShape)
            .padding(FetchTheme.spacing.xs),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .size(FetchTheme.spacing.lg)
                .clip(CircleShape)
                .background(knobColor)
        )
    }
}
