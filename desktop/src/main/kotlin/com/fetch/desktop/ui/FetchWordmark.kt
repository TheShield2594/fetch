package com.fetch.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fetch.tv.ui.brand.DotMatrix
import org.jetbrains.skia.Image as SkiaImage

/**
 * Fetch's dot-matrix wordmark, drawn from [DotMatrix] in `:shared`, the same letterforms the TV's
 * wordmark and the website's are set in. Sized by [height]; the width follows (33 dots wide by 7
 * tall). It is the product's name, so a screen reader hears "Fetch".
 */
@Composable
fun FetchWordmark(height: Dp, modifier: Modifier = Modifier, color: Color = FetchPalette.TextPrimary) {
    val (dots, width) = remember { DotMatrix.layout(com.fetch.tv.ui.brand.Wordmark.TEXT) }
    Canvas(
        modifier
            .height(height)
            .width(height * width / DotMatrix.ROWS)
            .semantics { contentDescription = "Fetch" }
    ) {
        val unit = size.height / DotMatrix.ROWS
        dots.forEach { dot ->
            drawCircle(color, radius = DotMatrix.DOT_RADIUS * unit, center = Offset(dot.x * unit, dot.y * unit))
        }
    }
}

/** The dog on the red tile: the app icon, for the screens that are nothing but brand. */
@Composable
fun FetchMark(size: Dp, modifier: Modifier = Modifier) {
    val painter = remember {
        Thread.currentThread().contextClassLoader.getResourceAsStream("fetch-icon.png")?.use { stream ->
            BitmapPainter(SkiaImage.makeFromEncoded(stream.readBytes()).toComposeImageBitmap())
        }
    } ?: return
    Image(painter, contentDescription = null, modifier = modifier.size(size).clip(RoundedCornerShape(percent = com.fetch.tv.ui.brand.Wordmark.MARK_CORNER_PERCENT)))
}
