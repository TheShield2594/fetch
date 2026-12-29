@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.theme.readableContentOn

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.data.local.AVAILABLE_SUBTITLE_LANGUAGES
import com.fetch.tv.data.local.AVAILABLE_TMDB_LANGUAGES
import com.fetch.tv.data.local.AudioLanguageOption
import com.fetch.tv.data.local.displayName
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import kotlin.math.roundToInt

@Composable
internal fun LanguageSelectionDialog(
    title: String,
    selectedLanguage: String?,
    showNoneOption: Boolean,
    extraOptions: List<Pair<String, String>> = emptyList(),
    onLanguageSelected: (String?) -> Unit,
    onDismiss: () -> Unit,
    // A flag picks the list, not a comparison with the translated title (#888).
    tmdbLanguages: Boolean = false
) {
    val baseList = if (tmdbLanguages) AVAILABLE_TMDB_LANGUAGES else AVAILABLE_SUBTITLE_LANGUAGES
    val originalHint = stringResource(R.string.audio_lang_original_hint)
    val leading: List<SettingsPickerOption<String?>> = buildList {
        if (showNoneOption) {
            add(SettingsPickerOption(null, stringResource(R.string.action_none)))
        }
        extraOptions.forEach { (code, name) ->
            add(SettingsPickerOption(
                code, name,
                description = if (code == AudioLanguageOption.ORIGINAL) originalHint else null,
                // Extras are modes such as "System", not languages, so they show no code.
                trailing = null
            ))
        }
    }
    LanguagePickerDialog(
        title = title,
        leading = leading,
        languages = baseList.map { it.code to it.displayName },
        selectedValue = selectedLanguage,
        onOptionSelected = onLanguageSelected,
        onDismiss = onDismiss
    )
}

/**
 * A picker of about 85 languages that a remote can get through (#901): [leading] rows (None,
 * System, Original) first, then the current pick, the device's own language and the last few
 * languages picked in any picker, then A to Z with fast-forward / rewind jumping a letter at a
 * time, in a list tall enough to show a screenful.
 */
@Composable
internal fun LanguagePickerDialog(
    title: String,
    leading: List<SettingsPickerOption<String?>>,
    languages: List<Pair<String, String>>,
    selectedValue: String?,
    onOptionSelected: (String?) -> Unit,
    onDismiss: () -> Unit,
    recentLanguages: RecentLanguagesViewModel = hiltViewModel()
) {
    val deviceLanguage = remember {
        android.content.res.Resources.getSystem().configuration.locales.takeIf { !it.isEmpty }?.get(0)?.toLanguageTag()
    }
    val recent by recentLanguages.recent.collectAsStateWithLifecycle()
    val names = remember(languages) { languages.toMap() }
    val order = remember(languages, selectedValue, deviceLanguage, recent) {
        val sorted = languages.sortedBy { it.second.lowercase() }.map { it.first }
        pinnedLanguageOrder(sorted, selectedValue, deviceLanguage, recent)
    }
    val deviceHint = stringResource(R.string.settings_language_device_hint)
    val options: List<SettingsPickerOption<String?>> = leading + order.codes.mapIndexed { index, code ->
        val isDevice = index < order.pinned && code == order.device
        SettingsPickerOption<String?>(
            code,
            names.getValue(code),
            description = if (isDevice) deviceHint else null,
            trailing = code.uppercase()
        )
    }
    val letters: List<Char?> = List(leading.size + order.pinned) { null } +
        order.codes.drop(order.pinned).map { jumpLetter(names.getValue(it)) }

    SettingsSingleChoiceDialog(
        title = title,
        subtitle = stringResource(R.string.settings_picker_letter_jump_hint),
        options = options,
        selectedValue = selectedValue,
        onOptionSelected = { code ->
            // Only languages are remembered, not None, System or Original.
            if (code != null && code in names) recentLanguages.onPicked(code)
            onOptionSelected(code)
        },
        onDismiss = onDismiss,
        width = 440.dp,
        maxHeight = 480.dp,
        jumpLetters = letters
    )
}

@Composable
internal fun ColorSelectionDialog(
    title: String,
    colors: List<Color>,
    selectedColor: Color,
    showTransparentOption: Boolean = false,
    /** Lowest opacity Apply can save; text colours pass 10 so subtitles can't be saved invisible. */
    minAlphaPercent: Int = 0,
    /** A sample of the colour as it will be used, drawn above the swatches. */
    preview: (@Composable (Color) -> Unit)? = null,
    onColorSelected: (Color) -> Unit,
    onDismiss: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }

    val initialChip = colors.find { it.toArgb() == selectedColor.toArgb() }
        ?: colors.find { it.copy(alpha = 1f).toArgb() == selectedColor.copy(alpha = 1f).toArgb() }
        ?: colors.firstOrNull()
        ?: selectedColor
    val focusedColorIndex = colors.indexOfFirst { it.toArgb() == initialChip.toArgb() }
        .let { if (it >= 0) it else 0 }
    val colorListState = rememberLazyListState(initialFirstVisibleItemIndex = focusedColorIndex)
    var currentChipColor by remember { mutableStateOf(initialChip) }
    var alphaPercent by remember {
        mutableIntStateOf((selectedColor.alpha * 100f).roundToInt().coerceIn(minAlphaPercent, 100))
    }

    FetchDialog(
        onDismiss = onDismiss,
        title = title,
        suppressFirstKeyUp = false
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
        ) {
            if (preview != null) {
                preview(currentChipColor.copy(alpha = alphaPercent / 100f))
                Spacer(modifier = Modifier.height(FetchTheme.spacing.md))
            }
            val firstColorFocusRequester = remember { FocusRequester() }
            LazyRow(
                state = colorListState,
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
                contentPadding = PaddingValues(horizontal = FetchTheme.spacing.sm),
                modifier = Modifier
                    .fillMaxWidth()
                    .settingsOptionRow(firstColorFocusRequester)
            ) {
                items(
                    count = colors.size,
                    key = { index -> colors[index].toArgb() }
                ) { index ->
                    val color = colors[index]
                    ColorOption(
                        color = color,
                        isSelected = color.toArgb() == currentChipColor.toArgb(),
                        isTransparent = color.alpha == 0f,
                        contentDescription = colorOptionDescription(color),
                        onClick = {
                            alphaPercent = colorChipAlphaPercent(
                                chip = color,
                                currentChip = currentChipColor,
                                currentAlphaPercent = alphaPercent,
                                minAlphaPercent = minAlphaPercent
                            )
                            currentChipColor = color
                        },
                        modifier = if (index == focusedColorIndex) {
                            Modifier.focusRequester(focusRequester)
                        } else {
                            Modifier
                        }.then(
                            if (index == 0) {
                                Modifier.focusRequester(firstColorFocusRequester)
                            } else {
                                Modifier
                            }
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(FetchTheme.spacing.lg))

            val opacityLabel = stringResource(R.string.sub_opacity)
            val decreaseOpacity = stringResource(R.string.cd_decrease_setting, opacityLabel)
            val increaseOpacity = stringResource(R.string.cd_increase_setting, opacityLabel)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = opacityLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = FetchTheme.colors.TextSecondary,
                    modifier = Modifier.width(70.dp)
                )
                Card(
                    onClick = { alphaPercent = (alphaPercent - 10).coerceAtLeast(minAlphaPercent) },
                    modifier = Modifier.semantics {
                        contentDescription = decreaseOpacity
                        stateDescription = "$alphaPercent%"
                    },
                    colors = CardDefaults.colors(
                        containerColor = FetchTheme.colors.BackgroundElevated,
                        contentColor = FetchTheme.colors.TextPrimary,
                        focusedContainerColor = FetchTheme.colors.Highlight,
                        focusedContentColor = FetchTheme.colors.OnHighlight
                    ),
                    border = CardDefaults.border(
                        focusedBorder = Border(
                            border = FetchTheme.focusRing.border(),
                            shape = RoundedCornerShape(FetchTheme.radii.sm)
                        )
                    ),
                    shape = CardDefaults.shape(shape = RoundedCornerShape(FetchTheme.radii.sm))
                ) {
                    Text(
                        text = "−",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.clearAndSetSemantics { }.padding(horizontal = FetchTheme.spacing.lg, vertical = FetchTheme.spacing.sm)
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(FetchTheme.spacing.sm)
                        .clip(RoundedCornerShape(FetchTheme.radii.xs))
                        .background(FetchTheme.colors.BackgroundElevated)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(alphaPercent / 100f)
                            .height(FetchTheme.spacing.sm)
                            .clip(RoundedCornerShape(FetchTheme.radii.xs))
                            .background(FetchTheme.colors.Primary)
                    )
                }
                Text(
                    text = "$alphaPercent%",
                    style = MaterialTheme.typography.bodyMedium,
                    color = FetchTheme.colors.TextPrimary
                )
                Card(
                    onClick = { alphaPercent = (alphaPercent + 10).coerceAtMost(100) },
                    modifier = Modifier.semantics {
                        contentDescription = increaseOpacity
                        stateDescription = "$alphaPercent%"
                    },
                    colors = CardDefaults.colors(
                        containerColor = FetchTheme.colors.BackgroundElevated,
                        contentColor = FetchTheme.colors.TextPrimary,
                        focusedContainerColor = FetchTheme.colors.Highlight,
                        focusedContentColor = FetchTheme.colors.OnHighlight
                    ),
                    border = CardDefaults.border(
                        focusedBorder = Border(
                            border = FetchTheme.focusRing.border(),
                            shape = RoundedCornerShape(FetchTheme.radii.sm)
                        )
                    ),
                    shape = CardDefaults.shape(shape = RoundedCornerShape(FetchTheme.radii.sm))
                ) {
                    Text(
                        text = "+",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.clearAndSetSemantics { }.padding(horizontal = FetchTheme.spacing.lg, vertical = FetchTheme.spacing.sm)
                    )
                }
            }

            Spacer(modifier = Modifier.height(FetchTheme.spacing.lg))

            SettingsDialogActionRow {
                SettingsDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = onDismiss
                )
                SettingsDialogActionButton(
                    text = stringResource(R.string.action_apply),
                    onClick = { onColorSelected(currentChipColor.copy(alpha = alphaPercent / 100f)) },
                    primary = true
                )
            }
        }
    }

    LaunchedEffect(focusedColorIndex) {
        focusRequester.requestFocusAfterFrames()
    }
}

/**
 * The opacity after picking [chip]: a translucent chip brings its own opacity, an opaque one
 * starts at 100%. Re-picking the chip already selected keeps the opacity the user set, so the
 * opacity row stays a separate, explicit step. Before, an opaque chip kept the carried-over
 * opacity, so Black picked over the default transparent background saved black at 0% (#883).
 */
internal fun colorChipAlphaPercent(
    chip: Color,
    currentChip: Color,
    currentAlphaPercent: Int,
    minAlphaPercent: Int = 0
): Int {
    val percent = if (chip.toArgb() == currentChip.toArgb()) {
        currentAlphaPercent
    } else {
        (chip.alpha * 100f).roundToInt()
    }
    return percent.coerceIn(minAlphaPercent, 100)
}

@Composable
private fun colorOptionDescription(color: Color): String =
    if (color.alpha == 0f) {
        stringResource(R.string.cd_color_transparent)
    } else {
        val rgb = String.format(java.util.Locale.ROOT, "#%06X", color.toArgb() and 0xFFFFFF)
        val alpha = (color.alpha * 100f).roundToInt()
        if (alpha < 100) {
            stringResource(R.string.cd_color_swatch_translucent, rgb, alpha)
        } else {
            stringResource(R.string.cd_color_swatch, rgb)
        }
    }

@Composable
private fun ColorOption(
    color: Color,
    isSelected: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
    isTransparent: Boolean = false,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }

    Card(
        onClick = onClick,
        modifier = Modifier
            .size(FetchTheme.spacing.xxxl)
            .then(modifier)
            .semantics { this.contentDescription = contentDescription }
            .onFocusChanged { isFocused = it.isFocused },
        colors = CardDefaults.colors(
            containerColor = Color.Transparent
        ),
        border = CardDefaults.border(
            focusedBorder = Border(
                border = FetchTheme.focusRing.border(),
                shape = CircleShape
            ),
            border = if (isSelected) Border(
                border = BorderStroke(3.dp, FetchTheme.colors.Primary),
                shape = CircleShape
            ) else Border.None
        ),
        shape = CardDefaults.shape(shape = CircleShape),
        scale = CardDefaults.scale(focusedScale = 1.15f)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize()
        ) {
            if (isTransparent) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.Gray)
                        .border(FetchTheme.spacing.hairline, FetchTheme.colors.Border, CircleShape)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(color)
                        .border(FetchTheme.spacing.hairline, FetchTheme.colors.Border, CircleShape)
                )
            }

            if (isSelected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = stringResource(R.string.cd_selected),
                    tint = readableContentOn(color),
                    modifier = Modifier.size(FetchTheme.sizes.settings.rowIcon)
                )
            }
        }
    }
}
