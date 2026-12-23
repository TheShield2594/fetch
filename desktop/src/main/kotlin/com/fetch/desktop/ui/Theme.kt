package com.fetch.desktop.ui

import com.fetch.tv.ui.brand.BrandPalette
import com.fetch.tv.ui.brand.FocusSpec
import com.fetch.tv.ui.brand.TypeScale
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.lerp
import com.fetch.tv.domain.model.AppTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The TV app's default dark palette: near-black surfaces, white text and its red accent. */
object FetchPalette {
    // The surfaces and text follow Appearance's contrast, AMOLED and Custom theme settings (see
    // ThemeLook.kt). Reading them in composition follows changes.
    private var appearance = com.fetch.desktop.data.AppearanceSettings()
    private var theme = AppTheme.FETCH
    private val surfaceState = mutableStateOf(SurfaceColors.Default)
    val Surfaces: SurfaceColors get() = surfaceState.value
    val Background: Color get() = surfaceState.value.background
    val Surface: Color get() = surfaceState.value.surface
    val SurfaceRaised: Color get() = surfaceState.value.surfaceRaised
    val SurfaceHigh: Color get() = surfaceState.value.surfaceHigh
    val Outline: Color get() = surfaceState.value.outline
    val TextPrimary: Color get() = surfaceState.value.textPrimary
    val TextSecondary: Color get() = surfaceState.value.textSecondary
    val TextMuted: Color get() = surfaceState.value.textMuted
    private val accentState = mutableStateOf(accentFor(AppTheme.FETCH))
    private val fontState = mutableStateOf(com.fetch.tv.domain.model.AppFont.SCHIBSTED_GROTESK)

    /** Appearance › App Font. */
    val Font: com.fetch.tv.domain.model.AppFont get() = fontState.value

    /** The Custom theme's accent, from its colours. */
    val CustomAccent: Color get() = customAccent(appearance.customColors)

    /** The keyboard focus ring: the TV app's near-white (`neutral100`), white with Increase contrast. */
    val FocusRing: Color get() = Color(if (HighContrast) FocusSpec.HIGH_CONTRAST_RING_ARGB else FocusSpec.RING_ARGB)

    /** Appearance › Increase contrast. */
    val HighContrast: Boolean get() = highContrastState.value
    private val highContrastState = mutableStateOf(false)
    /** Appearance › Reduce motion: cards don't grow under the pointer or the keyboard. */
    val ReduceMotion: Boolean get() = reduceMotionState.value
    private val reduceMotionState = mutableStateOf(false)

    /** The theme's accent. Reading it in composition follows theme changes. */
    val Accent: Color get() = accentState.value
    /**
     * The accent as the colour of words: lifted until it has 4.5:1 on every surface, the accent's own
     * tint included (#1753). Fetch's red needs it; the other built-in accents are light enough.
     */
    val AccentText: Color get() = Accent.liftedForContrast(listOf(Background, Surface, SurfaceRaised, SurfaceHigh, AccentDim, PointedAt), MIN_TEXT_CONTRAST)
    /** The edge of a field or a check box, which is all that shows where it is: 3:1 on what it sits on (#1753). */
    val ControlOutline: Color get() = Outline.liftedForContrast(listOf(Background, Surface, SurfaceRaised, PointedAt), MIN_CONTROL_CONTRAST)
    /** A raised row with the pointer on it: the lightest thing either of them is on. */
    private val PointedAt: Color get() = TextPrimary.copy(alpha = 0.08f).compositeOver(SurfaceRaised)
    /** The accent sunk into the background, for the selected sidebar tile. */
    val AccentDim: Color get() = lerp(Background, Accent, 0.22f)
    /** Text on the accent: dark on the light accents (White, Graphite, Amber…). */
    val OnAccent: Color get() = readableOn(listOf(Accent))

    fun setTheme(theme: AppTheme) {
        this.theme = theme
        accentState.value = accentFor(theme)
        surfaceState.value = surfaceColors(theme, appearance)
    }

    /** Appearance's contrast, AMOLED, Custom theme colours and font. */
    fun setAppearance(appearance: com.fetch.desktop.data.AppearanceSettings) {
        this.appearance = appearance
        highContrastState.value = appearance.highContrast
        reduceMotionState.value = appearance.reduceMotion
        fontState.value = appearance.appFont
        setTheme(theme)
    }
    val Imdb = Color(BrandPalette.Marks.IMDB)
    /** The TV's error red (see FocusSpec.ERROR_ARGB): softer than the accent, so it can't pass for a button. */
    val Error = Color(FocusSpec.ERROR_ARGB)
    val Warning = Color(BrandPalette.WARNING)
    val Success = Color(BrandPalette.SUCCESS)
    /** "Live": its own red, since the accent means go and here. */
    val Live = Color(BrandPalette.LIVE)
}

/** Each theme's accent, from :shared's palette (the same the TV reads). */
fun accentFor(theme: AppTheme): Color =
    if (theme == AppTheme.CUSTOM) FetchPalette.CustomAccent else Color(BrandPalette.theme(theme).accent)

private fun fetchColors() = darkColorScheme(
    primary = FetchPalette.Accent,
    onPrimary = FetchPalette.OnAccent,
    primaryContainer = FetchPalette.AccentDim,
    onPrimaryContainer = FetchPalette.TextPrimary,
    secondary = FetchPalette.TextPrimary,
    onSecondary = FetchPalette.Background,
    secondaryContainer = FetchPalette.SurfaceHigh,
    onSecondaryContainer = FetchPalette.TextPrimary,
    background = FetchPalette.Background,
    onBackground = FetchPalette.TextPrimary,
    surface = FetchPalette.Surface,
    onSurface = FetchPalette.TextPrimary,
    surfaceVariant = FetchPalette.SurfaceRaised,
    onSurfaceVariant = FetchPalette.TextSecondary,
    surfaceContainer = FetchPalette.Surface,
    surfaceContainerHigh = FetchPalette.SurfaceRaised,
    surfaceContainerHighest = FetchPalette.SurfaceHigh,
    outline = FetchPalette.Outline,
    outlineVariant = FetchPalette.SurfaceHigh,
    error = FetchPalette.Error,
    onError = readableOn(listOf(FetchPalette.Error))
)

/**
 * The TV's type scale, from :shared's TypeScale: the "title card" voice, display sizes in Medium
 * rather than Material's stock scale with an ExtraBold display, so a title on the desktop is set
 * the way the TV sets it. The family is applied per Appearance › App Font (see withFontFamily).
 */
private val FetchTypography: Typography = run {
    fun style(role: TypeScale.Role) = TextStyle(
        fontWeight = FontWeight(role.weight),
        fontSize = role.size.sp,
        lineHeight = role.lineHeight.sp,
        letterSpacing = role.letterSpacing.sp
    )
    Typography(
        displayLarge = style(TypeScale.displayLarge),
        displayMedium = style(TypeScale.displayMedium),
        displaySmall = style(TypeScale.displaySmall),
        headlineLarge = style(TypeScale.headlineLarge),
        headlineMedium = style(TypeScale.headlineMedium),
        headlineSmall = style(TypeScale.headlineSmall),
        titleLarge = style(TypeScale.titleLarge),
        titleMedium = style(TypeScale.titleMedium),
        titleSmall = style(TypeScale.titleSmall),
        bodyLarge = style(TypeScale.bodyLarge),
        bodyMedium = style(TypeScale.bodyMedium),
        bodySmall = style(TypeScale.bodySmall),
        labelLarge = style(TypeScale.labelLarge),
        labelMedium = style(TypeScale.labelMedium),
        labelSmall = style(TypeScale.labelSmall)
    )
}

/** Small uppercase label, like "BEST MATCH" on the TV detail page: the TV's badge style. */
val OverlineStyle = TextStyle(
    fontSize = TypeScale.labelSmall.size.sp,
    lineHeight = TypeScale.labelSmall.lineHeight.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = 1.6.sp
)

/**
 * A thin, rounded scrollbar that brightens on hover. Every long page has one, so a mouse user
 * can grab it to jump around instead of only using the wheel.
 */
private val FetchScrollbarStyle = ScrollbarStyle(
    minimalHeight = 48.dp,
    thickness = 8.dp,
    shape = RoundedCornerShape(4.dp),
    hoverDurationMillis = 250,
    unhoverColor = Color.White.copy(alpha = 0.18f),
    hoverColor = Color.White.copy(alpha = 0.45f)
)

@Composable
fun FetchTheme(content: @Composable () -> Unit) {
    val accent = FetchPalette.Accent
    val surfaces = FetchPalette.Surfaces
    val colors = remember(accent, surfaces) { fetchColors() }
    val font = FetchPalette.Font
    val typography = remember(font) { FetchTypography.withFontFamily(fontFamilyFor(font)) }
    MaterialTheme(colorScheme = colors, typography = typography) {
        CompositionLocalProvider(LocalScrollbarStyle provides FetchScrollbarStyle, content = content)
    }
}
