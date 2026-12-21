package com.fetch.tv.data.history

import com.fetch.tv.data.history.NextToWatch.Kind
import com.fetch.tv.domain.model.Video
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NextToWatchTest {

    private fun ep(season: Int, episode: Int, available: Boolean? = null) =
        Video(id = "tt1:$season:$episode", title = "Ep $episode", released = null, thumbnail = null, season = season, episode = episode, overview = null, available = available)

    private val episodes = listOf(ep(0, 1), ep(1, 1), ep(1, 2), ep(1, 3), ep(2, 1))

    private fun entry(video: Video, positionMs: Long = 0, durationMs: Long = 0, upNext: Boolean = false, remotePercent: Float? = null) = ProgressEntry(
        contentId = "tt1", contentType = "series", name = "Show", videoId = video.id, season = video.season, episode = video.episode,
        positionMs = positionMs, durationMs = durationMs, lastWatched = 1, upNext = upNext, remotePercent = remotePercent
    )

    private fun pick(entry: ProgressEntry? = null, watched: Set<String> = emptySet(), default: String? = null, fromFurthest: Boolean = true) =
        NextToWatch.pick(episodes, entry, watched, default, fromFurthest)

    @Test
    fun `a show not started plays its first episode - not a special`() {
        assertEquals(NextToWatch.Pick(ep(1, 1), Kind.PLAY), pick())
    }

    @Test
    fun `a show not started plays the episode the addon names`() {
        assertEquals(NextToWatch.Pick(ep(1, 2), Kind.PLAY), pick(default = "tt1:1:2"))
    }

    @Test
    fun `episodes not out yet and specials alone`() {
        val unaired = listOf(ep(1, 1, available = false), ep(1, 2))
        assertEquals(ep(1, 2), NextToWatch.pick(unaired, null, emptySet())?.video)
        assertEquals(NextToWatch.Pick(ep(0, 1), Kind.PLAY), NextToWatch.pick(listOf(ep(0, 1)), null, emptySet()))
        assertNull(NextToWatch.pick(emptyList(), null, emptySet()))
        // Given today, an episode released after it isn't next: nothing plays it yet.
        val dated = listOf(ep(1, 1), ep(1, 2).copy(released = "2030-01-01T00:00:00.000Z"))
        val today = kotlinx.datetime.LocalDate(2026, 12, 21)
        assertEquals(NextToWatch.Pick(ep(1, 1), Kind.PLAY), NextToWatch.pick(dated, null, setOf("tt1:1:1"), today = today))
        assertEquals(dated[1], NextToWatch.pick(dated, null, setOf("tt1:1:1"))?.video)
    }

    @Test
    fun `a part-watched episode resumes`() {
        val resumed = pick(entry(ep(1, 2), positionMs = 600_000, durationMs = 2_400_000), watched = setOf("tt1:1:1"))
        assertEquals(NextToWatch.Pick(ep(1, 2), Kind.RESUME), resumed)
        // Trakt's percentage counts too.
        assertEquals(Kind.RESUME, pick(entry(ep(1, 3), remotePercent = 40f))?.kind)
    }

    @Test
    fun `after the furthest episode watched comes the next unwatched one`() {
        assertEquals(NextToWatch.Pick(ep(1, 3), Kind.NEXT), pick(watched = setOf("tt1:1:1", "tt1:1:2")))
        assertEquals(NextToWatch.Pick(ep(2, 1), Kind.NEXT), pick(watched = setOf("tt1:1:1", "tt1:1:3")))
    }

    @Test
    fun `a gap before the furthest episode is next once nothing is after it`() {
        assertEquals(NextToWatch.Pick(ep(1, 1), Kind.NEXT), pick(watched = setOf("tt1:1:2", "tt1:1:3", "tt1:2:1")))
    }

    @Test
    fun `a rewatch takes the episode after the one watched last`() {
        val watched = setOf("tt1:1:1", "tt1:1:2", "tt1:1:3")
        // From furthest: S1 E3 is the furthest, then S2 E1.
        assertEquals(ep(2, 1), pick(watched = watched)?.video)
        // Next Up named an episode already watched in a rewatch: without from furthest it stays.
        assertEquals(ep(2, 1), pick(entry(ep(2, 1), upNext = true), watched = watched, fromFurthest = false)?.video)
    }

    @Test
    fun `a Next Up removed from Continue Watching still comes next`() {
        assertEquals(NextToWatch.Pick(ep(1, 2), Kind.NEXT), pick(entry(ep(1, 2), upNext = true), watched = setOf("tt1:1:1")))
    }

    @Test
    fun `every episode watched plays from the start`() {
        assertEquals(NextToWatch.Pick(ep(1, 1), Kind.PLAY), pick(watched = episodes.map { it.id }.toSet()))
    }

    @Test
    fun `resumable points`() {
        assertTrue(NextToWatch.resumable(entry(ep(1, 1), positionMs = 1_000, durationMs = 2_400_000)))
        assertFalse(NextToWatch.resumable(entry(ep(1, 1), positionMs = 2_390_000, durationMs = 2_400_000)))
        assertFalse(NextToWatch.resumable(entry(ep(1, 1), remotePercent = 95f)))
        assertFalse(NextToWatch.resumable(entry(ep(1, 1))))
    }
}
