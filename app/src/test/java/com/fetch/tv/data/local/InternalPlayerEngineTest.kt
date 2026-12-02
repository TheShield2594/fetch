package com.fetch.tv.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InternalPlayerEngineTest {

    @Test
    fun `every engine reads back from the name it is stored under`() {
        InternalPlayerEngine.entries.forEach { engine ->
            assertEquals(engine, InternalPlayerEngine.fromStoredName(engine.name))
        }
    }

    @Test
    fun `mpv stored under its old misspelt name is still mpv`() {
        assertEquals(InternalPlayerEngine.MPV_PLAYER, InternalPlayerEngine.fromStoredName("MVP_PLAYER"))
    }

    @Test
    fun `an unknown name reads as nothing`() {
        assertNull(InternalPlayerEngine.fromStoredName("VLC"))
    }
}
