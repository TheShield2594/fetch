package com.fetch.desktop

import com.fetch.desktop.mdblist.FakeReply
import com.fetch.desktop.mdblist.MdbListFakeHttp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    private var tags = listOf("v1.3.0")
    private val http = MdbListFakeHttp { _, _ ->
        FakeReply(200, tags.joinToString(",", "[", "]") { """{"tag_name":"$it","html_url":"https://gh/$it"}""" })
    }
    private val notified = mutableListOf<String>()

    private fun checker(scope: kotlinx.coroutines.CoroutineScope) = UpdateChecker(
        scope,
        http = http.client,
        current = { "1.3.0" },
        releasesUrl = "https://api.github.test/releases",
        notifier = { notified += it.version },
        prefsFile = prefs,
        clock = { now },
        detect = { ".deb" to null }
    )
    private var now = 1_000_000L
    private val prefsDir = kotlin.io.path.createTempDirectory("fetch-updates").toFile().also { it.deleteOnExit() }
    private val prefs = com.fetch.desktop.data.JsonFile(java.io.File(prefsDir, "updates.json"), UpdatePrefs.serializer(), ::UpdatePrefs)

    @Test
    fun `the background check notifies once per version, and the start-up check doesn't notify`() = runBlocking {
        val updates = checker(this)
        tags = listOf("v1.3.0", "v1.4.0")
        updates.check(beta = false)
        updates.checkAndWait()
        assertEquals("1.4.0", updates.available?.version)
        assertEquals(emptyList<String>(), notified)

        updates.check(beta = false, notify = true)
        updates.checkAndWait()
        updates.check(beta = false, notify = true)
        updates.checkAndWait()
        assertEquals(listOf("1.4.0"), notified)

        tags = listOf("v1.3.0", "v1.4.0", "v1.5.0")
        updates.check(beta = false, notify = true)
        updates.checkAndWait()
        assertEquals(listOf("1.4.0", "1.5.0"), notified)
    }

    @Test
    fun `Later hides the banner for a day, until a newer version turns up`() = runBlocking {
        val updates = checker(this)
        tags = listOf("v1.4.0")
        updates.check(beta = false)
        updates.checkAndWait()
        assertFalse(updates.hidden)
        updates.later()
        assertTrue(updates.hidden)

        now += UpdateChecker.LATER_MS - 1
        updates.check(beta = false)
        updates.checkAndWait()
        assertTrue("same version stays hidden for a day", updates.hidden)
        now += 2
        assertTrue("then shows again", !updates.hidden)

        updates.later()
        tags = listOf("v1.4.0", "v1.5.0")
        updates.check(beta = false)
        updates.checkAndWait()
        assertFalse("a newer version shows at once", updates.hidden)
    }

    @Test
    fun `Skip hides a version for good, and is remembered across launches`() = runBlocking {
        tags = listOf("v1.4.0")
        val first = checker(this)
        first.check(beta = false)
        first.checkAndWait()
        first.skip()
        // Saved off the UI thread; let it land.
        while (!java.io.File(prefsDir, "updates.json").exists()) kotlinx.coroutines.yield()
        Thread.sleep(50)

        val second = checker(this)
        now += 30L * UpdateChecker.LATER_MS
        second.check(beta = false, notify = true)
        second.checkAndWait()
        assertTrue("skipped after a restart", second.hidden)
        assertEquals("a skipped version isn't notified", emptyList<String>(), notified)

        second.unhide()
        assertFalse("Check now brings it back", second.hidden)
    }

    @Test
    fun `a check that fails says why in words`() {
        assertEquals("GitHub can't be reached. Are you online?", UpdateChecker.friendlyError(java.net.UnknownHostException("api.github.com")))
    }

    /** check() launches into the scope; let it finish before looking. */
    private suspend fun UpdateChecker.checkAndWait() {
        while (checking) kotlinx.coroutines.yield()
    }
}
