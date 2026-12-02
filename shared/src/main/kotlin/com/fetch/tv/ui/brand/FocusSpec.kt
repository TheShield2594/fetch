package com.fetch.tv.ui.brand

/**
 * How focus looks, for every Fetch client: the TV's `FetchFocusSpec` and the desktop's focus ring
 * both read these, so a change to focus is made once. Plain numbers, since :shared has no UI
 * toolkit: each client wraps them in its own Dp and Color.
 *
 * Colours are ARGB.
 */
object FocusSpec {
    /**
     * The ring's width in dp. 3dp rather than 2: at ten feet a 2dp ring on a white-filled Play
     * button was the only sign of focus, and too thin to find at a glance.
     */
    const val RING_WIDTH_DP = 3f

    /** "Increase contrast" draws the ring half as thick again: 4.5 dp. */
    const val HIGH_CONTRAST_RING_SCALE = 1.5f

    /** The ring: a soft white in every theme, so it never competes with the accent. */
    const val RING_ARGB = 0xFFF5F5F5L

    /** The ring with "Increase contrast": pure white. */
    const val HIGH_CONTRAST_RING_ARGB = 0xFFFFFFFFL

    /** How much a focused control grows: enough to see across a room, short of a card's lift. */
    const val CONTROL_SCALE = 1.05f

    /** How much a focused media card grows. */
    const val CARD_SCALE = 1.08f

    /**
     * Error text and icons. Red is kept for go, focus or here, so an error is the softer red the
     * TV has always used, not the accent: it reads as a warning without looking like a button.
     */
    const val ERROR_ARGB = 0xFFF28B82L

    /** The ring's width with or without "Increase contrast", in dp. */
    fun ringWidthDp(highContrast: Boolean): Float = if (highContrast) RING_WIDTH_DP * HIGH_CONTRAST_RING_SCALE else RING_WIDTH_DP
}
