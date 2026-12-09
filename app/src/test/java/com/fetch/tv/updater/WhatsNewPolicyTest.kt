package com.fetch.tv.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsNewPolicyTest {

    private fun due(
        installed: String = "1.10.0",
        linesVersion: String = "1.10.0",
        seen: String? = null,
        upgrade: Boolean = true,
        hasLines: Boolean = true
    ) = WhatsNewPolicy.isDue(installed, linesVersion, seen, upgrade, hasLines)

    @Test
    fun `due after an update to a version with lines written for it`() {
        assertTrue(due())
        assertTrue(due(seen = "1.9.9"))
    }

    @Test
    fun `not shown again once dismissed for this version`() {
        assertFalse(due(seen = "1.10.0"))
    }

    @Test
    fun `not shown on a fresh install`() {
        assertFalse(due(upgrade = false))
    }

    @Test
    fun `lines left from an earlier release are not shown`() {
        assertFalse(due(installed = "1.10.1", linesVersion = "1.10.0"))
        assertFalse(due(installed = "1.10.0", linesVersion = "1.10.0-beta.3"))
        assertFalse(due(linesVersion = ""))
    }

    @Test
    fun `nothing to show without lines`() {
        assertFalse(due(hasLines = false))
    }

    @Test
    fun `versions compare without a leading v`() {
        assertTrue(due(installed = "1.10.0", linesVersion = "v1.10.0", seen = "v1.9.9"))
        assertFalse(due(installed = "1.10.0", seen = "v1.10.0"))
    }

    @Test
    fun `lines are trimmed, blanks dropped and capped at three`() {
        assertEquals(
            listOf("One", "Two", "Three"),
            WhatsNewPolicy.lines(listOf("  One ", "", "   ", "Two", "Three", "Four"))
        )
    }
}
