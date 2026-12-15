package com.fetch.tv.core.util

/** Milliseconds since the Unix epoch, from the system clock. */
expect fun currentTimeMillis(): Long

/**
 * [value] with one decimal, in the device's locale ("1.5", or "1,5" in German), as
 * `"%.1f".format(value)` writes it on the JVM: rounded half-up, no grouping separators.
 */
expect fun formatOneDecimal(value: Double): String

/** [value] in the device's locale, as `"%d".format(value)` writes it on the JVM: no grouping separators. */
expect fun formatWhole(value: Long): String
