@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.fetch.tv.updater.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.fetch.tv.BuildConfig
import com.fetch.tv.R
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.updater.UpdateUiState
import com.fetch.tv.updater.model.AppUpdate
import kotlinx.coroutines.launch

@Composable
internal fun UpdateReleaseNotesDialog(
    update: AppUpdate,
    onDismiss: () -> Unit
) {
    MarkdownTextDialog(
        title = stringResource(R.string.update_release_notes),
        subtitle = update.title,
        markdown = update.notes.ifBlank { stringResource(R.string.update_no_release_notes) },
        onDismiss = onDismiss
    )
}

/**
 * The release notes of the version installed now (#902), for About and for the "What's new"
 * card's "See everything". Call loadInstalledNotes before showing it.
 */
@Composable
internal fun InstalledReleaseNotesDialog(
    state: UpdateUiState,
    onDismiss: () -> Unit
) {
    MarkdownTextDialog(
        title = stringResource(R.string.about_whats_new_in, BuildConfig.VERSION_NAME),
        subtitle = null,
        markdown = when {
            state.installedNotes != null -> state.installedNotes.orEmpty()
                .ifBlank { stringResource(R.string.update_no_release_notes) }
            state.installedNotesFailed -> stringResource(R.string.servers_error_unreachable)
            else -> "…"
        },
        onDismiss = onDismiss
    )
}

/**
 * Shown once, the first time Fetch opens on a new version: up to three plain lines, OK or Back
 * to close, and "See everything" for the full release notes.
 */
@Composable
internal fun WhatsNewDialog(
    lines: List<String>,
    onSeeEverything: () -> Unit,
    onDismiss: () -> Unit
) {
    val okFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        okFocusRequester.requestFocusAfterFrames()
    }

    FetchDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.about_whats_new_in, BuildConfig.VERSION_NAME),
        width = FetchTheme.sizes.settings.textDialogWidth
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
            lines.forEach { line ->
                Text(
                    text = "•  $line",
                    style = MaterialTheme.typography.bodyLarge,
                    color = FetchTheme.colors.TextPrimary
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
        ) {
            Button(
                onClick = onDismiss,
                modifier = Modifier.focusRequester(okFocusRequester),
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.Secondary,
                    focusedContainerColor = FetchTheme.colors.SecondaryVariant,
                    contentColor = FetchTheme.colors.OnSecondary,
                    focusedContentColor = FetchTheme.colors.OnSecondaryVariant
                ),
                shape = ButtonDefaults.shape(RoundedCornerShape(FetchTheme.radii.full))
            ) {
                Text(stringResource(R.string.whats_new_ok))
            }

            Button(
                onClick = onSeeEverything,
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.BackgroundCard,
                    focusedContainerColor = FetchTheme.colors.FocusBackground,
                    contentColor = FetchTheme.colors.TextPrimary,
                    focusedContentColor = FetchTheme.colors.Primary
                ),
                shape = ButtonDefaults.shape(RoundedCornerShape(FetchTheme.radii.full))
            ) {
                Text(stringResource(R.string.whats_new_see_everything))
            }
        }
    }
}

/**
 * Markdown in a dialog, one focus stop that Up and Down scroll, with a thumb showing how far
 * through it is: release notes, and the privacy policy read on the TV (#902).
 */
@Composable
internal fun MarkdownTextDialog(
    title: String,
    subtitle: String?,
    markdown: String,
    onDismiss: () -> Unit
) {
    val notesFocusRequester = remember { FocusRequester() }
    val scrollState = rememberScrollState()
    val coroutineScope = rememberCoroutineScope()
    var isFocused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(FetchTheme.radii.md)
    val focusRingColor = FetchTheme.colors.FocusRing

    LaunchedEffect(Unit) {
        notesFocusRequester.requestFocusAfterFrames()
    }

    FetchDialog(
        onDismiss = onDismiss,
        title = title,
        subtitle = subtitle,
        width = 680.dp,
        suppressFirstKeyUp = false
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .clip(shape)
                .background(FetchTheme.colors.BackgroundCard)
                .onFocusChanged { isFocused = it.isFocused }
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) {
                        false
                    } else {
                        when (event.key) {
                            Key.DirectionDown -> {
                                if (scrollState.value < scrollState.maxValue) {
                                    coroutineScope.launch { scrollState.animateScrollBy(160f) }
                                }
                                true
                            }
                            Key.DirectionUp -> {
                                if (scrollState.value > 0) {
                                    coroutineScope.launch { scrollState.animateScrollBy(-160f) }
                                }
                                true
                            }
                            else -> false
                        }
                    }
                }
                .focusRequester(notesFocusRequester)
                .focusable()
                .drawWithContent {
                    drawContent()
                    val maxScroll = scrollState.maxValue.toFloat()
                    if (maxScroll > 0f) {
                        val thumbHeight = (size.height / (maxScroll + size.height) * size.height)
                            .coerceAtLeast(32.dp.toPx())
                        val thumbOffset = scrollState.value / maxScroll * (size.height - thumbHeight)
                        drawRoundRect(
                            color = focusRingColor.copy(alpha = if (isFocused) 0.85f else 0.35f),
                            topLeft = Offset(size.width - 6.dp.toPx(), thumbOffset),
                            size = Size(3.dp.toPx(), thumbHeight),
                            cornerRadius = CornerRadius(2.dp.toPx())
                        )
                    }
                }
                .padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.sm)
                .verticalScroll(scrollState)
        ) {
            Markdown(
                content = markdown,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = FetchTheme.spacing.sm),
                colors = markdownColor(text = FetchTheme.colors.TextSecondary),
                typography = markdownTypography(
                    paragraph = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                    h1 = MaterialTheme.typography.titleLarge.copy(color = FetchTheme.colors.TextPrimary),
                    h2 = MaterialTheme.typography.titleMedium.copy(color = FetchTheme.colors.TextPrimary),
                    h3 = MaterialTheme.typography.bodyLarge.copy(color = FetchTheme.colors.TextPrimary)
                )
            )
        }
    }
}

@Composable
internal fun UpdateUnknownSourcesDialog(
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val settingsFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        settingsFocusRequester.requestFocusAfterFrames()
    }

    FetchDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.update_title),
        subtitle = stringResource(R.string.update_unknown_sources),
        width = 560.dp,
        suppressFirstKeyUp = false
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
        ) {
            Button(
                onClick = onOpenSettings,
                modifier = Modifier.focusRequester(settingsFocusRequester),
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.Secondary,
                    focusedContainerColor = FetchTheme.colors.SecondaryVariant,
                    contentColor = FetchTheme.colors.OnSecondary,
                    focusedContentColor = FetchTheme.colors.OnSecondaryVariant
                ),
                shape = ButtonDefaults.shape(RoundedCornerShape(50))
            ) {
                Text(stringResource(R.string.update_open_settings))
            }

            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.BackgroundCard,
                    focusedContainerColor = FetchTheme.colors.FocusBackground,
                    contentColor = FetchTheme.colors.TextPrimary,
                    focusedContentColor = FetchTheme.colors.Primary
                ),
                shape = ButtonDefaults.shape(RoundedCornerShape(50))
            ) {
                Text(stringResource(R.string.update_close))
            }
        }
    }
}
