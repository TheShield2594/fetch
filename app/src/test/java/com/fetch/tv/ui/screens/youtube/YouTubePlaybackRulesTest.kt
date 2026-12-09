package com.fetch.tv.ui.screens.youtube

import com.fetch.tv.data.youtube.YouTubePage
import com.fetch.tv.data.youtube.YouTubeShelf
import com.fetch.tv.data.youtube.YouTubeSkipSegment
import com.fetch.tv.data.youtube.YouTubeVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubePlaybackRulesTest {

    private fun video(id: String) = YouTubeVideo(videoId = id, title = id, thumbnailUrl = "")

    private val sponsor = YouTubeSkipSegment(startMs = 10_000, endMs = 40_000, category = "sponsor")

    @Test
    fun `the end card asks once autoplay has started enough videos in a row`() {
        assertEquals(false, shouldAskStillWatching(streak = 2, after = 3))
        assertEquals(true, shouldAskStillWatching(streak = 3, after = 3))
        assertEquals(false, shouldAskStillWatching(streak = 10, after = null))
    }

    @Test
    fun `a kids autoplay cap turns the still-watching end card on at the lower of cap and setting`() {
        assertNull(youTubeStillWatchingAfter(settingEnabled = false, threshold = 3, kidsAutoplayCap = null))
        assertEquals(3, youTubeStillWatchingAfter(settingEnabled = true, threshold = 3, kidsAutoplayCap = null))
        assertEquals(2, youTubeStillWatchingAfter(settingEnabled = false, threshold = 3, kidsAutoplayCap = 2))
        assertEquals(2, youTubeStillWatchingAfter(settingEnabled = true, threshold = 3, kidsAutoplayCap = 2))
        assertEquals(3, youTubeStillWatchingAfter(settingEnabled = true, threshold = 3, kidsAutoplayCap = 5))
        // A setting that couldn't be read leaves the cap in charge.
        assertEquals(2, youTubeStillWatchingAfter(settingEnabled = false, threshold = Int.MAX_VALUE, kidsAutoplayCap = 2))
        assertEquals(1, youTubeStillWatchingAfter(settingEnabled = true, threshold = 0, kidsAutoplayCap = null))
    }

    @Test
    fun `a segment is skipped once, and not in its last half second`() {
        assertEquals(sponsor, segmentToSkip(listOf(sponsor), 10_000, emptySet()))
        assertEquals(sponsor, segmentToSkip(listOf(sponsor), 25_000, emptySet()))
        assertNull(segmentToSkip(listOf(sponsor), 25_000, setOf(sponsor)))
        assertNull(segmentToSkip(listOf(sponsor), 39_700, emptySet()))
        assertNull(segmentToSkip(listOf(sponsor), 9_999, emptySet()))
    }

    @Test
    fun `Play next goes to the front of the queue, Add to queue to the end, and neither queues a video twice`() {
        val queue = listOf(video("a"), video("b"))

        assertEquals(listOf("c", "a", "b"), youTubeQueueWith(queue, video("c"), playNext = true).map { it.videoId })
        assertEquals(listOf("a", "b", "c"), youTubeQueueWith(queue, video("c"), playNext = false).map { it.videoId })
        assertEquals(listOf("b", "a"), youTubeQueueWith(queue, video("b"), playNext = true).map { it.videoId })
        assertEquals(listOf("b", "a"), youTubeQueueWith(queue, video("a"), playNext = false).map { it.videoId })
    }

    @Test
    fun `a queued video plays before YouTube's own pick`() {
        val playback = YouTubePlaybackState(video("now"), suggestedNext = video("suggested"))

        assertEquals("suggested", playback.upNext?.videoId)
        assertEquals("queued", playback.copy(queuedNext = video("queued")).upNext?.videoId)
    }

    @Test
    fun `holding a seek button speeds it up`() {
        assertEquals(10_000L, seekStepMs(0))
        assertEquals(30_000L, seekStepMs(8))
        assertEquals(60_000L, seekStepMs(20))
    }

    @Test
    fun `a next page continues the untitled row and adds titled rows`() {
        val shelves = listOf(YouTubeShelf(null, listOf(video("a"), video("b"))))
        val page = YouTubePage(
            shelves = listOf(
                YouTubeShelf(null, listOf(video("b"), video("c"))),
                YouTubeShelf("New row", listOf(video("d")))
            ),
            continuation = "next"
        )

        val result = appendPage(shelves, page)

        assertEquals(listOf("a", "b", "c"), result[0].videos.map { it.videoId })
        assertEquals("New row", result[1].title)
    }

    @Test
    fun `untitled videos extend a feed whose only row has a title`() {
        val shelves = listOf(YouTubeShelf("Results", listOf(video("a"))))
        val result = appendPage(shelves, YouTubePage(listOf(YouTubeShelf(null, listOf(video("b")))), null))

        assertEquals(1, result.size)
        assertEquals(listOf("a", "b"), result[0].videos.map { it.videoId })
    }
}
