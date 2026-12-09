package com.fetch.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.withStyle
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.streams.PlainSpecWords
import com.fetch.tv.core.streams.SpecLine
import com.fetch.tv.core.streams.inPlainWords
import com.fetch.tv.ui.theme.FetchTheme

/**
 * True when spec lines should be read in plain words ("Best picture · Cinema sound · Starts now")
 * instead of "4K · DV · Atmos · Cached": in Essential mode and on a Simple profile.
 */
val LocalPlainSpecLines = staticCompositionLocalOf { false }

/**
 * Draws a [SpecLine] in Fetch's spec style: dimmed separators, and the cached
 * label in [cachedColor] so the one thing that means "starts instantly" stands out.
 *
 * On a coloured surface, such as the detail page's Play button, pass the surface's content
 * colour as [cachedColor].
 *
 * Under [LocalPlainSpecLines] the line is shown in plain words; see [inPlainWords].
 */
@Composable
fun SpecStrip(
    line: SpecLine,
    modifier: Modifier = Modifier,
    style: TextStyle = FetchTheme.textStyles.spec,
    color: Color = FetchTheme.colors.TextSecondary,
    cachedColor: Color = FetchTheme.colors.TextPrimary
) {
    val shown = if (LocalPlainSpecLines.current) {
        val words = plainSpecWords()
        remember(line, words) { line.inPlainWords(words) }
    } else {
        line
    }
    if (shown.parts.isEmpty()) return
    val separatorColor = color.copy(alpha = color.alpha * 0.5f)
    val text = remember(shown, color, cachedColor, separatorColor) {
        buildAnnotatedString {
            shown.parts.forEachIndexed { index, part ->
                if (index > 0) withStyle(SpanStyle(color = separatorColor)) { append(SpecLine.SEPARATOR) }
                if (part == shown.cached && index == shown.parts.lastIndex) {
                    withStyle(SpanStyle(color = cachedColor)) { append(part) }
                } else {
                    append(part)
                }
            }
        }
    }
    Text(
        text = text,
        style = style,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

@Composable
private fun plainSpecWords(): PlainSpecWords {
    val best = stringResource(R.string.plain_spec_best_picture)
    val hd = stringResource(R.string.plain_spec_hd_picture)
    val sd = stringResource(R.string.plain_spec_sd_picture)
    val cinema = stringResource(R.string.plain_spec_cinema_sound)
    val surround = stringResource(R.string.plain_spec_surround_sound)
    val startsNow = stringResource(R.string.plain_spec_starts_now)
    return remember(best, hd, sd, cinema, surround, startsNow) {
        PlainSpecWords(best, hd, sd, cinema, surround, startsNow)
    }
}
