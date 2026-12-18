package com.fetch.tv.core.home

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpotlightRulesTest {
    private fun c(id: String, backdrop: Boolean = true, logo: Boolean = true, placeholder: Boolean = false) =
        SpotlightRules.Candidate(id, "movie:$id", placeholder, backdrop, logo)

    @Test
    fun `titles with a backdrop and logo lead - then a backdrop - then the rest`() {
        val row = listOf(c("plain", backdrop = false, logo = false), c("wide", logo = false), c("full"))
        assertEquals(listOf("full", "wide", "plain"), SpotlightRules.pick(listOf(row), { false }, day = 1))
    }

    @Test
    fun `only the first three rows with titles - fifteen each - without repeats - placeholders or watched`() {
        val first = (1..20).map { c("a$it") }
        val rows = listOf(emptyList(), first, listOf(c("a1"), c("__placeholder_1", placeholder = true), c("b")), listOf(c("w")), listOf(c("late")))
        val picked = SpotlightRules.pick(rows, { it == "w" }, day = 7, count = 100)
        assertEquals(16, picked.size)
        assertTrue("b" in picked)
        assertFalse("late" in picked || "w" in picked || "a16" in picked || "__placeholder_1" in picked)
        assertEquals(picked.size, picked.toSet().size)
    }

    @Test
    fun `ids differing only in case are different titles - an exact repeat is not`() {
        val rows = listOf(listOf(c("NewsA"), c("newsa"), c("third")), listOf(c("NewsA")))
        assertEquals(setOf("NewsA", "newsa", "third"), SpotlightRules.pick(rows, { false }, day = 3).toSet())
        assertEquals(3, SpotlightRules.pick(rows, { false }, day = 3).size)
    }

    @Test
    fun `the same day picks the same - another day can differ`() {
        val rows = listOf((1..15).map { c("t$it") })
        val today = SpotlightRules.pick(rows, { false }, day = 20_000)
        assertEquals(SpotlightRules.ITEM_COUNT, today.size)
        assertEquals(today, SpotlightRules.pick(rows, { false }, day = 20_000))
        assertTrue((20_001L..20_010L).any { SpotlightRules.pick(rows, { false }, day = it) != today })
    }

    @Test
    fun `fewer than three makes no row`() {
        assertEquals(emptyList(), SpotlightRules.pick(listOf(listOf(c("a"), c("b"))), { false }, day = 1))
    }

    @Test
    fun `the hero is on unless the website turns it off`() {
        fun settings(json: String) = Json.parseToJsonElement(json) as JsonObject
        assertTrue(SpotlightRules.heroEnabled(settings("{}")))
        assertFalse(SpotlightRules.heroEnabled(settings("""{"features":{"layout_settings":{"hero_section_enabled":{"value":false}}}}""")))
        assertTrue(SpotlightRules.heroEnabled(settings("""{"features":{"layout_settings":{"hero_section_enabled":{"value":true}}}}""")))
    }

    @Test
    fun `the hero backdrop fills the screen unless the website turns it off`() {
        fun settings(json: String) = Json.parseToJsonElement(json) as JsonObject
        assertTrue(SpotlightRules.fullScreenBackdrop(settings("{}")))
        assertFalse(SpotlightRules.fullScreenBackdrop(settings("""{"features":{"layout_settings":{"modern_hero_full_screen_backdrop":{"value":false}}}}""")))
        assertTrue(SpotlightRules.fullScreenBackdrop(settings("""{"features":{"layout_settings":{"hero_section_enabled":{"value":false}}}}""")))
    }
}
