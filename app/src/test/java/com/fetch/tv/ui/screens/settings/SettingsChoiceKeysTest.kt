package com.fetch.tv.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsChoiceKeysTest {
    @Test
    fun `distinct values keep their key when a row before them goes away`() {
        // Hidden from Up Next: restoring row 0 used to re-key every row below it.
        val before = settingsChoiceKeys(listOf("a", "b", "c"))
        val after = settingsChoiceKeys(listOf("b", "c"))
        assertEquals(before.drop(1), after)
    }

    @Test
    fun `repeated values fall back to unique position keys`() {
        val keys = settingsChoiceKeys(listOf("x", "x", null))
        assertEquals(listOf("0-x", "1-x", "2-null"), keys)
        assertEquals(keys.size, keys.toSet().size)
    }
}
