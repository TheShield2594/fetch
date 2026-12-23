package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class PlaceKeyTest {
    @Test
    fun `cards in a plain loop each have a place of their own`() = runComposeUiTest {
        val seen = mutableMapOf<String, Long>()
        setContent {
            Column { (0..5).toList().filter { it != 2 }.forEach { n -> ActionsMenuArea(items = { emptyList() }) { Card("a$n", seen) } } }
            Row { (0..5).forEach { n -> val x = n.takeIf { it != 2 } ?: return@forEach; Card("b$x", seen) } }
        }
        waitForIdle()
        assertEquals(seen.toString(), seen.size, seen.values.toSet().size)
    }

    @androidx.compose.runtime.Composable
    private fun Card(name: String, seen: MutableMap<String, Long>) {
        seen[name] = currentCompositeKeyHashCode
        Text(name)
    }
}
