package com.fetch.tv.ui.theme

import androidx.compose.ui.graphics.Color
import com.fetch.tv.ui.brand.BrandPalette
import com.fetch.tv.domain.model.AppTheme
import com.fetch.tv.domain.model.CustomThemeColors

data class ThemeColorPalette(
    val secondary: Color,
    val secondaryVariant: Color,
    val onSecondary: Color = FetchPrimitives.white,
    val onSecondaryVariant: Color = FetchPrimitives.white,
    val accentGradient: List<Color> = listOf(secondary),
    /**
     * The colour that marks "here" and "now": watch progress and the current page. The same as
     * the action colour unless a theme sets it apart.
     */
    val accent: Color = secondary,
    val focusBackground: Color,
    val background: Color = FetchPrimitives.neutral950,
    val backgroundElevated: Color = FetchPrimitives.neutral900,
    val backgroundCard: Color = FetchPrimitives.neutral825,
    val surface: Color = FetchPrimitives.neutral875,
    val surfaceVariant: Color = FetchPrimitives.neutral800,
    val panel: Color = FetchPrimitives.neutral900,
    val overlay: Color = Color(0xD9000000),
    val field: Color = FetchPrimitives.neutral850,
    val menu: Color = FetchPrimitives.neutral875,
    val modal: Color = FetchPrimitives.neutral900,
    val playerOverlay: Color = Color(0xCC000000)
)

/**
 * Fetch red: the main action, watch progress and the current page. Deep enough that white text
 * on it passes 4.5:1.
 */
val FetchRed = Color(BrandPalette.FETCH_RED)

/**
 * A built-in theme's palette from its :shared colours: the same values the desktop reads, so a
 * theme looks the same on both.
 */
private fun BrandPalette.Theme.toPalette() = ThemeColorPalette(
    secondary = Color(accent),
    secondaryVariant = Color(accentPressed),
    onSecondary = Color(onAccent),
    onSecondaryVariant = Color(onAccent),
    focusBackground = Color(focusBackground),
    background = Color(background),
    backgroundElevated = Color(backgroundElevated),
    backgroundCard = Color(backgroundCard),
    surface = Color(surface),
    surfaceVariant = Color(surfaceVariant),
    panel = Color(backgroundElevated),
    field = Color(surface),
    menu = Color(surface),
    modal = Color(backgroundElevated)
)

object ThemeColors {
    // Each built-in theme is an art direction, not a hue swap: its own tinted ground ramp
    // (background → elevated → card → surface → variant), an accent with a dark label on it,
    // and a focus background in the same family. Focus itself stays white in every theme.
    /**
     * Fetch's own look: near-monochrome. A true-dark ground with neutral greys and Fetch red
     * as the only colour: the main action, progress and the current page. The artwork brings
     * the rest.
     */
    val Fetch = BrandPalette.Fetch.toPalette()

    /** Blue-black night with a lifted blue, so the Play label can be dark. */
    val Ocean = BrandPalette.Ocean.toPalette()

    /** Green-room black with a clean signal green. */
    val Emerald = BrandPalette.Emerald.toPalette()

    /** Tungsten warmth: brown-black ground, a marquee-bulb accent. */
    val Amber = BrandPalette.Amber.toPalette()

    /**
     * The neutral theme: no hue at all, a near-white accent with a near-black label, so actions
     * read at the highest contrast any built-in theme has.
     */
    val White = ThemeColorPalette(
        secondary = FetchPrimitives.neutral100,
        secondaryVariant = FetchPrimitives.neutral200,
        onSecondary = FetchPrimitives.neutral925,
        onSecondaryVariant = FetchPrimitives.neutral925,
        focusBackground = Color(BrandPalette.White.focusBackground),
        backgroundCard = FetchPrimitives.neutral850
    )

    fun getColorPalette(
        theme: AppTheme,
        customColors: CustomThemeColors = CustomThemeColors.Default
    ): ThemeColorPalette {
        return when (theme) {
            AppTheme.CUSTOM -> customColors.toColorPalette()
            AppTheme.OCEAN -> Ocean
            AppTheme.EMERALD -> Emerald
            AppTheme.AMBER -> Amber
            AppTheme.WHITE -> White
            AppTheme.FETCH -> Fetch
        }
    }
}
