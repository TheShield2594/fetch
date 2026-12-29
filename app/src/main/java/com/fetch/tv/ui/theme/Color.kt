package com.fetch.tv.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance

@Immutable
data class FetchSurfaceColors(
    val background: Color,
    val raised: Color,
    val card: Color,
    val default: Color,
    val variant: Color,
    val panel: Color,
    val overlay: Color,
    val field: Color,
    val menu: Color,
    val modal: Color,
    val playerOverlay: Color,
    val divider: Color
)

@Immutable
data class FetchTextColors(
    val primary: Color,
    val secondary: Color,
    val tertiary: Color,
    val disabled: Color,
    val inverse: Color,
    val onAccent: Color,
    val onOverlay: Color,
    val metadata: Color
)

@Immutable
data class FetchFocusColors(
    val ring: Color,
    val background: Color,
    val content: Color,
    val accent: Color,
    val scrim: Color
)

@Immutable
data class FetchSelectionColors(
    val background: Color,
    val foreground: Color,
    val border: Color,
    val mutedBackground: Color,
    val mutedForeground: Color
)

@Immutable
data class FetchMediaColors(
    val heroScrim: Color,
    val imageScrim: Color,
    val posterFallback: Color,
    val videoControlsScrim: Color,
    val glassPanelTop: Color,
    val glassPanelMiddle: Color,
    val glassPanelBottom: Color,
    val glow: Color
)

@Immutable
data class FetchStatusColors(
    val rating: Color,
    val error: Color,
    val warning: Color,
    val success: Color,
    val info: Color,
    val torrent: Color,
    val premium: Color
)

@Immutable
data class FetchDisabledColors(
    val container: Color,
    val content: Color,
    val border: Color,
    val overlay: Color
)

@Immutable
data class FetchSourceColors(
    val trakt: Color,
    val tmdb: Color,
    val imdb: Color,
    val mdblist: Color
)

@Immutable
data class FetchContrastPair(
    val foreground: Color,
    val background: Color,
    /** Names the pair in ThemeContrastTest's report. */
    val label: String = ""
)

/**
 * @param highContrast the "Increase contrast" setting: secondary and tertiary text, borders,
 * dividers and the focus ring move to brighter neutrals, and scrims behind text get darker.
 */
class FetchColorScheme(
    palette: ThemeColorPalette,
    amoledMode: Boolean = false,
    amoledSurfacesMode: Boolean = false,
    highContrast: Boolean = false
) {
    private val pureBlack = FetchPrimitives.black
    private val pureBlackSurfaces = amoledMode && amoledSurfacesMode

    val Background = if (amoledMode) pureBlack else palette.background
    val BackgroundElevated = if (pureBlackSurfaces) pureBlack else palette.backgroundElevated
    val BackgroundCard = if (pureBlackSurfaces) pureBlack else palette.backgroundCard
    val Surface = if (pureBlackSurfaces) pureBlack else palette.surface
    val SurfaceVariant = if (pureBlackSurfaces) pureBlack else palette.surfaceVariant
    val Panel = if (pureBlackSurfaces) pureBlack else palette.panel
    val Overlay = palette.overlay
    val Field = if (pureBlackSurfaces) pureBlack else palette.field
    val Menu = if (pureBlackSurfaces) pureBlack else palette.menu
    val Modal = if (pureBlackSurfaces) pureBlack else palette.modal
    val PlayerOverlay = palette.playerOverlay
    val Divider = if (highContrast) FetchPrimitives.neutral600 else FetchPrimitives.neutral750

    val Primary = FetchPrimitives.neutral500
    val OnPrimary = FetchPrimitives.neutral925
    val Secondary = palette.secondary
    val SecondaryVariant = palette.secondaryVariant
    val OnSecondary = palette.onSecondary
    val OnSecondaryVariant = palette.onSecondaryVariant
    /** "Here" and "now": progress fills and the current page. Never a label colour. */
    val Accent = palette.accent
    /**
     * The accent as a label ("BEST MATCH"): lifted towards white until it reads at 4.5:1 on the
     * lightest solid surface, so it passes on every darker one too. Use this, not [Accent],
     * whenever the accent colours text.
     */
    val AccentText = palette.accent.liftedForContrast(
        background = if (pureBlackSurfaces) pureBlack else palette.surfaceVariant,
        minRatio = MIN_TEXT_CONTRAST
    )

    val TextPrimary = FetchPrimitives.white
    val TextSecondary = if (highContrast) FetchPrimitives.neutral200 else FetchPrimitives.neutral400
    val TextTertiary = if (highContrast) FetchPrimitives.neutral400 else FetchPrimitives.neutral450
    val TextDisabled = FetchPrimitives.neutral700
    val TextInverse = FetchPrimitives.neutral925

    val FocusRing = if (highContrast) FetchPrimitives.white else FetchPrimitives.neutral100
    val FocusBackground = palette.focusBackground
    val FocusContent = FetchPrimitives.white

    /**
     * Neutral fill for a focused or selected control that isn't the screen's primary action
     * (tabs, filter chips, the current sidebar page). The accent stays for primary actions.
     */
    val Highlight = FetchPrimitives.white
    val OnHighlight = FetchPrimitives.neutral925

    /**
     * A selected chip or button at rest: a light wash under white text, with a white edge and a
     * check. Only focus fills a control with [Highlight], so the choice made and the control the
     * remote is on never look alike.
     */
    val SelectedContainer = FetchPrimitives.white.copy(alpha = 0.16f)
    val OnSelectedContainer = FetchPrimitives.white

    /**
     * The row in use in a player panel or choice list (the current track, speed, mode): the
     * accent fill and its content colour. Focus is drawn by the ring, so a selected row keeps
     * its fill while focused and the two states never swap colours between panels (#938).
     */
    val SelectedRow = Secondary
    val OnSelectedRow = OnSecondary
    /** Secondary lines (language, codec, source) on a [SelectedRow]: muted only where that still reads. */
    val OnSelectedRowMuted = OnSecondary.copy(alpha = 0.72f)
        .takeIf { contrastRatio(it.compositeOver(SelectedRow), SelectedRow) >= MIN_TEXT_CONTRAST }
        ?: OnSelectedRow
    /**
     * Fill of a chip or count badge on a [SelectedRow], labelled in [OnSelectedRow]. A tint of the
     * label, except where that brings the fill too close to the label (white on Fetch red): there
     * it is tinted the other way.
     */
    val SelectedRowChip = OnSecondary.copy(alpha = 0.14f)
        .takeIf { contrastRatio(OnSelectedRow, it.compositeOver(SelectedRow)) >= MIN_TEXT_CONTRAST }
        ?: (if (OnSelectedRow.luminance() > 0.5f) FetchPrimitives.black else FetchPrimitives.white).copy(alpha = 0.22f)
    val FocusScrim = FetchPrimitives.black.copy(alpha = 0.32f)

    val Rating = FetchPrimitives.rating
    val Error = FetchPrimitives.error
    val Warning = FetchPrimitives.warning
    val Success = FetchPrimitives.success
    val Info = FetchPrimitives.info
    val Torrent = FetchPrimitives.torrent
    val Premium = FetchPrimitives.premium

    val Border = if (highContrast) FetchPrimitives.neutral600 else FetchPrimitives.neutral750
    val BorderFocused = FocusRing

    val Scrim = FetchPrimitives.black.copy(alpha = if (highContrast) 0.78f else 0.62f)
    val ImageScrim = FetchPrimitives.black.copy(alpha = if (highContrast) 0.74f else 0.58f)
    val VideoControlsScrim = FetchPrimitives.black.copy(alpha = 0.72f)
    val PosterFallback = BackgroundCard

    /** Chrome over video: controls, overlays, scrims. See [FetchPlayerChromeColors]. */
    val Player = FetchPlayerChromeColors(highContrast)

    val DisabledContainer = SurfaceVariant.copy(alpha = 0.42f)
    val DisabledContent = TextDisabled
    val DisabledBorder = Border.copy(alpha = 0.48f)
    val DisabledOverlay = FetchPrimitives.black.copy(alpha = 0.42f)

    val surfaces = FetchSurfaceColors(
        background = Background,
        raised = BackgroundElevated,
        card = BackgroundCard,
        default = Surface,
        variant = SurfaceVariant,
        panel = Panel,
        overlay = Overlay,
        field = Field,
        menu = Menu,
        modal = Modal,
        playerOverlay = PlayerOverlay,
        divider = Divider
    )

    val text = FetchTextColors(
        primary = TextPrimary,
        secondary = TextSecondary,
        tertiary = TextTertiary,
        disabled = TextDisabled,
        inverse = TextInverse,
        onAccent = OnSecondary,
        onOverlay = FetchPrimitives.white,
        metadata = TextSecondary
    )

    val focus = FetchFocusColors(
        ring = FocusRing,
        background = FocusBackground,
        content = FocusContent,
        accent = Secondary,
        scrim = FocusScrim
    )

    val selection = FetchSelectionColors(
        background = Secondary,
        foreground = OnSecondary,
        border = SecondaryVariant,
        mutedBackground = FocusBackground,
        mutedForeground = TextPrimary
    )

    val media = FetchMediaColors(
        heroScrim = Scrim,
        imageScrim = ImageScrim,
        posterFallback = PosterFallback,
        videoControlsScrim = VideoControlsScrim,
        glassPanelTop = Color(0xD64A4F59),
        glassPanelMiddle = Color(0xCC3F454F),
        glassPanelBottom = Color(0xC640474F),
        glow = FocusRing.copy(alpha = 0.32f)
    )

    val status = FetchStatusColors(
        rating = Rating,
        error = Error,
        warning = Warning,
        success = Success,
        info = Info,
        torrent = Torrent,
        premium = Premium
    )

    val disabled = FetchDisabledColors(
        container = DisabledContainer,
        content = DisabledContent,
        border = DisabledBorder,
        overlay = DisabledOverlay
    )

    val source = FetchSourceColors(
        trakt = FetchPrimitives.trakt,
        tmdb = FetchPrimitives.tmdb,
        imdb = FetchPrimitives.imdb,
        mdblist = FetchPrimitives.mdblist
    )

    /**
     * Every text colour on every surface it is drawn on. ThemeContrastTest holds each to WCAG AA
     * (4.5:1) in every built-in theme; translucent surfaces are measured over [Background].
     */
    val contrastPairs: List<FetchContrastPair> by lazy(LazyThreadSafetyMode.NONE) {
        buildList {
            val surfacesByName = listOf(
                "background" to Background,
                "elevated" to BackgroundElevated,
                "card" to BackgroundCard,
                "surface" to Surface,
                "surfaceVariant" to SurfaceVariant,
                "panel" to Panel,
                "field" to Field,
                "menu" to Menu,
                "modal" to Modal,
                "overlay" to Overlay,
                "playerOverlay" to PlayerOverlay,
                "focusBackground" to FocusBackground
            )
            val textByName = listOf(
                "textPrimary" to TextPrimary,
                "textSecondary" to TextSecondary,
                "textTertiary" to TextTertiary,
                "error" to Error,
                "warning" to Warning,
                "success" to Success
            )
            textByName.forEach { (textName, text) ->
                surfacesByName.forEach { (surfaceName, surface) ->
                    add(FetchContrastPair(text, surface, "$textName on $surfaceName"))
                }
            }
            listOf(
                "background" to Background,
                "elevated" to BackgroundElevated,
                "card" to BackgroundCard,
                "surface" to Surface,
                "surfaceVariant" to SurfaceVariant,
                "panel" to Panel
            ).forEach { (surfaceName, surface) ->
                add(FetchContrastPair(AccentText, surface, "accentText on $surfaceName"))
            }
            add(FetchContrastPair(OnPrimary, Primary, "onPrimary on primary"))
            add(FetchContrastPair(OnSecondary, Secondary, "onSecondary on secondary"))
            add(FetchContrastPair(OnSecondaryVariant, SecondaryVariant, "onSecondaryVariant on secondaryVariant"))
            add(FetchContrastPair(OnSelectedRowMuted, SelectedRow, "onSelectedRowMuted on selectedRow"))
            add(FetchContrastPair(OnSelectedRow, SelectedRowChip.compositeOver(SelectedRow), "onSelectedRow on selectedRowChip"))
            add(FetchContrastPair(FocusContent, FocusBackground, "focusContent on focusBackground"))
            add(FetchContrastPair(OnHighlight, Highlight, "onHighlight on highlight"))
            // A selected option chip (the collection editors): the accent at 30% over a card, labelled in TextPrimary.
            add(
                FetchContrastPair(
                    TextPrimary,
                    Secondary.copy(alpha = 0.3f).compositeOver(BackgroundCard),
                    "textPrimary on selected option tint"
                )
            )
        }
    }
}
