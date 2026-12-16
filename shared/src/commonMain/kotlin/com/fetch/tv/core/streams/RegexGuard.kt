package com.fetch.tv.core.streams

/**
 * Limits on user- and third-party-authored regular expressions: the auto-play pattern and stream
 * badge patterns (#1025).
 *
 * Badge patterns come from a URL anyone can publish, and each is run against about 20 strings per
 * stream, for every stream of every title. `java.util.regex` backtracks, so a pattern like
 * `(a+)+$` or `(a|aa)+$` against a long release name can run for minutes, and nothing can stop it:
 * a coroutine `withTimeout` doesn't interrupt it, and on Android the engine is ICU's native one,
 * which matches a `toString()` copy of the input, so even a deadline-checking [CharSequence]
 * never gets a say.
 *
 * So these patterns never reach `java.util.regex`, nor Kotlin's `Regex` on Native, which
 * backtracks too. They are compiled by RE2, which matches in time linear in the input: RE2/J on the
 * JVM, and Google's C++ RE2 through cinterop on Apple TV (`fetch_re2.h`). No pattern can backtrack,
 * so none can run away.
 * The cost is RE2's syntax: no lookaround and no backreferences. A pattern that needs them doesn't
 * compile and is skipped (a badge) or refused (the auto-play pattern, which the settings say). The
 * auto-play pattern's common leading "exclude these words" lookahead is handled separately; see
 * `StreamAutoPlaySelection`.
 */
object RegexGuard {
    /** Longer than any real badge or auto-play pattern; longer ones are refused. */
    const val MAX_PATTERN_LENGTH = 1_000

    /** Badge filters compiled per device, across every import. */
    const val MAX_BADGE_FILTERS = 1_000

    /** Largest badge import body read from a URL. */
    const val MAX_BADGE_IMPORT_BYTES = 2 * 1024 * 1024

    /**
     * [pattern] compiled for linear-time matching, or null when it is blank, too long, or uses
     * syntax RE2 doesn't have (lookaround, backreferences, possessive quantifiers).
     */
    fun compile(pattern: String, ignoreCase: Boolean = false): SafeRegex? {
        if (pattern.isBlank() || pattern.length > MAX_PATTERN_LENGTH) return null
        return compileSafeRegex(pythonNamedGroups(pattern), ignoreCase)
    }

    /**
     * [pattern] with each `(?<name>` group opener written `(?P<name>`. The website's RE2JS and
     * RE2/J take both; the C++ RE2 built for Apple TV only knows `(?P<name>`, so a badge pattern
     * with `(?<quality>2160p)` would otherwise be dropped there. Lookbehind (`(?<=`, `(?<!`) is
     * left alone and still refused, and so is anything escaped, quoted (`\Q…\E`) or inside a
     * character class.
     */
    internal fun pythonNamedGroups(pattern: String): String {
        if ("(?<" !in pattern) return pattern
        val out = StringBuilder(pattern.length + 4)
        var inClass = false
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                // \Q…\E is literal text (to the end when there is no \E): copied as it is.
                pattern.startsWith("\\Q", i) -> {
                    val end = pattern.indexOf("\\E", i + 2).let { if (it < 0) pattern.length else it + 2 }
                    out.append(pattern, i, end)
                    i = end
                    continue
                }
                c == '\\' -> {
                    out.append(c)
                    if (i + 1 < pattern.length) out.append(pattern[i + 1])
                    i += 2
                    continue
                }
                inClass -> if (c == ']') inClass = false
                c == '[' -> {
                    inClass = true
                    out.append(c)
                    i++
                    // A `]` first in the class (after an optional `^`) is a literal.
                    if (i < pattern.length && pattern[i] == '^') { out.append('^'); i++ }
                    if (i < pattern.length && pattern[i] == ']') { out.append(']'); i++ }
                    continue
                }
                pattern.startsWith("(?<", i) && i + 3 < pattern.length &&
                    (pattern[i + 3].isLetter() || pattern[i + 3] == '_') -> {
                    out.append("(?P<")
                    i += 3
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    /**
     * [text] as a literal, for building a pattern around user words: each of `\.+*?()|[]{}^$`
     * gets a backslash, as RE2/J's `Pattern.quote` does, so both engines see the same pattern.
     */
    fun quote(text: String): String = buildString(text.length * 2) {
        for (char in text) {
            if (char in QUOTED) append('\\')
            append(char)
        }
    }

    private const val QUOTED = "\\.+*?()|[]{}^$"
}

/** A compiled pattern that matches in linear time. Thread-safe. */
expect class SafeRegex {
    /** Whether the pattern matches anywhere in [input]. */
    fun containsMatchIn(input: CharSequence): Boolean
}

/** [pattern] compiled by this platform's RE2, or null when RE2 refuses it. */
internal expect fun compileSafeRegex(pattern: String, ignoreCase: Boolean): SafeRegex?
