package com.fetch.tv.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.Border
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.FilterChip
import androidx.tv.material3.FilterChipDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.ui.theme.FetchTheme

/**
 * Fetch's chip: a filter or a choice in a row of options (search type filters, source filters,
 * genres). It draws exactly as the Sources screen's addon chips do, so chips look the same on the
 * detail page, in Search and on Sources: a card fill with a hairline edge at rest, a light wash
 * with a white edge when selected, and the white Highlight fill and the ring only when focused, so
 * the current choice and the chip the remote is on never look alike. Selection is also announced.
 */
@Composable
fun FetchChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    focusEnabled: Boolean = true,
    onFocusChanged: (Boolean) -> Unit = {}
) {
    FetchChipSurface(
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        focusEnabled = focusEnabled,
        onFocusChanged = onFocusChanged
    ) { contentColor ->
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * [FetchChip]'s container with any content, for chips that show more than one label (a filter's
 * name and value, see [FetchFilterChip]). [content] gets the colour to draw in.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun FetchChipSurface(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** False keeps the chip on screen but out of D-pad focus (while a grid restores its focus). */
    focusEnabled: Boolean = true,
    onFocusChanged: (Boolean) -> Unit = {},
    content: @Composable (Color) -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val shape = FetchTheme.shapes.chip
    // Focus alone fills the chip white. A selected chip at rest is a light wash with white text
    // and a white edge, so the current filter and the chip the remote is on never look alike.
    val textColor = when {
        isFocused -> FetchTheme.colors.OnHighlight
        selected -> FetchTheme.colors.OnSelectedContainer
        else -> FetchTheme.colors.TextSecondary
    }
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .pointerClickable(enabled = enabled && focusEnabled, onClick = onClick)
            .focusProperties { canFocus = focusEnabled }
            .semantics { this.selected = selected }
            .onFocusChanged {
                isFocused = it.isFocused
                onFocusChanged(it.isFocused)
            },
        colors = FilterChipDefaults.colors(
            containerColor = FetchTheme.colors.BackgroundCard,
            focusedContainerColor = FetchTheme.colors.Highlight,
            selectedContainerColor = FetchTheme.colors.SelectedContainer,
            focusedSelectedContainerColor = FetchTheme.colors.Highlight,
            contentColor = textColor,
            focusedContentColor = textColor,
            selectedContentColor = textColor,
            focusedSelectedContentColor = textColor
        ),
        border = FilterChipDefaults.border(
            border = FetchFocusSpec.restingBorder(shape),
            focusedBorder = FetchFocusSpec.border(shape, FetchTheme.colors.Highlight),
            selectedBorder = Border(
                border = BorderStroke(FetchTheme.strokes.medium, FetchTheme.colors.OnSelectedContainer),
                shape = shape
            ),
            focusedSelectedBorder = FetchFocusSpec.border(shape, FetchTheme.colors.Highlight)
        ),
        shape = FilterChipDefaults.shape(shape = shape),
        // Chips sit in rows only a small gap apart and can be wide ("Rating  Any rating ⌄"); the
        // default 1.1x focus growth pushes a focused chip over its neighbours. The focus fill and
        // border already mark focus, so grow only slightly.
        scale = FilterChipDefaults.scale(
            focusedScale = FetchTheme.focus.subtleScale,
            focusedSelectedScale = FetchTheme.focus.subtleScale
        )
    ) {
        content(textColor)
    }
}
