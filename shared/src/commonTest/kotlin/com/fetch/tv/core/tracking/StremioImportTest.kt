package com.fetch.tv.core.tracking

import com.fetch.tv.domain.model.Video
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StremioImportTest {

    // Fixtures from stremio-core's own watched_bitfield tests.
    private val firstFiveOfNine = "tt2934286:1:5:5:eJyTZwAAAEAAIA=="
    private val allTwentyFour = "tt7767422:3:8:24:eJz7//8/AAX9Av4="

    @Test
    fun decodesStremiosOwnBitfield() {
        val videos = (1..9).map { episode("tt2934286", 1, it) }

        val watched = decodeStremioWatchedVideoIds(firstFiveOfNine, videos)

        assertEquals((1..5).map { "tt2934286:1:$it" }.toSet(), watched)
    }

    @Test
    fun decodesEveryEpisodeAcrossSeasons() {
        val videos = (1..3).flatMap { season -> (1..8).map { episode("tt7767422", season, it) } }

        assertEquals(24, decodeStremioWatchedVideoIds(allTwentyFour, videos)?.size)
    }

    @Test
    fun bitsAreRealignedOnTheAnchorWhenEpisodesWereAddedBeforeIt() {
        // A special added since the field was written sorts first and shifts every index by one.
        val videos = listOf(episode("tt2934286", 0, 1)) + (1..9).map { episode("tt2934286", 1, it) }

        val watched = decodeStremioWatchedVideoIds(firstFiveOfNine, videos)

        assertEquals((1..5).map { "tt2934286:1:$it" }.toSet(), watched)
    }

    @Test
    fun episodesArePutInStremiosOrderWhateverOrderTheAddonListsThemIn() {
        val videos = (1..9).map { episode("tt2934286", 1, it) }.reversed()

        val watched = decodeStremioWatchedVideoIds(firstFiveOfNine, videos)

        assertEquals((1..5).map { "tt2934286:1:$it" }.toSet(), watched)
    }

    @Test
    fun anAnchorMissingFromTheEpisodeListCantBeDecoded() {
        assertNull(decodeStremioWatchedVideoIds(firstFiveOfNine, (6..9).map { episode("tt2934286", 1, it) }))
        assertNull(decodeStremioWatchedVideoIds("undefined:1:eJwDAAAAAAE=", emptyList()))
        assertNull(decodeStremioWatchedVideoIds("not a field", emptyList()))
    }

    @Test
    fun parsesADatastoreGetResponse() {
        val items = parseStremioLibrary(
            """
            {"result":[
              {"_id":"tt0111161","type":"movie","name":"A Film","poster":"https://p/1.jpg","removed":false,"temp":false,
               "state":{"lastWatched":"2024-05-01T20:00:00.000Z","timeOffset":0,"duration":0,"timesWatched":1,
                        "flaggedWatched":1,"video_id":"tt0111161","watched":null}},
              {"_id":"","type":"movie","name":"No id","state":{}}
            ]}
            """.trimIndent()
        )

        val film = items.single()
        assertEquals("tt0111161", film.id)
        assertEquals(1_714_593_600_000L, film.lastWatched)
        assertEquals(1, film.timesWatched)
        assertNull(film.watched)
    }

    @Test
    fun readsNumbersAndBooleansSentAsStringsAsTheAndroidTvDid() {
        val item = parseStremioLibrary(
            """
            {"result":[{"_id":"tt1","type":"movie","name":null,"removed":"true","state":
              {"timeOffset":"1200","duration":2400.9,"timesWatched":"2","video_id":null,"lastWatched":"2024-05-01T20:00:00+02:00"}}]}
            """.trimIndent()
        ).single()

        assertTrue(item.removed)
        assertEquals(1200L, item.timeOffset)
        assertEquals(2400L, item.duration)
        assertEquals(2, item.timesWatched)
        assertNull(item.videoId)
        assertEquals(1_714_586_400_000L, item.lastWatched)
    }

    @Test
    fun aBitfieldThatIsNotZlibIsUnreadable() {
        // Base64 of plain bytes, not a zlib stream.
        assertNull(parseStremioWatchedField("tt1:1:1:AAECAw=="))
        assertNull(parseStremioWatchedField("tt1:1:1:not base64!"))
    }

    @Test
    fun anErrorResponseThrows() {
        assertFailsWith<StremioApiException> { parseStremioLibrary("""{"error":{"code":1,"message":"Session does not exist"}}""") }
    }

    @Test
    fun buildsWatchedMarksAndResumePoints() = runTest {
        val items = listOf(
            item("tt1", "movie", timesWatched = 1, lastWatched = 100L),
            item("tt2", "movie", timeOffset = 600_000L, duration = 6_000_000L, lastWatched = 200L, videoId = "tt2"),
            item(
                "tt2934286", "series",
                watched = firstFiveOfNine,
                videoId = "tt2934286:1:6", timeOffset = 300_000L, duration = 2_400_000L, lastWatched = 300L
            ),
            // Removed from the library by hand: Stremio keeps it out of Continue Watching.
            item("tt3", "movie", removed = true, timeOffset = 600_000L, duration = 6_000_000L),
            item("tv1", "tv", timesWatched = 4)
        )

        val snapshot = buildStremioSnapshot(items) { (1..9).map { episode("tt2934286", 1, it) } }

        assertEquals(
            setOf("tt1", "tt2934286:1:1", "tt2934286:1:2", "tt2934286:1:3", "tt2934286:1:4", "tt2934286:1:5"),
            snapshot.watched.map { listOfNotNull(it.contentId, it.season, it.episode).joinToString(":") }.toSet()
        )
        assertEquals(100L, snapshot.watched.single { it.contentId == "tt1" }.watchedAt)
        assertEquals(setOf("tt2", "tt2934286"), snapshot.inProgress.map { it.contentId }.toSet())
        val resume = snapshot.inProgress.single { it.contentId == "tt2934286" }
        assertEquals(1, resume.season)
        assertEquals(6, resume.episode)
        assertEquals(300_000L, resume.position)
        assertTrue(resume.isInProgress())
        assertEquals(0, snapshot.unreadable)
    }

    @Test
    fun withoutAnEpisodeListOnlyTheAnchorEpisodeAndTheResumePointComeThrough() = runTest {
        val items = listOf(
            item(
                "tt2934286", "series",
                watched = firstFiveOfNine,
                videoId = "tt2934286:1:5", lastWatched = 500L
            ),
            item("kitsu:1", "series", watched = "kitsu:1:7:7:eJyTZwAAAEAAIA==")
        )

        val snapshot = buildStremioSnapshot(items) { null }

        val mark = snapshot.watched.single()
        assertEquals("tt2934286", mark.contentId)
        assertEquals(1, mark.season)
        assertEquals(5, mark.episode)
        assertEquals(500L, mark.watchedAt)
        assertEquals(2, snapshot.unreadable)
    }

    @Test
    fun aFilmWatchedBeforeAndBeingPlayedAgainKeepsItsResumePoint() = runTest {
        val snapshot = buildStremioSnapshot(
            listOf(item("tt5", "movie", timesWatched = 1, lastWatched = 900L, timeOffset = 3_000_000L, duration = 6_000_000L))
        ) { null }

        // When it was first finished is unknown; lastWatched is the current playback.
        assertEquals(0L, snapshot.watched.single().watchedAt)
        val plan = planTrackingImport(snapshot, TrackingImportSnapshot())
        assertEquals(1, plan.watched.size)
        assertEquals(listOf("tt5"), plan.progress.map { it.contentId })
    }

    @Test
    fun watchedEpisodesWithoutNumbersAreCountedAsUnreadable() = runTest {
        // The episode list has the anchor but no season or episode numbers to file the marks under.
        val unnumbered = (1..9).map { episode("tt2934286", 1, it).copy(id = "x$it", season = null, episode = null) }
        val field = "x5:5:eJyTZwAAAEAAIA=="

        val snapshot = buildStremioSnapshot(listOf(item("tt2934286", "series", watched = field))) { unnumbered }

        assertTrue(snapshot.watched.isEmpty())
        assertEquals(1, snapshot.unreadable)
    }

    private fun episode(seriesId: String, season: Int, episode: Int) = Video(
        id = "$seriesId:$season:$episode",
        title = "S$season E$episode",
        released = null,
        thumbnail = null,
        season = season,
        episode = episode,
        overview = null
    )

    private fun item(
        id: String,
        type: String,
        removed: Boolean = false,
        temp: Boolean = false,
        lastWatched: Long = 0L,
        timeOffset: Long = 0L,
        duration: Long = 0L,
        timesWatched: Int = 0,
        videoId: String? = null,
        watched: String? = null
    ) = StremioLibraryItem(
        id = id,
        type = type,
        name = id,
        poster = null,
        removed = removed,
        temp = temp,
        lastWatched = lastWatched,
        timeOffset = timeOffset,
        duration = duration,
        timesWatched = timesWatched,
        flaggedWatched = 0,
        videoId = videoId,
        watched = watched
    )
}
