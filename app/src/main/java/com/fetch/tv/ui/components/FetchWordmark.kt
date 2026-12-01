package com.fetch.tv.ui.components

import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.fetch.tv.ui.theme.DotoFamily
import com.fetch.tv.ui.theme.FetchTheme

/**
 * Fetch's dot-matrix wordmark, drawn rather than a bitmap so it stays crisp at the rail's small
 * size. The logo only; content titles never use the dot-matrix face.
 *
 * Sized in dp, not sp, so a larger system font scale can't push it past the collapsed rail:
 * Doto is monospaced at 0.6em, so "FETCH" is about 3.6 × [size] wide with its letter spacing
 * (50dp at the default, inside the rail's 72dp). It never wraps.
 */
@Composable
fun FetchWordmark(modifier: Modifier = Modifier, size: Dp = 14.dp) {
    val fontSize = with(LocalDensity.current) { size.toSp() }
    Text(
        text = "FETCH",
        style = TextStyle(
            fontFamily = DotoFamily,
            fontWeight = FontWeight.Bold,
            fontSize = fontSize,
            lineHeight = fontSize,
            letterSpacing = fontSize * 0.12f
        ),
        color = FetchTheme.colors.TextPrimary,
        maxLines = 1,
        softWrap = false,
        modifier = modifier.clearAndSetSemantics { contentDescription = "Fetch" }
    )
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
            .clip(RoundedCornerShape(percent = MARK_CORNER_PERCENT))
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

/** The tile's corner, as a share of its side: the launcher icon's and the website's 23 of 100. */
private const val MARK_CORNER_PERCENT = 23
