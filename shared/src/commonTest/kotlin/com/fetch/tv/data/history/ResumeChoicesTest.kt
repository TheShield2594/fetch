package com.fetch.tv.data.history

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ResumeChoicesTest {
    private val hour = 3_600_000L

    private fun entry(positionMs: Long, durationMs: Long, source: String?, percent: Float? = null) = ProgressEntry(
        contentId = "tt1", contentType = "movie", name = "Movie", videoId = "tt1",
        positionMs = positionMs, durationMs = durationMs, lastWatched = 100, remotePercent = percent, source = source
    )

    private fun here(positionMs: Long) = DevicePositions().with(DevicePosition("tt1", "tt1", positionMs, 2 * hour, 50))

    @Test
    fun `a newer position from elsewhere far from this device's own offers both`() {
        val file = ProgressFile(entries = listOf(entry(hour, 2 * hour, "fetch_website")))
        assertEquals(ResumeChoice(600_000, hour, "fetch_website"), ResumeChoices.choice(file, here(600_000), "tt1"))
    }

    @Test
    fun `a percentage is placed with this device's length`() {
        val file = ProgressFile(entries = listOf(entry(0, 0, "trakt", percent = 50f)))
        assertEquals(ResumeChoice(600_000, hour, "trakt"), ResumeChoices.choice(file, here(600_000), "tt1"))
    }

    @Test
    fun `nothing is asked within two minutes or when the position is this device's or it has none`() {
        val remote = ProgressFile(entries = listOf(entry(hour, 2 * hour, "plex")))
        assertNull(ResumeChoices.choice(remote, here(hour - 120_000), "tt1"))
        assertNull(ResumeChoices.choice(remote, DevicePositions(), "tt1"))
        val local = ProgressFile(entries = listOf(entry(hour, 2 * hour, null)))
        assertNull(ResumeChoices.choice(local, here(600_000), "tt1"))
    }

    @Test
    fun `a finished side is never offered`() {
        val done = ProgressFile(entries = listOf(entry(2 * hour - 1_000, 2 * hour, "plex")))
        assertNull(ResumeChoices.choice(done, here(600_000), "tt1"))
        // Finishing it here forgets the position kept before.
        assertNull(here(600_000).with(DevicePosition("tt1", "tt1", 2 * hour - 1_000, 2 * hour, 60))["tt1"])
    }

    @Test
    fun `removing the title or marking the video forgets it - and only the newest are kept`() {
        assertNull(here(600_000).withoutTitle("tt1")["tt1"])
        assertNull(here(600_000).without(listOf("tt1"))["tt1"])
        val many = (0..DevicePositions.MAX_KEPT).fold(DevicePositions()) { kept, i -> kept.with(DevicePosition("s", "s:$i", 60_000, hour, i.toLong())) }
        assertEquals(DevicePositions.MAX_KEPT, many.positions.size)
        assertNull(many["s:0"])
    }
}
