package com.fetch.tv.core.util

import platform.Foundation.NSDate
import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSNumberFormatterDecimalStyle
import platform.Foundation.NSNumberFormatterRoundHalfUp
import platform.Foundation.currentLocale
import platform.Foundation.timeIntervalSince1970

actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

actual fun formatOneDecimal(value: Double): String = decimalFormatter(fractionDigits = 1).stringFromNumber(NSNumber(double = value)) ?: value.toString()

actual fun formatWhole(value: Long): String = decimalFormatter(fractionDigits = 0).stringFromNumber(NSNumber(longLong = value)) ?: value.toString()

private fun decimalFormatter(fractionDigits: Int) = NSNumberFormatter().apply {
    numberStyle = NSNumberFormatterDecimalStyle
    locale = NSLocale.currentLocale
    usesGroupingSeparator = false
    minimumFractionDigits = fractionDigits.toULong()
    maximumFractionDigits = fractionDigits.toULong()
    roundingMode = NSNumberFormatterRoundHalfUp
}
