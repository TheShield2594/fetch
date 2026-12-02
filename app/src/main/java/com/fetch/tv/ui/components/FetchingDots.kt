package com.fetch.tv.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import com.fetch.tv.ui.brand.DotMatrix
import com.fetch.tv.ui.brand.Wordmark
import com.fetch.tv.ui.theme.FetchMotion
import com.fetch.tv.ui.theme.FetchTheme
import kotlin.math.abs
import kotlin.math.max

/** One sweep of light across the dots, in ms: slow enough to read as searching, not alarm. */
private const val SWEEP_MS = 1400

/** How wide the lit band is, in dot columns. */
private const val BAND = 6f

/** A dot outside the band: lit enough to see the letters, dim enough that the band leads. */
private const val REST_ALPHA = 0.22f

/**
 * The Fetching state's signature: the FETCH dots, from :shared's [DotMatrix], with a band of light
 * travelling across them while addons are still answering, as the website's Play row does.
 * When [resolved] (a best stream has arrived) the dots dissolve, and the stream's own words take
 * their place in the panel. Decorative: the panel's live line already says what is happening.
 *
 * With reduced motion the dots are drawn still, at rest, and simply fade on resolve.
 */
@Composable
fun FetchingDots(resolved: Boolean, height: Dp, modifier: Modifier = Modifier) {
    val (dots, columns) = remember { DotMatrix.layout(Wordmark.TEXT) }
    val color = FetchTheme.colors.Secondary
    val moving = FetchTheme.fullMotion && !resolved
    val sweep by if (moving) {
        rememberInfiniteTransition(label = "fetching-sweep").animateFloat(
            initialValue = -BAND,
            targetValue = columns + BAND,
            animationSpec = infiniteRepeatable(tween(SWEEP_MS, easing = LinearEasing), RepeatMode.Restart),
            label = "fetching-sweep-x"
        )
    } else {
        remember { androidx.compose.runtime.mutableFloatStateOf(-BAND * 2) }
    }
    val presence by animateFloatAsState(
        targetValue = if (resolved) 0f else 1f,
        animationSpec = FetchMotion.exitTween(),
        label = "fetching-resolve"
    )
    Canvas(
        modifier
            .height(height)
            .width(height * columns / DotMatrix.ROWS)
            .clearAndSetSemantics { }
    ) {
        if (presence <= 0f) return@Canvas
        val unit = size.height / DotMatrix.ROWS
        dots.forEach { dot ->
            val lit = max(0f, 1f - abs(dot.x - sweep) / BAND)
            val alpha = (REST_ALPHA + (1f - REST_ALPHA) * lit) * presence
            // Resolving, each dot shrinks as it fades: the mark comes apart rather than dimming.
            val radius = DotMatrix.DOT_RADIUS * unit * (0.4f + 0.6f * presence)
            drawCircle(color.copy(alpha = alpha), radius = radius, center = Offset(dot.x * unit, dot.y * unit))
        }
    }
}
