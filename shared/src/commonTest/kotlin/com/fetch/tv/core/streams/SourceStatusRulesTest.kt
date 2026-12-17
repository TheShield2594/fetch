package com.fetch.tv.core.streams

import com.fetch.tv.core.streams.SourceStatusRules.Answer
import kotlin.test.Test
import kotlin.test.assertEquals

class SourceStatusRulesTest {

    @Test
    fun `each answer gets the Android TV's status`() {
        assertEquals(SourceStatus.TIMED_OUT, SourceStatusRules.of(Answer("A", 0, 0, "Timed out")))
        assertEquals(SourceStatus.ERROR, SourceStatusRules.of(Answer("A", 0, 0, "HTTP 503")))
        assertEquals(SourceStatus.NO_RESULTS, SourceStatusRules.of(Answer("A", 0, 0, null)))
        assertEquals(SourceStatus.UNPLAYABLE_ONLY, SourceStatusRules.of(Answer("A", 4, 0, null)))
        assertEquals(SourceStatus.SUCCESS, SourceStatusRules.of(Answer("A", 4, 1, null)))
    }

    @Test
    fun `sources not answered yet load and then time out once the search ends`() {
        val answers = listOf(Answer("Jellyfin", 1, 1, null), Answer("B", 2, 2, null))
        assertEquals(
            listOf("A" to SourceStatus.LOADING, "B" to SourceStatus.SUCCESS, "Jellyfin" to SourceStatus.SUCCESS),
            SourceStatusRules.statuses(listOf("A", "B"), answers, finished = false)
        )
        assertEquals(SourceStatus.TIMED_OUT, SourceStatusRules.statuses(listOf("A", "B"), answers, finished = true).first().second)
    }
}
