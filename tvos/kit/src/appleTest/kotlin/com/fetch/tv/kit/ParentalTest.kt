package com.fetch.tv.kit

import com.fetch.tv.core.parental.ApprovedTitle
import com.fetch.tv.core.parental.CertificationLevel
import com.fetch.tv.core.parental.ContentRestriction
import com.fetch.tv.core.parental.KidsRules
import com.fetch.tv.core.parental.KidsScreenTimeStatus
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.tmdb.TmdbCertifications
import com.fetch.tv.data.website.device.DeviceProfile
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ParentalTest {

    private val pg = ProfileLimits(ContentRestriction(CertificationLevel.PARENTAL_GUIDANCE, allowUnrated = false), null)

    /** A TMDB that rates tt1 PG and tt2 R, counting what it is asked. */
    private class FakeTmdb {
        var calls = 0
        val transport = com.fetch.tv.data.remote.http.HttpTransport { request ->
            calls++
            val url = request.url
            when {
                "find/tt1" in url -> HttpResponse(200, """{"movie_results":[{"id":1}],"tv_results":[]}""")
                "find/tt2" in url -> HttpResponse(200, """{"movie_results":[{"id":2}],"tv_results":[]}""")
                "find/" in url -> HttpResponse(200, """{"movie_results":[],"tv_results":[]}""")
                "movie/1/" in url -> HttpResponse(200, """{"results":[{"iso_3166_1":"US","release_dates":[{"certification":"PG"}]}]}""")
                "movie/2/" in url -> HttpResponse(200, """{"results":[{"iso_3166_1":"US","release_dates":[{"certification":"R"}]}]}""")
                else -> HttpResponse(404, "")
            }
        }
    }

    private fun gate(scope: TestScope, tmdb: FakeTmdb, files: MemoryFiles = MemoryFiles(), key: String? = "key", now: () -> Long = { 1_000L }) =
        ParentalGate(scope, files, TmdbCertifications(tmdb.transport, { key }), now = now)

    @Test
    fun `titles over the limit are hidden by TMDB's rating - and unrated ones by the profile's choice`() = runTest {
        val tmdb = FakeTmdb()
        val gate = gate(this, tmdb)
        val items = listOf(TitleRef("tt1", "movie"), TitleRef("tt2", "movie"), TitleRef("tt3", "movie"), TitleRef("kitsu:1", "series"))
        assertEquals(listOf("tt1"), gate.filter(items, pg) { it }.map { it.id })
        val lenient = ProfileLimits(ContentRestriction(CertificationLevel.PARENTAL_GUIDANCE, allowUnrated = true), null)
        assertEquals(listOf("tt1", "tt3", "kitsu:1"), gate.filter(items, lenient) { it }.map { it.id })
    }

    @Test
    fun `a title from a cast page is rated by its TMDB id`() = runTest {
        val gate = gate(this, FakeTmdb())
        val items = listOf(TitleRef("tmdb:1", "movie"), TitleRef("tmdb:2", "movie"))
        assertEquals(listOf("tmdb:1"), gate.filter(items, pg) { it }.map { it.id })
    }

    @Test
    fun `an addon's own rating is used without asking TMDB`() = runTest {
        val tmdb = FakeTmdb()
        val gate = gate(this, tmdb)
        val items = listOf(TitleRef("tt9", "movie", rating = "G"), TitleRef("tt8", "movie", rating = "R"))
        assertEquals(listOf("tt9"), gate.filter(items, pg) { it }.map { it.id })
        assertEquals(0, tmdb.calls)
    }

    @Test
    fun `an addon's rating counts whatever country the addon lists`() = runTest {
        val tmdb = FakeTmdb()
        val gate = gate(this, tmdb)
        val preview = com.fetch.tv.domain.model.MetaPreview(
            id = "tt9", type = com.fetch.tv.domain.model.ContentType.MOVIE, name = "Nine", poster = null,
            posterShape = com.fetch.tv.domain.model.PosterShape.POSTER, background = null, logo = null,
            description = null, releaseInfo = null, imdbRating = null, genres = emptyList(),
            ageRating = "R", country = "United States"
        )
        assertEquals(false, gate.decide(preview.toRef(), pg))
        assertEquals(0, tmdb.calls)
    }

    @Test
    fun `a rating kept past its time is looked up again - and isn't trusted meanwhile`() = runTest {
        var clock = 1_000L
        val tmdb = FakeTmdb()
        val files = MemoryFiles()
        val cached = """{"titles":{"movie:tt1":{"rating":"G","country":"US","savedAt":1000}}}"""
        files.write(ParentalGate.CACHE_FILE, cached)
        val gate = gate(this, tmdb, files, now = { clock })
        assertEquals(true, gate.decide(TitleRef("tt1", "movie"), pg))
        clock += ParentalGate.CACHE_TTL_MS
        assertNull(gate.decide(TitleRef("tt1", "movie"), pg))
        testScheduler.advanceUntilIdle()
        // TMDB now rates it PG, which the limit still allows; the fresh rating is what counts.
        assertEquals(true, gate.decide(TitleRef("tt1", "movie"), pg))
        assertTrue(tmdb.calls > 0)
    }

    @Test
    fun `ratings are kept on disk - so the next launch asks TMDB nothing`() = runTest {
        val tmdb = FakeTmdb()
        val files = MemoryFiles()
        gate(this, tmdb, files).filter(listOf(TitleRef("tt2", "movie")), pg) { it }
        testScheduler.advanceUntilIdle()
        assertTrue(files.read(ParentalGate.CACHE_FILE)!!.contains("movie:tt2"))
        val calls = tmdb.calls
        val again = gate(this, tmdb, files)
        assertEquals(false, again.decide(TitleRef("tt2", "movie"), pg))
        assertEquals(calls, tmdb.calls)
    }

    @Test
    fun `without a TMDB key every title counts as unrated`() = runTest {
        val tmdb = FakeTmdb()
        val gate = gate(this, tmdb, key = null)
        val lenient = ProfileLimits(ContentRestriction(CertificationLevel.ALL_AGES, allowUnrated = true), null)
        assertEquals(1, gate.filter(listOf(TitleRef("tt2", "movie")), lenient) { it }.size)
        assertEquals(0, gate.filter(listOf(TitleRef("tt2", "movie")), pg) { it }.size)
        assertEquals(0, tmdb.calls)
    }

    @Test
    fun `approved titles always show - and only they do in approved-only mode`() = runTest {
        val gate = gate(this, FakeTmdb())
        val rules = KidsRules(approvedTitles = listOf(ApprovedTitle(ids = listOf("tt2"))))
        val kids = ProfileLimits(pg.restriction, rules)
        assertEquals(true, gate.decide(TitleRef("tt2:1:3", "series"), kids))
        val only = ProfileLimits(ContentRestriction.Unrestricted, rules.copy(approvedTitlesOnly = true))
        assertEquals(false, gate.decide(TitleRef("tt1", "movie"), only))
        assertEquals(true, gate.decide(TitleRef("tt2", "movie"), only))
        // A cast page's credit, known to be tt2.
        assertEquals(true, gate.decide(TitleRef("tmdb:5", "movie", aliases = listOf("tt2")), only))
        assertEquals(false, gate.decide(TitleRef("tmdb:5", "movie"), only))
    }

    @Test
    fun `continue watching leaves out a title until its rating is known`() {
        val scope = TestScope()
        val gate = gate(scope, FakeTmdb())
        val row = listOf(progress("tt1"), progress("tt2"))
        assertEquals(emptyList<String>(), gate.filterNow(row, pg).map { it.contentId })
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("tt1"), gate.filterNow(row, pg).map { it.contentId })
    }

    @Test
    fun `rules apply to kids profiles only - with the defaults until the website sets some`() {
        val kids = ProfileLimits.of(DeviceProfile(slot = 2, name = "Kid", isKidsProfile = true, maxRating = "ALL_AGES"))
        assertEquals(KidsRules.Default, kids.rules)
        assertTrue(kids.filters)
        val adult = ProfileLimits.of(DeviceProfile(slot = 1, name = "Me"))
        assertNull(adult.rules)
        assertEquals(false, adult.filters)
    }

    @Test
    fun `screen time counts what played - not pauses or seeks`() {
        var clock = 0L
        val files = MemoryFiles()
        val keeper = ScreenTimeKeeper(files) { clock }
        keeper.report(2, 0, "2026-12-17")
        clock += 10_000; keeper.report(2, 10_000, "2026-12-17")
        // Paused: time passes, the position doesn't.
        clock += 10_000; keeper.report(2, 10_000, "2026-12-17")
        // A seek far ahead counts only the time that passed.
        clock += 10_000; keeper.report(2, 600_000, "2026-12-17")
        assertEquals(20_000, keeper.day(2, "2026-12-17").watchedMs)
        val rules = KidsRules(dailyMinutes = 1)
        assertIs<KidsScreenTimeStatus.Allowed>(keeper.status(2, rules, "2026-12-17", 600))
        clock += 10_000; keeper.report(2, 610_000, "2026-12-17")
        clock += 10_000; keeper.report(2, 620_000, "2026-12-17")
        clock += 10_000; keeper.report(2, 630_000, "2026-12-17")
        clock += 10_000; keeper.report(2, 640_000, "2026-12-17")
        assertEquals(KidsScreenTimeStatus.DailyLimitReached, keeper.status(2, rules, "2026-12-17", 600))
        // A new day starts afresh.
        assertIs<KidsScreenTimeStatus.Allowed>(keeper.status(2, rules, "2026-12-18", 600))
        assertEquals(KidsScreenTimeStatus.Bedtime, keeper.status(2, KidsRules(bedtimeStartMinute = 20 * 60, bedtimeEndMinute = 7 * 60), "2026-12-18", 21 * 60))
    }

    @Test
    fun `a parent adds time to today and past bedtime - or lifts the limits until midnight`() {
        var clock = 1_000_000L
        val files = MemoryFiles()
        val keeper = ScreenTimeKeeper(files) { clock }
        val today = "2026-12-17"
        keeper.report(2, 0, today)
        repeat(7) { clock += 10_000; keeper.report(2, (it + 1) * 10_000L, today) }
        val daily = KidsRules(dailyMinutes = 1)
        assertEquals(KidsScreenTimeStatus.DailyLimitReached, keeper.status(2, daily, today, 600))
        keeper.grant(2, 15, today, daily.dailyMinutes)
        // 70 s watched of a 1-minute allowance: the minute over is covered, then 15 more.
        assertEquals(16, keeper.day(2, today).extraMinutes)
        val remaining = keeper.status(2, daily, today, 600)
        assertIs<KidsScreenTimeStatus.Allowed>(remaining)
        assertTrue(remaining.remainingMs!! >= 15 * 60_000L)

        val bedtime = KidsRules(bedtimeStartMinute = 20 * 60, bedtimeEndMinute = 7 * 60)
        assertIs<KidsScreenTimeStatus.Allowed>(keeper.status(2, bedtime, today, 21 * 60))
        clock += 15 * 60_000L
        assertEquals(KidsScreenTimeStatus.Bedtime, keeper.status(2, bedtime, today, 21 * 60))

        keeper.unlockForDay(2, today)
        assertIs<KidsScreenTimeStatus.Allowed>(keeper.status(2, bedtime, today, 21 * 60))
        // Only for that day.
        assertEquals(KidsScreenTimeStatus.Bedtime, keeper.status(2, bedtime, "2026-12-18", 21 * 60))
    }

    private fun progress(id: String) = ProgressSummary(
        contentId = id, contentType = "movie", name = id, poster = null, background = null, videoId = id,
        season = 0, episode = 0, episodeTitle = null, upNext = false, label = "", fraction = 0.5
    )
}
