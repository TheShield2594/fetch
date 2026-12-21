package com.fetch.tv.data.home

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeChartMemoryTest {
    @Test
    fun `charts are kept per profile and turned on and off`() {
        val memory = HomeChartMemory().with("addon:a:movie:top", true).with("addon:b:series:x", true).with("addon:b:series:x", false)
        assertEquals(setOf("addon:a:movie:top"), memory.keys)
        val raw = HomeChartMemory.encode(memory, "website:p1")
        assertEquals(memory, HomeChartMemory.decode(raw, "website:p1"))
        assertEquals(HomeChartMemory(), HomeChartMemory.decode(raw, "website:p2"))
        assertEquals(HomeChartMemory(), HomeChartMemory.decode("not json", "website:p1"))
        assertEquals(HomeChartMemory(), HomeChartMemory.decode(null, "website:p1"))
    }

    @Test
    fun `a chart shows ten titles - personal rows follow the kids rules`() {
        assertEquals((1..10).toList(), HomeChartMemory.topTen((1..25).toList()))
        assertTrue(HomeChartMemory.personalRowsAllowed(kidsHome = false, approvedTitlesOnly = false))
        assertFalse(HomeChartMemory.personalRowsAllowed(kidsHome = true, approvedTitlesOnly = false))
        assertTrue(HomeChartMemory.personalRowsAllowed(kidsHome = true, approvedTitlesOnly = true))
        val items = listOf(1, 2, 3, 4)
        assertEquals(items, HomeChartMemory.personalRowItems(items, false, false) { it % 2 == 0 })
        assertEquals(emptyList(), HomeChartMemory.personalRowItems(items, true, false) { it % 2 == 0 })
        assertEquals(listOf(2, 4), HomeChartMemory.personalRowItems(items, true, true) { it % 2 == 0 })
    }
}
