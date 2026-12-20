package com.fetch.tv.domain.model

import kotlin.test.Test
import kotlin.test.assertEquals

class AmbientModeTest {

    @Test
    fun `settings come back as saved`() {
        val saved = AmbientModeSettings(enabled = false, timeoutMinutes = 10, catalogKeys = listOf("a", "b"), face = AmbientFace.CLOCK)
        assertEquals(saved, AmbientModeCodec.decode(AmbientModeCodec.encode(saved)))
    }

    @Test
    fun `no file - a broken one or an unknown value - reads as the defaults`() {
        assertEquals(AmbientModeSettings(), AmbientModeCodec.decode(null))
        assertEquals(AmbientModeSettings(), AmbientModeCodec.decode("{not json"))
        val odd = AmbientModeCodec.decode("""{"timeoutMinutes":7,"face":"VIDEO","catalogKeys":["a","a","b","c","d"]}""")
        assertEquals(AmbientModeSettings.DEFAULT_TIMEOUT_MINUTES, odd.timeoutMinutes)
        assertEquals(null, odd.face)
        assertEquals(listOf("a", "b", "c"), odd.catalogKeys)
    }

    @Test
    fun `the chosen catalogs still there are shown - else Home's first`() {
        assertEquals(listOf("b", "a"), AmbientSlides.chosen(listOf("b", "gone", "a"), setOf("a", "b"), "home"))
        assertEquals(listOf("home"), AmbientSlides.chosen(listOf("gone"), setOf("a"), "home"))
        assertEquals(emptyList(), AmbientSlides.chosen(emptyList(), emptySet(), null))
    }

    @Test
    fun `slides take a title from each catalog in turn - once each - with a backdrop`() {
        val rows = listOf(listOf("a1", "a2", "shared"), listOf("b1", "shared", "b3"), listOf("c1"))
        assertEquals(listOf("a1", "b1", "c1", "a2", "shared", "b3"), AmbientSlides.interleave(rows).distinct())
        val picked = AmbientSlides.pick(rows, key = { it }, hasBackdrop = { it != "b1" })
        assertEquals(listOf("a1", "c1", "a2", "shared", "b3"), picked)
        val many = listOf((1..100).map { "x$it" })
        assertEquals(AmbientSlides.MAX_SLIDES, AmbientSlides.pick(many, { it }, { true }).size)
    }
}
