package com.fetch.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import com.fetch.desktop.data.AppearanceSettings

/** Appearance › Text size (#1754), and its keys: Ctrl with +, − and 0, as in a browser. */
object TextZoom {
    /** Sets the open profile's size from the one it has; null with none open. */
    internal var change: (((Int) -> Int) -> Unit)? = null

    fun larger(size: Int): Int = AppearanceSettings.TEXT_SIZES.firstOrNull { it > size } ?: AppearanceSettings.TEXT_SIZES.last()
    fun smaller(size: Int): Int = AppearanceSettings.TEXT_SIZES.lastOrNull { it < size } ?: AppearanceSettings.TEXT_SIZES.first()

    /** For the window's preview of every key, so that it works in a dialog and in the player too. */
    fun onWindowKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown || !event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return false
        val step: (Int) -> Int = when (event.key) {
            // "+" is Shift with "=" on many keyboards, and browsers take it without the Shift.
            Key.Plus, Key.Equals, Key.NumPadAdd -> ::larger
            Key.Minus, Key.NumPadSubtract -> ::smaller
            Key.Zero, Key.NumPad0 -> { _ -> AppearanceSettings.TEXT_SIZES.first() }
            else -> return false
        }
        change?.invoke(step) ?: return false
        return true
    }
}

/** [content] with its text at [percent] of the normal size. */
@Composable
internal fun ScaledText(percent: Int, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * percent / 100f), content = content)
}

/** A size that has to hold text, grown with Text size. */
@Composable
internal fun Dp.withText(): Dp = this * LocalDensity.current.fontScale.coerceAtLeast(1f)
