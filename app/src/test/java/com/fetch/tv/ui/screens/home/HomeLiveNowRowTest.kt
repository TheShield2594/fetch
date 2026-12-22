package com.fetch.tv.ui.screens.home

import com.fetch.tv.core.livetv.LiveSports
import com.fetch.tv.core.livetv.LiveSportsProgram
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvChannelListing
import com.fetch.tv.core.livetv.LiveTvProgram
import com.fetch.tv.core.livetv.LiveTvRepository
import com.fetch.tv.core.livetv.LiveTvSource
import com.fetch.tv.core.livetv.SportsLeague
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.CatalogExtra
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.HomeBuiltInRow
import com.fetch.tv.domain.model.withBuiltInHomeRows
import com.fetch.tv.ui.util.asStable
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home's Live Now row: where it looks for games, and when it shows. */
class HomeLiveNowRowTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L

    private fun addonSource(id: String, genres: List<String> = emptyList(), genreRequired: Boolean = false): LiveTvSource.AddonCatalog {
        val extras = if (genres.isEmpty()) emptyList() else listOf(CatalogExtra("genre", isRequired = genreRequired, options = genres))
        val catalog = CatalogDescriptor(type = ContentType.fromString("tv"), rawType = "tv", id = "channels", name = "Channels", extra = extras)
        val addon = Addon(
            id = id, name = id, version = "1.0.0", description = null, logo = null, baseUrl = "https://$id.example",
            catalogs = listOf(catalog), types = emptyList(), resources = emptyList()
        )
        return LiveTvSource.AddonCatalog(addon, catalog)
    }

    private fun channel(source: LiveTvSource, name: String) =
        LiveTvChannel(sourceKey = source.key, videoId = "${source.key}:$name", type = "tv", name = name)

    private fun onNow(channel: LiveTvChannel, title: String, categories: List<String> = emptyList()) =
        LiveTvProgram(channel.key, title, now - hour, now + hour, categories = categories)

    @Test
    fun `a game opened from Home zaps through its source's channels with their guide`() = runTest {
        val source = addonSource("iptv")
        val espn = channel(source, "ESPN")
        val bbc = channel(source, "BBC One")
        val later = LiveTvProgram(espn.key, "SportsCenter", now + hour, now + 2 * hour)
        val repository = mockk<LiveTvRepository> {
            coEvery { guideKind(source) } returns LiveTvRepository.GuideKind.WHOLE
            coEvery { channelListing(source, null) } returns LiveTvChannelListing(listOf(espn, bbc))
            coEvery { programs(source, any(), any(), any(), any()) } returns listOf(
                onNow(espn, "NFL: Bears at Packers"), later, onNow(bbc, "EastEnders")
            )
        }

        val look = liveNowLook(repository, listOf(source), now)
        val game = LiveSportsProgram(espn, onNow(espn, "NFL: Bears at Packers"), SportsLeague.NFL)
        val (channels, programs) = liveNowZapLineup(game, listOf(game), look.lineups[source.key])

        // Every channel of the source, not only the row's, and what comes next.
        assertEquals(listOf(espn, bbc), channels)
        assertTrue(later in programs[espn.key].orEmpty())
        assertEquals(listOf("EastEnders"), programs[bbc.key].orEmpty().map { it.title })
    }

    @Test
    fun `without its source's channels a game zaps through the row`() {
        val source = addonSource("iptv")
        val espn = channel(source, "ESPN")
        val fox = channel(source, "FOX")
        val one = LiveSportsProgram(espn, onNow(espn, "NFL: Bears at Packers"), SportsLeague.NFL)
        val two = LiveSportsProgram(fox, onNow(fox, "NFL: Jets at Bills"), SportsLeague.NFL)
        val (channels, programs) = liveNowZapLineup(one, listOf(one, two), kept = null)
        assertEquals(listOf(espn, fox), channels)
        assertEquals(listOf(one.program), programs[espn.key])
    }

    @Test
    fun `a whole guide is read for every channel, without a request per channel`() = runTest {
        val source = addonSource("iptv")
        val espn = channel(source, "ESPN")
        val bbc = channel(source, "BBC One")
        val repository = mockk<LiveTvRepository> {
            coEvery { guideKind(source) } returns LiveTvRepository.GuideKind.WHOLE
            coEvery { channelListing(source, null) } returns LiveTvChannelListing(listOf(espn, bbc))
            coEvery { programs(source, any(), any(), any(), any()) } returns listOf(
                onNow(espn, "NFL: Bears at Packers"),
                onNow(bbc, "EastEnders")
            )
        }

        val candidates = liveNowCandidates(repository, listOf(source), now)

        assertEquals(listOf("NFL: Bears at Packers", "EastEnders"), candidates.map { it.program.title })
        coVerify { repository.programs(source, listOf(espn, bbc), now, now + LIVE_NOW_GUIDE_WINDOW_MS, false) }
    }

    @Test
    fun `a guide per channel is only asked for sports channels, capped`() = runTest {
        val source = addonSource("iptv", genres = listOf("News", "Sports"))
        val inGenre = channel(source, "Channel 7")
        val named = (1..60).map { channel(source, "Sky Sports $it") }
        val other = channel(source, "BBC One")
        val repository = mockk<LiveTvRepository> {
            coEvery { guideKind(source) } returns LiveTvRepository.GuideKind.PER_CHANNEL
            coEvery { channelListing(source, "Sports") } returns LiveTvChannelListing(listOf(inGenre))
            coEvery { channelListing(source, null) } returns LiveTvChannelListing(listOf(other) + named)
            coEvery { programs(source, any(), any(), any(), any()) } returns listOf(onNow(inGenre, "Duke @ UNC"))
        }

        val candidates = liveNowCandidates(repository, listOf(source), now)

        val asked = listOf(inGenre) + named.take(LIVE_NOW_MAX_PER_CHANNEL_LOOKUPS - 1)
        coVerify { repository.programs(source, asked, now, now + LIVE_NOW_GUIDE_WINDOW_MS, true) }
        coVerify(exactly = 0) { repository.channelListing(source, "News") }
        // The channel came from the sports genre, which lets a bare fixture count.
        assertTrue(candidates.single().inSportsGenre)
    }

    @Test
    fun `a catalog that needs a genre is only read in its sports genres`() = runTest {
        val source = addonSource("iptv", genres = listOf("UK", "Sport"), genreRequired = true)
        val sky = channel(source, "Sky Sports 1")
        val repository = mockk<LiveTvRepository> {
            coEvery { guideKind(source) } returns LiveTvRepository.GuideKind.WHOLE
            coEvery { channelListing(source, "Sport") } returns LiveTvChannelListing(listOf(sky))
            coEvery { programs(source, any(), any(), any(), any()) } returns emptyList()
        }

        liveNowCandidates(repository, listOf(source), now)

        coVerify(exactly = 0) { repository.channelListing(source, null) }
        coVerify { repository.programs(source, listOf(sky), any(), any(), false) }
    }

    @Test
    fun `a source with no guide, a failing one and a slow one are left out`() = runTest {
        val none = addonSource("noguide")
        val failing = addonSource("failing")
        val slow = addonSource("slow")
        val good = LiveTvSource.MediaServer("jf", "Jellyfin")
        val goodChannel = channel(good, "ESPN")
        val repository = mockk<LiveTvRepository> {
            coEvery { guideKind(none) } returns LiveTvRepository.GuideKind.NONE
            coEvery { guideKind(failing) } returns LiveTvRepository.GuideKind.WHOLE
            coEvery { channelListing(failing, null) } throws IllegalStateException("offline")
            coEvery { guideKind(slow) } returns LiveTvRepository.GuideKind.WHOLE
            coEvery { channelListing(slow, null) } coAnswers {
                delay(10 * LIVE_NOW_SOURCE_TIMEOUT_MS)
                LiveTvChannelListing(emptyList())
            }
            coEvery { guideKind(good) } returns LiveTvRepository.GuideKind.WHOLE
            coEvery { channelListing(good, null) } returns LiveTvChannelListing(listOf(goodChannel))
            coEvery { programs(good, any(), any(), any(), any()) } returns listOf(onNow(goodChannel, "NBA: Lakers vs. Celtics"))
        }

        val candidates = liveNowCandidates(repository, listOf(none, failing, slow, good), now)

        assertEquals(listOf("NBA: Lakers vs. Celtics"), candidates.map { it.program.title })
        coVerify(exactly = 0) { repository.channelListing(none, any()) }
    }

    @Test
    fun `a second look within the hour lists no channels but reads the programmes again`() = runTest {
        val source = addonSource("iptv", genres = listOf("Sports"))
        val inGenre = channel(source, "Channel 7")
        val espn = channel(source, "ESPN")
        val repository = mockk<LiveTvRepository> {
            coEvery { guideKind(source) } returns LiveTvRepository.GuideKind.PER_CHANNEL
            coEvery { channelListing(source, "Sports") } returns LiveTvChannelListing(listOf(inGenre))
            coEvery { channelListing(source, null) } returns LiveTvChannelListing(listOf(espn))
            coEvery { programs(source, any(), any(), any(), any()) } returnsMany listOf(
                listOf(onNow(inGenre, "Duke @ UNC")), listOf(onNow(inGenre, "Bears at Packers")), emptyList()
            )
        }
        var clock = 0L
        val picks = LiveNowChannelPicks { clock }

        assertEquals("Duke @ UNC", liveNowCandidates(repository, listOf(source), now, picks = picks).single().program.title)
        clock = LIVE_NOW_CHANNELS_TTL_MS - 1
        val second = liveNowCandidates(repository, listOf(source), now, picks = picks).single()

        assertEquals("Bears at Packers", second.program.title)
        // Kept channels still know they came from the sports genre.
        assertTrue(second.inSportsGenre)
        coVerify(exactly = 1) { repository.channelListing(source, "Sports") }
        coVerify(exactly = 1) { repository.channelListing(source, null) }
        coVerify(exactly = 2) { repository.programs(source, listOf(inGenre, espn), any(), any(), true) }

        // After the hour they are listed again.
        clock = LIVE_NOW_CHANNELS_TTL_MS
        liveNowCandidates(repository, listOf(source), now, picks = picks)
        coVerify(exactly = 2) { repository.channelListing(source, null) }
    }

    @Test
    fun `channels are listed again after a failure, for another kind of guide, and once the addon went away`() = runTest {
        val source = addonSource("iptv", genres = listOf("Sports"))
        val espn = channel(source, "ESPN")
        var kind = LiveTvRepository.GuideKind.PER_CHANNEL
        var genreFails = true
        val repository = mockk<LiveTvRepository> {
            coEvery { guideKind(source) } answers { kind }
            coEvery { channelListing(source, "Sports") } answers { if (genreFails) error("offline") else LiveTvChannelListing(listOf(espn)) }
            coEvery { channelListing(source, null) } returns LiveTvChannelListing(listOf(espn))
            coEvery { programs(source, any(), any(), any(), any()) } returns emptyList()
        }
        val picks = LiveNowChannelPicks { 0L }
        suspend fun look() = liveNowCandidates(repository, listOf(source), now, picks = picks)

        // Its sports genre couldn't be listed, so this list isn't kept for an hour.
        look()
        genreFails = false
        look()
        coVerify(exactly = 2) { repository.channelListing(source, null) }
        look()
        coVerify(exactly = 2) { repository.channelListing(source, null) }

        // A guide file was set: every channel is looked up now, not only the sports ones.
        kind = LiveTvRepository.GuideKind.WHOLE
        look()
        coVerify(exactly = 3) { repository.channelListing(source, null) }

        picks.keepOnly(listOf(source))
        look()
        coVerify(exactly = 3) { repository.channelListing(source, null) }
        picks.keepOnly(emptyList())
        look()
        coVerify(exactly = 4) { repository.channelListing(source, null) }
    }

    @Test
    fun `channels missing a page are used but listed again at the next look`() = runTest {
        val source = addonSource("iptv")
        val espn = channel(source, "ESPN")
        val fox = channel(source, "FOX")
        val repository = mockk<LiveTvRepository> {
            coEvery { guideKind(source) } returns LiveTvRepository.GuideKind.WHOLE
            coEvery { channelListing(source, null) } returnsMany listOf(
                LiveTvChannelListing(listOf(espn), complete = false), LiveTvChannelListing(listOf(espn, fox))
            )
            coEvery { programs(source, any(), any(), any(), any()) } returns emptyList()
        }
        val picks = LiveNowChannelPicks { 0L }
        repeat(3) { liveNowCandidates(repository, listOf(source), now, picks = picks) }
        coVerify(exactly = 1) { repository.programs(source, listOf(espn), any(), any(), any()) }
        coVerify(exactly = 2) { repository.programs(source, listOf(espn, fox), any(), any(), any()) }
        coVerify(exactly = 2) { repository.channelListing(source, null) }
    }

    @Test
    fun `a media server is asked for its channels at each look`() = runTest {
        val source = LiveTvSource.MediaServer("jf", "Jellyfin")
        val espn = channel(source, "ESPN")
        val repository = mockk<LiveTvRepository> {
            coEvery { guideKind(source) } returns LiveTvRepository.GuideKind.WHOLE
            coEvery { channelListing(source, null) } returns LiveTvChannelListing(listOf(espn))
            coEvery { programs(source, any(), any(), any(), any()) } returns emptyList()
        }
        val picks = LiveNowChannelPicks { 0L }
        repeat(2) { liveNowCandidates(repository, listOf(source), now, picks = picks) }
        coVerify(exactly = 2) { repository.channelListing(source, null) }
    }

    @Test
    fun `the row shows only with Live TV on and no profile limits`() {
        assertTrue(liveNowRowAllowed(liveTvEnabled = true, restrictedProfile = false))
        assertFalse(liveNowRowAllowed(liveTvEnabled = false, restrictedProfile = false))
        assertFalse(liveNowRowAllowed(liveTvEnabled = true, restrictedProfile = true))
    }

    @Test
    fun `Live Now is a built-in row that leads, and has content only while a game is on`() {
        // A profile that already has the other built-in rows gets Live Now first, under Continue Watching.
        val existing = listOf(HomeBuiltInRow.WATCHLIST.key, "addon_movie_top", HomeBuiltInRow.NEW_EPISODES.key)
        assertEquals(listOf(HomeBuiltInRow.LIVE_NOW.key) + existing, withBuiltInHomeRows(existing))
        assertEquals(HomeBuiltInRow.keys, withBuiltInHomeRows(emptyList()))
        val source = LiveTvSource.MediaServer("jf", "Jellyfin")
        val espn = channel(source, "ESPN")
        val game = LiveSportsProgram(espn, onNow(espn, "NFL: Bears at Packers"), SportsLeague.NFL)
        assertFalse(hasBuiltInContent(HomeBuiltInRow.LIVE_NOW, emptyList(), emptyList(), emptyList()))
        assertTrue(hasBuiltInContent(HomeBuiltInRow.LIVE_NOW, emptyList(), emptyList(), listOf(game)))
        assertEquals(
            setOf(HomeBuiltInRow.LIVE_NOW),
            builtInRowsWithContent(emptyList(), emptyList(), listOf(game))
        )
    }

    @Test
    fun `games of several leagues can be narrowed to one, and a league with none on shows all`() {
        val source = LiveTvSource.MediaServer("jf", "Jellyfin")
        val espn = channel(source, "ESPN")
        val tnt = channel(source, "TNT Sports")
        val hour = 60 * 60 * 1000L
        fun later(title: String, inMs: Long) = onNow(tnt, title).copy(startMs = now + inMs, endMs = now + inMs + hour)
        val candidates = listOf(
            LiveSports.Candidate(espn, onNow(espn, "NFL: Bears at Packers")),
            LiveSports.Candidate(tnt, later("NBA: Lakers vs. Celtics", 5 * hour)),
            LiveSports.Candidate(tnt, later("NBA: Knicks vs. Heat", 3 * hour)),
            LiveSports.Candidate(tnt, later("NHL: Leafs at Habs", 40 * hour))
        )
        val all = liveNowGames(candidates, now, LiveNowPreferences(teams = listOf("lakers")))
        assertEquals(listOf("NFL: Bears at Packers"), all.onNow.map { it.program.title })
        // The favourite team first, then by start; nothing past the day and a half.
        assertEquals(listOf("NBA: Lakers vs. Celtics", "NBA: Knicks vs. Heat"), all.upcoming.map { it.program.title })
        assertEquals(listOf(SportsLeague.NFL, SportsLeague.NBA), all.leagues)

        val nba = liveNowGames(candidates, now, LiveNowPreferences(league = SportsLeague.NBA))
        assertEquals(emptyList<LiveSportsProgram>(), nba.onNow)
        assertEquals(2, nba.upcoming.size)
        assertEquals(SportsLeague.NBA, nba.league)

        val none = liveNowGames(candidates, now, LiveNowPreferences(league = SportsLeague.F1))
        assertEquals(null, none.league)
        assertEquals(1, none.onNow.size)
        // One league: nothing to pick between.
        assertEquals(emptyList<SportsLeague>(), liveNowGames(candidates.take(1), now, LiveNowPreferences()).leagues)
    }

    @Test
    fun `focus lands on the first game, past the league chips`() {
        val espn = channel(LiveTvSource.MediaServer("jf", "Jellyfin"), "ESPN")
        val game = buildLiveNowItem(LiveSportsProgram(espn, onNow(espn, "NFL: Bears at Packers"), SportsLeague.NFL), "Ends 9", "Live")
        val chip = buildLiveLeagueItem(SportsLeague.NFL, "NFL", selected = false, hero = game.heroPreview)
        val row = HomeRowModel(key = "live", title = "Live now", globalRowIndex = 0, items = listOf(chip, chip, game).asStable())
        assertEquals(2, row.firstCardIndex())
        assertEquals(0, row.copy(items = listOf(game).asStable()).firstCardIndex())
    }

    @Test
    fun `a game's card and hero show its picture, or the channel's logo whole`() {
        val espn = channel(LiveTvSource.MediaServer("jf", "Jellyfin"), "ESPN").copy(logo = "https://img/espn.png")
        val plain = LiveSportsProgram(espn, onNow(espn, "NFL: Bears at Packers"), SportsLeague.NFL)
        val pictured = LiveSportsProgram(espn, onNow(espn, "NFL: Jets at Bills").copy(image = "https://img/jets.jpg"), SportsLeague.NFL)
        val items = listOf(plain, pictured).map { buildLiveNowItem(it, endsText = "Ends 9", liveTag = "Live") }
        assertEquals(listOf("https://img/espn.png", "https://img/jets.jpg"), items.map { it.imageUrl })
        assertEquals(listOf("https://img/espn.png", "https://img/jets.jpg"), items.map { it.heroPreview.backdrop })
        // Only the logo is drawn whole behind the hero; a picture fills it.
        val row = HomeRowModel(key = "live", title = "Live now", globalRowIndex = 0, items = items.asStable())
        assertEquals(setOf("https://img/espn.png"), channelLogoBackdrops(listOf(row)))
        assertEquals(emptySet<String>(), channelLogoBackdrops(listOf(row.copy(items = listOf(items[1]).asStable()))))
    }
}
