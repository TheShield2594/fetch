@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import androidx.core.content.edit
import com.fetch.tv.ui.theme.FetchTheme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import com.fetch.tv.LocaleCache
import com.fetch.tv.R
import com.fetch.tv.domain.model.AppIconOption
import com.fetch.tv.domain.model.AppTheme
import com.fetch.tv.domain.model.CustomThemeColors
import com.fetch.tv.ui.components.FocusMarqueeText
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import com.fetch.tv.ui.theme.ThemeColors
import com.fetch.tv.ui.theme.accentBrush
import com.fetch.tv.ui.theme.getFontFamily
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun ThemeSettingsContent(
    viewModel: ThemeSettingsViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null,
    essentialMode: Boolean = false
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val appIconState by viewModel.appIconState.collectAsStateWithLifecycle()
    var showFontDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showAppIconDialog by remember { mutableStateOf(false) }
    var showCustomThemeDialog by remember { mutableStateOf(false) }
    var restoreCustomThemeFocus by remember { mutableStateOf(false) }
    var appIconConfirmation by remember { mutableStateOf<AppIconOption?>(null) }
    var lastPickedAppIcon by remember { mutableStateOf<AppIconOption?>(null) }
    // A language picked but not yet applied: applying it restarts the app, so it is asked first,
    // as the bitmap settings and the icon change are (#888). The empty string is the system language.
    var languageToConfirm by remember { mutableStateOf<String?>(null) }
    var pendingLanguageRestart by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val strLanguageSystem = stringResource(R.string.appearance_language_system)
    var selectedTag by remember {
        mutableStateOf(
            context.getSharedPreferences("app_locale", android.content.Context.MODE_PRIVATE)
                .getString("locale_tag", null)?.takeIf { it.isNotEmpty() }
        )
    }
    val supportedLocales = remember(strLanguageSystem) {
        // The languages offered are the ones in res/xml/locale_config.xml, so this list and the
        // system's per-app language picker always agree. A language picked before it was hidden
        // (too little of it is translated) stays listed for whoever still has it selected.
        val tags = (offeredLocaleTags(context) + listOfNotNull(selectedTag)).distinct()
        listOf(null to strLanguageSystem) + tags.map { tag ->
            val locale = Locale.forLanguageTag(tag)
            tag to locale.getDisplayName(locale).replaceFirstChar { it.uppercase() }
        }.sortedBy { it.second }
    }
    val currentLocaleName = supportedLocales.firstOrNull { it.first == selectedTag }?.second ?: stringResource(R.string.appearance_language_system)
    val strRestartHint = stringResource(R.string.appearance_language_restart_hint)
    var showRestartHint by remember { mutableStateOf(false) }

    LaunchedEffect(pendingLanguageRestart) {
        if (pendingLanguageRestart) {
            // Let the dialog window detach before recreating the Activity to avoid focus/window ANRs.
            delay(150)
            val activity = context.findActivity()
            if (activity != null) activity.recreate() else showRestartHint = true
            pendingLanguageRestart = false
        }
    }

    val firstThemeFocusRequester = remember { FocusRequester() }
    val customThemeFocusRequester = remember { FocusRequester() }
    LaunchedEffect(showCustomThemeDialog, uiState.availableThemes) {
        if (AppTheme.CUSTOM !in uiState.availableThemes) {
            val wasEditing = showCustomThemeDialog
            showCustomThemeDialog = false
            restoreCustomThemeFocus = false
            if (wasEditing) firstThemeFocusRequester.requestFocusAfterFrames()
        } else if (!showCustomThemeDialog && restoreCustomThemeFocus) {
            restoreCustomThemeFocus = false
            customThemeFocusRequester.requestFocusAfterFrames()
        }
    }

    val themeScrollState = rememberScrollState()
    val themeRowState = rememberLazyListState()
    var initialTheme by remember { mutableStateOf<AppTheme?>(null) }
    LaunchedEffect(uiState.themesLoaded) {
        if (!uiState.themesLoaded || initialTheme != null) return@LaunchedEffect
        initialTheme = uiState.selectedTheme
        val selectedIndex = uiState.availableThemes.indexOf(initialTheme)
        if (selectedIndex < 0) return@LaunchedEffect
        themeRowState.scrollToItem(selectedIndex)
        initialFocusRequester?.requestFocusAfterFrames()
    }
    SettingsPage(
        title = stringResource(R.string.appearance_title),
        // Essential mode hides the font option, so its header does not mention it (#888).
        subtitle = stringResource(
            if (essentialMode) R.string.appearance_subtitle_essential else R.string.appearance_subtitle
        ),
        scrollState = themeScrollState
    ) {
        SettingsGroupCard(
            modifier = Modifier.fillMaxWidth(),
            title = stringResource(R.string.appearance_color_theme),
            subtitle = stringResource(R.string.appearance_color_theme_subtitle),
            // Theme, contrast and AMOLED show a small Home in the look they give (#898).
            previewSample = { ThemeSample() }
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                LazyRow(
                    state = themeRowState,
                    modifier = Modifier
                        .fillMaxWidth()
                        // The swatches report as one row: the setting and the theme chosen.
                        .settingsPreviewSource(
                            title = stringResource(R.string.appearance_color_theme),
                            description = stringResource(R.string.appearance_color_theme_subtitle),
                            value = uiState.selectedTheme.localizedName()
                        )
                        .settingsOptionRow(firstThemeFocusRequester),
                    contentPadding = PaddingValues(horizontal = FetchTheme.spacing.xs, vertical = FetchTheme.spacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
                ) {
                    itemsIndexed(
                        items = uiState.availableThemes,
                        key = { _, theme -> theme.name }
                    ) { themeIndex, theme ->
                        ThemeSwatchChip(
                            theme = theme,
                            customColors = uiState.customThemeColors,
                            isSelected = theme == uiState.selectedTheme,
                            onClick = {
                                if (
                                    theme == AppTheme.CUSTOM &&
                                    uiState.hasSavedCustomTheme &&
                                    uiState.selectedTheme != AppTheme.CUSTOM
                                ) {
                                    // A saved custom theme is picked like any other; pressing
                                    // it again, once selected, opens the editor (#888).
                                    viewModel.onEvent(ThemeSettingsEvent.SelectTheme(theme))
                                } else if (theme == AppTheme.CUSTOM) {
                                    restoreCustomThemeFocus = true
                                    showCustomThemeDialog = true
                                } else {
                                    viewModel.onEvent(ThemeSettingsEvent.SelectTheme(theme))
                                }
                            },
                            // The chip selected now, not the one selected on entry, so coming
                            // back to the page lands on the current theme (#887).
                            modifier = if (
                                uiState.themesLoaded &&
                                theme == uiState.selectedTheme &&
                                initialFocusRequester != null
                            ) {
                                Modifier.focusRequester(initialFocusRequester)
                            } else {
                                Modifier
                            }.then(
                                if (themeIndex == 0) {
                                    Modifier.focusRequester(firstThemeFocusRequester)
                                } else {
                                    Modifier
                                }
                            ).then(
                                if (theme == AppTheme.CUSTOM) Modifier.focusRequester(customThemeFocusRequester)
                                else Modifier
                            )
                        )
                    }
                }
                SettingsHorizontalScrollIndicators(state = themeRowState)
            }
            // Essential mode keeps the theme, contrast, language and ambient mode; the rest is Advanced.
            SettingsToggleRow(
                title = stringResource(R.string.appearance_high_contrast),
                subtitle = stringResource(R.string.appearance_high_contrast_subtitle),
                checked = uiState.highContrast,
                onToggle = {
                    viewModel.onEvent(ThemeSettingsEvent.ToggleHighContrast(!uiState.highContrast))
                }
            )
            // Accessibility, so it stays in Essential mode like contrast.
            SettingsToggleRow(
                title = stringResource(R.string.appearance_reduce_motion),
                subtitle = stringResource(R.string.appearance_reduce_motion_subtitle),
                checked = uiState.reduceMotion,
                onToggle = {
                    viewModel.onEvent(ThemeSettingsEvent.ToggleReduceMotion(!uiState.reduceMotion))
                }
            )
            if (!essentialMode) SettingsToggleRow(
                title = stringResource(R.string.appearance_amoled_mode),
                subtitle = stringResource(R.string.appearance_amoled_mode_subtitle),
                checked = uiState.amoledMode,
                onToggle = {
                    viewModel.onEvent(ThemeSettingsEvent.ToggleAmoledMode(!uiState.amoledMode))
                }
            )
            if (uiState.amoledMode && !essentialMode) {
                SettingsToggleRow(
                    title = stringResource(R.string.appearance_amoled_surfaces_mode),
                    subtitle = stringResource(R.string.appearance_amoled_surfaces_mode_subtitle),
                    checked = uiState.amoledSurfacesMode,
                    onToggle = {
                        viewModel.onEvent(
                            ThemeSettingsEvent.ToggleAmoledSurfacesMode(!uiState.amoledSurfacesMode)
                        )
                    }
                )
            }
            // The theme and the switches above it; the custom theme's colours, the app icon, the
            // font and the language are left as they are (#900).
            if (!essentialMode) {
                SettingsResetButton(
                    text = stringResource(R.string.playback_reset_to_default),
                    confirmTitle = stringResource(R.string.playback_reset_to_default),
                    onConfirm = { viewModel.onEvent(ThemeSettingsEvent.ResetColorTheme) }
                )
            }
        }

        if (!essentialMode) SettingsGroupCard(
            modifier = Modifier.fillMaxWidth(),
            title = stringResource(R.string.appearance_launcher_artwork),
            subtitle = stringResource(R.string.appearance_launcher_artwork_subtitle)
        ) {
            SettingsActionRow(
                title = stringResource(R.string.appearance_app_icon_and_banner),
                subtitle = stringResource(R.string.appearance_app_icon_and_banner_subtitle),
                value = appIconState.selected.localizedName(),
                onClick = {
                    viewModel.onEvent(ThemeSettingsEvent.DismissAppIconFailure)
                    showAppIconDialog = true
                }
            )
        }

        AmbientModeSettingsCard(essentialMode = essentialMode)

        // The font picker is Advanced: Fetch's own type is the default look.
        SettingsGroupCard(
            modifier = Modifier.fillMaxWidth(),
            title = stringResource(
                if (essentialMode) R.string.appearance_language else R.string.appearance_font_and_language
            ),
            subtitle = stringResource(
                if (essentialMode) R.string.appearance_language_subtitle else R.string.appearance_font_and_language_subtitle
            ),
            // The font shows in the small Home too.
            previewSample = { ThemeSample() }
        ) {
            if (!essentialMode) SettingsActionRow(
                title = stringResource(R.string.appearance_font),
                subtitle = stringResource(R.string.appearance_font_subtitle),
                value = uiState.selectedFont.displayName,
                onClick = { showFontDialog = true }
            )
            SettingsActionRow(
                title = stringResource(R.string.appearance_language),
                subtitle = stringResource(R.string.appearance_language_subtitle),
                value = currentLocaleName,
                onClick = { showLanguageDialog = true }
            )
            // Inline rather than a toast (#897), for when the app cannot restart itself.
            if (showRestartHint) {
                SettingsInlineMessage(text = strRestartHint, tone = SettingsMessageTone.Info)
            }
        }
    }

    if (showCustomThemeDialog && AppTheme.CUSTOM in uiState.availableThemes) {
        CustomThemeDialog(
            initialColors = uiState.customThemeColors,
            onSave = { colors ->
                viewModel.onEvent(ThemeSettingsEvent.SaveCustomTheme(colors))
                showCustomThemeDialog = false
            },
            onDismiss = { showCustomThemeDialog = false }
        )
    }

    if (showFontDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.appearance_font_dialog_title),
            options = uiState.availableFonts.map { font ->
                SettingsPickerOption(font, font.displayName, titleFontFamily = getFontFamily(font))
            },
            selectedValue = uiState.selectedFont,
            onOptionSelected = { font ->
                viewModel.onEvent(ThemeSettingsEvent.SelectFont(font))
                showFontDialog = false
            },
            onDismiss = { showFontDialog = false },
            width = 400.dp,
            maxHeight = 280.dp
        )
    }

    if (showLanguageDialog) {
        LanguagePickerDialog(
            title = stringResource(R.string.appearance_language_dialog_title),
            leading = supportedLocales.filter { it.first == null }.map { (tag, name) -> SettingsPickerOption(tag, name) },
            languages = supportedLocales.mapNotNull { (tag, name) -> tag?.let { it to name } },
            selectedValue = selectedTag,
            onOptionSelected = { tag ->
                showLanguageDialog = false
                if (selectedTag != tag) languageToConfirm = tag ?: ""
            },
            onDismiss = { showLanguageDialog = false }
        )
    }

    languageToConfirm?.let { newTag ->
        SettingsConfirmDialog(
            heading = stringResource(R.string.advanced_restart_confirm_title),
            message = stringResource(R.string.advanced_restart_confirm_message),
            confirmText = stringResource(R.string.advanced_restart_confirm_action),
            onConfirm = {
                languageToConfirm = null
                context.getSharedPreferences("app_locale", android.content.Context.MODE_PRIVATE)
                    .edit { putString("locale_tag", newTag) }
                LocaleCache.localeTag = newTag
                selectedTag = newTag.ifEmpty { null }
                pendingLanguageRestart = true
            },
            onDismiss = { languageToConfirm = null }
        )
    }

    if (showAppIconDialog && appIconConfirmation == null) {
        AppIconPickerDialog(
            state = appIconState,
            onSelected = { option ->
                viewModel.onEvent(ThemeSettingsEvent.DismissAppIconFailure)
                if (option != appIconState.selected) {
                    lastPickedAppIcon = option
                    appIconConfirmation = option
                }
            },
            onDismiss = {
                viewModel.onEvent(ThemeSettingsEvent.DismissAppIconFailure)
                lastPickedAppIcon = null
                showAppIconDialog = false
            },
            // Cancelling the confirmation re-opens the picker on the icon just chosen, not the old one.
            focusOption = lastPickedAppIcon ?: appIconState.selected
        )
    }

    appIconConfirmation?.let { option ->
        // Asked first like every change that restarts the app (#888); confirming relaunches Fetch
        // under the new icon rather than only closing it.
        SettingsConfirmDialog(
            heading = stringResource(R.string.appearance_app_icon_confirmation_title),
            message = stringResource(R.string.appearance_app_icon_restart_message, option.localizedName()),
            confirmText = stringResource(R.string.advanced_restart_confirm_action),
            onConfirm = {
                appIconConfirmation = null
                viewModel.selectAppIconAndRestart(option)
            },
            onDismiss = { appIconConfirmation = null }
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun ThemeSwatchChip(
    theme: AppTheme,
    customColors: CustomThemeColors,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }
    val palette = remember(theme, customColors) { ThemeColors.getColorPalette(theme, customColors) }
    val chipShape = RoundedCornerShape(FetchTheme.radii.xl)
    val label = theme.localizedName()

    Card(
        onClick = onClick,
        modifier = modifier
            .width(96.dp)
            .onFocusChanged { state ->
                val nowFocused = state.isFocused
                if (isFocused != nowFocused) {
                    isFocused = nowFocused
                }
            },
        colors = CardDefaults.colors(
            containerColor = FetchTheme.colors.Background,
            focusedContainerColor = FetchTheme.colors.FocusBackground
        ),
        border = CardDefaults.border(
            border = Border.None,
            focusedBorder = Border(
                border = FetchTheme.focusRing.border(),
                shape = chipShape
            )
        ),
        shape = CardDefaults.shape(chipShape),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clearAndSetSemantics {
                    contentDescription = label
                    role = Role.RadioButton
                    this.selected = isSelected
                }
                .padding(horizontal = FetchTheme.spacing.sm, vertical = FetchTheme.spacing.md),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(palette.accentBrush()),
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = stringResource(R.string.cd_selected),
                        tint = palette.onSecondary,
                        modifier = Modifier.size(FetchTheme.sizes.settings.rowIcon)
                    )
                }
            }

            Spacer(modifier = Modifier.height(FetchTheme.spacing.sm))

            // The chip is a fixed width in a row of swatches, so a long name scrolls on focus
            // instead of wrapping and pushing the row out of line.
            FocusMarqueeText(
                text = theme.localizedName(),
                focused = isFocused,
                style = MaterialTheme.typography.labelMedium,
                color = if (isFocused || isSelected) FetchTheme.colors.TextPrimary else FetchTheme.colors.TextSecondary,
                textAlign = TextAlign.Center
            )
        }
    }
}

/**
 * Language tags offered in res/xml/locale_config.xml. Indonesian is kept as "in", the tag this
 * screen has always stored, so an existing choice still matches.
 */
private fun offeredLocaleTags(context: android.content.Context): List<String> {
    val tags = mutableListOf<String>()
    context.resources.getXml(R.xml.locale_config).use { parser ->
        while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "locale") {
                val tag = parser.getAttributeValue("http://schemas.android.com/apk/res/android", "name")
                if (!tag.isNullOrBlank()) tags += if (tag == "id") "in" else tag
            }
        }
    }
    return tags
}

@Composable
private fun AppTheme.localizedName(): String = when (this) {
    AppTheme.CUSTOM -> stringResource(R.string.theme_color_custom)
    AppTheme.OCEAN -> stringResource(R.string.theme_color_ocean)
    AppTheme.EMERALD -> stringResource(R.string.theme_color_emerald)
    AppTheme.AMBER -> stringResource(R.string.theme_color_amber)
    AppTheme.WHITE -> stringResource(R.string.theme_color_white)
    AppTheme.FETCH -> stringResource(R.string.theme_color_fetch)
}
