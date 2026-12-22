package com.fetch.tv.core.livetv

import com.fetch.tv.domain.livetv.LiveChannel
import com.fetch.tv.domain.livetv.LiveProgramme
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

/** Telling sports apart in a Live TV guide, for Home's Live Now row. */
class LiveSportsTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L

    private fun channel(name: String, id: String = name) =
        LiveChannel(sourceKey = "addon:x", videoId = id, type = "tv", name = name)

    private fun program(
        title: String,
        channel: LiveChannel = channel("Channel"),
        categories: List<String> = emptyList(),
        start: Long = now - hour,
        end: Long = now + hour,
        repeat: Boolean = false
    ) = LiveProgramme(channel.key, title, start, end, categories = categories, previouslyShown = repeat)

    private fun sports(title: String, channelName: String = "Channel", categories: List<String> = emptyList(), genre: Boolean = false): Boolean {
        val channel = channel(channelName)
        return LiveSports.isLiveSports(program(title, channel, categories), channel, inSportsGenre = genre)
    }

    @Test
    fun `leagues are found in titles - the more specific first`() {
        assertEquals(SportsLeague.NFL, LiveSports.leagueOf("NFL: Bears at Packers"))
        assertEquals(SportsLeague.NFL, LiveSports.leagueOf("Sunday Night Football"))
        assertEquals(SportsLeague.WNBA, LiveSports.leagueOf("WNBA Finals: Game 3"))
        assertEquals(SportsLeague.NBA, LiveSports.leagueOf("NBA Basketball: Lakers vs. Celtics"))
        assertEquals(SportsLeague.COLLEGE_FOOTBALL, LiveSports.leagueOf("College Football: Alabama at Georgia"))
        assertEquals(SportsLeague.COLLEGE_BASKETBALL, LiveSports.leagueOf("College Basketball: Duke at UNC"))
        assertEquals(SportsLeague.PREMIER_LEAGUE, LiveSports.leagueOf("Premier League: Arsenal v Chelsea"))
        assertEquals(SportsLeague.F1, LiveSports.leagueOf("Formula 1: Monaco Grand Prix"))
    }

    @Test
    fun `a league must be a word of its own`() {
        // "nba" inside a word, "f1" inside a code, "mls" inside a name.
        assertNull(LiveSports.leagueOf("Snbag"))
        assertNull(LiveSports.leagueOf("Episode F12"))
        assertNull(LiveSports.leagueOf("Remlsx"))
    }

    @Test
    fun `the league can come from the categories or the channel`() {
        assertEquals(SportsLeague.NHL, LiveSports.leagueOf("Maple Leafs at Canadiens", categories = listOf("Sports", "NHL Hockey")))
        assertEquals(SportsLeague.NFL, LiveSports.leagueOf("Chiefs at Bills", channelName = "NFL Network"))
        assertNull(LiveSports.leagueOf("Chiefs at Bills", channelName = "ESPN"))
    }

    @Test
    fun `a sports category or a league is sports - a sport in the title only on a sports channel`() {
        assertTrue(sports("Chiefs at Bills", categories = listOf("Sports")))
        assertTrue(sports("Monday Night Football"))
        assertTrue(sports("NBA: Lakers vs. Celtics"))
        assertTrue(sports("Live Tennis: Wimbledon", channelName = "Eurosport 1"))
        // A sport named off a sports channel could be a film or a show about it.
        assertFalse(sports("The Football Factory", channelName = "Film4"))
    }

    @Test
    fun `a fixture counts on a sports channel or in a sports genre - not elsewhere`() {
        assertTrue(sports("Bears at Packers", channelName = "ESPN2"))
        assertTrue(sports("Arsenal v Chelsea", channelName = "Sky Sports Main Event"))
        assertTrue(sports("Duke @ UNC", genre = true))
        // "at" and "v" are ordinary words elsewhere.
        assertFalse(sports("Breakfast at Tiffany's", channelName = "TCM"))
        assertFalse(sports("Kramer vs. Kramer", channelName = "Movies 24"))
    }

    @Test
    fun `replays and highlights and news and talk are not games on now`() {
        assertFalse(sports("NFL Highlights", channelName = "NFL Network"))
        assertFalse(sports("Classic Super Bowl", channelName = "NFL Network"))
        assertFalse(sports("SportsCenter", channelName = "ESPN"))
        assertFalse(sports("Bears at Packers", channelName = "ESPN", categories = listOf("Sports", "Sports talk")))
        val channel = channel("ESPN")
        assertFalse(LiveSports.isLiveSports(program("Bears at Packers", channel, listOf("Sports"), repeat = true), channel))
    }

    @Test
    fun `ordinary programmes are not sports`() {
        assertFalse(sports("EastEnders", categories = listOf("Drama")))
        assertFalse(sports("The Simpsons", channelName = "FOX"))
        assertFalse(sports("Pregame chat", channelName = "Cooking Channel"))
    }

    @Test
    fun `sports genres and channel names`() {
        assertTrue(LiveSports.isSportsGenre("Sports"))
        assertTrue(LiveSports.isSportsGenre("⚽ Sport"))
        assertTrue(LiveSports.isSportsGenre("US Sports"))
        assertTrue(LiveSports.isSportsGenre("NFL"))
        assertFalse(LiveSports.isSportsGenre("News"))
        assertFalse(LiveSports.isSportsGenre("🇬🇧 United Kingdom"))
        assertTrue(LiveSports.isSportsChannelName("ESPN2 HD"))
        assertTrue(LiveSports.isSportsChannelName("Sky Sports Premier League"))
        assertTrue(LiveSports.isSportsChannelName("NFL RedZone"))
        assertFalse(LiveSports.isSportsChannelName("BBC One"))
        assertFalse(LiveSports.isSportsChannelName("Crispnet"))
    }

    @Test
    fun `on now keeps what is airing - favourites and known leagues first - each game once`() {
        val espn = channel("ESPN")
        val espn2 = channel("ESPN2")
        val fav = channel("Local Sports")
        val bbc = channel("BBC One")
        val candidates = listOf(
            // A game with no league Fetch knows, first in the guide.
            LiveSports.Candidate(espn, program("Darts: World Championship", espn)),
            LiveSports.Candidate(espn2, program("NFL: Bears at Packers", espn2)),
            // The same game on a second channel.
            LiveSports.Candidate(espn, program("NFL: Bears at Packers", espn).copy(channelKey = espn.key)),
            LiveSports.Candidate(fav, program("High School Football: North at South", fav)),
            // Ended, not started yet, and not sports.
            LiveSports.Candidate(espn2, program("NBA: Lakers vs. Celtics", espn2, start = now - 2 * hour, end = now)),
            LiveSports.Candidate(espn2, program("NHL: Leafs at Habs", espn2, start = now + 1, end = now + hour)),
            LiveSports.Candidate(bbc, program("EastEnders", bbc))
        )
        val result = LiveSports.onNow(candidates, now, favourites = setOf(fav.key))
        assertEquals(
            listOf("High School Football: North at South", "NFL: Bears at Packers", "Darts: World Championship"),
            result.map { it.program.title }
        )
        assertEquals(listOf(fav, espn2, espn), result.map { it.channel })
        assertEquals(SportsLeague.NFL, result[1].league)
        assertNull(result[2].league)
        assertEquals(2, LiveSports.onNow(candidates, now, max = 2).size)
    }

    @Test
    fun `a favourite team's game comes before favourite channels and known leagues`() {
        val espn = channel("ESPN")
        val fav = channel("Local Sports")
        val candidates = listOf(
            LiveSports.Candidate(espn, program("NFL: Bears at Packers", espn)),
            LiveSports.Candidate(fav, program("High School Football: North at South", fav)),
            LiveSports.Candidate(espn, program("Soccer: Real Madrid vs. Getafe", espn))
        )
        val result = LiveSports.onNow(candidates, now, favourites = setOf(fav.key), teams = listOf("real madrid"))
        assertEquals(
            listOf("Soccer: Real Madrid vs. Getafe", "High School Football: North at South", "NFL: Bears at Packers"),
            result.map { it.program.title }
        )
    }

    @Test
    fun `a team is found as whole words in either case`() {
        assertTrue(LiveSports.namesTeam("MLB: REDS at Cubs", listOf("Reds")))
        assertFalse(LiveSports.namesTeam("NFL: Redskins at Cowboys", listOf("Reds")))
        assertFalse(LiveSports.namesTeam("Bears at Packers", emptyList()))
        assertFalse(LiveSports.namesTeam("Bears at Packers", listOf(" ")))
        assertEquals(listOf("Bears", "Real Madrid"), LiveSports.teamsOf(" Bears, Real Madrid\nbears,, "))
    }

    @Test
    fun `games coming up are sports in the window - the team's first then by start - each once`() {
        val espn = channel("ESPN")
        val espn2 = channel("ESPN2")
        fun later(title: String, channel: LiveChannel, inHours: Int) = LiveSports.Candidate(
            channel, program(title, channel, start = now + inHours * hour, end = now + (inHours + 2) * hour)
        )
        val candidates = listOf(
            LiveSports.Candidate(espn, program("NFL: Jets at Bills", espn)),
            later("NBA: Lakers vs. Celtics", espn, 20),
            later("NHL: Leafs at Habs", espn, 2),
            later("NHL: Leafs at Habs", espn2, 2),
            later("SportsCenter", espn, 3),
            later("NBA: Knicks vs. Heat", espn, 40)
        )
        val games = LiveSports.upcoming(candidates, now, now + 36 * hour, teams = listOf("Lakers"))
        assertEquals(listOf("NBA: Lakers vs. Celtics", "NHL: Leafs at Habs"), games.map { it.program.title })
        assertEquals(listOf(SportsLeague.NBA, SportsLeague.NHL), LiveSports.leaguesIn(games + games).sortedBy { it.ordinal })
    }

    @Test
    fun `progress runs from the start of the slot to its end`() {
        val channel = channel("ESPN")
        val game = LiveSportsProgram(channel, program("NFL", channel, start = now - hour, end = now + hour), SportsLeague.NFL)
        assertEquals(0.5f, game.progress(now), 0.001f)
        assertEquals(0f, game.progress(now - 2 * hour), 0.001f)
        assertEquals(1f, game.progress(now + 2 * hour), 0.001f)
    }
}
