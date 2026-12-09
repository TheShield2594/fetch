package com.fetch.tv.ui.screens.home

import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.HomeBuiltInRow
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimpleHomeTest {

    private fun item(id: String, type: String) = MetaPreview(
        id = id,
        type = ContentType.fromString(type),
        rawType = type,
        name = id,
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList()
    )

    private fun row(id: String, type: String) = CatalogRow(
        addonId = "addon",
        addonName = "Addon",
        addonBaseUrl = "https://addon",
        catalogId = id,
        catalogName = id,
        type = ContentType.fromString(type),
        rawType = type,
        items = listOf(item("$id-1", type))
    )

    private val upcoming = ContinueWatchingItem.NextUp(
        NextUpInfo(
            "show", "series", "Show", null, null, null, "show:2:1", 2, 1, "Upcoming",
            thumbnail = null, released = "2999-01-01", hasAired = false, airDateLabel = "Soon",
            lastWatched = 100, sortTimestamp = 100, isReleaseAlert = true, isNewSeasonRelease = true
        )
    )

    private fun busyHome() = ModernHomePresentationInput(
        homeRows = listOf(
            HomeRow.Catalog(row("m", "movie")),
            HomeRow.BuiltIn(HomeBuiltInRow.NEW_EPISODES),
            HomeRow.Catalog(row("s", "series"))
        ),
        catalogRows = listOf(row("m", "movie"), row("s", "series")),
        becauseYouWatchedRows = listOf(row("byw", "movie")),
        continueWatchingItems = emptyList(),
        upcomingItems = listOf(upcoming),
        newEpisodeItems = listOf(upcoming),
        chartRowKeys = setOf("addon_movie_m"),
        useLandscapePosters = false,
        showCatalogTypeSuffix = true,
        showFullReleaseDate = false,
        showImdbRatings = true,
        localeTag = "en",
        contentFilter = HomeContentFilter.MOVIES
    )

    @Test
    fun `a simple Home keeps only the favourites row after Continue Watching`() {
        val simple = busyHome().forSimpleHome()

        assertEquals(listOf(HomeRow.BuiltIn(HomeBuiltInRow.WATCHLIST)), simple.homeRows)
        assertTrue(simple.catalogRows.isEmpty())
        assertTrue(simple.becauseYouWatchedRows.isEmpty())
        assertTrue(simple.upcomingItems.isEmpty())
        assertTrue(simple.newEpisodeItems.isEmpty())
        assertTrue(simple.chartRowKeys.isEmpty())
        assertTrue(simple.simpleHome)
    }

    @Test
    fun `a simple Home shows no ratings, type suffixes or filter`() {
        val simple = busyHome().forSimpleHome()

        assertFalse(simple.showImdbRatings)
        assertFalse(simple.showCatalogTypeSuffix)
        assertEquals(HomeContentFilter.ALL, simple.contentFilter)
        assertEquals(emptyList<HomeContentFilter>(), availableHomeContentFilters(simple))
    }

    @Test
    fun `plain Home is kids or simple`() {
        assertFalse(HomeUiState().plainHome)
        assertTrue(HomeUiState(kidsHome = true).plainHome)
        assertTrue(HomeUiState(simpleHome = true).plainHome)
    }

    @Test
    fun `hidden catalogs don't keep a Simple Home from its empty state, and its Watchlist counts`() {
        val loaded = HomeDrawableContent(
            hasCatalogItems = true,
            hasCatalogRowsBesidePlaceholders = true,
            hasCollections = true,
            hasContinueWatching = false,
            hasPendingContinueWatchingRemoval = false,
            hasBuiltInRows = false
        )

        org.junit.Assert.assertFalse(loaded.forSimpleHome(hasWatchlist = false).any)
        org.junit.Assert.assertTrue(loaded.forSimpleHome(hasWatchlist = true).any)
    }
}
