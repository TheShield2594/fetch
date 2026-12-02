package com.fetch.desktop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** What every connected account says under its name (#900). */
class ConnectedAccountRowTest {
    @Test
    fun `who it is, or just connected with no name`() {
        assertEquals("Connected as Ann", AccountLines.who("Ann"))
        assertEquals("Connected", AccountLines.who(null))
        assertEquals("Connected", AccountLines.who(" "))
    }

    @Test
    fun `when it last synced`() {
        val now = Calendar.getInstance().apply { set(2026, Calendar.MARCH, 4, 15, 0) }.timeInMillis
        val earlierToday = now - 60 * 60 * 1000L
        val lastWeek = now - 7 * 24 * 60 * 60 * 1000L
        // Nothing to sync (YouTube): no line.
        assertNull(AccountLines.lastSync(syncs = false, syncing = false, error = null, at = earlierToday, now = now))
        assertEquals("Syncing…", AccountLines.lastSync(true, syncing = true, error = "x", at = earlierToday, now = now))
        assertEquals("The last sync failed: offline", AccountLines.lastSync(true, false, "offline", earlierToday, now))
        assertEquals("Fetch syncs when it starts.", AccountLines.lastSync(true, false, null, null, now))
        val today = AccountLines.lastSync(true, false, null, earlierToday, now)!!
        val older = AccountLines.lastSync(true, false, null, lastWeek, now)!!
        assertTrue(today, today.startsWith("Last synced "))
        // Another day says which.
        assertTrue(older, older.length > today.length)
    }
}
