package com.fetch.tv.ui.screens.livetv

import com.fetch.tv.R
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvGuideSearch
import com.fetch.tv.core.livetv.LiveTvProgram
import com.fetch.tv.core.livetv.LiveTvSourceException
import com.fetch.tv.data.mediaserver.ServerException
import com.fetch.tv.data.mediaserver.ServerFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.UnknownHostException

/** Searching the guide, moving it by pages, and saying why a source failed (#1689, #1692). */
class LiveTvGuideSearchTest {
    private val hour = 60 * 60 * 1000L
    private val now = 1_800_000_000_000L - 1_800_000_000_000L % LiveTvGuideWindow.SLOT_MS
    private val news = LiveTvChannel("s", "1", "tv", "World News", number = "7")
    private val sport = LiveTvChannel("s", "2", "tv", "Sport One", number = "70")

    private fun program(channel: LiveTvChannel, title: String, startHours: Long, hours: Long = 1) =
        LiveTvProgram(channel.key, title, now + startHours * hour, now + (startHours + hours) * hour)

    private val programs = mapOf(
        news.key to listOf(program(news, "Morning Report", -2), program(news, "Evening Report", 0)),
        sport.key to listOf(program(sport, "Bears at Packers", 8, 3))
    )
    private val channels = listOf(news, sport)

    private fun found(query: String) = LiveTvGuideSearch.channels(channels, programs, query, now)

    @Test
    fun `a channel is found by its name, its whole number or a programme that has not ended`() {
        assertEquals(channels, found("  "))
        assertEquals(listOf(news), found("NEWS world"))
        assertEquals(listOf(news), found("7"))
        assertEquals(listOf(sport), found("packers"))
        assertEquals(emptyList<LiveTvChannel>(), found("morning report"))
        // Every word has to be there.
        assertEquals(emptyList<LiveTvChannel>(), found("evening packers"))
    }

    @Test
    fun `the window moves only when what was found is later than it shows`() {
        fun target(query: String) = LiveTvGuideSearch.windowFor(channels, programs, query, now, now)
        assertEquals(now + 8 * hour, target("packers"))
        assertNull(target("evening"))
        assertNull(target("sport one"))
        assertNull(target("nothing like it"))
        assertNull(target(""))
    }

    @Test
    fun `a page is the guide's own width, clamped to now and a day ahead`() {
        assertEquals(now + LiveTvGuideWindow.WIDTH_MS, LiveTvGuideWindow.page(back = false, now, now))
        assertNull(LiveTvGuideWindow.page(back = true, now, now))
        assertEquals(now, LiveTvGuideWindow.page(back = true, now + LiveTvGuideWindow.SLOT_MS, now))
        assertNull(LiveTvGuideWindow.page(back = false, LiveTvGuideWindow.latestStart(now), now))
    }

    @Test
    fun `a failure says what happened, never its technical message`() {
        assertEquals(LiveTvError.SIGNED_OUT, liveTvError(ServerException(ServerFailure.AUTH_REQUIRED)))
        assertEquals(LiveTvError.NOT_RESPONDING, liveTvError(ServerException(ServerFailure.UNREACHABLE)))
        assertEquals(LiveTvError.NOT_RESPONDING, liveTvError(LiveTvSourceException("Bad Gateway", 502)))
        assertEquals(LiveTvError.BUSY, liveTvError(LiveTvSourceException("", 429)))
        assertEquals(LiveTvError.GONE, liveTvError(LiveTvSourceException("Not Found", 404)))
        assertEquals(LiveTvError.REFUSED, liveTvError(LiveTvSourceException("Unauthorized", 401)))
        assertEquals(LiveTvError.REFUSED, liveTvError(LiveTvSourceException("Forbidden", 403)))
        assertEquals(LiveTvError.NO_CONNECTION, liveTvError(LiveTvSourceException("Unable to resolve host", null)))
        assertEquals(LiveTvError.NO_CONNECTION, liveTvError(UnknownHostException("iptv.example")))
        assertEquals(LiveTvError.GENERIC, liveTvError(IllegalStateException("x")))
        assertEquals(R.string.live_tv_error_generic, LiveTvError.GENERIC.headline)
    }
}
