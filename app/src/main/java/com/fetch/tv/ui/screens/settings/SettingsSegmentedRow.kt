package com.fetch.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.focusGroup
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.ui.theme.FetchTheme

/** One choice of a [SettingsSegmentedRow]. */
internal data class SettingsSegment<T>(val value: T, val label: String)

/**
 * A setting with two to four options, chosen in place (#900): its title, the options as chips
 * side by side, and [subtitle] under them, which can describe the chosen option. Left and Right
 * move between options and OK picks one, with no dialog to open and close.
 */
@Composable
internal fun <T> SettingsSegmentedRow(
    title: String,
    options: List<SettingsSegment<T>>,
    selected: T,
    onSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true
) {
    val contentAlpha = if (enabled) 1f else SettingsDisabledContentAlpha
    Column(
        modifier = modifier
            .settingsRowTarget(title)
            .settingsPreviewSource(title, subtitle, value = options.firstOrNull { it.value == selected }?.label)
            .fillMaxWidth()
            .padding(horizontal = SettingsRowContentInset, vertical = FetchTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = FetchTheme.colors.TextPrimary.copy(alpha = contentAlpha)
        )
        Row(
            modifier = Modifier.focusRestorer().focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
        ) {
            options.forEach { option ->
                SettingsChoiceChip(
                    label = option.label,
                    selected = option.value == selected,
                    onClick = { if (enabled && option.value != selected) onSelected(option.value) },
                    enabled = enabled
                )
            }
        }
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = FetchTheme.colors.TextSecondary.copy(alpha = contentAlpha),
                maxLines = settingsRowSubtitleMaxLines(otherwise = Int.MAX_VALUE),
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
