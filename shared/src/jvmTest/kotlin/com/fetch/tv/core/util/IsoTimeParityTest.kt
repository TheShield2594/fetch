package com.fetch.tv.core.util

import com.fetch.tv.data.mdblist.parseMdbListLocalTimestampUtcMillis
import com.fetch.tv.data.mdblist.portableParseMdbListLocalTimestampUtcMillis
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The portable ISO-8601 functions (what tvOS runs) against the java.time ones (what Android and
 * desktop run): the same answer for every input here, or a difference listed in [KNOWN_DIFFERENCES].
 */
class IsoTimeParityTest {

    @Test
    fun instantMillisMatchJavaTime() = assertParity("parseIsoInstantMillis", ::parseIsoInstantMillis, ::portableParseIsoInstantMillis)

    @Test
    fun zonedInstantsMatchJavaTime() = assertParity("parseIsoZonedInstant", ::parseIsoZonedInstant, ::portableParseIsoZonedInstant)

    @Test
    fun localDateTimesMatchJavaTime() = assertParity("parseIsoLocalDateTime", ::parseIsoLocalDateTime, ::portableParseIsoLocalDateTime)

    @Test
    fun localDatesMatchJavaTime() = assertParity("parseIsoLocalDate", ::parseIsoLocalDate, ::portableParseIsoLocalDate)

    @Test
    fun mdbListLocalTimestampsMatchJavaTime() = assertParity(
        "parseMdbListLocalTimestampUtcMillis",
        ::parseMdbListLocalTimestampUtcMillis,
        ::portableParseMdbListLocalTimestampUtcMillis,
        INPUTS + MDBLIST_INPUTS
    )

    @Test
    fun httpDatesMatchJavaTime() = assertParity(
        "parseHttpDateMillis",
        ::parseHttpDateMillis,
        ::portableParseHttpDateMillis,
        INPUTS + listOf(
            "Wed, 21 Oct 2015 07:28:00 GMT", "Tue, 3 Jun 2008 11:05:30 GMT", "Sun, 01 Jan 2023 00:00:00 +0200",
            "Thu, 01 Jan 1970 00:00:00 GMT", "21 Oct 2015 07:28:00 GMT", "Wed, 21 Oct 2015 07:28 GMT",
            "Wednesday, 21-Oct-15 07:28:00 GMT", "Wed, 21 Oct 2015 07:28:00", "Wed, 21 Oct 2015 07:28:00 UTC",
            "wed, 21 oct 2015 07:28:00 gmt", "Mon, 21 Oct 2015 07:28:00 GMT", "Wed, 32 Oct 2015 07:28:00 GMT", "120", " "
        )
    )

    @Test
    fun printedInstantsMatchJavaTime() {
        val millis = listOf(
            0L, 1L, 999L, 1_000L, 1_704_067_200_000L, 1_704_067_200_123L, 1_704_067_200_100L,
            1_704_067_200_010L, -1L, -86_400_000L, 253_402_300_799_999L, 253_402_300_800_000L
        )
        val mismatches = millis.filter { epochMillisToIsoInstant(it) != portableEpochMillisToIsoInstant(it) }
            .map { "epochMillisToIsoInstant($it): java.time ${epochMillisToIsoInstant(it)}, portable ${portableEpochMillisToIsoInstant(it)}" }
        assertEquals("", mismatches.joinToString("\n"))
    }

    @Test
    fun nowPrintsAnInstantBothRead() {
        val now = portableNowIsoInstant()
        assertEquals(parseIsoInstantMillis(now), portableParseIsoInstantMillis(now))
    }

    /** Every input where [portable] differs from [jvm], beyond [KNOWN_DIFFERENCES], in one failure. */
    private fun assertParity(name: String, jvm: (String) -> Any?, portable: (String) -> Any?, inputs: List<String> = INPUTS) {
        val mismatches = inputs.mapNotNull { input ->
            val key = "$name(\"$input\")"
            val expected = if (key in KNOWN_DIFFERENCES) KNOWN_DIFFERENCES[key] else jvm(input)
            val actual = portable(input)
            if (expected == actual) null else "$key: expected $expected, portable $actual"
        }
        assertEquals("", mismatches.joinToString("\n"))
    }

    private companion object {
        val INPUTS = listOf(
            "", " ", "garbage", "2024", "2024-01", "20240101",
            "2024-01-01", "2024-1-1", "2024-02-29", "2023-02-29", "2024-02-30", "2024-13-01", "0000-01-01", "+10000-01-01",
            "2024-01-01T10:00", "2024-01-01T10:00:00", "2024-01-01T10:00:00.5", "2024-01-01T10:00:00.123456789",
            "2024-01-01T10:00:00.1234567891", "2024-01-01t10:00:00", "2024-01-01 10:00:00", "2024-01-01T24:00:00",
            "2024-01-01T10:00:60", "2024-01-01T10",
            "2024-01-01T10:00:00Z", "2024-01-01T10:00Z", "2024-01-01T10:00:00.123Z", "2024-01-01T10:00:00.000Z",
            "2024-01-01T10:00:00z", "2024-01-01T10:00:00+01:00", "2024-01-01T10:00+01:00", "2024-01-01T10:00:00-05:30",
            "2024-01-01T10:00:00+0100", "2024-01-01T10:00:00+01", "2024-01-01T10:00:00+01:00:30", "2024-01-01T10:00:00+18:00",
            "2024-01-01T10:00:00+19:00", "2024-01-01T10:00:00.5+05:30",
            "2024-01-01T10:00:00+01:00[Europe/Paris]", "2024-01-01T10:00:00Z[UTC]", "2024-01-01T10:00:00+05:00[Europe/Paris]",
            "2024-01-01T10:00:00[Europe/Paris]", "2024-03-31T02:30:00+01:00[Europe/Paris]",
            "2024-01-01T10:00:00.000+00:00", "1970-01-01T00:00:00Z", "1969-12-31T23:59:59.999Z",
            " 2024-01-01", "2024-01-01 ", "2024-01-01T10:00:00Z ", "Released 2024-01-01"
        )

        /** MDBList's own local form, `yyyy-MM-dd HH:mm:ss[.f]`, and its near misses. */
        val MDBLIST_INPUTS = listOf(
            "2024-01-01 10:00:00", "2024-01-01 10:00:00.5", "2024-01-01 10:00:00.123456", "2024-01-01 10:00:00.123456789",
            "2024-01-01 10:00:00.1234567891", "2024-01-01 10:00", "2024-01-01 10:00:00.", "2024-01-01 1:00:00",
            "2024-1-01 10:00:00", "2024-02-30 10:00:00", "2023-02-29 10:00:00", "2024-04-31 10:00:00", "2024-13-01 10:00:00",
            "2024-01-01 24:00:00", "2024-01-01 23:59:60", "12024-01-01 10:00:00", "+2024-01-01 10:00:00", "0000-01-01 00:00:00",
            "2024-01-01  10:00:00", "2024-01-01 10:00:00Z", "2024-01-01T10:00:00"
        )

        /** Inputs where tvOS knowingly answers differently, with the portable answer. Empty: none. */
        val KNOWN_DIFFERENCES: Map<String, Any?> = emptyMap()
    }
}
