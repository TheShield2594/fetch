package com.fetch.desktop.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.fetch.desktop.data.AppearanceSettings
import com.fetch.tv.domain.model.AppFont
import com.fetch.tv.domain.model.AppTheme
import com.fetch.tv.domain.model.CustomThemeColors
import com.fetch.tv.ui.brand.BrandPalette
import com.fetch.tv.ui.brand.BrandPalette.CustomGround

/**
 * The window's surfaces and text, worked out from the theme and Appearance's settings as the TV
 * app's `FetchColorScheme` does: Increase contrast brightens secondary text and borders, AMOLED
 * Mode makes the background pure black (and with Pure Black Surfaces the cards too), and the
 * Custom theme tints the surfaces with its colour.
 */
data class SurfaceColors(
    val background: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val surfaceHigh: Color,
    val outline: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color
) {
    companion object {
        /** A built-in theme's ground and text, from :shared, as the TV draws them. */
        fun of(theme: BrandPalette.Theme) = SurfaceColors(
            background = Color(theme.background),
            surface = Color(theme.surface),
            surfaceRaised = Color(theme.surfaceVariant),
            surfaceHigh = Color(theme.focusBackground),
            outline = Color(BrandPalette.BORDER),
            textPrimary = Color(BrandPalette.TEXT_PRIMARY),
            textSecondary = Color(BrandPalette.TEXT_SECONDARY),
            textMuted = Color(BrandPalette.TEXT_TERTIARY)
        )

        val Default = of(BrandPalette.Fetch)
    }
}

fun surfaceColors(theme: AppTheme, appearance: AppearanceSettings): SurfaceColors {
    // Each theme's own tinted ground, as on TV: Ocean is blue-black, Amber brown-black.
    var c = SurfaceColors.of(BrandPalette.theme(theme))
    if (theme == AppTheme.CUSTOM) {
        // The TV's custom palette: surfaces take a faint tint of the middle colour.
        val tint = Color(appearance.customColors.second or 0xFF000000.toInt())
        fun surface(base: Long, amount: Float) = lerp(Color(base), tint, amount)
        c = c.copy(
            background = surface(CustomGround.BACKGROUND, 0.025f),
            surface = surface(CustomGround.SURFACE, 0.05f),
            // The card the accent is lifted against (see customCard), so the 3:1 holds.
            surfaceRaised = surface(CustomGround.CARD, 0.06f),
            surfaceHigh = surface(CustomGround.FOCUS, 0.18f)
        )
    }
    if (appearance.highContrast) {
        c = c.copy(
            textSecondary = Color(BrandPalette.TEXT_SECONDARY_HIGH_CONTRAST),
            textMuted = Color(BrandPalette.TEXT_TERTIARY_HIGH_CONTRAST),
            outline = Color(BrandPalette.BORDER_HIGH_CONTRAST)
        )
    }
    if (appearance.amoledMode) c = c.copy(background = Color(BrandPalette.BLACK))
    if (appearance.pureBlackSurfaces) c = c.copy(surface = Color(BrandPalette.BLACK), surfaceRaised = Color(BrandPalette.BLACK))
    return c
}

/**
 * The Custom theme's accent: its middle colour, lifted towards white until it has 3:1 contrast
 * with the cards it sits on, as on TV, so a very dark pick still gives a visible Play button.
 * The stored colours never change.
 */
fun customAccent(colors: CustomThemeColors): Color =
    Color(colors.second or 0xFF000000.toInt()).liftedForContrast(customCard(colors), MIN_CONTROL_CONTRAST)

private fun customCard(colors: CustomThemeColors): Color =
    lerp(Color(CustomGround.CARD), Color(colors.second or 0xFF000000.toInt()), 0.06f)

/**
 * The Custom editor's contrast check, as on TV (the TV draws a saved gradient, so all three
 * colours count there): with the label black or white, whichever reads better, it reaches 4.5:1
 * on every colour of the accent, and each colour reaches 3:1 against the cards. The editor
 * won't save colours that fail.
 */
fun customColorsMeetContrast(colors: CustomThemeColors): Boolean {
    val card = customCard(colors)
    val brush = if (colors.isSolid) {
        listOf(customAccent(colors))
    } else {
        colors.colors.map { Color(it or 0xFF000000.toInt()).liftedForContrast(card, MIN_CONTROL_CONTRAST) }
    }
    val label = readableOn(brush)
    return brush.all { contrastRatio(label, it) >= MIN_TEXT_CONTRAST && contrastRatio(it, card) >= MIN_CONTROL_CONTRAST }
}

/** Black or white, whichever has the higher worst-case contrast on [fills] (as the TV's labels). */
fun readableOn(fills: List<Color>): Color {
    val onBlack = fills.minOf { contrastRatio(Color.Black, it) }
    val onWhite = fills.minOf { contrastRatio(Color.White, it) }
    return if (onBlack > onWhite) Color.Black else Color.White
}

/** WCAG's minimum for body-size text. */
const val MIN_TEXT_CONTRAST = 4.5f

/** WCAG's minimum for a control against what surrounds it. */
const val MIN_CONTROL_CONTRAST = 3f

/** True when [customAccent] had to lighten the picked colour. */
fun customAccentAdjusted(colors: CustomThemeColors): Boolean =
    customAccent(colors) != Color(colors.second or 0xFF000000.toInt())

fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance() + 0.05f
    val lb = b.luminance() + 0.05f
    return if (la > lb) la / lb else lb / la
}

internal fun Color.liftedForContrast(background: Color, minRatio: Float): Color = liftedForContrast(listOf(background), minRatio)

/** This colour, mixed with white until it has [minRatio] on every one of [grounds]. */
internal fun Color.liftedForContrast(grounds: List<Color>, minRatio: Float): Color {
    fun passes(color: Color) = grounds.all { contrastRatio(color, it) >= minRatio }
    if (passes(this)) return this
    for (step in 1..40) {
        val lifted = lerp(this, Color.White, step / 40f)
        if (passes(lifted)) return lifted
    }
    return Color.White
}

// --- Fonts ---

/** The bundled font files (copied from the TV app's `res/font` at build time). */
private fun fontFile(font: AppFont): String? = when (font) {
    AppFont.SCHIBSTED_GROTESK -> "fonts/schibsted_grotesk_variable.ttf"
    AppFont.INTER -> "fonts/inter_variable.ttf"
    AppFont.DM_SANS -> "fonts/dm_sans_variable.ttf"
    AppFont.OPEN_SANS -> "fonts/opensans_variable.ttf"
}

private val fontFamilies = mutableMapOf<AppFont, FontFamily>()

/**
 * The app font, one variable font file set to each weight (without the weight axis set, every
 * weight draws as the file's default, as the TV app found). Falls back to the system font when the
 * file isn't on the classpath (a build without the TV app's fonts).
 */
fun fontFamilyFor(font: AppFont): FontFamily = fontFamilies.getOrPut(font) {
    val path = fontFile(font)?.takeIf { Thread.currentThread().contextClassLoader?.getResource(it) != null || AppFont::class.java.classLoader.getResource(it) != null }
        ?: return@getOrPut FontFamily.Default
    val weights = listOf(FontWeight.Light, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold)
    runCatching {
        @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
        FontFamily(weights.map { w ->
            androidx.compose.ui.text.platform.Font(path, w, androidx.compose.ui.text.font.FontStyle.Normal, FontVariation.Settings(FontVariation.weight(w.weight)))
        })
    }.getOrDefault(FontFamily.Default)
}

/** [this] with every style in [family]. */
fun Typography.withFontFamily(family: FontFamily): Typography {
    fun TextStyle.f() = copy(fontFamily = family)
    return copy(
        displayLarge = displayLarge.f(), displayMedium = displayMedium.f(), displaySmall = displaySmall.f(),
        headlineLarge = headlineLarge.f(), headlineMedium = headlineMedium.f(), headlineSmall = headlineSmall.f(),
        titleLarge = titleLarge.f(), titleMedium = titleMedium.f(), titleSmall = titleSmall.f(),
        bodyLarge = bodyLarge.f(), bodyMedium = bodyMedium.f(), bodySmall = bodySmall.f(),
        labelLarge = labelLarge.f(), labelMedium = labelMedium.f(), labelSmall = labelSmall.f()
    )
}
