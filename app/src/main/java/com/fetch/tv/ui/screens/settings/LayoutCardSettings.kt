@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import com.fetch.tv.domain.model.THEME_CARD_CORNER_RADIUS
import com.fetch.tv.ui.theme.FetchTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import com.fetch.tv.core.build.AppFeaturePolicy
import com.fetch.tv.core.poster.CustomPosterScreen
import com.fetch.tv.domain.model.ContinueWatchingCardStyle
import com.fetch.tv.domain.model.ContinueWatchingSortMode
import com.fetch.tv.domain.model.FocusedPosterTrailerPlaybackTarget

@Composable
internal fun LayoutContinueWatchingSection(
    uiState: LayoutSettingsUiState,
    onEvent: (LayoutSettingsEvent) -> Unit
) {
    SettingsToggleRow(
        title = stringResource(R.string.layout_cw_enabled),
        subtitle = stringResource(R.string.layout_cw_enabled_sub),
        checked = uiState.continueWatchingEnabled,
        onToggle = { onEvent(LayoutSettingsEvent.SetContinueWatchingEnabled(!uiState.continueWatchingEnabled)) }
    )

    SettingsDependentRows(visible = uiState.continueWatchingEnabled) {
        ChoiceRow(
            title = stringResource(R.string.layout_cw_card_style),
            selectedValue = uiState.continueWatchingCardStyle,
            options = listOf(
                PresetOption(stringResource(R.string.layout_cw_card_style_card), ContinueWatchingCardStyle.CARD),
                PresetOption(stringResource(R.string.layout_cw_card_style_wide), ContinueWatchingCardStyle.WIDE),
                PresetOption(stringResource(R.string.layout_cw_card_style_poster), ContinueWatchingCardStyle.POSTER)
            ),
            onSelected = { style -> onEvent(LayoutSettingsEvent.SetContinueWatchingCardStyle(style)) }
        )
        val episodeThumbnailsApply = uiState.continueWatchingCardStyle != ContinueWatchingCardStyle.POSTER
        if (episodeThumbnailsApply) {
            SettingsToggleRow(
                title = stringResource(R.string.layout_use_episode_thumbnails_cw),
                subtitle = stringResource(R.string.layout_use_episode_thumbnails_cw_sub),
                checked = uiState.useEpisodeThumbnailsInCw,
                onToggle = { onEvent(LayoutSettingsEvent.SetUseEpisodeThumbnailsInCw(!uiState.useEpisodeThumbnailsInCw)) }
            )
        }
        if (episodeThumbnailsApply && uiState.useEpisodeThumbnailsInCw) {
            SettingsToggleRow(
                title = stringResource(R.string.layout_blur_cw_next_up),
                subtitle = stringResource(R.string.layout_blur_cw_next_up_sub),
                checked = uiState.blurContinueWatchingNextUp,
                onToggle = { onEvent(LayoutSettingsEvent.SetBlurContinueWatchingNextUp(!uiState.blurContinueWatchingNextUp)) }
            )
        }
        SettingsToggleRow(
            title = stringResource(R.string.layout_next_up_furthest_episode),
            subtitle = stringResource(R.string.layout_next_up_furthest_episode_sub),
            checked = uiState.nextUpFromFurthestEpisode,
            onToggle = { onEvent(LayoutSettingsEvent.SetNextUpFromFurthestEpisode(!uiState.nextUpFromFurthestEpisode)) }
        )
        SettingsToggleRow(
            title = stringResource(R.string.layout_show_unaired_next_up),
            subtitle = stringResource(R.string.layout_show_unaired_next_up_sub),
            checked = uiState.showUnairedNextUp,
            onToggle = { onEvent(LayoutSettingsEvent.SetShowUnairedNextUp(!uiState.showUnairedNextUp)) }
        )
        ContinueWatchingSortModeRow(uiState, onEvent)
        HiddenNextUpRow(uiState)
    }
}

/** The row that opens the shows removed from Up Next (TheShield2594/fetch#648), a level below (#896). */
@Composable
private fun HiddenNextUpRow(uiState: LayoutSettingsUiState) {
    val hidden = uiState.hiddenNextUp
    SettingsDrillInRow(
        key = LAYOUT_HIDDEN_NEXT_UP,
        title = stringResource(R.string.layout_hidden_next_up),
        subtitle = stringResource(R.string.layout_hidden_next_up_sub),
        summary = if (hidden.isEmpty()) {
            stringResource(R.string.layout_hidden_next_up_none)
        } else {
            hidden.size.toString()
        }
    )
}

/**
 * Layout › Continue watching › Hidden from Up Next: each show removed from Up Next, restored by
 * selecting it. Focus moves to the show that took its place.
 */
@Composable
internal fun HiddenNextUpSettingsContent(
    uiState: LayoutSettingsUiState,
    onEvent: (LayoutSettingsEvent) -> Unit,
    initialFocusRequester: FocusRequester?
) {
    val hidden = uiState.hiddenNextUp
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    fun requesterFor(key: String) = requesters.getOrPut(key) { FocusRequester() }
    var pendingFocusIndex by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(hidden) {
        val index = pendingFocusIndex ?: return@LaunchedEffect
        pendingFocusIndex = null
        val next = hidden.getOrNull(index.coerceAtMost(hidden.lastIndex))
        // The last show restored leaves the empty message, which takes focus in its place.
        val target = next?.let { requesterFor(it.contentId) } ?: initialFocusRequester ?: return@LaunchedEffect
        target.requestFocusAfterFrames(frames = 1)
    }
    val restoreLabel = stringResource(R.string.layout_hidden_next_up_restore)
    SettingsLazyPage(
        title = stringResource(R.string.layout_hidden_next_up),
        subtitle = stringResource(R.string.layout_hidden_next_up_dialog_sub),
        initialFocusRequester = initialFocusRequester,
        state = if (hidden.isEmpty()) {
            SettingsPageState.Empty(stringResource(R.string.layout_hidden_next_up_empty))
        } else {
            SettingsPageState.Content
        }
    ) {
        itemsIndexed(hidden, key = { _, dismissal -> dismissal.contentId }) { index, dismissal ->
            val season = dismissal.season
            val episode = dismissal.episode
            SettingsActionRow(
                title = dismissal.title?.takeIf { it.isNotBlank() } ?: dismissal.contentId,
                subtitle = if (season != null && episode != null) {
                    stringResource(R.string.detail_btn_next_episode, season, episode)
                } else {
                    null
                },
                value = restoreLabel,
                onClick = {
                    pendingFocusIndex = index
                    onEvent(LayoutSettingsEvent.RestoreHiddenNextUp(dismissal.contentId))
                },
                modifier = Modifier.focusRequester(requesterFor(dismissal.contentId))
            )
        }
    }
}

internal const val LAYOUT_HIDDEN_NEXT_UP = "hidden_next_up"

@Composable
internal fun ContinueWatchingSortModeRow(
    uiState: LayoutSettingsUiState,
    onEvent: (LayoutSettingsEvent) -> Unit
) {
    var showSortModeDialog by rememberSaveable { mutableStateOf(false) }

    SettingsActionRow(
        title = stringResource(R.string.layout_cw_sort_mode),
        subtitle = stringResource(R.string.layout_cw_sort_mode_sub),
        value = when (uiState.continueWatchingSortMode) {
            ContinueWatchingSortMode.DEFAULT -> stringResource(R.string.layout_cw_sort_default)
            ContinueWatchingSortMode.STREAMING_STYLE -> stringResource(R.string.layout_cw_sort_streaming)
            ContinueWatchingSortMode.SPLIT_UPCOMING -> stringResource(R.string.layout_cw_sort_split_upcoming)
        },
        onClick = { showSortModeDialog = true }
    )

    if (showSortModeDialog) {
        ContinueWatchingSortModeDialog(
            currentMode = uiState.continueWatchingSortMode,
            onModeSelected = { mode ->
                onEvent(LayoutSettingsEvent.SetContinueWatchingSortMode(mode))
                showSortModeDialog = false
            },
            onDismiss = { showSortModeDialog = false }
        )
    }
}

// Expand-on-focus only applies to portrait posters; every other row is about in-app trailers.
internal fun LayoutSettingsUiState.focusedPosterHasOptions(): Boolean =
    !modernLandscapePostersEnabled || AppFeaturePolicy.inAppTrailerPlaybackEnabled

@Composable
internal fun LayoutFocusedPosterSection(
    uiState: LayoutSettingsUiState,
    onEvent: (LayoutSettingsEvent) -> Unit
) {
    val isModernLandscape = uiState.modernLandscapePostersEnabled
    val showAutoplayRow = AppFeaturePolicy.inAppTrailerPlaybackEnabled &&
        (uiState.focusedPosterBackdropExpandEnabled || isModernLandscape)

    if (!isModernLandscape) {
        SettingsToggleRow(
            title = stringResource(R.string.layout_expand_focused_card),
            subtitle = stringResource(R.string.layout_expand_focused_card_sub),
            checked = uiState.focusedPosterBackdropExpandEnabled,
            onToggle = {
                onEvent(LayoutSettingsEvent.SetFocusedPosterBackdropExpandEnabled(!uiState.focusedPosterBackdropExpandEnabled))
            }
        )
        SettingsDependentRows(visible = uiState.focusedPosterBackdropExpandEnabled) {
            ChoiceRow(
                title = stringResource(R.string.layout_expand_delay),
                selectedValue = uiState.focusedPosterBackdropExpandDelaySeconds,
                options = EXPAND_DELAY_OPTIONS_SECONDS.map { seconds ->
                    PresetOption(stringResource(R.string.layout_expand_delay_value, seconds), seconds)
                },
                onSelected = { seconds ->
                    onEvent(LayoutSettingsEvent.SetFocusedPosterBackdropExpandDelaySeconds(seconds))
                }
            )
        }
    }

    if (showAutoplayRow) {
        SettingsToggleRow(
            title = stringResource(R.string.layout_autoplay_trailer),
            subtitle = stringResource(R.string.layout_autoplay_trailer_sub),
            checked = uiState.focusedPosterBackdropTrailerEnabled,
            onToggle = {
                onEvent(LayoutSettingsEvent.SetFocusedPosterBackdropTrailerEnabled(!uiState.focusedPosterBackdropTrailerEnabled))
            }
        )
        SettingsDependentRows(visible = uiState.focusedPosterBackdropTrailerEnabled) {
            SettingsToggleRow(
                title = stringResource(R.string.layout_trailer_muted),
                subtitle = stringResource(R.string.layout_trailer_muted_sub_preview),
                checked = uiState.focusedPosterBackdropTrailerMuted,
                onToggle = {
                    onEvent(LayoutSettingsEvent.SetFocusedPosterBackdropTrailerMuted(!uiState.focusedPosterBackdropTrailerMuted))
                }
            )
            ChoiceRow(
                title = stringResource(R.string.layout_trailer_target),
                selectedValue = uiState.focusedPosterBackdropTrailerPlaybackTarget,
                options = listOf(
                    PresetOption(
                        stringResource(R.string.layout_trailer_target_hero),
                        FocusedPosterTrailerPlaybackTarget.HERO_MEDIA
                    ),
                    PresetOption(
                        stringResource(R.string.layout_trailer_target_card),
                        FocusedPosterTrailerPlaybackTarget.EXPANDED_CARD
                    )
                ),
                onSelected = { target ->
                    onEvent(LayoutSettingsEvent.SetFocusedPosterBackdropTrailerPlaybackTarget(target))
                }
            )
        }
    }

    // Also covers the details page's background trailer, so it shows without home autoplay.
    if (AppFeaturePolicy.inAppTrailerPlaybackEnabled) {
        SettingsToggleRow(
            title = stringResource(R.string.layout_trailer_crop_to_fill),
            subtitle = stringResource(R.string.layout_trailer_crop_to_fill_sub),
            checked = uiState.trailerCropToFill,
            onToggle = {
                onEvent(LayoutSettingsEvent.SetTrailerCropToFill(!uiState.trailerCropToFill))
            }
        )
    }
}

@Composable
internal fun LayoutPosterCardSection(
    uiState: LayoutSettingsUiState,
    onEvent: (LayoutSettingsEvent) -> Unit
) {
    val widthOptions = listOf(
        PresetOption(stringResource(R.string.layout_preset_compact), 104),
        PresetOption(stringResource(R.string.layout_preset_dense), 112),
        PresetOption(stringResource(R.string.layout_preset_standard), 120),
        PresetOption(stringResource(R.string.layout_preset_balanced), 126),
        PresetOption(stringResource(R.string.layout_preset_comfort), 134),
        PresetOption(stringResource(R.string.layout_preset_large), 140)
    )
    val radiusOptions = listOf(
        PresetOption(stringResource(R.string.layout_preset_theme), THEME_CARD_CORNER_RADIUS),
        PresetOption(stringResource(R.string.layout_preset_sharp), 0),
        PresetOption(stringResource(R.string.layout_preset_subtle), 4),
        PresetOption(stringResource(R.string.layout_preset_classic), 8),
        PresetOption(stringResource(R.string.layout_preset_rounded), 12),
        PresetOption(stringResource(R.string.layout_preset_pill), 16)
    )

    ChoiceRow(
        title = stringResource(R.string.layout_card_width),
        selectedValue = uiState.posterCardWidthDp,
        options = widthOptions,
        onSelected = { width -> onEvent(LayoutSettingsEvent.SetPosterCardWidth(width)) }
    )
    ChoiceRow(
        title = stringResource(R.string.layout_card_radius),
        selectedValue = uiState.posterCardCornerRadiusDp,
        options = radiusOptions,
        onSelected = { radius -> onEvent(LayoutSettingsEvent.SetPosterCardCornerRadius(radius)) }
    )
    SettingsToggleRow(
        title = stringResource(R.string.layout_landscape_posters),
        subtitle = stringResource(R.string.layout_landscape_posters_sub),
        checked = uiState.modernLandscapePostersEnabled,
        onToggle = {
            onEvent(LayoutSettingsEvent.SetModernLandscapePostersEnabled(!uiState.modernLandscapePostersEnabled))
        }
    )
    SettingsToggleRow(
        title = stringResource(R.string.layout_always_show_landscape_clearlogo),
        subtitle = stringResource(R.string.layout_always_show_landscape_clearlogo_sub),
        checked = uiState.alwaysShowLandscapeClearlogo,
        onToggle = { onEvent(LayoutSettingsEvent.SetAlwaysShowLandscapeClearlogo(!uiState.alwaysShowLandscapeClearlogo)) }
    )
    SettingsResetButton(
        text = stringResource(R.string.layout_reset_default),
        confirmTitle = stringResource(R.string.layout_reset_poster_confirm_title),
        onConfirm = { onEvent(LayoutSettingsEvent.ResetPosterCardStyle) }
    )
}

@Composable
internal fun LayoutCustomPosterSection(
    uiState: LayoutSettingsUiState,
    onEvent: (LayoutSettingsEvent) -> Unit,
    onConfigureViaPhone: () -> Unit,
    configureError: String? = null,
    configureFocusRequester: FocusRequester = remember { FocusRequester() }
) {
    val pattern = uiState.customPosterUrlPattern
    val isActive = pattern.isNotBlank()
    var confirmClear by remember { mutableStateOf(false) }
    var restoreClearFocus by remember { mutableStateOf(false) }

    SettingsNote(text = stringResource(R.string.layout_custom_poster_description))
    if (isActive) {
        Text(
            text = pattern,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = FetchTheme.colors.TextSecondary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .background(FetchTheme.colors.BackgroundElevated, RoundedCornerShape(FetchTheme.radii.sm))
                .padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.md)
        )
    }
    SettingsActionRow(
        title = stringResource(R.string.layout_custom_poster_qr),
        subtitle = if (isActive) stringResource(R.string.layout_custom_poster_active) else null,
        onClick = onConfigureViaPhone,
        modifier = Modifier.focusRequester(configureFocusRequester)
    )
    configureError?.let { error ->
        SettingsInlineMessage(text = error, tone = SettingsMessageTone.Failure)
    }
    if (isActive) {
        SettingsActionRow(
            title = stringResource(R.string.layout_custom_poster_clear),
            subtitle = null,
            // Destructive and one press removed the pattern, so it asks first, as the poster-card
            // reset above does.
            onClick = { confirmClear = true }
        )
        SettingsSectionLabel(text = stringResource(R.string.layout_custom_poster_apply_to))
        listOf(
            CustomPosterScreen.HOME to R.string.layout_custom_poster_screen_home,
            CustomPosterScreen.CONTINUE_WATCHING to R.string.layout_custom_poster_screen_continue_watching,
            CustomPosterScreen.COLLECTIONS to R.string.layout_custom_poster_screen_collections,
            CustomPosterScreen.LIBRARY to R.string.layout_custom_poster_screen_library,
            CustomPosterScreen.SEARCH to R.string.layout_custom_poster_screen_search,
            CustomPosterScreen.DETAILS to R.string.layout_custom_poster_screen_details,
            CustomPosterScreen.TV_RECOMMENDATIONS to R.string.layout_custom_poster_screen_tv_recommendations
        ).forEach { (screen, label) ->
            val enabled = screen in uiState.customPosterEnabledScreens
            SettingsToggleRow(
                title = stringResource(label),
                subtitle = null,
                checked = enabled,
                onToggle = { onEvent(LayoutSettingsEvent.SetCustomPosterScreenEnabled(screen, !enabled)) }
            )
        }
    }
    if (confirmClear) {
        // A dialog title, not a row: kept out of the settings search index.
        val confirmTitle = stringResource(R.string.layout_custom_poster_clear_confirm_title)
        FetchDialog(
            onDismiss = { confirmClear = false },
            title = confirmTitle,
            subtitle = stringResource(R.string.layout_custom_poster_clear_confirm_message)
        ) {
            SettingsDialogActionRow {
                SettingsDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = { confirmClear = false }
                )
                SettingsDialogActionButton(
                    text = stringResource(R.string.layout_custom_poster_clear),
                    onClick = {
                        confirmClear = false
                        // Clearing removes this row and everything under it; the Configure row
                        // above stays, so focus goes there instead of being lost (#887).
                        restoreClearFocus = true
                        onEvent(LayoutSettingsEvent.ClearCustomPosterSettings)
                    },
                    destructive = true
                )
            }
        }
    }
    LaunchedEffect(restoreClearFocus, confirmClear) {
        if (!restoreClearFocus || confirmClear) return@LaunchedEffect
        configureFocusRequester.requestFocusAfterFrames(frames = 1)
        restoreClearFocus = false
    }
}

@Composable
internal fun ContinueWatchingSortModeDialog(
    currentMode: ContinueWatchingSortMode,
    onModeSelected: (ContinueWatchingSortMode) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        SettingsPickerOption(
            ContinueWatchingSortMode.DEFAULT,
            stringResource(R.string.layout_cw_sort_default),
            stringResource(R.string.layout_cw_sort_default_desc)
        ),
        SettingsPickerOption(
            ContinueWatchingSortMode.STREAMING_STYLE,
            stringResource(R.string.layout_cw_sort_streaming),
            stringResource(R.string.layout_cw_sort_streaming_desc)
        ),
        SettingsPickerOption(
            ContinueWatchingSortMode.SPLIT_UPCOMING,
            stringResource(R.string.layout_cw_sort_split_upcoming),
            stringResource(R.string.layout_cw_sort_split_upcoming_desc)
        )
    )

    SettingsSingleChoiceDialog(
        title = stringResource(R.string.layout_cw_sort_mode),
        options = options,
        selectedValue = currentMode,
        onOptionSelected = onModeSelected,
        onDismiss = onDismiss,
        width = 420.dp,
        maxHeight = 320.dp
    )
}

@Composable
private fun <T : Any> ChoiceRow(
    title: String,
    selectedValue: T,
    options: List<PresetOption<T>>,
    onSelected: (T) -> Unit
) {
    val selectedLabel = options.firstOrNull { it.value == selectedValue }?.label ?: stringResource(R.string.layout_custom)

    Text(
        text = "$title ($selectedLabel)",
        style = MaterialTheme.typography.labelLarge,
        color = FetchTheme.colors.TextSecondary
    )

    val firstOptionFocusRequester = remember { FocusRequester() }
    LazyRow(
        modifier = Modifier
            .settingsRowTarget(title)
            .settingsOptionRow(firstOptionFocusRequester),
        contentPadding = PaddingValues(end = FetchTheme.spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
    ) {
        itemsIndexed(
            items = options,
            key = { _, option -> option.value }
        ) { optionIndex, option ->
            ValueChip(
                label = option.label,
                isSelected = option.value == selectedValue,
                onClick = { onSelected(option.value) },
                modifier = if (optionIndex == 0) {
                    Modifier.focusRequester(firstOptionFocusRequester)
                } else {
                    Modifier
                }
            )
        }
    }
}

@Composable
private fun ValueChip(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    SettingsChoiceChip(
        modifier = modifier,
        label = label,
        selected = isSelected,
        onClick = onClick
    )
}

private data class PresetOption<T : Any>(
    val label: String,
    val value: T
)

private val EXPAND_DELAY_OPTIONS_SECONDS = listOf(0, 1, 2, 3, 5, 8)
