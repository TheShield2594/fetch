package com.fetch.tv.ui.brand

import com.fetch.tv.domain.model.CustomThemeColors
import kotlin.math.pow

/**
 * The Custom theme's colours for a client that draws in plain RGB (the Apple TV), worked out from
 * the person's three colours as the Android TV's `CustomThemePalette` does: the ground takes a few
 * percent of the middle colour, each colour is lightened until it reaches 3:1 against the cards it
 * sits on, the label on the accent is black or white, whichever reads better, and colours whose
 * label can't reach 4.5:1 on every one of them aren't saved. Mixing is in sRGB, so a tint can land
 * a shade apart from the Android TV's.
 */
object CustomThemeLook {
    const val MIN_CONTROL_CONTRAST = 3.0
    const val MIN_TEXT_CONTRAST = 4.5
    private const val LIFT_STEPS = 40
    private const val WHITE = 0xFFFFFF
    private const val BLACK = 0x000000

    /** Colours as 0xRRGGBB. [gradient] is what the accent brush draws: [accent] alone for one colour. */
    data class Look(
        val accent: Int,
        val gradient: List<Int>,
        val label: Int,
        val background: Int,
        val card: Int,
        val focus: Int,
        /** Whether a picked colour had to be lightened to stay visible. */
        val adjusted: Boolean,
        /** Whether the label reads on every colour of the brush: the editor saves only then. */
        val meetsContrast: Boolean,
    )

    fun of(colors: CustomThemeColors): Look {
        val tint = colors.second
        fun ground(base: Long, amount: Double) = mix((base and 0xFFFFFF).toInt(), tint, amount)
        val card = ground(BrandPalette.CustomGround.CARD, 0.06)
        val lifted = colors.colors.map { lift(it, card) }
        val accent = lifted[1]
        val picked = if (colors.isSolid) listOf(colors.second) else colors.colors
        val pickedBrush = if (colors.isSolid) listOf(accent) else lifted
        val label = bestLabel(pickedBrush)
        val labelContrast = pickedBrush.minOf { contrast(label, it) }
        val brush = if (labelContrast >= MIN_TEXT_CONTRAST) pickedBrush else listOf(accent)
        return Look(
            accent = accent,
            gradient = brush,
            label = bestLabel(brush),
            background = ground(BrandPalette.CustomGround.BACKGROUND, 0.025),
            card = card,
            focus = ground(BrandPalette.CustomGround.FOCUS, 0.18),
            adjusted = picked != pickedBrush,
            meetsContrast = labelContrast >= MIN_TEXT_CONTRAST && pickedBrush.all { contrast(it, card) >= MIN_CONTROL_CONTRAST },
        )
    }

    /** WCAG contrast between two 0xRRGGBB colours, 1 to 21. */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val c = ((color shr shift) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    /** [color] mixed towards white in small steps until it reaches 3:1 against [background]. */
    private fun lift(color: Int, background: Int): Int {
        if (contrast(color, background) >= MIN_CONTROL_CONTRAST) return color
        for (step in 1..LIFT_STEPS) {
            val lifted = mix(color, WHITE, step.toDouble() / LIFT_STEPS)
            if (contrast(lifted, background) >= MIN_CONTROL_CONTRAST) return lifted
        }
        return WHITE
    }

    private fun bestLabel(fills: List<Int>): Int {
        val onBlack = fills.minOf { contrast(BLACK, it) }
        val onWhite = fills.minOf { contrast(WHITE, it) }
        return if (onBlack > onWhite) BLACK else WHITE
    }

    private fun mix(from: Int, to: Int, amount: Double): Int {
        fun channel(shift: Int): Int {
            val a = (from shr shift) and 0xFF
            val b = (to shr shift) and 0xFF
            return (a + (b - a) * amount + 0.5).toInt().coerceIn(0, 255)
        }
        return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
