package com.fetch.tv.core.util

import kotlin.random.Random
import org.junit.Assert.assertEquals

/** Random strings stitched from [tokens], so they look like the inputs a parser branches on. */
internal fun Random.stitch(tokens: List<String>, maxTokens: Int): String =
    buildString { repeat(nextInt(0, maxTokens + 1)) { append(tokens[nextInt(tokens.size)]) } }

/** Both sides return equal values, or both throw the same exception class. */
internal fun <T> assertSameOutcome(label: String, jvm: () -> T, portable: () -> T) {
    val expected = runCatching(jvm)
    val actual = runCatching(portable)
    if (expected.isSuccess && actual.isSuccess) {
        assertEquals(label, expected.getOrThrow(), actual.getOrThrow())
    } else {
        assertEquals(
            "$label: ${expected.exceptionOrNull()} vs ${actual.exceptionOrNull()}",
            expected.exceptionOrNull()?.javaClass,
            actual.exceptionOrNull()?.javaClass
        )
    }
}

/** A string for a failure message: control characters, non-ASCII and surrogates as \uXXXX. */
internal fun String.visible(): String = buildString {
    for (c in this@visible) if (c.code in 0x20..0x7e) append(c) else append("\\u" + c.code.toString(16).padStart(4, '0'))
}
