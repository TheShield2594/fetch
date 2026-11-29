package com.fetch.tv.ui.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.theme.FetchTheme

/**
 * A card in a Top 10 row (#815) with its place drawn large beside it. [rank] null draws the card
 * alone, so every catalog row goes through here. The numeral takes no focus: D-pad moves between
 * the cards as in any row, and the card keeps its own focus ring and size.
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
    val density = LocalDensity.current
    val numeralSize = with(density) { (cardHeight * TOP_TEN_NUMERAL_HEIGHT_FRACTION).toSp() }
    val description = stringResource(R.string.home_row_top_ten_rank, rank)
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
    ) {
        Box(
            modifier = Modifier
                .height(cardHeight)
                .clearAndSetSemantics { contentDescription = description },
            contentAlignment = Alignment.BottomCenter
        ) {
            Text(
                text = rank.toString(),
                modifier = Modifier.padding(bottom = FetchTheme.spacing.xxs),
                maxLines = 1,
                softWrap = false,
                style = TextStyle(
                    fontSize = numeralSize,
                    lineHeight = numeralSize,
                    fontWeight = FontWeight.Black,
                    color = FetchTheme.colors.TextPrimary,
                    // Outlined, so the numeral reads as a place and not as part of the artwork.
                    drawStyle = Stroke(width = with(density) { FetchTheme.strokes.heavy.toPx() })
                )
            )
        }
        content()
    }
}

/** How tall the numeral is beside its card, as a share of the card's height. */
private const val TOP_TEN_NUMERAL_HEIGHT_FRACTION = 0.62f
