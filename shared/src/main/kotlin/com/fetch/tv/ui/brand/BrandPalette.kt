package com.fetch.tv.ui.brand

import com.fetch.tv.domain.model.AppTheme

/**
 * Fetch's colours, for every client: the TV's `FetchPrimitives` and `ThemeColors` and the
 * desktop's `FetchPalette` and `SurfaceColors` all read these, so the TV and the desktop are one
 * product rather than two that look alike. Plain ARGB numbers, since :shared has no UI toolkit:
 * each client wraps them in its own Color. (The web's CSS custom properties carry the same
 * values; see web/apps/web/src/index.css.)
 *
 * The values are the TV's, where the brand was first drawn.
 */
object BrandPalette {
    // ─── Neutrals ──────────────────────────────────────────────────────────────
    const val BLACK = 0xFF000000L
    const val WHITE = 0xFFFFFFFFL
    const val NEUTRAL_950 = 0xFF0D0D0DL
    const val NEUTRAL_925 = 0xFF111111L
    const val NEUTRAL_900 = 0xFF1A1A1AL
    const val NEUTRAL_875 = 0xFF1E1E1EL
    const val NEUTRAL_850 = 0xFF222222L
    const val NEUTRAL_825 = 0xFF242424L
    const val NEUTRAL_800 = 0xFF2D2D2DL
    const val NEUTRAL_750 = 0xFF333333L
    const val NEUTRAL_700 = 0xFF4D4D4DL
    const val NEUTRAL_600 = 0xFF808080L
    const val NEUTRAL_500 = 0xFF9E9E9EL
    const val NEUTRAL_450 = 0xFFA3A3A3L
    const val NEUTRAL_400 = 0xFFB3B3B3L
    const val NEUTRAL_200 = 0xFFE0E0E0L
    const val NEUTRAL_100 = 0xFFF5F5F5L

    // ─── Text ──────────────────────────────────────────────────────────────────
    const val TEXT_PRIMARY = WHITE
    const val TEXT_SECONDARY = NEUTRAL_400
    const val TEXT_TERTIARY = NEUTRAL_450
    const val TEXT_DISABLED = NEUTRAL_700

    /** "Increase contrast" lifts secondary and tertiary text a step each. */
    const val TEXT_SECONDARY_HIGH_CONTRAST = NEUTRAL_200
    const val TEXT_TERTIARY_HIGH_CONTRAST = NEUTRAL_400

    /** Hairlines and borders; brighter with "Increase contrast". */
    const val BORDER = NEUTRAL_750
    const val BORDER_HIGH_CONTRAST = NEUTRAL_600

    // ─── Status ────────────────────────────────────────────────────────────────
    /** Errors: the soft red of [FocusSpec.ERROR_ARGB], so an error never passes for a button. */
    const val ERROR = FocusSpec.ERROR_ARGB
    const val WARNING = 0xFFFFB74DL
    const val SUCCESS = 0xFF66BB6AL

    /** A star rating's gold. */
    const val RATING = 0xFFFFD700L

    /** "Live" on a broadcast: the accent is for go and here, so live is its own red. */
    const val LIVE = 0xFFE53935L

    /** A profile with no colour of its own: neutral, never a hue the app uses nowhere else. */
    const val PROFILE_NEUTRAL = NEUTRAL_700

    // ─── Themes ────────────────────────────────────────────────────────────────

    /**
     * One built-in theme: its accent, the label colour on the accent, and its tinted ground ramp
     * from the page background up to the focused tile.
     */
    data class Theme(
        val accent: Long,
        val accentPressed: Long,
        val onAccent: Long,
        val background: Long,
        val backgroundElevated: Long,
        val backgroundCard: Long,
        val surface: Long,
        val surfaceVariant: Long,
        val focusBackground: Long,
    )

    /** Fetch red: deep enough that white text on it passes 4.5:1. */
    const val FETCH_RED = 0xFFDC2B33L

    val Fetch = Theme(
        accent = FETCH_RED,
        accentPressed = 0xFFC0222AL,
        onAccent = WHITE,
        background = 0xFF0A0A0BL,
        backgroundElevated = 0xFF111113L,
        backgroundCard = 0xFF151517L,
        surface = 0xFF18181BL,
        surfaceVariant = 0xFF202023L,
        focusBackground = 0xFF2A2A2EL,
    )

    val Ocean = Theme(
        accent = 0xFF4CB5F5L,
        accentPressed = 0xFF2E95D6L,
        onAccent = 0xFF0A0F14L,
        background = 0xFF0A0F14L,
        backgroundElevated = 0xFF101820L,
        backgroundCard = 0xFF131D27L,
        surface = 0xFF16212CL,
        surfaceVariant = 0xFF1A2733L,
        focusBackground = 0xFF1F3242L,
    )

    val Emerald = Theme(
        accent = 0xFF3DD68CL,
        accentPressed = 0xFF26B873L,
        onAccent = 0xFF0B110EL,
        background = 0xFF0B110EL,
        backgroundElevated = 0xFF111A15L,
        backgroundCard = 0xFF142019L,
        surface = 0xFF16231CL,
        surfaceVariant = 0xFF1B2A22L,
        focusBackground = 0xFF213A2DL,
    )

    val Amber = Theme(
        accent = 0xFFF5A524L,
        accentPressed = 0xFFD88A0EL,
        onAccent = 0xFF120F0BL,
        background = 0xFF120F0BL,
        backgroundElevated = 0xFF1B1711L,
        backgroundCard = 0xFF201B14L,
        surface = 0xFF231D16L,
        surfaceVariant = 0xFF2C251BL,
        focusBackground = 0xFF3A2F20L,
    )

    val White = Theme(
        accent = NEUTRAL_100,
        accentPressed = NEUTRAL_200,
        onAccent = NEUTRAL_925,
        background = NEUTRAL_950,
        backgroundElevated = NEUTRAL_900,
        backgroundCard = NEUTRAL_850,
        surface = NEUTRAL_875,
        surfaceVariant = NEUTRAL_800,
        focusBackground = 0xFF303030L,
    )

    /**
     * The built-in theme's colours. Custom is worked out from the person's own colours by each
     * client, so it falls back to Fetch's ground here.
     */
    fun theme(theme: AppTheme): Theme = when (theme) {
        AppTheme.FETCH, AppTheme.CUSTOM -> Fetch
        AppTheme.OCEAN -> Ocean
        AppTheme.EMERALD -> Emerald
        AppTheme.AMBER -> Amber
        AppTheme.WHITE -> White
    }

    /**
     * The Custom theme's ground before the person's colour tints it: each client mixes a few
     * percent of the picked middle colour into these.
     */
    object CustomGround {
        const val BACKGROUND = 0xFF0C0D0FL
        const val ELEVATED = 0xFF17191DL
        const val SURFACE = 0xFF1C1F23L
        const val CARD = 0xFF20242AL
        const val FIELD = 0xFF24282EL
        const val VARIANT = 0xFF292E35L
        const val FOCUS = 0xFF242424L
    }

    // ─── Other people's marks ──────────────────────────────────────────────────
    /**
     * Colours that belong to someone else's brand or to a convention outside Fetch, drawn only
     * on that service's own badge or segment.
     */
    object Marks {
        const val IMDB = 0xFFF5C518L
        const val TMDB = 0xFF01B4E4L
        const val TMDB_INK = 0xFF0D253FL
        const val TRAKT = 0xFFED1C24L
        const val MDBLIST = 0xFF7DD3FCL
        const val LETTERBOXD = 0xFF202830L
        const val LETTERBOXD_INK = 0xFF40BCF4L
        const val MAL = 0xFF2E51A2L
        const val YOUTUBE_LIVE = 0xFFCC0000L

        const val RT_FRESH = 0xFFFA320AL
        const val RT_ROTTEN = 0xFF0AC855L
        const val RT_AUDIENCE = 0xFFFFB600L
        const val RT_AUDIENCE_STALE = 0xFF6E7A8AL

        /** Metacritic-style score bands. */
        const val SCORE_GOOD = 0xFF00CE7AL
        const val SCORE_MIXED = 0xFFFFBD3FL
        const val SCORE_BAD = 0xFFFF6874L

        /** SponsorBlock's own segment colours, so a segment looks as it does everywhere else. */
        const val SB_SPONSOR = 0xFF00D400L
        const val SB_SELF_PROMO = 0xFFFFFF00L
        const val SB_INTERACTION = 0xFFCC00FFL
        const val SB_INTRO = 0xFF00FFFFL
        const val SB_OUTRO = 0xFF0202EDL
        const val SB_PREVIEW = 0xFF008FD6L
        const val SB_MUSIC_OFFTOPIC = 0xFFFF9900L
        const val SB_FILLER = 0xFF7300FFL
    }
}
