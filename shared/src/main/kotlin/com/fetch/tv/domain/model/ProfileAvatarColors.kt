package com.fetch.tv.domain.model

/**
 * The colours a profile can pick, on every client (the web's `PROFILE_COLORS` mirrors this list).
 *
 * Muted mid-tones, each carrying a white initial at 5:1 or better, and none of them the accent:
 * a bright crimson profile chip beside a red Play button read as a second button. The names are
 * the ones the colours have always had, so their translations still fit.
 */
val PROFILE_AVATAR_COLORS: List<String> = listOf(
    "#9A3F36", // Crimson
    "#35577F", // Ocean
    "#5B4A86", // Violet
    "#2F6B4A", // Emerald
    "#8A6416", // Amber
    "#8A3F62", // Rose
    "#2A6A73", // Cyan
    "#6D4C41"  // Brown
)

/**
 * The palette before it was muted, in the same order. Profiles saved with one of these keep their
 * colour's name and take its new shade; see [profileAvatarColor].
 */
val LEGACY_PROFILE_AVATAR_COLORS: List<String> = listOf(
    "#E53935", "#1E88E5", "#8E24AA", "#43A047", "#FFB300", "#D81B60", "#00ACC1", "#6D4C41"
)

/**
 * The colour to draw for a stored [hex]: a colour from the old bright palette becomes its muted
 * counterpart, so a profile made before the change is drawn like one made after it. Anything else
 * (a colour from the current palette, or one chosen elsewhere) is returned as stored.
 */
fun profileAvatarColor(hex: String): String {
    val index = LEGACY_PROFILE_AVATAR_COLORS.indexOfFirst { it.equals(hex.trim(), ignoreCase = true) }
    return if (index >= 0) PROFILE_AVATAR_COLORS[index] else hex
}
