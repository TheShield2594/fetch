package com.fetch.tv.data.mdblist

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.format.DateTimeComponents
import kotlinx.datetime.format.char
import kotlinx.datetime.format.optional
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant

/*
 * `yyyy-MM-dd HH:mm:ss[.f]`, the java.time-free version, for tvOS. In commonMain so the JVM tests
 * can hold it to the java.time formatter (IsoTimeParityTest), whose SMART resolver it copies:
 * a day past the month's end (29 to 31) is clamped to its last day, `24:00:00` is midnight at the
 * end of that day, and the year is of the era, so it starts at 1.
 */
private val mdbListLocalTimestamp = DateTimeComponents.Format {
    year(); char('-'); monthNumber(); char('-'); day()
    char(' ')
    hour(); char(':'); minute(); char(':'); second()
    optional { char('.'); secondFraction(1, 9) }
}

internal fun portableParseMdbListLocalTimestampUtcMillis(value: String): Long? = runCatching {
    val c = mdbListLocalTimestamp.parse(value)
    val year = c.year!!
    val month = c.monthNumber!!
    val day = c.day!!
    val hour = c.hour!!
    val minute = c.minute!!
    val second = c.second!!
    val nanos = c.nanosecond ?: 0
    if (year < 1 || month !in 1..12 || day !in 1..31) return null
    val firstOfMonth = LocalDate(year, month, 1)
    val monthLength = firstOfMonth.plus(1, DateTimeUnit.MONTH).toEpochDays() - firstOfMonth.toEpochDays()
    val date = LocalDate(year, month, if (day > monthLength && day >= 29) monthLength.toInt() else day)
    val dateTime = if (hour == 24 && minute == 0 && second == 0 && nanos == 0) {
        LocalDateTime(date.plus(1, DateTimeUnit.DAY), LocalTime(0, 0))
    } else {
        LocalDateTime(date, LocalTime(hour, minute, second, nanos))
    }
    dateTime.toInstant(TimeZone.UTC).toEpochMilliseconds()
}.getOrNull()
