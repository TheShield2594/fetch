package com.fetch.tv.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import com.fetch.tv.ui.theme.FetchComponents

val LocalLandscapePosterMode = staticCompositionLocalOf { false }
val LocalAlwaysBackdropWithLogo = staticCompositionLocalOf { false }

/** Whether background trailers zoom to fill their frame; false plays them whole, letterboxed. */
val LocalTrailerCropToFill = staticCompositionLocalOf { true }

/**
 * Told the link of a background trailer that failed to play. Home provides it so the dead link
 * leaves its focus-preview map and the next focus resolves a fresh one (#955); elsewhere it
 * does nothing.
 */
val LocalTrailerPreviewFailed = staticCompositionLocalOf<(String) -> Unit> { {} }

@Immutable
data class PosterCardStyle(
    val width: Dp = FetchComponents.tokens.posterCard.width,
    val height: Dp = FetchComponents.tokens.posterCard.height,
    val cornerRadius: Dp = FetchComponents.tokens.posterCard.cornerRadius,
    val focusedScale: Float = FetchComponents.tokens.posterCard.focusedScale,
    /** Draws [FetchCardDefaults.restingBorder] on the card while it isn't focused. */
    val showRestingBorder: Boolean = false
) {
    val aspectRatio: Float
        get() = width.value / height.value
}

object PosterCardDefaults {
    val Style = PosterCardStyle()
}
