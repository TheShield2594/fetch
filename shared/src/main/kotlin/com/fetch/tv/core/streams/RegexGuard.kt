package com.fetch.tv.core.streams

import java.util.regex.Matcher

/**
 * Limits on user- and third-party-authored regular expressions: the auto-play pattern and stream
 * badge patterns (#1025).
 *
 * `java.util.regex` backtracks, so a pattern like `(a+)+$` against a long release name can run for
 * minutes, and it is not cancellable: a coroutine `withTimeout` never interrupts it. Badge
 * patterns come from a URL anyone can publish, and each one is run against about 20 strings per
 * stream, for every stream of every title. So every match runs against a [CharSequence] that
 * throws once a time budget is spent, and a pattern that trips it is switched off for the rest of
 * the session instead of being tried again on the next stream.
 *
 * That time budget only works on the desktop JVM. On Android, `java.util.regex` is ICU's native
 * engine: `Matcher.reset` takes a plain `toString()` copy of the input, so the guarded
 * [CharSequence] is never read during the match and the deadline can't fire. So patterns are also
 * screened before they are compiled, on both platforms: [isAcceptable] refuses one with a
 * repeated group around an unbounded quantifier (`(a+)+`, `(.*a){30}`), the shape behind
 * catastrophic backtracking. It is a heuristic, not a proof: overlapping alternation like
 * `(a|aa)+` gets past it, and the length cap and the desktop budget are what remain for that.
 */
object RegexGuard {
    /** Longer than any real badge or auto-play pattern; longer ones are refused at compile. */
    const val MAX_PATTERN_LENGTH = 1_000

    /** Badge filters compiled per device, across every import. */
    const val MAX_BADGE_FILTERS = 1_000

    /** Largest badge import body read from a URL. */
    const val MAX_BADGE_IMPORT_BYTES = 2 * 1024 * 1024

    /** Time one match may take before its pattern is treated as runaway. */
    const val MATCH_BUDGET_NANOS = 50_000_000L

    /** Whether [pattern] may be compiled: not too long, and no nested repetition. */
    fun isAcceptable(pattern: String): Boolean =
        pattern.length <= MAX_PATTERN_LENGTH && !hasNestedRepetition(pattern)

    /**
     * True when a group that repeats (`*`, `+`, `{n,}` or `{n,m}` with m > 1) contains an unbounded
     * quantifier (`*`, `+` or `{n,}`) at any depth. A rough parse: escapes, `\Q…\E` and character
     * classes are skipped as single atoms, and a pattern it can't follow is left to the compiler.
     */
    fun hasNestedRepetition(pattern: String): Boolean {
        // One entry per open group: whether an unbounded quantifier has appeared inside it.
        val groups = ArrayDeque<Boolean>()
        var unboundedHere = false
        // What the last atom was: a closed group (and whether it held an unbounded quantifier).
        var lastGroupHadUnbounded: Boolean? = null
        var i = 0
        val n = pattern.length
        while (i < n) {
            val c = pattern[i]
            when {
                c == '\\' -> {
                    if (i + 1 < n && pattern[i + 1] == 'Q') {
                        val end = pattern.indexOf("\\E", i + 2)
                        i = if (end < 0) n else end + 2
                    } else {
                        i += 2
                    }
                    lastGroupHadUnbounded = null
                    continue
                }
                c == '[' -> {
                    i = skipCharClass(pattern, i)
                    lastGroupHadUnbounded = null
                    continue
                }
                c == '(' -> {
                    groups.addLast(unboundedHere)
                    unboundedHere = false
                    lastGroupHadUnbounded = null
                    i++
                    continue
                }
                c == ')' -> {
                    val inner = unboundedHere
                    unboundedHere = (groups.removeLastOrNull() ?: false) || inner
                    lastGroupHadUnbounded = inner
                    i++
                    continue
                }
                c == '*' || c == '+' || c == '?' || c == '{' -> {
                    val quantifier = readQuantifier(pattern, i)
                    if (quantifier == null) {
                        lastGroupHadUnbounded = null
                        i++
                        continue
                    }
                    val (repeats, unbounded, next) = quantifier
                    if (repeats && lastGroupHadUnbounded == true) return true
                    if (unbounded) unboundedHere = true
                    lastGroupHadUnbounded = null
                    i = next
                    continue
                }
                else -> {
                    lastGroupHadUnbounded = null
                    i++
                }
            }
        }
        return false
    }

    private val BOUNDS = Regex("""(\d+)(,(\d*))?""")

    /** Index just past the character class that opens at [start]. */
    private fun skipCharClass(pattern: String, start: Int): Int {
        var depth = 0
        var i = start
        while (i < pattern.length) {
            when (pattern[i]) {
                '\\' -> i++
                '[' -> depth++
                ']' -> if (--depth == 0) return i + 1
            }
            i++
        }
        return pattern.length
    }

    /**
     * The quantifier at [start]: whether it repeats, whether it is unbounded, and the index after it
     * (and after a lazy `?` or possessive `+`). Null when `{` doesn't open a quantifier.
     */
    private fun readQuantifier(pattern: String, start: Int): Triple<Boolean, Boolean, Int>? {
        val repeats: Boolean
        val unbounded: Boolean
        var i: Int
        when (pattern[start]) {
            '*', '+' -> { repeats = true; unbounded = true; i = start + 1 }
            '?' -> { repeats = false; unbounded = false; i = start + 1 }
            else -> {
                val close = pattern.indexOf('}', start)
                if (close < 0) return null
                val body = pattern.substring(start + 1, close)
                val match = BOUNDS.matchEntire(body) ?: return null
                val min = match.groupValues[1].toIntOrNull() ?: return null
                val hasComma = match.groupValues[2].isNotEmpty()
                val max = if (hasComma) match.groupValues[3].toIntOrNull() else min
                unbounded = hasComma && max == null
                repeats = unbounded || (max ?: 0) > 1
                i = close + 1
            }
        }
        if (i < pattern.length && (pattern[i] == '?' || pattern[i] == '+')) i++
        return Triple(repeats, unbounded, i)
    }

    /**
     * Runs [Matcher.find] against [input] with a deadline. Returns null when the budget ran out,
     * so the caller can tell "no match" from "gave up".
     */
    fun find(matcher: Matcher, input: CharSequence, budgetNanos: Long = MATCH_BUDGET_NANOS): Boolean? {
        val guarded = DeadlineCharSequence(input, System.nanoTime() + budgetNanos)
        return try {
            matcher.reset(guarded)
            matcher.find()
        } catch (timeout: RegexTimeoutException) {
            null
        } finally {
            // Don't keep the candidate string alive through the thread-local matcher.
            matcher.reset("")
        }
    }

    /** As [find], for a Kotlin [Regex]. */
    fun containsMatchIn(regex: Regex, input: CharSequence, budgetNanos: Long = MATCH_BUDGET_NANOS): Boolean? {
        val guarded = DeadlineCharSequence(input, System.nanoTime() + budgetNanos)
        return try {
            regex.containsMatchIn(guarded)
        } catch (timeout: RegexTimeoutException) {
            null
        }
    }
}

/** Thrown from [DeadlineCharSequence] when a match has run past its deadline. */
class RegexTimeoutException : RuntimeException("Regular expression ran past its time budget") {
    // Thrown on a hot path purely as control flow; the stack trace is never read.
    override fun fillInStackTrace(): Throwable = this
}

/**
 * A [CharSequence] whose [get] throws [RegexTimeoutException] once [deadlineNanos] has passed.
 * The regex engine reads its input only through [get], so this bounds every match, however much
 * it backtracks. The clock is read every 1024 reads to keep the overhead negligible.
 */
internal class DeadlineCharSequence(
    private val inner: CharSequence,
    private val deadlineNanos: Long,
) : CharSequence {
    private var reads = 0

    override val length: Int get() = inner.length

    override fun get(index: Int): Char {
        if (++reads and 0x3FF == 0 && System.nanoTime() > deadlineNanos) throw RegexTimeoutException()
        return inner[index]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
        DeadlineCharSequence(inner.subSequence(startIndex, endIndex), deadlineNanos)

    override fun toString(): String = inner.toString()
}
