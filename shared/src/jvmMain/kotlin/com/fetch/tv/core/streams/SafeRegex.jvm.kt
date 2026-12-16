package com.fetch.tv.core.streams

import com.google.re2j.Pattern as Re2Pattern
import com.google.re2j.PatternSyntaxException as Re2SyntaxException

/** RE2/J: Java's port of RE2. See [RegexGuard]. */
actual class SafeRegex internal constructor(private val pattern: Re2Pattern) {
    actual fun containsMatchIn(input: CharSequence): Boolean = pattern.matcher(input).find()

    override fun toString(): String = pattern.pattern()
}

internal actual fun compileSafeRegex(pattern: String, ignoreCase: Boolean): SafeRegex? {
    val flags = if (ignoreCase) Re2Pattern.CASE_INSENSITIVE else 0
    return try {
        SafeRegex(Re2Pattern.compile(pattern, flags))
    } catch (invalid: Re2SyntaxException) {
        null
    } catch (invalid: IllegalArgumentException) {
        null
    }
}
