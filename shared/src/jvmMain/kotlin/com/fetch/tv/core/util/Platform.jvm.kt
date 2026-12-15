package com.fetch.tv.core.util

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun formatOneDecimal(value: Double): String = "%.1f".format(value)

actual fun formatWhole(value: Long): String = "%d".format(value)
