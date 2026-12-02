package com.fetch.tv.ui.theme

import androidx.annotation.FontRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import com.fetch.tv.ui.brand.TypeScale
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Typography
import com.fetch.tv.R
import com.fetch.tv.domain.model.AppFont

/**
 * One weight of a variable font. Without the weight axis set, Android draws the font's default
 * instance for every weight, so SemiBold and Bold came out Regular.
 */
@OptIn(ExperimentalTextApi::class)
private fun variableFont(@FontRes resId: Int, weight: FontWeight) = Font(
    resId = resId,
    weight = weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight))
)

val DMSansFamily = FontFamily(
    variableFont(R.font.dm_sans_variable, FontWeight.Normal),
    variableFont(R.font.dm_sans_variable, FontWeight.Medium),
    variableFont(R.font.dm_sans_variable, FontWeight.SemiBold),
    variableFont(R.font.dm_sans_variable, FontWeight.Bold)
)

val InterFamily = FontFamily(
    variableFont(R.font.inter_variable, FontWeight.Normal),
    variableFont(R.font.inter_variable, FontWeight.Medium),
    variableFont(R.font.inter_variable, FontWeight.SemiBold),
    variableFont(R.font.inter_variable, FontWeight.Bold)
)

val OpenSansFamily = FontFamily(
    variableFont(R.font.opensans_variable, FontWeight.Normal),
    variableFont(R.font.opensans_variable, FontWeight.Medium),
    variableFont(R.font.opensans_variable, FontWeight.SemiBold),
    variableFont(R.font.opensans_variable, FontWeight.Bold)
)

val SchibstedGroteskFamily = FontFamily(
    variableFont(R.font.schibsted_grotesk_variable, FontWeight.Normal),
    variableFont(R.font.schibsted_grotesk_variable, FontWeight.Medium),
    variableFont(R.font.schibsted_grotesk_variable, FontWeight.SemiBold),
    variableFont(R.font.schibsted_grotesk_variable, FontWeight.Bold),
    variableFont(R.font.schibsted_grotesk_variable, FontWeight.ExtraBold)
)

fun getFontFamily(appFont: AppFont): FontFamily = when (appFont) {
    AppFont.SCHIBSTED_GROTESK -> SchibstedGroteskFamily
    AppFont.INTER -> InterFamily
    AppFont.DM_SANS -> DMSansFamily
    AppFont.OPEN_SANS -> OpenSansFamily
}

@Immutable
data class FetchTextStyleTokens(
    val headline: TextStyle,
    val sectionTitle: TextStyle,
    val cardTitle: TextStyle,
    /** A title that leads its row or panel: the card title's size in SemiBold. */
    val titleStrong: TextStyle,
    val body: TextStyle,
    val bodyCompact: TextStyle,
    val metadata: TextStyle,
    /** Stream specs ("4K · DV · Atmos · Cached"). */
    val spec: TextStyle,
    val badge: TextStyle,
    /** Tracked capitals above or beside a title, such as the Library source label. */
    val eyebrow: TextStyle,
    val button: TextStyle,
    val tab: TextStyle
)

/**
 * The scale has one style per size and weight. Material's slots that used to differ only by a
 * hair of letter spacing (bodyMedium and bodySmall; titleSmall, labelLarge and labelMedium) now
 * share one style each, so 14sp text looks the same whichever slot a screen picked.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
fun buildFetchTypography(fontFamily: FontFamily): Typography {
    // The roles live in :shared's TypeScale, so the desktop sets the same scale. Display sizes
    // are titles over artwork: medium, not heavy, a cinema title card rather than a headline.
    fun style(role: TypeScale.Role) = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight(role.weight),
        fontSize = role.size.sp,
        lineHeight = role.lineHeight.sp,
        letterSpacing = role.letterSpacing.sp
    )
    return Typography(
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
        // 12sp is the floor for every style: 24px at 1080p. Only badges and chips sit here.
        labelSmall = style(TypeScale.labelSmall)
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
val FetchTypography = buildFetchTypography(SchibstedGroteskFamily)

@OptIn(ExperimentalTvMaterial3Api::class)
fun buildFetchTextStyles(typography: Typography): FetchTextStyleTokens = FetchTextStyleTokens(
    headline = typography.headlineLarge,
    sectionTitle = typography.headlineMedium,
    cardTitle = typography.titleMedium,
    titleStrong = typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    body = typography.bodyLarge,
    bodyCompact = typography.bodyMedium,
    metadata = typography.labelMedium,
    // No tabular figures: they widen the decimal point ("18 . 2 GB") and a spec line never
    // lines up in columns.
    spec = typography.labelMedium.copy(
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.sp
    ),
    badge = typography.labelSmall.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.5.sp
    ),
    eyebrow = typography.labelLarge.copy(
        fontWeight = FontWeight.Medium,
        letterSpacing = 2.sp
    ),
    button = typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    tab = typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
)

@OptIn(ExperimentalTvMaterial3Api::class)
val FetchTextStyles = buildFetchTextStyles(FetchTypography)
