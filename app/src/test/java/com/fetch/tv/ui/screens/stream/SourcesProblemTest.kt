package com.fetch.tv.ui.screens.stream

import com.fetch.tv.core.streams.AddonHealth
import com.fetch.tv.core.streams.AddonHealthSample
import com.fetch.tv.core.streams.AddonRequestOutcome
import com.fetch.tv.core.streams.ranking.ExclusionReason
import com.fetch.tv.domain.model.StreamSourceOutcome
import com.fetch.tv.domain.model.StreamSourceOutcome.EMPTY
import com.fetch.tv.domain.model.StreamSourceOutcome.FAILED
import com.fetch.tv.domain.model.StreamSourceOutcome.TIMED_OUT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcesProblemTest {

    @Test
    fun `no source answering reads as the connection, with Try again`() {
        val problem = classifySourcesSearch(3, listOf(FAILED, TIMED_OUT, FAILED))
        assertEquals(SourcesSearchProblem.NONE_ANSWERED, problem)
        assertEquals(SourcesProblemAction.TRY_AGAIN, problem.action)
    }

    @Test
    fun `some silent and the rest empty is told apart from not found`() {
        assertEquals(SourcesSearchProblem.SOME_DID_NOT_ANSWER, classifySourcesSearch(2, listOf(EMPTY, TIMED_OUT)))
        val notFound = classifySourcesSearch(2, listOf(EMPTY, EMPTY))
        assertEquals(SourcesSearchProblem.NOT_FOUND, notFound)
        assertEquals(SourcesProblemAction.ADD_SOURCE, notFound.action)
    }

    @Test
    fun `nothing installed for the kind of title asks for a source`() {
        assertEquals(SourcesSearchProblem.NO_SOURCE_FOR_TYPE, classifySourcesSearch(0, emptyList<StreamSourceOutcome>()))
        assertEquals(SourcesSearchProblem.SEARCH_FAILED, classifySourcesSearch(2, emptyList<StreamSourceOutcome>()))
    }

    private fun failing(name: String, lastSuccessAt: Long?, failures: Int, firstSampleAt: Long = 0L) = AddonHealth(
        addonName = name,
        samples = listOf(AddonHealthSample(AddonRequestOutcome.ERROR, 100, firstSampleAt)),
        lastSuccessAtMs = lastSuccessAt,
        consecutiveFailures = failures
    )

    @Test
    fun `an addon silent for days that keeps failing is offered to be turned off`() {
        val now = 10 * DAY
        val health = mapOf(
            "Torrentio" to failing("Torrentio", lastSuccessAt = now - 3 * DAY - 1, failures = 6),
            "Other" to failing("Other", lastSuccessAt = now - 5 * DAY, failures = 6)
        )
        assertEquals(FailingAddon("Torrentio", 3), failingAddonToTurnOff(listOf("Torrentio"), health, now))
        // The one silent longest wins.
        assertEquals(FailingAddon("Other", 5), failingAddonToTurnOff(listOf("Torrentio", "Other"), health, now))
    }

    @Test
    fun `a fresh failure or a short run of them is not`() {
        val now = 10 * DAY
        assertNull(failingAddonToTurnOff(listOf("A"), mapOf("A" to failing("A", now - 2 * DAY, failures = 2)), now))
        assertNull(failingAddonToTurnOff(listOf("A"), mapOf("A" to failing("A", now - 3_600_000, failures = 9)), now))
        assertNull(failingAddonToTurnOff(listOf("B"), mapOf("A" to failing("A", now - 3 * DAY, failures = 9)), now))
    }

    @Test
    fun `an addon that never answered counts from its first request`() {
        val now = 10 * DAY
        val health = mapOf("A" to failing("A", lastSuccessAt = null, failures = 7, firstSampleAt = now - 2 * DAY))
        assertEquals(FailingAddon("A", 2), failingAddonToTurnOff(listOf("A"), health, now))
    }

    @Test
    fun `only files the TV can't play needs every shown stream passed over for the device`() {
        val device = mapOf("a" to ExclusionReason.UNSUPPORTED_DOLBY_VISION, "b" to ExclusionReason.UNSUPPORTED_AUDIO)
        assertTrue(onlyFilesTvCantPlay(listOf("a", "b"), device))
        // One eligible stream, or one passed over for the household's own rule, is not that.
        assertFalse(onlyFilesTvCantPlay(listOf("a", "b", "c"), device))
        assertFalse(onlyFilesTvCantPlay(listOf("a", "c"), device + ("c" to ExclusionReason.CAM_OR_TELESYNC)))
        assertFalse(onlyFilesTvCantPlay(emptyList(), device))
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
