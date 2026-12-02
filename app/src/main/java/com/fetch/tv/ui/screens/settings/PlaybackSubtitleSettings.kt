package com.fetch.tv.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shadow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.ui.theme.FetchTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fetch.tv.R
import com.fetch.tv.data.local.AVAILABLE_SUBTITLE_LANGUAGES
import com.fetch.tv.data.local.LibassRenderType
import com.fetch.tv.data.local.PlayerPreference
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.SubtitleMode
import com.fetch.tv.data.local.SubtitleLanguageOption
import com.fetch.tv.data.local.SubtitleStyleSettings
import com.fetch.tv.data.local.displayName
import com.fetch.tv.ui.theme.FetchPrimitives
import com.fetch.tv.ui.theme.FetchContentColors

private val subtitleColors = FetchContentColors.subtitleSettingsTextPresets

private val subtitleBackgroundColors = listOf(
    Color.Transparent,
    Color.Black,
    FetchContentColors.subtitleBackgroundHalfBlack,
    FetchPrimitives.neutral900,
    FetchPrimitives.neutral800
)

private val subtitleOutlineColors = listOf(
    Color.Black,
    FetchPrimitives.neutral900,
    FetchPrimitives.neutral750,
    Color.White
)

/** Text can't be saved fully transparent: 0% gives invisible subtitles with no hint why. */
private const val SUBTITLE_TEXT_MIN_ALPHA_PERCENT = 10

/** A sample line over a video-dark backdrop, so a colour and its opacity show before Apply. */
@Composable
private fun SubtitleColorPreview(text: Color, background: Color, outline: Color? = null) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(FetchTheme.radii.sm))
            .background(FetchPrimitives.neutral750)
            .padding(vertical = FetchTheme.spacing.md)
    ) {
        Text(
            text = stringResource(R.string.sub_color_preview_sample),
            style = MaterialTheme.typography.titleMedium.copy(
                shadow = outline?.let { Shadow(color = it, blurRadius = 4f) }
            ),
            color = text,
            modifier = Modifier
                .background(background)
                .padding(horizontal = FetchTheme.spacing.sm, vertical = FetchTheme.spacing.xs)
        )
    }
}

/**
 * Auto, Off or On (#902): the default the player's subtitle overlay switches between, set here too
 * rather than only from inside a video. The line under it says what the chosen mode does.
 */
@Composable
internal fun SubtitleModeRow(
    mode: SubtitleMode,
    onSelected: (SubtitleMode) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    SettingsSegmentedRow(
        title = stringResource(R.string.sub_show_subtitles),
        options = listOf(
            SettingsSegment(SubtitleMode.AUTO, stringResource(R.string.subtitle_mode_auto)),
            SettingsSegment(SubtitleMode.OFF, stringResource(R.string.subtitle_mode_off)),
            SettingsSegment(SubtitleMode.ON, stringResource(R.string.subtitle_mode_on))
        ),
        selected = mode,
        onSelected = onSelected,
        subtitle = stringResource(
            when (mode) {
                SubtitleMode.AUTO -> R.string.subtitle_mode_auto_hint
                SubtitleMode.OFF -> R.string.subtitle_mode_off_hint
                SubtitleMode.ON -> R.string.subtitle_mode_on_hint
            }
        ),
        enabled = enabled,
        modifier = modifier
    )
}

@Composable
internal fun PlaybackSubtitlesSection(
    settings: PlayerSettings,
    onUpdate: PlaybackSettingsUpdate,
    onOpenDialog: (PlaybackDialog) -> Unit
) {
    val style = settings.subtitleStyle
    val enabled = settings.playerPreference != PlayerPreference.EXTERNAL
    val languageSelectionEnabled = enabled || settings.externalPlayerForwardSubtitles

    if (!enabled) {
        // With forwarding on, the language rows still apply (they pick what is forwarded).
        SettingsNote(
            text = stringResource(
                if (settings.externalPlayerForwardSubtitles) {
                    R.string.settings_external_player_disabled_subtitles_note
                } else {
                    R.string.settings_external_player_disabled_note
                }
            )
        )
    }

    SettingsSectionLabel(text = stringResource(R.string.sub_languages_label))
    SubtitleModeRow(
        mode = style.mode,
        onSelected = { mode -> onUpdate { setSubtitleMode(mode) } },
        enabled = languageSelectionEnabled
    )
    SettingsActionRow(
        title = stringResource(R.string.sub_preferred_lang),
        subtitle = null,
        value = subtitleLanguageLabel(style),
        enabled = languageSelectionEnabled,
        onClick = { onOpenDialog(PlaybackDialog.SUBTITLE_LANGUAGE) }
    )
    SettingsActionRow(
        title = stringResource(R.string.sub_secondary_lang),
        subtitle = null,
        value = style.secondaryPreferredLanguage
            ?.let { code -> AVAILABLE_SUBTITLE_LANGUAGES.find { it.code == code }?.displayName }
            ?: stringResource(R.string.sub_not_set),
        enabled = languageSelectionEnabled,
        onClick = { onOpenDialog(PlaybackDialog.SECONDARY_SUBTITLE_LANGUAGE) }
    )
    autoSyncSettingsItems(enabled = enabled) // AutoSync hook

    SettingsToggleRow(
        title = stringResource(R.string.sub_use_forced_subtitles),
        subtitle = stringResource(R.string.sub_use_forced_subtitles_desc),
        checked = style.useForcedSubtitles,
        onToggle = { onUpdate { setUseForcedSubtitles(!style.useForcedSubtitles) } },
        enabled = enabled
    )
    SettingsToggleRow(
        title = stringResource(R.string.sub_show_only_preferred_languages),
        subtitle = stringResource(R.string.sub_show_only_preferred_languages_desc),
        checked = style.showOnlyPreferredLanguages,
        onToggle = { onUpdate { setSubtitleShowOnlyPreferredLanguages(!style.showOnlyPreferredLanguages) } },
        enabled = enabled
    )
    SettingsToggleRow(
        title = stringResource(R.string.sub_strip_sdh),
        subtitle = stringResource(R.string.sub_strip_sdh_desc),
        checked = style.stripSdh,
        onToggle = { onUpdate { setSubtitleStripSdh(!style.stripSdh) } },
        enabled = enabled
    )

    // Each style row shows a line in the style set so far (#898).
    SettingsPreviewSample(sample = { SubtitleStyleSample(style) }) {
        SettingsSectionLabel(text = stringResource(R.string.sub_style_label))
        SettingsToggleRow(
            title = stringResource(R.string.sub_use_system_caption_style),
            subtitle = stringResource(R.string.sub_use_system_caption_style_sub),
            checked = style.useSystemCaptionStyle,
            onToggle = { onUpdate { setSubtitleUseSystemCaptionStyle(!style.useSystemCaptionStyle) } },
            enabled = enabled
        )
        // The system style replaces these only while captions are on in the system settings;
        // otherwise the app style below still applies, on both engines. Position always does.
        val systemStyleApplies = com.fetch.tv.ui.screens.player.systemCaptionStyleApplies(
            androidx.compose.ui.platform.LocalContext.current,
            style
        )
        val styleEnabled = enabled && !systemStyleApplies
        SliderSettingsItem(
            title = stringResource(R.string.sub_size),
            value = style.size,
            valueText = "${style.size}%",
            minValue = 50,
            maxValue = 200,
            step = 10,
            onValueChange = { size -> onUpdate { setSubtitleSize(size) } },
            enabled = styleEnabled
        )
        SliderSettingsItem(
            title = stringResource(R.string.sub_vertical_offset),
            value = style.verticalOffset,
            valueText = "${style.verticalOffset}%",
            minValue = -20,
            maxValue = 50,
            step = 1,
            onValueChange = { offset -> onUpdate { setSubtitleVerticalOffset(offset) } },
            enabled = enabled,
            formatValue = { "$it%" }
        )
        SettingsToggleRow(
            title = stringResource(R.string.sub_bold),
            subtitle = stringResource(R.string.sub_bold_sub),
            checked = style.bold,
            onToggle = { onUpdate { setSubtitleBold(!style.bold) } },
            enabled = styleEnabled
        )
        ColorSettingsItem(
            title = stringResource(R.string.sub_text_color),
            currentColor = Color(style.textColor),
            onClick = { onOpenDialog(PlaybackDialog.SUBTITLE_TEXT_COLOR) },
            enabled = styleEnabled
        )
        ColorSettingsItem(
            title = stringResource(R.string.sub_bg_color),
            currentColor = Color(style.backgroundColor),
            showTransparent = style.backgroundColor == Color.Transparent.toArgb(),
            onClick = { onOpenDialog(PlaybackDialog.SUBTITLE_BACKGROUND_COLOR) },
            enabled = styleEnabled
        )
        SettingsToggleRow(
            title = stringResource(R.string.sub_outline),
            subtitle = stringResource(R.string.sub_outline_sub),
            checked = style.outlineEnabled,
            onToggle = { onUpdate { setSubtitleOutlineEnabled(!style.outlineEnabled) } },
            enabled = styleEnabled
        )
        if (style.outlineEnabled) {
            ColorSettingsItem(
                title = stringResource(R.string.sub_outline_color),
                currentColor = Color(style.outlineColor),
                onClick = { onOpenDialog(PlaybackDialog.SUBTITLE_OUTLINE_COLOR) },
                enabled = styleEnabled
            )
        }
    }
    // The HDR rows show the line as it looks on HDR video.
    SettingsPreviewSample(sample = { SubtitleStyleSample(style.forVideo(isHdrVideo = true)) }) {
        SettingsToggleRow(
            title = stringResource(R.string.sub_hdr_style),
            subtitle = stringResource(R.string.sub_hdr_style_sub),
            checked = style.hdrStyleEnabled,
            onToggle = { onUpdate { setSubtitleHdrStyleEnabled(!style.hdrStyleEnabled) } },
            enabled = enabled
        )
        if (style.hdrStyleEnabled) {
            ColorSettingsItem(
                title = stringResource(R.string.sub_hdr_text_color),
                currentColor = Color(style.hdrTextColor),
                onClick = { onOpenDialog(PlaybackDialog.SUBTITLE_HDR_TEXT_COLOR) },
                enabled = enabled
            )
            SliderSettingsItem(
                title = stringResource(R.string.sub_hdr_brightness),
                value = style.hdrBrightness,
                valueText = "${style.hdrBrightness}%",
                minValue = SubtitleStyleSettings.HDR_BRIGHTNESS_MIN,
                maxValue = SubtitleStyleSettings.HDR_BRIGHTNESS_MAX,
                step = 5,
                onValueChange = { brightness -> onUpdate { setSubtitleHdrBrightness(brightness) } },
                enabled = enabled
            )
        }
    }

    SettingsSectionLabel(text = stringResource(R.string.sub_advanced_section))
    SettingsToggleRow(
        title = stringResource(R.string.sub_libass),
        subtitle = stringResource(R.string.sub_libass_sub),
        checked = settings.useLibass,
        onToggle = { onUpdate { setUseLibass(!settings.useLibass) } },
        enabled = enabled
    )
    SettingsDependentRows(visible = settings.useLibass) {
        val libassMode = libassRenderTypeOptions().firstOrNull { it.value == settings.libassRenderType }
        SettingsActionRow(
            title = stringResource(R.string.sub_libass_mode),
            // What the chosen mode does, as its option in the picker says (#898).
            subtitle = libassMode?.description,
            value = libassMode?.title,
            enabled = enabled,
            onClick = { onOpenDialog(PlaybackDialog.LIBASS_RENDER_TYPE) }
        )
    }
}

@Composable
internal fun subtitleLanguageLabel(style: SubtitleStyleSettings): String = when {
    style.preferredLanguage == "none" -> stringResource(R.string.action_none)
    style.isPreferredLanguageSystemDefault -> stringResource(R.string.appearance_language_system)
    else -> AVAILABLE_SUBTITLE_LANGUAGES.find { it.code == style.preferredLanguage }?.displayName
        ?: stringResource(R.string.appearance_language_system)
}

@Composable
private fun libassRenderTypeOptions(): List<SettingsPickerOption<LibassRenderType>> = listOf(
    SettingsPickerOption(
        LibassRenderType.OVERLAY_OPEN_GL,
        stringResource(R.string.sub_mode_overlay_gl),
        stringResource(R.string.sub_mode_overlay_gl_sub)
    ),
    SettingsPickerOption(
        LibassRenderType.OVERLAY_CANVAS,
        stringResource(R.string.sub_mode_overlay_canvas),
        stringResource(R.string.sub_mode_overlay_canvas_sub)
    ),
    SettingsPickerOption(
        LibassRenderType.EFFECTS_OPEN_GL,
        stringResource(R.string.sub_mode_effects_gl),
        stringResource(R.string.sub_mode_effects_gl_sub)
    ),
    SettingsPickerOption(
        LibassRenderType.EFFECTS_CANVAS,
        stringResource(R.string.sub_mode_effects_canvas),
        stringResource(R.string.sub_mode_effects_canvas_sub)
    ),
    SettingsPickerOption(
        LibassRenderType.CUES,
        stringResource(R.string.sub_mode_standard),
        stringResource(R.string.sub_mode_standard_sub)
    )
)

@Composable
internal fun SubtitleSettingsDialogs(
    dialog: PlaybackDialog?,
    settings: PlayerSettings,
    onUpdate: PlaybackSettingsUpdate,
    onDismiss: () -> Unit
) {
    val style = settings.subtitleStyle
    when (dialog) {
        PlaybackDialog.SUBTITLE_LANGUAGE -> LanguageSelectionDialog(
            title = stringResource(R.string.sub_preferred_lang),
            selectedLanguage = when {
                style.preferredLanguage == "none" -> null
                style.isPreferredLanguageSystemDefault -> SubtitleLanguageOption.DEVICE
                else -> style.preferredLanguage
            },
            showNoneOption = true,
            extraOptions = listOf(SubtitleLanguageOption.DEVICE to stringResource(R.string.appearance_language_system)),
            onLanguageSelected = { language ->
                onUpdate { setSubtitlePreferredLanguage(language ?: "none") }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.SECONDARY_SUBTITLE_LANGUAGE -> LanguageSelectionDialog(
            title = stringResource(R.string.sub_secondary_lang),
            selectedLanguage = style.secondaryPreferredLanguage,
            showNoneOption = true,
            onLanguageSelected = { language ->
                onUpdate { setSubtitleSecondaryLanguage(language) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.SUBTITLE_TEXT_COLOR -> ColorSelectionDialog(
            title = stringResource(R.string.sub_text_color),
            colors = subtitleColors,
            selectedColor = Color(style.textColor),
            minAlphaPercent = SUBTITLE_TEXT_MIN_ALPHA_PERCENT,
            preview = { color -> SubtitleColorPreview(text = color, background = Color(style.backgroundColor)) },
            onColorSelected = { color ->
                onUpdate { setSubtitleTextColor(color.toArgb()) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.SUBTITLE_BACKGROUND_COLOR -> ColorSelectionDialog(
            title = stringResource(R.string.sub_bg_color),
            colors = subtitleBackgroundColors,
            selectedColor = Color(style.backgroundColor),
            showTransparentOption = true,
            preview = { color -> SubtitleColorPreview(text = Color(style.textColor), background = color) },
            onColorSelected = { color ->
                onUpdate { setSubtitleBackgroundColor(color.toArgb()) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.SUBTITLE_OUTLINE_COLOR -> ColorSelectionDialog(
            title = stringResource(R.string.sub_outline_color),
            colors = subtitleOutlineColors,
            selectedColor = Color(style.outlineColor),
            preview = { color ->
                SubtitleColorPreview(text = Color(style.textColor), background = Color(style.backgroundColor), outline = color)
            },
            onColorSelected = { color ->
                onUpdate { setSubtitleOutlineColor(color.toArgb()) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.SUBTITLE_HDR_TEXT_COLOR -> ColorSelectionDialog(
            title = stringResource(R.string.sub_hdr_text_color),
            colors = subtitleColors,
            selectedColor = Color(style.hdrTextColor),
            minAlphaPercent = SUBTITLE_TEXT_MIN_ALPHA_PERCENT,
            preview = { color -> SubtitleColorPreview(text = color, background = Color(style.backgroundColor)) },
            onColorSelected = { color ->
                onUpdate { setSubtitleHdrTextColor(color.toArgb()) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.LIBASS_RENDER_TYPE -> SettingsSingleChoiceDialog(
            title = stringResource(R.string.sub_libass_mode),
            options = libassRenderTypeOptions(),
            selectedValue = settings.libassRenderType,
            onOptionSelected = { renderType ->
                onUpdate { setLibassRenderType(renderType) }
                onDismiss()
            },
            onDismiss = onDismiss,
            width = 480.dp,
            maxHeight = 380.dp
        )
        else -> Unit
    }
}
