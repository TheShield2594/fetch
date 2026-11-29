package com.fetch.desktop.ui

import androidx.compose.ui.input.key.Key
import com.fetch.desktop.collections.CollectionEditing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings edits that used to be lost (#892). */
class SettingsEditsTest {
    @Test
    fun `both Enter keys commit`() {
        assertTrue(TextCommit.isEnter(Key.Enter))
        assertTrue(TextCommit.isEnter(Key.NumPadEnter))
        assertFalse(TextCommit.isEnter(Key.Escape))
    }

    @Test
    fun `a text row saves only new text, once`() {
        assertEquals("abc", TextCommit.pending("  abc ", "old", null))
        assertNull(TextCommit.pending(" old ", "old", null))
        // Enter saved it; the row leaving the screen before the new value arrives doesn't save it again.
        assertNull(TextCommit.pending("abc", "old", "abc"))
        assertEquals("abcd", TextCommit.pending("abcd", "old", "abc"))
    }

    @Test
    fun `number filters keep one point at most`() {
        assertEquals("7.5", numberFilterInput("7..5", decimal = true))
        assertEquals("75", numberFilterInput("7.5", decimal = false))
        assertEquals("2024", numberFilterInput("20a24", decimal = false))
    }

    @Test
    fun `back closes an unchanged editor one level at a time`() {
        val drafts = CollectionEditorDrafts()
        assertFalse(drafts.back())
        drafts.open(CollectionEditing.newCollection("c1"))
        drafts.openFolder(CollectionEditing.newFolder("f1"))
        assertTrue(drafts.back())
        assertNull(drafts.folder)
        assertTrue(drafts.isOpen)
        assertTrue(drafts.back())
        assertFalse(drafts.isOpen)
        assertNull(drafts.confirmDiscard)
    }

    @Test
    fun `back with changes asks before discarding`() {
        val drafts = CollectionEditorDrafts()
        drafts.open(CollectionEditing.newCollection("c1"))
        drafts.draft = drafts.draft!!.copy(title = "Studios")
        drafts.openFolder(CollectionEditing.newFolder("f1"))
        drafts.folder = drafts.folder!!.copy(title = "A24")

        // The folder first: asked, and nothing is dropped until Discard.
        assertTrue(drafts.back())
        val discardFolder = assertNotNull(drafts.confirmDiscard)
        assertEquals("A24", drafts.folder?.title)
        drafts.confirmDiscard = null
        discardFolder()
        assertNull(drafts.folder)
        assertEquals("Studios", drafts.draft?.title)

        // Then the folder row.
        assertTrue(drafts.back())
        val discardRow = assertNotNull(drafts.confirmDiscard)
        assertTrue(drafts.isOpen)
        discardRow()
        assertFalse(drafts.isOpen)
    }

    private fun <T> assertNotNull(value: T?): T {
        org.junit.Assert.assertNotNull(value)
        return value!!
    }
}
