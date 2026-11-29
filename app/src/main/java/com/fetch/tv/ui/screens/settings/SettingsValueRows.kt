@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import com.fetch.tv.ui.theme.FetchTheme

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import com.fetch.tv.R
import com.fetch.tv.domain.model.formatHexColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlin.math.roundToInt

@Composable
internal fun SliderSettingsItem(
    title: String,
    value: Int,
    valueText: String,
    minValue: Int,
    maxValue: Int,
    step: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onFocused: () -> Unit = {},
    enabled: Boolean = true,
    /**
     * Formats a value for the list OK opens. Without it OK does nothing; give it to a slider with
     * many steps, so a far value is one pick away (#901).
     */
    formatValue: ((Int) -> String)? = null,
    /** The OK list doubles from the minimum, for sizes, instead of splitting the range evenly. */
    geometricPresets: Boolean = false,
) {
    var showPresets by remember { mutableStateOf(false) }
    val span = (maxValue - minValue).toFloat()
    val progress = if (span > 0f) (value - minValue).toFloat() / span else 0f

    SliderSettingsItemLayout(
        title = title,
        valueText = valueText,
        subtitle = subtitle,
        enabled = enabled,
        progressFraction = progress,
        rangeInfo = ProgressBarRangeInfo(
            current = value.toFloat(),
            range = minValue.toFloat()..maxValue.toFloat(),
            steps = if (step > 0) ((maxValue - minValue) / step - 1).coerceAtLeast(0) else 0
        ),
        onSetProgress = { target ->
            val stepCount = if (step > 0) ((target - minValue) / step).roundToInt() else 0
            // A maximum off the step grid is still reachable, as it is with Right.
            val newValue = if (target >= maxValue) maxValue
                else (minValue + stepCount * step).coerceIn(minValue, maxValue)
            if (newValue != value) onValueChange(newValue)
        },
        onDecrease = { steps ->
            val newValue = sliderSteppedValue(value, step, -steps, minValue, maxValue)
            if (newValue != value) onValueChange(newValue)
        },
        onIncrease = { steps ->
            val newValue = sliderSteppedValue(value, step, steps, minValue, maxValue)
            if (newValue != value) onValueChange(newValue)
        },
        onClick = if (formatValue != null) ({ showPresets = true }) else null,
        onFocused = onFocused,
        modifier = modifier
    )

    if (showPresets && formatValue != null) {
        val presets = remember(minValue, maxValue, step, geometricPresets, value) {
            (sliderPresets(minValue, maxValue, step, geometricPresets) + value).distinct().sorted()
        }
        SettingsSingleChoiceDialog(
            title = title,
            options = presets.map { SettingsPickerOption(it, formatValue(it)) },
            selectedValue = value,
            onOptionSelected = { picked ->
                showPresets = false
                if (picked != value) onValueChange(picked)
            },
            onDismiss = { showPresets = false }
        )
    }
}

@Composable
internal fun SliderSettingsItem(
    title: String,
    values: List<Int>,
    selected: Int,
    valueText: String,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onFocused: () -> Unit = {},
    enabled: Boolean = true,
) {
    require(values.isNotEmpty()) { "SliderSettingsItem.values must not be empty" }

    val index = values.indexOf(selected).coerceAtLeast(0)
    val lastIndex = values.lastIndex
    val progress = if (lastIndex > 0) index.toFloat() / lastIndex.toFloat() else 0f

    SliderSettingsItemLayout(
        title = title,
        valueText = valueText,
        subtitle = subtitle,
        enabled = enabled,
        progressFraction = progress,
        rangeInfo = ProgressBarRangeInfo(
            current = index.toFloat(),
            range = 0f..lastIndex.toFloat().coerceAtLeast(0f),
            steps = (lastIndex - 1).coerceAtLeast(0)
        ),
        onSetProgress = { target ->
            val newValue = values[target.roundToInt().coerceIn(0, lastIndex)]
            if (newValue != selected) onValueChange(newValue)
        },
        onDecrease = { steps ->
            val newValue = values[(index - steps).coerceAtLeast(0)]
            if (newValue != selected) onValueChange(newValue)
        },
        onIncrease = { steps ->
            val newValue = values[(index + steps).coerceAtMost(lastIndex)]
            if (newValue != selected) onValueChange(newValue)
        },
        onClick = null,
        onFocused = onFocused,
        modifier = modifier
    )
}

@Composable
private fun SliderSettingsItemLayout(
    title: String,
    valueText: String,
    subtitle: String?,
    enabled: Boolean,
    progressFraction: Float,
    rangeInfo: ProgressBarRangeInfo,
    onSetProgress: (Float) -> Unit,
    /** Moves the value down or up by the given number of steps. */
    onDecrease: (Int) -> Unit,
    onIncrease: (Int) -> Unit,
    /** What OK does; null when OK has nothing to open. */
    onClick: (() -> Unit)?,
    onFocused: () -> Unit,
    modifier: Modifier
) {
    var isFocused by remember { mutableStateOf(false) }
    val contentAlpha = if (enabled) 1f else SettingsDisabledContentAlpha
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val shape = settingsTallRowShape()

    Card(
        onClick = { if (enabled) onClick?.invoke() },
        modifier = modifier
            .settingsRowTarget(title)
            .fillMaxWidth()
            .onFocusChanged { state ->
                val nowFocused = state.isFocused
                if (isFocused != nowFocused) {
                    isFocused = nowFocused
                    if (nowFocused) onFocused()
                }
            }
            .onKeyEvent { event ->
                if (!enabled) return@onKeyEvent false
                if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onKeyEvent false
                // Holding the key speeds up, so a long range doesn't take hundreds of presses.
                val steps = sliderStepMultiplier(event.nativeKeyEvent.repeatCount)
                when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (isRtl) onIncrease(steps) else onDecrease(steps)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (isRtl) onDecrease(steps) else onIncrease(steps)
                        true
                    }
                    else -> false
                }
            }
            // The row is the one control: Left/Right move the value, and TalkBack hears an
            // adjustable range with its current value rather than a button.
            .semantics(mergeDescendants = true) {
                if (!enabled) disabled()
                progressBarRangeInfo = rangeInfo
                stateDescription = valueText
                setProgress { target ->
                    if (enabled) onSetProgress(target)
                    enabled
                }
            },
        colors = settingsRowColors(),
        border = settingsRowBorder(contentAlpha = if (enabled) 1f else 0.3f, shape = shape),
        shape = CardDefaults.shape(shape = shape),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = SettingsRowContentInset, vertical = FetchTheme.spacing.md)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyLarge,
                        color = FetchTheme.colors.TextPrimary.copy(alpha = contentAlpha),
                        maxLines = settingsRowTextMaxLines(isFocused),
                        overflow = TextOverflow.Ellipsis
                    )
                    if (subtitle != null) {
                        Spacer(modifier = Modifier.height(FetchTheme.spacing.xxs))
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = FetchTheme.colors.TextSecondary.copy(alpha = contentAlpha),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.width(FetchTheme.spacing.md))

                Text(
                    text = valueText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = FetchTheme.colors.TextPrimary.copy(alpha = contentAlpha)
                )
            }

            Spacer(modifier = Modifier.height(FetchTheme.spacing.sm))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
                modifier = Modifier.fillMaxWidth()
            ) {
                SliderStepIcon(icon = Icons.Default.Remove, enabled = enabled, onTap = { onDecrease(1) })

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(FetchTheme.spacing.sm)
                        .clip(RoundedCornerShape(FetchTheme.radii.xs))
                        .background(FetchTheme.colors.BackgroundElevated)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progressFraction.coerceIn(0f, 1f))
                            .height(FetchTheme.spacing.sm)
                            .clip(RoundedCornerShape(FetchTheme.radii.xs))
                            .background(FetchTheme.colors.Accent.copy(alpha = contentAlpha))
                    )
                }

                SliderStepIcon(icon = Icons.Default.Add, enabled = enabled, onTap = { onIncrease(1) })
            }
        }
    }
}

/**
 * The − and + beside the track. They can't take focus, since the row already handles Left and
 * Right and extra stops only trapped them, but a tap with a pointer or touch still steps the value.
 */
@Composable
private fun SliderStepIcon(
    icon: ImageVector,
    enabled: Boolean,
    onTap: () -> Unit
) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = FetchTheme.colors.TextSecondary.copy(alpha = if (enabled) 1f else SettingsDisabledContentAlpha),
        modifier = Modifier
            .size(FetchTheme.sizes.settings.rowIcon)
            .pointerInput(enabled, onTap) {
                if (enabled) detectTapGestures { onTap() }
            }
    )
}

@Composable
internal fun ColorSettingsItem(
    title: String,
    currentColor: Color,
    showTransparent: Boolean = false,
    onClick: () -> Unit,
    onFocused: () -> Unit = {},
    enabled: Boolean = true
) {
    var isFocused by remember { mutableStateOf(false) }
    val contentAlpha = if (enabled) 1f else SettingsDisabledContentAlpha
    // The swatch is colour only: say the value, the role and a disabled state (#888).
    val colorValue = if (showTransparent || currentColor.alpha == 0f) {
        stringResource(R.string.cd_color_transparent)
    } else {
        stringResource(R.string.cd_color_swatch, formatHexColor(currentColor.toArgb() and 0xFFFFFF))
    }

    Card(
        onClick = { if (enabled) onClick() },
        modifier = Modifier
            .settingsRowTarget(title)
            .fillMaxWidth()
            .semantics {
                if (!enabled) disabled()
                role = Role.Button
                stateDescription = colorValue
            }
            .onFocusChanged { state ->
                val nowFocused = state.isFocused
                if (isFocused != nowFocused) {
                    isFocused = nowFocused
                    if (nowFocused) onFocused()
                }
            },
        colors = settingsRowColors(),
        border = settingsRowBorder(contentAlpha = if (enabled) 1f else 0.3f),
        shape = CardDefaults.shape(shape = settingsRowShape()),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = SettingsRowMinHeight)
                .padding(horizontal = SettingsRowContentInset, vertical = FetchTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = FetchTheme.colors.TextPrimary.copy(alpha = contentAlpha),
                maxLines = settingsRowTextMaxLines(isFocused),
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            Spacer(modifier = Modifier.width(FetchTheme.spacing.md))

            if (showTransparent || currentColor.alpha == 0f) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color.Gray)
                        .border(FetchTheme.spacing.xxs, FetchTheme.colors.Border, CircleShape)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(brush = Brush.linearGradient(colors = listOf(Color.White, Color.Gray, Color.White)))
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(currentColor)
                        .border(FetchTheme.spacing.xxs, FetchTheme.colors.Border, CircleShape)
                )
            }
        }
    }
}
