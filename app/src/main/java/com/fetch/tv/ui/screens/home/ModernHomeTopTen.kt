package com.fetch.tv.ui.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.Text
import com.fetch.tv.ui.theme.FetchTheme

/**
 * A card in a Top 10 row (#815) with its place drawn large beside it. [rank] null draws the card
 * alone, so every catalog row goes through here. The numeral takes no focus: D-pad moves between
 * the cards as in any row, and the card keeps its own focus ring and size. It is hidden from
 * accessibility too: the card's own label names its place (`home_row_top_ten_card_label`), so
 * TalkBack reads "Number 1, <title>" in one stop.
 */
@Composable
internal fun TopTenRankSlot(
    rank: Int?,
    cardHeight: Dp,
    content: @Composable () -> Unit
) {
    if (rank == null) {
        content()
        return
    }
    val style = topTenNumeralStyle(cardHeight)
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(TopTenNumeralSpacing)
    ) {
        Box(
            modifier = Modifier
                .height(cardHeight)
                .clearAndSetSemantics { },
            contentAlignment = Alignment.BottomCenter
        ) {
            Text(
                text = rank.toString(),
                modifier = Modifier.padding(bottom = FetchTheme.spacing.xxs),
                maxLines = 1,
                softWrap = false,
                style = style
            )
        }
        content()
    }
}

/**
 * How far the card sits from the start of its row item in a Top 10 row: the numeral's width and
 * the space after it, in pixels, for a given rank. Home's expanded-card scroll adds it so a card
 * near the edge widens fully into view. Zero for a row that isn't ranked.
 */
@Composable
internal fun rememberTopTenRankPrefixWidthPx(ranked: Boolean, cardHeight: Dp): (rank: Int) -> Int {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = topTenNumeralStyle(cardHeight)
    val spacingPx = with(density) { TopTenNumeralSpacing.roundToPx() }
    return remember<(Int) -> Int>(ranked, measurer, style, spacingPx) {
        if (!ranked) {
            { _: Int -> 0 }
        } else {
            { rank: Int ->
                measurer.measure(rank.toString(), style, maxLines = 1, softWrap = false).size.width + spacingPx
            }
        }
    }
}

private val TopTenNumeralSpacing: Dp
    @Composable get() = FetchTheme.spacing.xs

@Composable
private fun topTenNumeralStyle(cardHeight: Dp): TextStyle {
    val density = LocalDensity.current
    val numeralSize = with(density) { (cardHeight * TOP_TEN_NUMERAL_HEIGHT_FRACTION).toSp() }
    val color = FetchTheme.colors.TextPrimary
    val strokePx = with(density) { FetchTheme.strokes.heavy.toPx() }
    return remember(numeralSize, color, strokePx) {
        TextStyle(
            fontSize = numeralSize,
            lineHeight = numeralSize,
            fontWeight = FontWeight.Black,
            color = color,
            // Outlined, so the numeral reads as a place and not as part of the artwork.
            drawStyle = Stroke(width = strokePx)
        )
    }
}

/** How tall the numeral is beside its card, as a share of the card's height. */
private const val TOP_TEN_NUMERAL_HEIGHT_FRACTION = 0.62f
