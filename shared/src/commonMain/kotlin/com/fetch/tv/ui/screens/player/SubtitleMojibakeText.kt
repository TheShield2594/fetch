package com.fetch.tv.ui.screens.player

/**
 * Fixes common character encoding artifacts where UTF-8 subtitle text was read as Windows-1252
 * or ISO-8859-1 (`â™ª` instead of `♪`). Plain text; the Android TV's `SubtitleMojibakeSanitizer`
 * applies the same table to styled cues.
 */
object SubtitleMojibakeText {

    // Longer patterns must precede their shorter fallback prefixes.
    val replacements = listOf(
        "â™ª" to "♪",
        "â™«" to "♫",
        "â€™" to "’",
        "â€˜" to "‘",
        "â€œ" to "“",
        "â€\u009D" to "”",
        "â€\u009C" to "“",
        "â€\u0098" to "‘",
        "â€\u0099" to "’",
        "â€“" to "–",
        "â€”" to "—",
        "â€¦" to "…",
        "\u00C2\u00A0" to " ",
        "Â¿" to "¿",
        "Â¡" to "¡",
        "Â«" to "«",
        "Â»" to "»",
        "Â " to " ",
        "â™" to "♪",
        "â€" to "”",
        "\uFFFD" to ""
    )

    fun sanitize(text: String): String {
        if (!hasPotentialMojibake(text)) return text
        var sanitized = text
        for ((pattern, replacement) in replacements) {
            if (sanitized.contains(pattern)) sanitized = sanitized.replace(pattern, replacement)
        }
        return sanitized
    }

    fun hasPotentialMojibake(text: CharSequence): Boolean {
        for (index in 0 until text.length) {
            if (text[index] == 'â' || text[index] == 'Â' || text[index] == '\uFFFD') return true
        }
        return false
    }
}
