package com.fetch.tv.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
data class FetchIconSizes(
    /** Inline glyphs beside a label: check marks, row chevrons, status icons. */
    val sm: Dp,
    /** A control's own icon, such as the glyph inside an icon button. */
    val md: Dp
)

/**
 * How big a focusable control is. Sizes come from here rather than from [FetchSpacingTokens], so
 * a gap and a control's height can change independently.
 */
@Immutable
data class FetchControlSizes(
    /** Dense lists and inline actions. */
    val compact: Dp,
    /** Every ordinary button and field. */
    val default: Dp,
    /** The square an icon-only button occupies. */
    val icon: Dp
)

@Immutable
data class FetchSettingsSizes(
    val railWidth: Dp,
    val rowMinHeight: Dp,
    /** A code beside a text field, read from the sofa: big enough to scan, small enough to share the dialog. */
    val qrInline: Dp,
    /** A code that is the dialog's content. */
    val qrStandalone: Dp,
    /** A code that carries a lot of text, such as a diagnostics report, so it needs more room to scan. */
    val qrDense: Dp,
    /** The settings text dialog: wide enough for a URL or a key on one line beside the phone code. */
    val textDialogWidth: Dp,
    /** A long block of text (a licence) read in place, scrolled with Up and Down. */
    val textBlockMaxHeight: Dp,
    /** The widest a row's value runs before it is cut short. */
    val valueMaxWidth: Dp,
    /** A short list in a dialog, such as a few placements to pick from. */
    val shortListMaxHeight: Dp,
    /** A switch's track. */
    val switchWidth: Dp,
    /** An icon inside a row or option, such as a check mark. */
    val rowIcon: Dp,
    /** The narrowest pane that has room for the preview panel beside its list (#898). */
    val previewMinPaneWidth: Dp,
    /** The page's icon in the preview panel's hero. */
    val previewHeroIcon: Dp
)

@Immutable
data class FetchPlayerSizes(
    /** A frame of the video above the seek time (#769). */
    val seekThumbnailWidth: Dp
)

@Immutable
data class FetchSizeTokens(
    val icons: FetchIconSizes,
    val controls: FetchControlSizes,
    val settings: FetchSettingsSizes,
    val player: FetchPlayerSizes
)

object FetchSizes {
    val tokens = FetchSizeTokens(
        icons = FetchIconSizes(
            sm = 18.dp,
            md = 24.dp
        ),
        controls = FetchControlSizes(
            compact = 40.dp,
            default = 52.dp,
            icon = 44.dp
        ),
        settings = FetchSettingsSizes(
            railWidth = 220.dp,
            rowMinHeight = 64.dp,
            qrInline = 112.dp,
            qrStandalone = 180.dp,
            qrDense = 300.dp,
            textDialogWidth = 700.dp,
            textBlockMaxHeight = 320.dp,
            valueMaxWidth = 260.dp,
            shortListMaxHeight = 260.dp,
            switchWidth = 46.dp,
            rowIcon = 20.dp,
            previewMinPaneWidth = 600.dp,
            previewHeroIcon = 48.dp
        ),
        player = FetchPlayerSizes(
            seekThumbnailWidth = 192.dp
        )
    )
}
