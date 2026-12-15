package com.fetch.tv.core.player

import com.fetch.tv.domain.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceHostFailuresTest {

    @Test
    fun `an ordinary host is passed over after two distinct failures`() {
        val failures = SourceHostFailures()
        val next = stream("https://cdn.example.com/c.mkv", "Debrid")
        failures.record("https://cdn.example.com/a.mkv", "a", "Debrid")
        assertFalse(failures.isHostExhausted(next))
        // The same stream failing again isn't a second stream.
        failures.record("https://cdn.example.com/a.mkv", "a", "Debrid")
        assertFalse(failures.isHostExhausted(next))
        failures.record("https://cdn.example.com/b.mkv", "b", "Debrid")
        assertTrue(failures.isHostExhausted(next))
        assertFalse(failures.isHostExhausted(stream("https://other.example.com/c.mkv", "Debrid")))
    }

    @Test
    fun `a per-file resolver gets four failures`() {
        val failures = SourceHostFailures()
        val next = stream("https://torrentio.strem.fun/resolve/realdebrid/key/hash/null/5/e.mkv", "Torrentio")
        repeat(3) { failures.record("https://torrentio.strem.fun/resolve/realdebrid/key/h$it/null/0/f.mkv", "s$it", "Torrentio") }
        assertFalse(failures.isHostExhausted(next))
        failures.record("https://torrentio.strem.fun/resolve/realdebrid/key/h4/null/0/f.mkv", "s4", "Torrentio")
        assertTrue(failures.isHostExhausted(next))
    }

    @Test
    fun `resolvers are recognised by host or addon name`() {
        assertTrue(SourceHostFailures.isPerFileResolver("comet.elfhosted.com", null))
        assertTrue(SourceHostFailures.isPerFileResolver("my-instance.example", "AIOStreams"))
        assertTrue(SourceHostFailures.isPerFileResolver(null, "MediaFusion | ElfHosted"))
        assertFalse(SourceHostFailures.isPerFileResolver("download.real-debrid.com", "My addon"))
    }

    @Test
    fun `hosts are normalised`() {
        assertEquals("example.com", SourceHostFailures.hostOf("https://WWW.Example.com/a.mkv"))
        assertEquals("10.0.0.2", SourceHostFailures.hostOf("http://10.0.0.2:8096/videos/1"))
        assertNull(SourceHostFailures.hostOf("magnet:?xt=urn:btih:abc"))
        assertNull(SourceHostFailures.hostOf(""))
        assertNull(SourceHostFailures.hostOf("not a url"))
    }

    @Test
    fun `clear starts every host afresh`() {
        val failures = SourceHostFailures()
        failures.record("https://cdn.example.com/a.mkv", "a", null)
        failures.record("https://cdn.example.com/b.mkv", "b", null)
        failures.clear()
        assertFalse(failures.isHostExhausted(stream("https://cdn.example.com/c.mkv", "x")))
        assertEquals(0, failures.failedCount("https://cdn.example.com/c.mkv"))
    }

    private fun stream(url: String, addonName: String) = Stream(
        name = null, title = null, description = null, url = url, ytId = null, infoHash = null,
        fileIdx = null, externalUrl = null, behaviorHints = null, addonName = addonName, addonLogo = null
    )
}
