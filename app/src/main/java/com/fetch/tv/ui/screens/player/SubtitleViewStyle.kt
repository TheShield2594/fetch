@file:androidx.annotation.OptIn(UnstableApi::class)

package com.fetch.tv.ui.screens.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import com.fetch.tv.data.local.SubtitleStyleSettings

/**
 * Styles a subtitle view with the profile's subtitle settings: size, bold, colours, outline and
 * position. The player and Settings' subtitle sample (#898) both use this, so the sample shows the
 * line as the player would draw it. [textSizeScale] shrinks the text for a view smaller than the
 * screen; [liftPx] keeps the line clear of the player's controls.
 */
internal fun SubtitleView.applyFetchSubtitleStyle(
    subtitleStyle: SubtitleStyleSettings,
    useSystemStyle: Boolean,
    isAss: Boolean,
    liftPx: Float,
    textSizeScale: Float = 1f
) {
    if (useSystemStyle) {
        setUserDefaultTextSize()
        setUserDefaultStyle()
        setApplyEmbeddedFontSizes(false)
        alpha = 1f
    } else {
        val baseFontSize = 24f
        val scaledFontSize = baseFontSize * (subtitleStyle.size / 100f) * textSizeScale
        setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, scaledFontSize)
        setApplyEmbeddedFontSizes(false)

        val typeface = if (subtitleStyle.bold) {
            android.graphics.Typeface.DEFAULT_BOLD
        } else {
            android.graphics.Typeface.DEFAULT
        }

        val edgeType = if (subtitleStyle.outlineEnabled) {
            androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE
        } else {
            androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE
        }

        val layerColors = subtitleLayerColors(
            textColor = subtitleStyle.textColor,
            backgroundColor = subtitleStyle.backgroundColor,
            outlineColor = subtitleStyle.outlineColor,
            outlineEnabled = subtitleStyle.outlineEnabled
        )
        setStyle(
            androidx.media3.ui.CaptionStyleCompat(
                layerColors.text,
                layerColors.background,
                android.graphics.Color.TRANSPARENT,
                edgeType,
                layerColors.outline,
                typeface
            )
        )
        alpha = layerColors.layerAlpha
    }

    // Embedded colours and fonts would override the system style the user chose.
    setApplyEmbeddedStyles(!isAss && !useSystemStyle)

    val bottomPaddingFraction =
        (0.06f + (subtitleStyle.verticalOffset / 250f)).coerceIn(0f, 0.4f)
    setBottomPaddingFraction(bottomPaddingFraction)

    post {
        val extraPadding = (height * (subtitleStyle.verticalOffset / 400f)).toInt().coerceAtLeast(0)
        setPadding(paddingLeft, paddingTop, paddingRight, extraPadding)
        val availableHeight = height - extraPadding
        if (liftPx > 0f && availableHeight > 0) {
            setBottomPaddingFraction(
                maxOf(bottomPaddingFraction, (liftPx - extraPadding) / availableHeight).coerceIn(0f, 0.5f)
            )
        }
    }
}
