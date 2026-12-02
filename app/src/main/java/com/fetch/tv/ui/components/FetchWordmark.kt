package com.fetch.tv.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import com.fetch.tv.ui.brand.DotMatrix
import com.fetch.tv.ui.brand.Wordmark
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.tv.material3.Icon
import com.fetch.tv.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fetch.tv.ui.theme.FetchTheme

/**
 * Fetch's dot-matrix wordmark, drawn from [DotMatrix] in `:shared`: the same dots the desktop and
 * the website draw, at the sizes [Wordmark] sets, so the three are one mark. It was set in the
 * Doto font here, close to the shared letterforms but not the same. The logo only; content titles
 * never use the dot-matrix face.
 *
 * Sized in dp, not sp, so a larger system font scale can't push it past the rail. It never wraps.
 */
@Composable
fun FetchWordmark(modifier: Modifier = Modifier, height: Dp = Wordmark.RAIL_HEIGHT_DP.dp) {
    val color = FetchTheme.colors.TextPrimary
    val (dots, columns) = remember { DotMatrix.layout(Wordmark.TEXT) }
    Canvas(
        modifier
            .height(height)
            .width(height * columns / DotMatrix.ROWS)
            .clearAndSetSemantics { contentDescription = "Fetch" }
    ) {
        val unit = size.height / DotMatrix.ROWS
        dots.forEach { dot ->
            drawCircle(color, radius = DotMatrix.DOT_RADIUS * unit, center = Offset(dot.x * unit, dot.y * unit))
        }
    }
}

/**
 * The Fetch mark: the dog with the play-button ear on a rounded tile in the theme's own colour,
 * so it changes with Settings › Appearance like the rest of the brand: red on Fetch, blue on
 * Ocean, and so on, with the dog in that colour's own label colour so it always reads. Drawn
 * from a vector (the website's path), not the red launcher bitmap, so it can follow the theme.
 *
 * Decoration beside the name or in place of it, so a screen reader hears "Fetch" only once.
 */
@Composable
fun FetchMark(size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(percent = Wordmark.MARK_CORNER_PERCENT))
            .background(FetchTheme.colors.Secondary),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_fetch_dog),
            contentDescription = null,
            tint = FetchTheme.colors.OnSecondary,
            modifier = Modifier.fillMaxSize()
        )
    }
}
