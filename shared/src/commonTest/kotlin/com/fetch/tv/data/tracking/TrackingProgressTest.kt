package com.fetch.tv.data.tracking

import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.domain.model.Video
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TrackingProgressTest {

    private fun settings(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `synced tracking options are read as the TV writes them`() {
        val options = SyncedTrackingOptions.from(
            settings(
                """{"features":{
                    "trakt_settings":{"watch_progress_source":{"type":"string","value":"FETCH_WEBSITE"},
                                      "continue_watching_days_cap":{"type":"int","value":3}},
                    "layout_settings":{"next_up_from_furthest_episode":{"type":"boolean","value":false}}}}"""
            )
        )
        assertEquals(WatchProgressSourceOption.FETCH_WEBSITE, options.watchProgressSource)
        // The TV's bounds: 0 is all, anything else 7 to 365.
        assertEquals(7, options.continueWatchingDays)
        assertEquals(false, options.nextUpFromFurthest)
    }

    @Test
    fun `a show's episode the metadata doesn't list isn't sent as a movie`() {
        fun target(type: String, video: Video?, episodes: List<Video> = emptyList()) =
            PlaybackTarget("tt0903747", type, "Breaking Bad", null, null, null, video, episodes)
        val episode = Video(id = "tt0903747:1:2", title = "Cat's in the Bag", released = null, thumbnail = null, season = 1, episode = 2, overview = null)

        assertEquals(TrackedItem("tt0903747", TrackedItem.TYPE_SERIES, 1, 2, "Breaking Bad"), trackedItem(target("series", episode, listOf(episode))))
        assertNull(trackedItem(target("series", null, listOf(episode))))
        assertNull(trackedItem(target("anime", null, listOf(episode))))
        assertEquals(TrackedItem("tt0903747", TrackedItem.TYPE_MOVIE, title = "Breaking Bad"), trackedItem(target("movie", null)))
        // No episodes and no type the TV knows: a film, as before.
        assertEquals(TrackedItem.TYPE_MOVIE, trackedItem(target("other", null))?.type)
        assertNull(trackedItem(PlaybackTarget("kitsu:1", "movie", "x", null, null, null, null)))
    }

    @Test
    fun `missing or unknown options keep the TV defaults`() {
        assertEquals(SyncedTrackingOptions(), SyncedTrackingOptions.from(settings("{}")))
        val unknown = SyncedTrackingOptions.from(
            settings("""{"features":{"trakt_settings":{"watch_progress_source":{"type":"string","value":"SOMETHING_NEW"}}}}""")
        )
        assertEquals(WatchProgressSourceOption.TRAKT, unknown.watchProgressSource)
        assertEquals(60, unknown.continueWatchingDays)
        assertEquals(true, unknown.nextUpFromFurthest)
    }

    private fun entry(id: String, source: String?) =
        ProgressEntry(contentId = id, contentType = "movie", name = id, videoId = id, positionMs = 0, durationMs = 0, lastWatched = 1, source = source)

    @Test
    fun `only the chosen source counts while it is connected`() {
        val all = listOf(entry("tt1", "trakt"), entry("tt2", "fetch_website"))
        val both = setOf(WatchProgressSourceOption.TRAKT, WatchProgressSourceOption.FETCH_WEBSITE)
        assertEquals(listOf("tt1"), playbackForSource(all, WatchProgressSourceOption.TRAKT, both).map { it.contentId })
        // Trakt chosen but only the website connected: the website is the source in use.
        val website = setOf(WatchProgressSourceOption.FETCH_WEBSITE)
        val source = effectiveProgressSource(WatchProgressSourceOption.TRAKT, website)
        assertEquals(WatchProgressSourceOption.FETCH_WEBSITE, source)
        assertEquals(listOf("tt2"), playbackForSource(all, source, website).map { it.contentId })
        // Nothing connected: the stored choice, and everything counts.
        assertEquals(WatchProgressSourceOption.TRAKT, effectiveProgressSource(WatchProgressSourceOption.TRAKT, emptySet()))
        assertEquals(2, playbackForSource(all, WatchProgressSourceOption.TRAKT, emptySet()).size)
    }

    @Test
    fun `a Trakt resume point keys an episode by its show`() {
        val playback = RemotePlayback(
            TrackedItem("tt9", TrackedItem.TYPE_SERIES, season = 2, episode = 5),
            progressPercent = 40f, pausedAtEpochMs = 123L, showTitle = "The Show", episodeTitle = "Five"
        )
        val entry = playback.toProgressEntry("trakt")!!
        assertEquals("tt9:2:5", entry.videoId)
        assertEquals("series", entry.contentType)
        assertEquals("The Show", entry.name)
        assertEquals("trakt", entry.source)
        assertNull(RemotePlayback(TrackedItem("tmdb:1", TrackedItem.TYPE_MOVIE), 1f, 1L, null, null).toProgressEntry("trakt"))
    }
}
