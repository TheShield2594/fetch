package com.fetch.tv.core.livetv

/**
 * A league a live game can belong to, with the short name its card shows. Matched from the
 * programme's title, its guide categories and the channel's name, in this order of entries, so a
 * more specific league (WNBA, College Basketball) is tried before the one it contains (NBA).
 */
enum class SportsLeague(val shortName: String, private val patterns: List<String>) {
    NFL("NFL", listOf("nfl", "sunday night football", "monday night football", "thursday night football")),
    COLLEGE_FOOTBALL("CFB", listOf("ncaaf", "cfb", "college football", "ncaa football", "college gameday")),
    WNBA("WNBA", listOf("wnba")),
    COLLEGE_BASKETBALL("NCAAB", listOf("ncaab", "ncaam", "ncaaw", "college basketball", "ncaa basketball", "march madness")),
    NBA("NBA", listOf("nba")),
    NHL("NHL", listOf("nhl", "hockey night")),
    MLB("MLB", listOf("mlb", "baseball tonight")),
    MLS("MLS", listOf("mls")),
    PREMIER_LEAGUE("EPL", listOf("premier league", "epl")),
    CHAMPIONS_LEAGUE("UCL", listOf("champions league", "uefa")),
    F1("F1", listOf("formula 1", "formula one", "f1", "grand prix")),
    NASCAR("NASCAR", listOf("nascar")),
    UFC("UFC", listOf("ufc")),
    PGA("PGA", listOf("pga", "masters tournament", "ryder cup"));

    internal val regex: Regex = Regex(
        patterns.joinToString("|", prefix = "(?<![\\p{L}\\p{N}])(?:", postfix = ")(?![\\p{L}\\p{N}])") { Regex.escape(it) },
        RegexOption.IGNORE_CASE
    )
}

/** A sports programme on now, for Home's Live Now row. */
data class LiveSportsProgram(
    val channel: LiveTvChannel,
    val program: LiveTvProgram,
    /** The league it was matched to; null for a game whose league isn't one Fetch knows. */
    val league: SportsLeague?
) {
    val key: String get() = "${channel.key}|${program.startMs}"

    /** How far through the broadcast [nowMs] is, from 0 to 1. */
    fun progress(nowMs: Long): Float {
        val length = program.endMs - program.startMs
        if (length <= 0) return 0f
        return ((nowMs - program.startMs).toFloat() / length).coerceIn(0f, 1f)
    }
}

/**
 * Tells sports apart from everything else in a Live TV guide (Live Now on Home). The guide says
 * little: a programme has a title, sometimes categories (XMLTV `<category>`, a server's genres),
 * and the channel has a name. So a programme is sports when:
 * - one of its categories is a sport or "Sports", or
 * - its title names a league ("NFL", "Premier League"), or
 * - it's on a sports channel (in a sports genre of its addon (#751), or named like one) and its
 *   title reads like a fixture ("Bears at Packers", "Arsenal v Chelsea") or names a sport, or
 * - its title reads like a fixture and names a sport ("Football: North at South").
 * A sport named on any other channel isn't enough: it could be a film or a show about it.
 * Replays, highlights, news and talk are left out: the row is for what is being played now.
 */
object LiveSports {
    private val SPORT_WORDS = listOf(
        "sport", "sports", "football", "soccer", "basketball", "baseball", "hockey", "tennis", "golf",
        "rugby", "cricket", "boxing", "wrestling", "mma", "motorsport", "motorsports", "racing",
        "volleyball", "lacrosse", "darts", "snooker", "cycling", "athletics", "olympics", "softball"
    )
    private val SPORT_WORD = wordRegex(SPORT_WORDS)

    /** Words for what isn't a game being played now. */
    private val NOT_LIVE = wordRegex(
        listOf(
            "highlights", "replay", "classic", "classics", "rewind", "encore", "rerun", "re-air",
            "news", "talk", "podcast", "magazine", "documentary", "review", "reviews", "analysis", "recap",
            "sportscenter", "film room", "the best of", "top 10", "top ten"
        )
    )

    /** "Bears at Packers", "Arsenal v Chelsea", "Lakers vs. Celtics", "Duke @ UNC". */
    private val FIXTURE = Regex(
        "\\S\\s+(?:vs\\.?|v\\.?|at|@)\\s+\\S",
        RegexOption.IGNORE_CASE
    )

    /** Channel names that are sports channels ("ESPN2", "Sky Sports Main Event", "NFL Network"). */
    private val SPORTS_CHANNEL = Regex(
        "(?<![\\p{L}\\p{N}])(?:espn\\w*|fs1|fs2|fox sports|sky sports|tnt sports|bt sport|dazn|bein|sportsnet|tsn\\d?|" +
            "nfl network|nba tv|nhl network|mlb network|redzone|acc network|sec network|big ten network|btn|" +
            "pac-12|golf channel|tennis channel|eurosport|super ?sport|premier sports|setanta|willow|cbs sports|nbcsn|" +
            "peacock sports|sports?)(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE
    )

    /** The league [title], [categories] or [channelName] name, the title first. */
    fun leagueOf(title: String, categories: List<String> = emptyList(), channelName: String = ""): SportsLeague? {
        val texts = listOf(title) + categories + channelName
        return texts.firstNotNullOfOrNull { text -> SportsLeague.entries.firstOrNull { it.regex.containsMatchIn(text) } }
    }

    /** The teams in [text] (#1677), separated by commas or lines, each once. */
    fun teamsOf(text: String): List<String> =
        text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

    /**
     * Finds [teams] in a title: whole words in either case, so "Reds" isn't found in "Redskins".
     * Null when there are none to look for.
     */
    private fun teamRegex(teams: Collection<String>): Regex? =
        teams.map { it.trim() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }?.let(::wordRegex)

    /** Whether [title] names one of [teams]. */
    fun namesTeam(title: String, teams: Collection<String>): Boolean = teamRegex(teams)?.containsMatchIn(title) == true

    fun isSportsChannelName(name: String): Boolean = SPORTS_CHANNEL.containsMatchIn(name)

    /** Whether a catalog genre (#751) is a sports one: "Sports", "⚽ Sport", "US Sports". */
    fun isSportsGenre(genre: String): Boolean = SPORT_WORD.containsMatchIn(genre) || leagueOf(genre) != null

    /**
     * Whether [program] on [channel] is a game or event being played. [inSportsGenre] says the
     * channel came from a sports genre of its catalog.
     */
    fun isLiveSports(program: LiveTvProgram, channel: LiveTvChannel, inSportsGenre: Boolean = false): Boolean {
        val title = program.title
        // "Sports news" and "Sports talk" are categories too: any such word leaves it out.
        if (NOT_LIVE.containsMatchIn(title) || program.categories.any { NOT_LIVE.containsMatchIn(it) }) return false
        if (program.previouslyShown) return false
        val league = leagueOf(title, program.categories)
        val sportsCategory = program.categories.any { SPORT_WORD.containsMatchIn(it) || leagueOf(it) != null }
        val fixture = FIXTURE.containsMatchIn(title)
        val sportsChannel = inSportsGenre || isSportsChannelName(channel.name)
        return when {
            sportsCategory -> true
            league != null -> true
            fixture && (sportsChannel || SPORT_WORD.containsMatchIn(title)) -> true
            else -> sportsChannel && SPORT_WORD.containsMatchIn(title)
        }
    }

    /**
     * The sports programmes on at [nowMs], one per game: the same title starting at the same time
     * on two channels (a simulcast, or a channel in two genres) shows once, on the first channel.
     * Games of favourite [teams] first (#1677), then favourite channels, then games with a known
     * league, then in guide order.
     */
    fun onNow(
        candidates: List<Candidate>,
        nowMs: Long,
        favourites: Set<String> = emptySet(),
        max: Int = MAX_ITEMS,
        teams: Collection<String> = emptyList()
    ): List<LiveSportsProgram> {
        val seen = HashSet<String>()
        val team = teamRegex(teams)
        val found = candidates.mapIndexedNotNull { index, candidate ->
            val program = candidate.program
            if (program.startMs > nowMs || program.endMs <= nowMs) return@mapIndexedNotNull null
            if (!isLiveSports(program, candidate.channel, candidate.inSportsGenre)) return@mapIndexedNotNull null
            val league = leagueOf(program.title, program.categories, candidate.channel.name)
            Triple(index, candidate, league)
        }
        return found
            .sortedWith(
                compareBy<Triple<Int, Candidate, SportsLeague?>>(
                    { team?.containsMatchIn(it.second.program.title) != true },
                    { it.second.channel.key !in favourites },
                    { it.third == null },
                    { it.first }
                )
            )
            .filter { (_, candidate, _) -> seen.add(gameKey(candidate.program)) }
            .take(max.coerceAtLeast(0))
            .map { (_, candidate, league) -> LiveSportsProgram(candidate.channel, candidate.program, league) }
    }

    /**
     * The games starting after [nowMs] and before [untilMs] (#1679), told apart from other
     * programmes as [onNow] does and one per game: favourite [teams] first, then by start time,
     * favourite channels and known leagues.
     */
    fun upcoming(
        candidates: List<Candidate>,
        nowMs: Long,
        untilMs: Long,
        favourites: Set<String> = emptySet(),
        teams: Collection<String> = emptyList(),
        max: Int = MAX_ITEMS
    ): List<LiveSportsProgram> {
        val seen = HashSet<String>()
        val team = teamRegex(teams)
        return candidates
            .filter { it.program.startMs in (nowMs + 1) until untilMs && isLiveSports(it.program, it.channel, it.inSportsGenre) }
            .map { LiveSportsProgram(it.channel, it.program, leagueOf(it.program.title, it.program.categories, it.channel.name)) }
            .sortedWith(
                compareBy(
                    { team?.containsMatchIn(it.program.title) != true },
                    { it.program.startMs },
                    { it.channel.key !in favourites },
                    { it.league == null }
                )
            )
            .filter { seen.add(gameKey(it.program)) }
            .take(max.coerceAtLeast(0))
    }

    /** The leagues [games] are in, in [SportsLeague]'s order: what the row can be narrowed to (#1678). */
    fun leaguesIn(games: List<LiveSportsProgram>): List<SportsLeague> =
        games.mapNotNull { it.league }.distinct().sortedBy { it.ordinal }

    /** A programme with the channel it's on, and whether that channel came from a sports genre. */
    data class Candidate(val channel: LiveTvChannel, val program: LiveTvProgram, val inSportsGenre: Boolean = false)

    /** The most cards the row shows. */
    const val MAX_ITEMS = 20

    private fun gameKey(program: LiveTvProgram): String =
        program.title.lowercase().filter { it.isLetterOrDigit() } + "|" + program.startMs

    private fun wordRegex(words: List<String>): Regex = Regex(
        words.joinToString("|", prefix = "(?<![\\p{L}\\p{N}])(?:", postfix = ")(?![\\p{L}\\p{N}])") { Regex.escape(it) },
        RegexOption.IGNORE_CASE
    )
}
