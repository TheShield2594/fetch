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
