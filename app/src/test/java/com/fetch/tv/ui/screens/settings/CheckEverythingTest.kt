package com.fetch.tv.ui.screens.settings

import com.fetch.tv.core.streams.AddonHealth
import com.fetch.tv.core.streams.AddonHealthSample
import com.fetch.tv.core.streams.AddonRequestOutcome
import org.junit.Assert.assertEquals
import org.junit.Test

class CheckEverythingTest {

    private fun health(name: String, outcome: AddonRequestOutcome, lastSuccessAt: Long? = null) =
        AddonHealth(name, samples = listOf(AddonHealthSample(outcome, 200, 1_000)), lastSuccessAtMs = lastSuccessAt)

    @Test
    fun `sources are green when every turned-on addon answered last time or was never asked`() {
        val result = sourcesCheck(
            listOf("A", "B"),
            mapOf("A" to health("A", AddonRequestOutcome.SUCCESS))
        )
        assertEquals(SourcesCheck.Answering(2), result)
        assertEquals(CheckTone.GOOD, result.tone)
    }

    @Test
    fun `sources are amber with the failing ones named, longest silent first`() {
        val result = sourcesCheck(
            listOf("A", "B", "C"),
            mapOf(
                "A" to health("A", AddonRequestOutcome.ERROR, lastSuccessAt = 500),
                "B" to health("B", AddonRequestOutcome.TIMEOUT, lastSuccessAt = 100),
                "C" to health("C", AddonRequestOutcome.EMPTY)
            )
        )
        assertEquals(SourcesCheck.NotAnswering(listOf("B", "A")), result)
        assertEquals(CheckTone.ATTENTION, result.tone)
    }

    @Test
    fun `no sources at all is amber`() {
        assertEquals(SourcesCheck.NoneAdded, sourcesCheck(emptyList(), emptyMap()))
    }

    @Test
    fun `storage turns amber below the low mark`() {
        assertEquals(CheckTone.ATTENTION, StorageCheck(StorageCheck.LOW_STORAGE_BYTES - 1).tone)
        assertEquals(CheckTone.GOOD, StorageCheck(StorageCheck.LOW_STORAGE_BYTES).tone)
    }

    @Test
    fun `the clock allows for network delay and the header's resolution`() {
        val server = 1_000_000_000L
        assertEquals(ClockCheck.Right, clockCheck(server + 60_000, server, roundTripMs = 400))
        assertEquals(ClockCheck.Off(7 * 60_000L - 200), clockCheck(server + 7 * 60_000, server, roundTripMs = 400))
        assertEquals(ClockCheck.Off(-(3 * 60_000L) - 200), clockCheck(server - 3 * 60_000, server, roundTripMs = 400))
    }

    @Test
    fun `how far out is said in the largest whole unit`() {
        assertEquals(7 to SkewUnit.MINUTES, skewAmount(7 * 60_000L))
        assertEquals(1 to SkewUnit.MINUTES, skewAmount(-30_000L))
        assertEquals(3 to SkewUnit.HOURS, skewAmount(-(3 * 3_600_000L + 5)))
        assertEquals(5 to SkewUnit.DAYS, skewAmount(5 * 86_400_000L))
    }
}
