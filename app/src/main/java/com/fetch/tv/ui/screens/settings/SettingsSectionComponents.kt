@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import com.fetch.tv.ui.theme.FetchMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.runtime.Composable
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.theme.FetchTheme

internal val SettingsRowContentInset = 18.dp

internal enum class SettingsNoteTone { Info, Warning, Danger }

/**
 * The heading of a page's section, the upper of the two heading levels (#897). In-section
 * sub-headings use [SettingsSectionLabel], which is smaller, upper case and quieter.
 */
@Composable
internal fun SettingsSectionHeading(
    text: String,
    modifier: Modifier = Modifier,
    description: String? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = SettingsRowContentInset,
                end = SettingsRowContentInset,
                top = FetchTheme.spacing.lg,
                bottom = FetchTheme.spacing.xs
            ),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xxs)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            color = FetchTheme.colors.TextPrimary
        )
        if (!description.isNullOrBlank()) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = FetchTheme.colors.TextSecondary
            )
        }
    }
}

@Composable
internal fun SettingsSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    description: String? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = SettingsRowContentInset,
                end = SettingsRowContentInset,
                top = FetchTheme.spacing.md,
                bottom = FetchTheme.spacing.xxs
            ),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xxs)
    ) {
        Text(
            text = text.uppercase(LocalConfiguration.current.locales[0]),
            style = MaterialTheme.typography.labelMedium,
            letterSpacing = 1.2.sp,
            color = FetchTheme.colors.TextTertiary
        )
        if (!description.isNullOrBlank()) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = FetchTheme.colors.TextTertiary
            )
        }
    }
}

@Composable
internal fun SettingsNote(
    text: String,
    modifier: Modifier = Modifier,
    tone: SettingsNoteTone = SettingsNoteTone.Info
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = when (tone) {
            SettingsNoteTone.Info -> FetchTheme.colors.TextSecondary
            SettingsNoteTone.Warning -> FetchTheme.colors.Warning
            SettingsNoteTone.Danger -> FetchTheme.colors.Error
        },
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = SettingsRowContentInset,
                end = SettingsRowContentInset,
                top = FetchTheme.spacing.xxs,
                bottom = FetchTheme.spacing.xs
            )
    )
}

/** What an inline message reports: an action that worked, one that failed, or a plain note. */
internal enum class SettingsMessageTone { Success, Failure, Info }

/**
 * The one inline message for success and failure in Settings (#897), in place of toasts. It sits
 * under the row it is about and stays until the page clears it, so it can be read at ten feet and
 * is still there after a second press; a toast was gone in two seconds and often missed. The icon
 * carries the tone as well as the colour, and TalkBack reads it out when it appears.
 */
@Composable
internal fun SettingsInlineMessage(
    text: String,
    tone: SettingsMessageTone,
    modifier: Modifier = Modifier
) {
    val color = when (tone) {
        SettingsMessageTone.Success -> FetchTheme.colors.Success
        SettingsMessageTone.Failure -> FetchTheme.colors.Error
        SettingsMessageTone.Info -> FetchTheme.colors.TextSecondary
    }
    val icon = when (tone) {
        SettingsMessageTone.Success -> Icons.Filled.CheckCircle
        SettingsMessageTone.Failure -> Icons.Filled.Warning
        SettingsMessageTone.Info -> Icons.Filled.Info
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = SettingsRowContentInset,
                end = SettingsRowContentInset,
                top = FetchTheme.spacing.xxs,
                bottom = FetchTheme.spacing.xs
            )
            .semantics(mergeDescendants = true) {
                liveRegion = if (tone == SettingsMessageTone.Failure) LiveRegionMode.Assertive else LiveRegionMode.Polite
            },
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(FetchTheme.sizes.icons.sm)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (tone == SettingsMessageTone.Info) FetchTheme.colors.TextSecondary else color
        )
    }
}

@Composable
internal fun SettingsRailHeading(text: String, first: Boolean) {
    // Not focusable: it names the category, and only its entries can be picked.
    Text(
        text = text.uppercase(LocalConfiguration.current.locales[0]),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = FetchTheme.colors.TextTertiary,
        maxLines = 1,
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = SettingsRowContentInset,
                end = SettingsRowContentInset,
                top = if (first) FetchTheme.spacing.none else FetchTheme.spacing.md,
                bottom = FetchTheme.spacing.xs
            )
    )
}

/**
 * The one confirmation for an action that can't be undone (#900): Cancel takes focus, so OK pressed
 * by habit changes nothing, and the action itself is in the error tone. Back cancels.
 */
@Composable
internal fun SettingsConfirmDialog(
    // Not "title": a confirmation is not a row, so settings search does not list it.
    heading: String,
    message: String?,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val cancelFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { cancelFocusRequester.requestFocusAfterFrames() }
    FetchDialog(
        onDismiss = onDismiss,
        title = heading,
        subtitle = message,
        suppressFirstKeyUp = false
    ) {
        SettingsDialogActionRow {
            SettingsDialogActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss,
                modifier = Modifier.focusRequester(cancelFocusRequester)
            )
            SettingsDialogActionButton(
                text = confirmText,
                onClick = onConfirm,
                destructive = true
            )
        }
    }
}

@Composable
internal fun SettingsResetButton(
    text: String,
    confirmTitle: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {}
) {
    val shape = RoundedCornerShape(SettingsPillRadius)
    // A reset overwrites several tuned values at once and has no undo, so it asks first.
    var confirming by remember { mutableStateOf(false) }
    if (confirming) {
        SettingsConfirmDialog(
            heading = confirmTitle,
            message = stringResource(R.string.settings_reset_confirm_message),
            confirmText = stringResource(R.string.settings_reset_confirm_action),
            onConfirm = {
                confirming = false
                onConfirm()
            },
            onDismiss = { confirming = false }
        )
    }
    Button(
        onClick = { confirming = true },
        modifier = modifier.onFocusChanged { if (it.isFocused) onFocused() },
        shape = ButtonDefaults.shape(shape = shape),
        colors = ButtonDefaults.colors(
            containerColor = FetchTheme.colors.Background,
            focusedContainerColor = FetchTheme.colors.FocusBackground
        ),
        border = ButtonDefaults.border(
            focusedBorder = Border(
                border = FetchTheme.focusRing.border(),
                shape = shape
            )
        ),
        scale = ButtonDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.RestartAlt,
                contentDescription = null,
                tint = FetchTheme.colors.TextSecondary,
                modifier = Modifier.size(FetchTheme.sizes.icons.sm)
            )
            Spacer(modifier = Modifier.width(FetchTheme.spacing.sm))
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = FetchTheme.colors.TextPrimary
            )
        }
    }
}

/**
 * Rows that only mean something while a parent switch is on. The one rule (#897): they are hidden
 * while it is off, rather than some pages dimming them and others hiding them, and they grow in and
 * out beneath it. Under Reduce motion they appear and disappear at once.
 */
@Composable
internal fun SettingsDependentRows(
    visible: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    val fullMotion = FetchTheme.fullMotion
    val durations = FetchMotion.tokens.durations
    AnimatedVisibility(
        visible = visible,
        enter = if (fullMotion) {
            expandVertically(tween(durations.enter)) + fadeIn(tween(durations.enter))
        } else {
            EnterTransition.None
        },
        exit = if (fullMotion) {
            shrinkVertically(tween(durations.exit)) + fadeOut(tween(durations.exit))
        } else {
            ExitTransition.None
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(SettingsPageItemSpacing), content = content)
    }
}
