package com.fetch.tv.core.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackingHistorySelectionTest {
    private data class Row(val show: String, val watchedAt: Long, val usable: Boolean = true)

    private fun select(
        page: List<Row>,
        alreadySelected: Set<String> = emptySet(),
        cutoff: Long? = null,
        maxShows: Int = 300
    ) = selectNewestHistoryRowPerShow(
        page = page,
        alreadySelected = alreadySelected,
        cutoffEpochMs = cutoff,
        maxShows = maxShows,
        contentIdOf = Row::show,
        watchedAtEpochMsOf = Row::watchedAt,
        isUsable = Row::usable
    )

    @Test
    fun `binge of one show takes one slot`() {
        val binge = (50 downTo 1).map { Row("binge", watchedAt = 1_000L + it) }
        val page = binge + Row("other", watchedAt = 500L)

        val result = select(page, maxShows = 2)

        assertEquals(listOf(Row("binge", 1_050L), Row("other", 500L)), result.rows)
        assertTrue(result.reachedEnd)
    }

    @Test
    fun `cap counts shows across pages`() {
        val result = select(
            page = listOf(Row("a", 10L), Row("b", 9L), Row("c", 8L)),
            alreadySelected = setOf("x"),
            maxShows = 3
        )

        assertEquals(listOf("a", "b"), result.rows.map { it.show })
        assertTrue(result.reachedEnd)
    }

    @Test
    fun `shows already selected on earlier pages are skipped`() {
        val result = select(page = listOf(Row("a", 10L), Row("b", 9L)), alreadySelected = setOf("a"))

        assertEquals(listOf("b"), result.rows.map { it.show })
        assertFalse(result.reachedEnd)
    }

    @Test
    fun `rows older than the cutoff end the history`() {
        val result = select(page = listOf(Row("a", 200L), Row("b", 50L)), cutoff = 100L)

        assertEquals(listOf("a"), result.rows.map { it.show })
        assertTrue(result.reachedEnd)
    }

    @Test
    fun `unusable newest row does not hide an older usable row of the show`() {
        val result = select(page = listOf(Row("a", 10L, usable = false), Row("a", 9L)))

        assertEquals(listOf(Row("a", 9L)), result.rows)
    }

    @Test
    fun `blank content ids are ignored`() {
        val result = select(page = listOf(Row("", 10L), Row("a", 9L)))

        assertEquals(listOf("a"), result.rows.map { it.show })
    }
}
