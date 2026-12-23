package com.fetch.desktop.data

import com.fetch.tv.core.sync.TvSyncDefaults
import com.fetch.tv.domain.model.AppFont
import com.fetch.tv.domain.model.CustomThemeColors
import kotlinx.serialization.Serializable

/**
 * The TV app's `theme_settings` beyond the theme itself (Settings › Appearance there): Increase
 * contrast, Reduce motion, AMOLED Mode and Pure Black Surfaces, the Custom theme's colours and the app font.
 * Synced with the TV under its keys.
 */
@Serializable
data class AppearanceSettings(
    /** `high_contrast`: brighter secondary text and borders. */
    val highContrast: Boolean = TvSyncDefaults.ThemeSettings.HIGH_CONTRAST,
    /** `reduce_motion`: no trailer or video starts by itself, and the hero, Ambient Mode's pictures and cards hold still. */
    val reduceMotion: Boolean = TvSyncDefaults.ThemeSettings.REDUCE_MOTION,
    /** `amoled_mode`: pure black backgrounds. */
    val amoledMode: Boolean = TvSyncDefaults.ThemeSettings.AMOLED_MODE,
    /** `amoled_surfaces_mode`: cards and panels pure black too; only with [amoledMode]. */
    val amoledSurfaces: Boolean = TvSyncDefaults.ThemeSettings.AMOLED_SURFACES_MODE,
    /** `custom_theme_colors`: three `#RRGGBB` colours, comma-separated, as the TV stores them; the TV's gradient until changed. */
    val customThemeColors: String = CustomThemeColors.Default.encode(),
    /** `selected_font`: an [AppFont] name. */
    val font: String = TvSyncDefaults.ThemeSettings.SELECTED_FONT,
    /** Text size in percent, one of [TEXT_SIZES]. This computer's own: a TV is read from further away. */
    val textSize: Int = 100
) {
    val customColors: CustomThemeColors get() = CustomThemeColors.decode(customThemeColors)

    val appFont: AppFont get() = AppFont.entries.firstOrNull { it.name == font } ?: AppFont.SCHIBSTED_GROTESK

    /** Pure black surfaces only count while AMOLED Mode is on, as on TV. */
    val pureBlackSurfaces: Boolean get() = amoledMode && amoledSurfaces

    companion object {
        val TEXT_SIZES = listOf(100, 110, 125, 150, 175, 200)
    }
}
