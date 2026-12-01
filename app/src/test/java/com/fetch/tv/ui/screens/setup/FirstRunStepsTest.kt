package com.fetch.tv.ui.screens.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FirstRunStepsTest {
    @Test
    fun `opens on the invite question alone`() {
        assertEquals(listOf(FirstRunStep.INVITE), firstRunSteps(restricted = false, path = null))
    }

    @Test
    fun `the invite path pairs and goes Home, skipping sources and setup`() {
        val steps = firstRunSteps(restricted = false, path = FirstRunPath.INVITED)
        assertEquals(listOf(FirstRunStep.INVITE, FirstRunStep.PAIR), steps)
        assertFalse(FirstRunStep.SOURCES in steps)
        assertFalse(FirstRunStep.SERVER in steps)
        assertFalse(FirstRunStep.EXPERIENCE in steps)
    }

    @Test
    fun `setting it up yourself keeps server, sources and the experience choice`() {
        assertEquals(
            listOf(FirstRunStep.INVITE, FirstRunStep.SERVER, FirstRunStep.SOURCES, FirstRunStep.EXPERIENCE),
            firstRunSteps(restricted = false, path = FirstRunPath.OWN)
        )
    }

    @Test
    fun `a profile behind a parent PIN only picks the experience`() {
        for (path in listOf(null, FirstRunPath.INVITED, FirstRunPath.OWN)) {
            assertEquals(listOf(FirstRunStep.EXPERIENCE), firstRunSteps(restricted = true, path = path))
        }
    }
}
