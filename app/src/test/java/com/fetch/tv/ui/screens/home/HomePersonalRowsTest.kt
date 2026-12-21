package com.fetch.tv.ui.screens.home

import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.HomeBuiltInRow
import com.fetch.tv.domain.model.LibraryEntry
import com.fetch.tv.domain.model.LibraryListTab
import com.fetch.tv.domain.model.LibrarySourceMode
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.domain.model.isFreeHomeRowKey
import com.fetch.tv.domain.model.withBuiltInHomeRows
import com.fetch.tv.core.sync.withLocalOnlyKeys
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneOffset

class HomePersonalRowsTest {

    private val day = 24L * 60L * 60L * 1000L
    private val now = 1_000L * day

    private fun entry(id: String, type: String = "movie", listedAt: Long = 0L, lists: Set<String> = emptySet()) =
        LibraryEntry(
            id = id, type = type, name = id, poster = null, background = null, logo = null,
            description = null, releaseInfo = null, imdbRating = null, genres = emptyList(),
            addonBaseUrl = null, listKeys = lists, listedAt = listedAt
        )

    private fun nextUp(
        show: String,
        released: Long?,
        hasAired: Boolean = true,
        shuffle: Boolean = false,
        episode: Int = 2
    ) = ContinueWatchingItem.NextUp(
        NextUpInfo(
            show, "series", show, null, null, null, "$show:1:$episode", 1, episode, null,
            thumbnail = null, hasAired = hasAired, lastWatched = 1, sortTimestamp = 1,
            releaseTimestamp = released
        ),
        shufflePlayback = shuffle
    )

    private fun inProgress(id: String, type: String = "movie") = ContinueWatchingItem.InProgress(
        WatchProgress(
            contentId = id, contentType = type, name = id, poster = null, backdrop = null,
            logo = null, videoId = id, season = null, episode = null, episodeTitle = null,
            position = 10, duration = 100, lastWatched = 1
        )
    )

    private fun preview(id: String, imdbId: String? = null, type: ContentType = ContentType.MOVIE) = MetaPreview(
        id = id, type = type, rawType = type.toApiString(), name = id, poster = null,
        posterShape = PosterShape.POSTER, background = null, logo = null, description = null,
        releaseInfo = null, imdbRating = null, genres = emptyList(), imdbId = imdbId
    )

    private fun row(id: String, vararg items: MetaPreview) = CatalogRow(
        addonId = "byw", addonName = "", addonBaseUrl = "", catalogId = id, catalogName = id,
        type = ContentType.MOVIE, items = items.toList()
    )

    // --- Watchlist ---

    @Test
    fun `watchlist is the tracking service's watchlist tab, most recently added first, movies and shows`() {
        val tabs = listOf(
            LibraryListTab("wl", "Watchlist", LibraryListTab.Type.WATCHLIST),
            LibraryListTab("faves", "Favourites", LibraryListTab.Type.PERSONAL)
        )
        val entries = listOf(
            entry("old", listedAt = 1, lists = setOf("wl")),
            entry("show", type = "series", listedAt = 3, lists = setOf("wl")),
            entry("fave", listedAt = 5, lists = setOf("faves")),
            entry("new", listedAt = 4, lists = setOf("wl"))
        )
        assertEquals(
            listOf("new", "show", "old"),
            watchlistEntries(entries, tabs, LibrarySourceMode.TRAKT).map { it.id }
        )
    }

    @Test
    fun `local library counts every saved title, capped`() {
        val entries = (1..5).map { entry("t$it", listedAt = it.toLong()) }
        assertEquals(
            listOf("t5", "t4", "t3"),
            watchlistEntries(entries, emptyList(), LibrarySourceMode.LOCAL, max = 3).map { it.id }
        )
    }

    // --- New episodes ---

    @Test
    fun `new episodes keeps aired next-ups from the last seven days, newest first`() {
        val items = listOf(
            nextUp("week-old", released = now - 6 * day),
            nextUp("too-old", released = now - 8 * day),
            nextUp("today", released = now - 1_000),
            nextUp("unaired", released = now + day, hasAired = false),
            nextUp("undated", released = null),
            nextUp("shuffled", released = now - day, shuffle = true),
            inProgress("started")
        )
        assertEquals(
            listOf("today", "week-old"),
            newEpisodeItems(items, now).map { it.info.contentId }
        )
    }

    @Test
    fun `new episodes shows one card per show`() {
        val items = listOf(
            nextUp("show", released = now - 3 * day, episode = 2),
            nextUp("show", released = now - day, episode = 3)
        )
        val result = newEpisodeItems(items, now)
        assertEquals(1, result.size)
        assertEquals(3, result.single().info.episode)
    }

    @Test
    fun `air day reads today, yesterday or the weekday`() {
        val zone = ZoneOffset.UTC
        // Wednesday 2026-11-25 at noon.
        val nowMs = LocalDateTime.of(2026, 11, 25, 12, 0).toInstant(zone).toEpochMilli()
        val at = { d: Int, h: Int -> LocalDateTime.of(2026, 11, d, h, 0).toInstant(zone).toEpochMilli() }
        assertEquals(AirDay.Today, newEpisodeAirDay(at(25, 1), nowMs, zone))
        assertEquals(AirDay.Yesterday, newEpisodeAirDay(at(24, 23), nowMs, zone))
        assertEquals(AirDay.Weekday(DayOfWeek.SATURDAY), newEpisodeAirDay(at(21, 20), nowMs, zone))
    }

    // --- Kids ---

    @Test
    fun `a kids Home has no personal rows unless approved titles only`() {
        val items = listOf("approved", "other")
        val approved: (String) -> Boolean = { it == "approved" }
        assertEquals(items, personalRowItems(items, kidsHome = false, approvedTitlesOnly = false, isApproved = approved))
        assertEquals(emptyList<String>(), personalRowItems(items, kidsHome = true, approvedTitlesOnly = false, isApproved = approved))
        assertEquals(listOf("approved"), personalRowItems(items, kidsHome = true, approvedTitlesOnly = true, isApproved = approved))
        assertTrue(personalRowsAllowed(kidsHome = false, approvedTitlesOnly = false))
        assertFalse(personalRowsAllowed(kidsHome = true, approvedTitlesOnly = false))
        assertTrue(personalRowsAllowed(kidsHome = true, approvedTitlesOnly = true))
    }

    // --- Top 10 ---

    @Test
    fun `top ten keeps the catalog's first ten in its order`() {
        val items = (1..25).toList()
        assertEquals((1..10).toList(), topTen(items))
        assertEquals(listOf(3, 1), topTen(listOf(3, 1)))
    }

    @Test
    fun `a chart row is ranked only where personal rows may show`() {
        val charts = setOf("addon_movie_trending")
        assertTrue(isChartRow("addon_movie_trending", charts, kidsHome = false, approvedTitlesOnly = false))
        assertFalse(isChartRow("addon_movie_popular", charts, kidsHome = false, approvedTitlesOnly = false))
        assertFalse(isChartRow("addon_movie_trending", charts, kidsHome = true, approvedTitlesOnly = false))
        assertTrue(isChartRow("addon_movie_trending", charts, kidsHome = true, approvedTitlesOnly = true))
    }

    @Test
    fun `a chart row shows ten cards, ranked and without paging`() {
        val cards = (1..20).map { i ->
            ModernCarouselItem(
                key = "k$i", title = "t$i", subtitle = null, imageUrl = null,
                heroPreview = com.fetch.tv.ui.components.hero.HeroPreview(
                    title = "", logo = null, description = null, contentTypeText = null, yearText = null,
                    imdbText = null, genres = com.fetch.tv.ui.util.StableList(emptyList()), poster = null,
                    backdrop = null, imageUrl = null
                ),
                payload = ModernPayload.Catalog("f$i", "id$i", "movie", "", "t$i", null, "movie")
            )
        }
        val row = HomeRowModel(
            key = "r", title = "Trending", globalRowIndex = 0,
            items = com.fetch.tv.ui.util.StableList(cards), hasMore = true
        )
        val chart = row.asTopTen("Top 10")
        assertEquals((1..10).map { "k$it" }, chart.items.list.map { it.key })
        assertTrue(chart.ranked)
        assertFalse(chart.hasMore)
        assertEquals("Top 10", chart.subtitle)
    }

    // --- Because you watched ---

    @Test
    fun `because you watched skips titles already in continue watching`() = runBlocking {
        val cw = listOf(inProgress("tt1"), nextUp("tt2", released = now))
        val ids = continueWatchingTitleIds(cw) { id, _ -> mapOf("tt1" to "101", "tt2" to "tmdb:202")[id] }
        assertEquals(setOf("tt1", "tmdb:movie:101", "tt2", "tmdb:series:202"), ids)

        val rows = listOf(
            row("a", preview("tmdb:101"), preview("tmdb:300")),
            row("b", preview("tmdb:202", type = ContentType.SERIES)),
            row("c", preview("tmdb:400", imdbId = "tt1"), preview("tmdb:500"))
        )
        val result = withoutTitles(rows, ids)
        assertEquals(listOf("a", "c"), result.map { it.catalogId })
        assertEquals(listOf("tmdb:300"), result[0].items.map { it.id })
        assertEquals(listOf("tmdb:500"), result[1].items.map { it.id })
        // Nothing to skip leaves the rows as they were.
        assertTrue(withoutTitles(rows, emptySet()) === rows)
    }

    @Test
    fun `a tmdb exclusion needs the same media type`() = runBlocking {
        // A show in Continue Watching shares its TMDB number with an unrelated movie.
        val cw = listOf(nextUp("tt-show", released = now), inProgress("tmdb:77", type = "movie"))
        val ids = continueWatchingTitleIds(cw) { id, _ -> if (id == "tt-show") "101" else null }
        assertEquals(setOf("tt-show", "tmdb:series:101", "tmdb:movie:77"), ids)

        val rows = listOf(
            row(
                "a",
                preview("tmdb:101"),
                preview("tmdb:101", type = ContentType.SERIES),
                preview("tmdb:77"),
                preview("tmdb:77", type = ContentType.SERIES)
            )
        )
        val kept = withoutTitles(rows, ids).single().items.map { it.id to it.type }
        assertEquals(listOf("tmdb:101" to ContentType.MOVIE, "tmdb:77" to ContentType.SERIES), kept)
        assertEquals("tmdb:series:5", tmdbExclusionKey("tmdb:5", "tv"))
        assertEquals("tmdb:movie:5", tmdbExclusionKey("5", "movie"))
    }

    // --- Watchlist cap ---

    @Test
    fun `the watchlist cap counts only titles the profile may see`() {
        // The newest titles are hidden by the profile's limits; older allowed ones fill the row.
        val watchlist = watchlistEntries(
            (1..6).map { entry("t$it", listedAt = it.toLong()) }, emptyList(), LibrarySourceMode.LOCAL, max = Int.MAX_VALUE
        )
        val hidden = setOf("t6", "t5")
        val row = homeWatchlistRowEntries(
            watchlist = watchlist,
            allowed = { list -> list.filterNot { it.id in hidden } },
            kidsHome = false,
            approvedTitlesOnly = false,
            isApproved = { true },
            max = 3
        )
        assertEquals(listOf("t4", "t3", "t2"), row.map { it.id })

        // A kids Home in approved-only mode caps after the approval check too.
        val kidsRow = homeWatchlistRowEntries(
            watchlist = watchlist,
            allowed = { it },
            kidsHome = true,
            approvedTitlesOnly = true,
            isApproved = { it.id in setOf("t1", "t2") },
            max = 3
        )
        assertEquals(listOf("t2", "t1"), kidsRow.map { it.id })
    }

    // --- Built-in rows as content ---

    @Test
    fun `a built-in row counts as content only when it has titles`() {
        val withWatchlist = builtInRowsWithContent(watchlistEntries = listOf(entry("t1")), newEpisodeItems = emptyList())
        assertEquals(setOf(HomeBuiltInRow.WATCHLIST), withWatchlist)

        val order = listOf(HomeRow.BuiltIn(HomeBuiltInRow.WATCHLIST), HomeRow.BuiltIn(HomeBuiltInRow.NEW_EPISODES))
        assertTrue(order.hasBuiltInRowContent(withWatchlist))
        assertFalse(order.hasBuiltInRowContent(emptySet()))
        // Turned off: not in the order, so nothing is drawn.
        assertFalse(listOf<HomeRow>(HomeRow.BuiltIn(HomeBuiltInRow.NEW_EPISODES)).hasBuiltInRowContent(withWatchlist))

        val nothingElse = HomeDrawableContent(
            hasCatalogItems = false, hasCatalogRowsBesidePlaceholders = false, hasCollections = false,
            hasContinueWatching = false, hasPendingContinueWatchingRemoval = false
        )
        assertFalse(nothingElse.any)
        assertTrue(nothingElse.copy(hasBuiltInRows = order.hasBuiltInRowContent(withWatchlist)).any)
    }

    // --- New episodes without Continue Watching ---

    @Test
    fun `new episodes reads the episodes even with continue watching turned off`() {
        val items = listOf(nextUp("show", released = now - day), inProgress("film"))
        val input = ContinueWatchingPosterInput(
            enabled = false, pattern = "", screens = emptySet(),
            continueWatchingItems = items, upcomingItems = emptyList()
        )
        val marked = { list: List<ContinueWatchingItem>, _: String -> list }
        val off = continueWatchingPosterOverlay(input, marked)
        assertTrue(off.continueWatchingItems.isEmpty())
        assertEquals(items, off.allContinueWatchingItems)
        assertEquals(
            listOf("show"),
            newEpisodeItems(off.allContinueWatchingItems + off.allUpcomingItems, now).map { it.info.contentId }
        )

        // With the row on, the shown and the underlying lists are the same, as before.
        val on = continueWatchingPosterOverlay(input.copy(enabled = true), marked)
        assertEquals(items, on.continueWatchingItems)
        assertEquals(on.continueWatchingItems, on.allContinueWatchingItems)
    }

    // --- Row order and sync ---

    @Test
    fun `built-in rows join an order at the top and keep a saved place`() {
        assertEquals(HomeBuiltInRow.keys + listOf("a", "b"), withBuiltInHomeRows(listOf("a", "b")))
        val saved = listOf("a", HomeBuiltInRow.NEW_EPISODES.key, "b")
        assertEquals(listOf(HomeBuiltInRow.LIVE_NOW.key, HomeBuiltInRow.WATCHLIST.key) + saved, withBuiltInHomeRows(saved))
        val all = listOf("a", HomeBuiltInRow.WATCHLIST.key, HomeBuiltInRow.NEW_EPISODES.key, HomeBuiltInRow.LIVE_NOW.key)
        assertEquals(all, withBuiltInHomeRows(all))
        assertTrue(isFreeHomeRowKey(HomeBuiltInRow.WATCHLIST.key))
        assertTrue(isFreeHomeRowKey("collection_x"))
        assertFalse(isFreeHomeRowKey("addon_movie_top"))
    }

    @Test
    fun `a pulled order keeps built-in rows where this device has them`() {
        val local = listOf("a", HomeBuiltInRow.WATCHLIST.key, "b", "unknown_row")
        val remote = listOf("b", "a", "c")
        assertEquals(listOf("b", HomeBuiltInRow.WATCHLIST.key, "a", "c"), remote.withLocalOnlyKeys(local))
    }

    @Test
    fun `a pulled order moves the built-in rows it places and only those`() {
        val local = listOf(HomeBuiltInRow.LIVE_NOW.key, HomeBuiltInRow.WATCHLIST.key, "a", "b")
        val remote = listOf("a", HomeBuiltInRow.LIVE_NOW.key, "b")
        assertEquals(
            listOf("a", HomeBuiltInRow.WATCHLIST.key, HomeBuiltInRow.LIVE_NOW.key, "b"),
            remote.withLocalOnlyKeys(local)
        )
    }

    @Test
    fun `no addons shows the empty state only when no built-in row has titles`() {
        assertTrue(showHomeNoAddonsState(HomeErrorKind.NO_ADDONS, hasCatalogRows = false, hasBuiltInRows = false))
        // The last addon removed while the Watchlist still has titles: Home keeps the row.
        assertFalse(showHomeNoAddonsState(HomeErrorKind.NO_ADDONS, hasCatalogRows = false, hasBuiltInRows = true))
        assertFalse(showHomeNoAddonsState(HomeErrorKind.NO_ADDONS, hasCatalogRows = true, hasBuiltInRows = false))
        assertFalse(showHomeNoAddonsState(null, hasCatalogRows = false, hasBuiltInRows = false))
    }
}
