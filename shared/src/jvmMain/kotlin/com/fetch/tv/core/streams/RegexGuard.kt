package com.fetch.tv.core.streams

import com.google.re2j.Pattern as Re2Pattern
import com.google.re2j.PatternSyntaxException as Re2SyntaxException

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
 * So these patterns never reach `java.util.regex`. They are compiled by RE2/J, which matches in
 * time linear in the input on every platform: no pattern can backtrack, so none can run away.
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
        val flags = if (ignoreCase) Re2Pattern.CASE_INSENSITIVE else 0
        return try {
            SafeRegex(Re2Pattern.compile(pattern, flags))
        } catch (invalid: Re2SyntaxException) {
            null
        } catch (invalid: IllegalArgumentException) {
            null
        }
    }

    /** [text] as a literal, for building a pattern around user words. */
    fun quote(text: String): String = Re2Pattern.quote(text)
}

/** A compiled pattern that matches in linear time. Thread-safe. */
class SafeRegex internal constructor(private val pattern: Re2Pattern) {
    /** Whether the pattern matches anywhere in [input]. */
    fun containsMatchIn(input: CharSequence): Boolean = pattern.matcher(input).find()

    override fun toString(): String = pattern.pattern()
}
