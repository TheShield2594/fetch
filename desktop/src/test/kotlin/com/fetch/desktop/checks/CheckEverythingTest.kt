package com.fetch.desktop.checks

import com.fetch.desktop.SettingsPage
import com.fetch.desktop.tracking.FakeHttp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.cert.CertificateNotYetValidException
import javax.net.ssl.SSLHandshakeException

/** Settings › Check everything (#1708). */
class CheckEverythingTest {
    private open class Probes : CheckProbes {
        override suspend fun sources() = listOf(ProbeAnswer("Cinemeta", true))
        override suspend fun sync() = SyncProbe.IN_SYNC
        override suspend fun servers() = emptyList<ProbeAnswer>()
        override suspend fun trackers() = emptyList<Pair<String, TrackerProbe>>()
        override suspend fun freeBytes(): Long? = 40_000_000_000
        override suspend fun clock(): ClockProbe = ClockProbe.Read(0)
    }

    @Test
    fun `everything fine is green, and what this profile doesn't have has no row`() = runBlocking(Dispatchers.Default) {
        val state = CheckEverythingState(this, Probes())
        state.checkAll()
        coroutineContext.job.children.toList().forEach { it.join() }
        assertTrue(!state.checking)
        listOf(CheckKind.SOURCES, CheckKind.SYNC, CheckKind.STORAGE, CheckKind.CLOCK).forEach { assertEquals("$it", CheckTone.GOOD, state[it]?.tone) }
        assertNull(state[CheckKind.SERVERS])
        assertNull(state[CheckKind.TRACKERS])
    }

    @Test
    fun `checking again drops the check still running`() = runBlocking {
        val first = CompletableDeferred<List<ProbeAnswer>>()
        var asked = 0
        val state = CheckEverythingState(this, object : Probes() {
            override suspend fun sources() = if (asked++ == 0) first.await() else listOf(ProbeAnswer("Second", false))
        })
        state.check(CheckKind.SOURCES)
        delay(20)
        assertEquals(CheckTone.CHECKING, state[CheckKind.SOURCES]?.tone)
        state.check(CheckKind.SOURCES)
        first.complete(listOf(ProbeAnswer("First", true)))
        coroutineContext.job.children.toList().forEach { it.join() }
        assertEquals("Second isn’t answering.", state[CheckKind.SOURCES]?.detail)
    }

    @Test
    fun `what needs attention names it and opens the page that fixes it`() {
        val sources = CheckEverythingState.sources(listOf(ProbeAnswer("Cinemeta", true), ProbeAnswer("Torrentio", false)))
        assertEquals(CheckResult(CheckTone.ATTENTION, "Torrentio isn’t answering.", SettingsPage.ADDONS), sources)
        assertEquals(SettingsPage.ADDONS, CheckEverythingState.sources(emptyList()).fix)
        assertEquals(SettingsPage.ACCOUNT, CheckEverythingState.sync(SyncProbe.SIGNED_OUT).fix)
        assertEquals(CheckTone.GOOD, CheckEverythingState.sync(SyncProbe.NOT_SET_UP).tone)
        assertEquals(SettingsPage.MEDIA_SERVERS, CheckEverythingState.servers(listOf(ProbeAnswer("Den", false)))?.fix)
        assertEquals(CheckTone.ATTENTION, CheckEverythingState.storage(100_000_000).tone)
        assertEquals(CheckTone.ATTENTION, CheckEverythingState.storage(0).tone)
        assertEquals(CheckTone.ATTENTION, CheckEverythingState.storage(null).tone)

        val both = CheckEverythingState.trackers(listOf("Trakt" to TrackerProbe.SIGNED_OUT, "MDBList" to TrackerProbe.UNREACHABLE))
        assertEquals("Trakt signed this computer out. Connect it again. Fetch couldn’t reach MDBList.", both?.detail)
        assertEquals(SettingsPage.TRACKING, both?.fix)
        assertEquals(SettingsPage.MDBLIST, CheckEverythingState.trackers(listOf("Trakt" to TrackerProbe.OK, "MDBList" to TrackerProbe.SIGNED_OUT))?.fix)
    }

    @Test
    fun `a clock that is out says how far and which way`() {
        assertEquals(
            "The computer’s clock is 3 hours fast. Sources and sign-ins can fail when it’s wrong.",
            CheckEverythingState.clock(ClockProbe.Read(3 * 3_600_000L)).detail
        )
        assertEquals(
            "The computer’s clock is 1 hour slow. Sources and sign-ins can fail when it’s wrong.",
            CheckEverythingState.clock(ClockProbe.Read(-3_600_000L)).detail
        )
    }

    @Test
    fun `the clock is read from a server's Date, and a certificate not valid yet means it is far out`() = runBlocking {
        val date = FakeHttp.always(200).client.newBuilder().apply {
            interceptors().add(0) { chain ->
                chain.proceed(chain.request()).newBuilder().header("Date", "Wed, 02 Dec 2026 12:00:00 GMT").build()
            }
        }.build()
        val noon = 1_796_212_800_000L
        assertEquals(ClockProbe.Read(0), ClockReader(date, now = { noon + 30_000 }).read())
        val hourAhead = ClockReader(date, now = { noon + 3_600_000 }).read() as ClockProbe.Read
        assertTrue("${hourAhead.skewMs}", hourAhead.skewMs in 3_590_000..3_600_000)

        fun failing(e: IOException) = ClockReader(FakeHttp { throw e }.client)
        assertEquals(ClockProbe.Unreachable, failing(IOException("offline")).read())
        assertEquals(ClockProbe.FarOut, failing(SSLHandshakeException("bad").apply { initCause(CertificateNotYetValidException()) }).read())
    }

    @Test
    fun `each thing is asked on its own`() = runBlocking {
        val answers = probeEach(listOf("a", "b", "c"), { it }) { if (it == "b") throw IOException("down") }
        assertEquals(listOf(true, false, true), answers.map { it.ok })
    }
}
