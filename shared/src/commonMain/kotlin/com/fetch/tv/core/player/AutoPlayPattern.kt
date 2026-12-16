package com.fetch.tv.core.player

import com.fetch.tv.core.streams.RegexGuard
import com.fetch.tv.core.streams.SafeRegex

/**
 * The "Regex match" auto-play pattern, compiled for linear-time matching (see [RegexGuard]), so a
 * pattern can't stall auto-play however it is written (#1025).
 *
 * RE2 has no lookaround, but the usual way to say "not these" is a lookahead at the very start, as
 * in the built-in presets: `^(?!.*\b(cam|ts)\b).*$`, optionally after inline flags like `(?is)`.
 * Lookaheads there are checked exactly without one: `^(?!X)` holds when `^(?:X)` doesn't match,
 * `^(?=X)` when it does, each compiled on its own. A flat word list in a leading negative lookahead
 * is also applied as whole words across the whole text, as before (the pattern's `.` stops at a
 * line break, so the lookahead alone only ever checked the first line). A lookaround anywhere else
 * doesn't compile, and the pattern is refused, which the settings screens say.
 */
class AutoPlayPattern private constructor(
    private val include: SafeRegex,
    /** Leading lookaheads: each must match (`true`) or must not (`false`) at the start. */
    private val lookaheads: List<Pair<Boolean, SafeRegex>>,
    private val exclude: SafeRegex?,
) {
    /** Whether [text] matches the pattern and contains none of its excluded words. */
    fun matches(text: CharSequence): Boolean =
        lookaheads.all { (mustMatch, regex) -> regex.containsMatchIn(text) == mustMatch } &&
            include.containsMatchIn(text) &&
            (exclude == null || !exclude.containsMatchIn(text))

    companion object {
        private val INLINE_FLAGS = Regex("^\\(\\?[a-zA-Z]+\\)")

        /** A leading negative lookahead over a flat word group. Group 1 is the words. */
        private val LEADING_WORDS = Regex("^\\(\\?![^()]*?\\(([^()]+)\\)")

        /**
         * [pattern] ready to match, or null when it is blank, has no letter or digit, or won't
         * compile. The settings screens use this too, so a pattern they accept is one auto-play
         * can run.
         */
        fun compile(pattern: String): AutoPlayPattern? {
            val trimmed = pattern.trim()
            if (trimmed.isEmpty() || trimmed.none { it.isLetterOrDigit() }) return null
            val flags = INLINE_FLAGS.find(trimmed)?.value.orEmpty()
            var rest = trimmed.substring(flags.length)
            val lookaheads = mutableListOf<Pair<Boolean, SafeRegex>>()
            val words = mutableListOf<String>()
            if (rest.startsWith("^")) {
                var tail = rest.substring(1)
                while (tail.startsWith("(?!") || tail.startsWith("(?=")) {
                    val close = closingParen(tail) ?: return null
                    val mustMatch = tail.startsWith("(?=")
                    if (!mustMatch) {
                        LEADING_WORDS.find(tail)?.groupValues?.get(1)
                            ?.split("|")
                            ?.map { it.trim() }
                            ?.filterTo(words) { it.isNotBlank() }
                    }
                    val body = tail.substring(3, close)
                    lookaheads += mustMatch to (RegexGuard.compile("$flags^(?:$body)", ignoreCase = true) ?: return null)
                    tail = tail.substring(close + 1)
                }
                rest = "^$tail"
            }
            val include = RegexGuard.compile(flags + rest, ignoreCase = true) ?: return null
            // Words are matched literally and whole: they were written as part of a larger pattern,
            // so on their own they may not compile. A word boundary is anything but a letter or
            // digit, as `\b` would have treated these release names.
            val exclude = if (words.isNotEmpty()) {
                RegexGuard.compile(
                    "(?:^|[^A-Za-z0-9])(?:${words.joinToString("|") { RegexGuard.quote(it) }})(?:[^A-Za-z0-9]|$)",
                    ignoreCase = true,
                ) ?: return null
            } else null
            return AutoPlayPattern(include, lookaheads, exclude)
        }

        /** Index of the `)` closing the group that opens [text], skipping escapes and classes. */
        private fun closingParen(text: String): Int? {
            var depth = 0
            var i = 0
            var inClass = false
            while (i < text.length) {
                val c = text[i]
                when {
                    c == '\\' -> i++
                    inClass -> if (c == ']') inClass = false
                    c == '[' -> inClass = true
                    c == '(' -> depth++
                    c == ')' -> if (--depth == 0) return i
                }
                i++
            }
            return null
        }
    }
}
