package com.fetch.tv.core.help

import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.data.website.FetchWebsiteClient
import com.fetch.tv.data.website.FetchWebsiteStore
import com.fetch.tv.data.website.FetchWebsiteSyncService
import com.fetch.tv.data.website.WebsiteHelpReport
import com.fetch.tv.data.website.WebsiteHelpSession
import com.fetch.tv.data.website.WebsiteHelpStart
import com.fetch.tv.data.website.WebsiteHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HelpSessionControllerTest {

    private val now = Instant.parse("2026-12-09T12:00:00Z").toEpochMilli()
    private val expires = "2026-12-09T13:00:00Z"
    private val client = mockk<FetchWebsiteClient>(relaxed = true)
    private val store = mockk<FetchWebsiteStore> { every { isPaired } returns true }
    private val sync = mockk<FetchWebsiteSyncService> {
        coEvery { syncNow() } returns Result.success(Unit)
        coEvery { remoteFor(any()) } returns null
    }
    private val profiles = mockk<ProfileManager> { every { activeProfileId } returns MutableStateFlow(2) }

    private fun TestScope.controller(clock: () -> Long = { now }) =
        HelpSessionController(client, store, sync, profiles, backgroundScope, clock)

    private fun started() = WebsiteHelpStart(
        id = "s1",
        code = "ABC-DEF",
        helpUrl = "https://fetch.example/help",
        expiresAt = expires,
        helper = null,
        pollIntervalSec = 5
    )

    private fun session(helper: String? = null, changedAt: String? = null) = WebsiteHelpSession(
        id = "s1",
        expiresAt = expires,
        helper = helper?.let { WebsiteHelper(it) },
        changedAt = changedAt,
        pollIntervalSec = 5
    )

    @Test
    fun `get help shows the code for the active profile`() = runTest {
        coEvery { client.startHelp(2, any(), any()) } returns started()
        val controller = controller()

        controller.start(WebsiteHelpReport(rows = emptyList()))
        runCurrent()

        assertEquals(
            HelpState.Waiting("ABC-DEF", "https://fetch.example/help", Instant.parse(expires).toEpochMilli()),
            controller.state.value
        )
    }

    @Test
    fun `a helper joining shows their name and their change is pulled at once`() = runTest {
        coEvery { client.startHelp(any(), any(), any()) } returns started()
        coEvery { client.helpSession() } returnsMany listOf(
            session(helper = "Sam"),
            session(helper = "Sam", changedAt = "2026-12-09T12:00:10Z"),
            session(helper = "Sam", changedAt = "2026-12-09T12:00:10Z")
        )
        val controller = controller()

        controller.start(null)
        runCurrent()
        advanceTimeBy(5_001)
        assertEquals("Sam", (controller.state.value as HelpState.Connected).helperName)
        coVerify(exactly = 0) { sync.syncNow() }

        advanceTimeBy(5_000)
        coVerify(exactly = 1) { sync.syncNow() }

        // The same change isn't pulled twice.
        advanceTimeBy(5_000)
        coVerify(exactly = 1) { sync.syncNow() }
    }

    @Test
    fun `stop ends it on the website and turns the banner off`() = runTest {
        coEvery { client.startHelp(any(), any(), any()) } returns started()
        coEvery { client.helpSession() } returns session(helper = "Sam")
        val controller = controller()
        controller.start(null)
        runCurrent()
        advanceTimeBy(5_001)

        controller.stop()
        runCurrent()

        assertEquals(HelpState.Off, controller.state.value)
        coVerify { client.stopHelp() }
    }

    @Test
    fun `the session ending on the website turns it off`() = runTest {
        coEvery { client.startHelp(any(), any(), any()) } returns started()
        coEvery { client.helpSession() } returns null
        val controller = controller()
        controller.start(null)
        runCurrent()

        advanceTimeBy(5_001)

        assertEquals(HelpState.Off, controller.state.value)
    }

    @Test
    fun `the hour running out turns it off without asking`() = runTest {
        coEvery { client.startHelp(any(), any(), any()) } returns started()
        var time = now
        val controller = controller { time }
        controller.start(null)
        runCurrent()

        time = Instant.parse(expires).toEpochMilli()
        advanceTimeBy(5_001)

        assertEquals(HelpState.Off, controller.state.value)
        coVerify(exactly = 0) { client.helpSession() }
    }

    @Test
    fun `a missed check is tried again`() = runTest {
        coEvery { client.startHelp(any(), any(), any()) } returns started()
        coEvery { client.helpSession() } throws IOException("offline") andThen session(helper = "Sam")
        val controller = controller()
        controller.start(null)
        runCurrent()

        advanceTimeBy(5_001)
        assertTrue(controller.state.value is HelpState.Waiting)
        advanceTimeBy(5_000)
        assertTrue(controller.state.value is HelpState.Connected)
    }

    @Test
    fun `no code shows the failure, and it can be dismissed`() = runTest {
        coEvery { client.startHelp(any(), any(), any()) } throws IOException("offline")
        val controller = controller()

        controller.start(null)
        runCurrent()
        assertEquals(HelpState.Failed, controller.state.value)

        controller.dismissFailure()
        assertEquals(HelpState.Off, controller.state.value)
    }

    @Test
    fun `report changes are sent only while a session is open`() = runTest {
        coEvery { client.startHelp(any(), any(), any()) } returns started()
        val controller = controller()
        val report = WebsiteHelpReport(rows = emptyList(), appVersion = "1")

        controller.updateReport(report)
        runCurrent()
        coVerify(exactly = 0) { client.putHelpReport(any()) }

        controller.start(report)
        runCurrent()
        controller.updateReport(report)
        controller.updateReport(WebsiteHelpReport(rows = emptyList(), appVersion = "2"))
        runCurrent()
        coVerify(exactly = 1) { client.putHelpReport(WebsiteHelpReport(rows = emptyList(), appVersion = "2")) }
    }

    @Test
    fun `stop stays ending until the website confirms it`() = runTest {
        coEvery { client.startHelp(any(), any(), any()) } returns started()
        coEvery { client.stopHelp() } throws IOException("offline") andThen Unit
        val controller = controller()
        controller.start(null)
        runCurrent()

        controller.stop()
        runCurrent()
        assertEquals(HelpState.Stopping, controller.state.value)

        advanceTimeBy(2_001)
        assertEquals(HelpState.Off, controller.state.value)
        coVerify(exactly = 2) { client.stopHelp() }
    }

    @Test
    fun `a helper's change that fails to pull is pulled at the next check`() = runTest {
        coEvery { client.startHelp(any(), any(), any()) } returns started()
        coEvery { client.helpSession() } returns session(helper = "Sam", changedAt = "2026-12-09T12:00:10Z")
        coEvery { sync.syncNow() } returns Result.failure(IOException("offline")) andThen Result.success(Unit)
        val controller = controller()
        controller.start(null)
        runCurrent()

        advanceTimeBy(5_001)
        advanceTimeBy(5_000)
        advanceTimeBy(5_000)
        coVerify(exactly = 2) { sync.syncNow() }
    }

    @Test
    fun `a report that failed to send, or came while starting, is sent at the next chance`() = runTest {
        val first = WebsiteHelpReport(rows = emptyList(), appVersion = "1")
        val second = WebsiteHelpReport(rows = emptyList(), appVersion = "2")
        coEvery { client.startHelp(any(), any(), any()) } returns started()
        coEvery { client.helpSession() } returns session()
        coEvery { client.putHelpReport(second) } throws IOException("offline") andThen Unit
        val controller = controller()

        controller.start(first)
        controller.updateReport(second)
        runCurrent()
        coVerify(exactly = 1) { client.putHelpReport(second) }

        advanceTimeBy(5_001)
        coVerify(exactly = 2) { client.putHelpReport(second) }
        advanceTimeBy(5_000)
        coVerify(exactly = 2) { client.putHelpReport(second) }
    }

    @Test
    fun `the active profile's PIN token goes with get help`() = runTest {
        val remote = mockk<com.fetch.tv.data.website.WebsiteSlottedProfile> { every { id } returns "p2" }
        coEvery { sync.remoteFor(2) } returns remote
        every { sync.profileToken("p2") } returns "tok"
        coEvery { client.startHelp(2, any(), "tok") } returns started()
        val controller = controller()

        controller.start(null)
        runCurrent()

        assertTrue(controller.state.value is HelpState.Waiting)
    }
}
