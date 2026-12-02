package com.fetch.tv.ui.screens.settings

import java.util.Locale

/**
 * Orders a long language list for a picker (#901): the current pick first, then the device's own
 * language, then up to [MAX_RECENT_LANGUAGES] recent picks, then everything else in [sortedCodes]'
 * order. Each code appears once. [pinned] is how many leading codes were moved up, so the dialog
 * knows where the alphabetical part starts.
 */
internal data class PinnedLanguageOrder(val codes: List<String>, val pinned: Int, val device: String? = null)

internal fun pinnedLanguageOrder(
    sortedCodes: List<String>,
    selected: String?,
    deviceLanguage: String?,
    recent: List<String> = emptyList()
): PinnedLanguageOrder {
    val current = sortedCodes.firstOrNull { it.equals(selected, ignoreCase = true) }
    // An exact tag (en-AU) wins over the plain language (en), which is only the fallback.
    val device = deviceLanguage?.let { tag ->
        sortedCodes.firstOrNull { it.equals(tag, ignoreCase = true) }
            ?: sortedCodes.firstOrNull { sameLanguage(it, tag) }
    }
    val fixed = listOfNotNull(current, device).distinct()
    // Recent picks this list offers, after the current and device rows they may repeat.
    val recentPins = recent
        .mapNotNull { code -> sortedCodes.firstOrNull { it.equals(code, ignoreCase = true) } }
        .filterNot { it in fixed }
        .distinct()
        .take(MAX_RECENT_LANGUAGES)
    val pins = fixed + recentPins
    return PinnedLanguageOrder(pins + sortedCodes.filterNot { it in pins }, pins.size, device.takeIf { it != current })
}

/** How many recently picked languages a language picker pins. */
internal const val MAX_RECENT_LANGUAGES = 3

/**
 * The recent-languages list after [picked] is chosen: it moves to the front, each language once,
 * and only the last few are kept. Kept a little longer than [MAX_RECENT_LANGUAGES] so a pinned row
 * that is also the current pick doesn't push the rest out.
 */
internal fun recentLanguagesAfterPick(recent: List<String>, picked: String): List<String> =
    (listOf(picked) + recent.filterNot { it.equals(picked, ignoreCase = true) }).take(MAX_RECENT_LANGUAGES + 2)

/** "pt-BR" and "pt" are the same language for pinning; a region only matters when both name one. */
private fun sameLanguage(code: String, device: String): Boolean {
    if (code.equals(device, ignoreCase = true)) return true
    val codeLanguage = code.substringBefore('-').lowercase(Locale.ROOT)
    val deviceLanguage = device.substringBefore('-').lowercase(Locale.ROOT)
    return codeLanguage == deviceLanguage && !code.contains('-')
}

/**
 * The index the letter jump moves to from [current] (#901): the first row of the next letter, or
 * of the previous one when [forward] is false. [letters] holds each row's letter, or null for a row
 * outside the A to Z part (None, System, pinned rows). Going back from inside a letter first lands
 * on that letter's first row. Returns null when there is nowhere to go.
 */
internal fun letterJumpTarget(letters: List<Char?>, current: Int, forward: Boolean): Int? {
    if (letters.isEmpty()) return null
    val here = letters.getOrNull(current)
    return if (forward) {
        (current + 1 until letters.size).firstOrNull { i ->
            val letter = letters[i] ?: return@firstOrNull false
            here == null || letter != here
        }
    } else {
        val firstOfHere = if (here != null) {
            var i = current
            while (i > 0 && letters[i - 1] == here) i--
            i
        } else {
            current
        }
        if (here != null && firstOfHere < current) return firstOfHere
        val previous = (firstOfHere - 1 downTo 0).firstOrNull { letters[it] != null } ?: return null
        var i = previous
        while (i > 0 && letters[i - 1] == letters[previous]) i--
        i
    }
}

/** The letter a row is filed under for the jump: its title's first letter or digit, upper case. */
internal fun jumpLetter(title: String): Char? =
    title.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()
