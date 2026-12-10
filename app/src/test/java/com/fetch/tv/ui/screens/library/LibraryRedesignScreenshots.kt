package com.fetch.tv.ui.screens.library

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.requestFocus
import com.fetch.tv.data.local.BestMatchCacheDataStore
import com.fetch.tv.data.local.CachedBestMatch
import com.fetch.tv.data.mediaserver.ServersUiState
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.LibraryEntry
import com.fetch.tv.domain.model.LibraryListTab
import com.fetch.tv.domain.model.LibrarySourceMode
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.WatchedItem
import com.fetch.tv.screenshots.SampleArtwork
import com.fetch.tv.ui.components.posteroptions.LocalParentalTitleDialogHost
import com.fetch.tv.ui.screens.servers.ServerShelf
import com.fetch.tv.ui.screens.servers.ServersScreen
import com.fetch.tv.ui.screens.servers.ServersViewModel
import com.fetch.tv.ui.theme.FetchTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Reference shots of the reworked Library and the Servers page, from the real screens. Titles
 * are real films and shows so the layout reads like a real library; the artwork is still
 * [SampleArtwork]'s drawn stand-ins, so no studio's art is used. Opt-in:
 * `FETCH_LIBRARY_SHOTS=<dir> ./gradlew :app:testDebugUnitTest --tests '*LibraryRedesignScreenshots*'`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class LibraryRedesignScreenshots {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val outDir: String? = System.getenv("FETCH_LIBRARY_SHOTS")

    @Before
    fun onlyWhenAsked() {
        assumeTrue("Set FETCH_LIBRARY_SHOTS=<dir> to render the Library reference shots", outDir != null)
        SampleArtwork.install(compose.activity.applicationContext)
    }

    private data class Title(val id: String, val name: String, val type: String, val year: String, val genre: String, val hue: Int)

    private val films = listOf(
        Title("tt15239678", "Dune: Part Two", "movie", "2024", "Science Fiction", 32),
        Title("tt15398776", "Oppenheimer", "movie", "2023", "Drama", 18),
        Title("tt13238346", "Past Lives", "movie", "2023", "Romance", 205),
        Title("tt9362722", "Spider-Man: Across the Spider-Verse", "movie", "2023", "Animation", 300),
        Title("tt6710474", "Everything Everywhere All at Once", "movie", "2022", "Comedy", 330),
        Title("tt14849194", "The Holdovers", "movie", "2023", "Comedy", 25),
        Title("tt14230458", "Poor Things", "movie", "2023", "Comedy", 270),
        Title("tt1856101", "Blade Runner 2049", "movie", "2017", "Science Fiction", 20),
        Title("tt2543164", "Arrival", "movie", "2016", "Science Fiction", 190),
        Title("tt1392190", "Mad Max: Fury Road", "movie", "2015", "Action", 28),
        Title("tt6751668", "Parasite", "movie", "2019", "Thriller", 120),
        Title("tt0816692", "Interstellar", "movie", "2014", "Science Fiction", 215)
    )
    private val shows = listOf(
        Title("tt14452776", "The Bear", "series", "2022", "Comedy", 10),
        Title("tt11280740", "Severance", "series", "2022", "Thriller", 180),
        Title("tt2788316", "Shōgun", "series", "2024", "Drama", 5),
        Title("tt9253284", "Andor", "series", "2022", "Science Fiction", 240),
        Title("tt3581920", "The Last of Us", "series", "2023", "Drama", 95),
        Title("tt5834204", "Slow Horses", "series", "2022", "Thriller", 55)
    )

    private val watchlist = LibraryListTab("mdblist:watchlist", "Watchlist", LibraryListTab.Type.WATCHLIST)
    private val sciFi = LibraryListTab("mdblist:list:1", "Sci-fi to rewatch", LibraryListTab.Type.PERSONAL)
    private val awards = LibraryListTab("mdblist:list:2", "Awards season", LibraryListTab.Type.PERSONAL)
    private val weekend = LibraryListTab("mdblist:list:3", "Weekend binge", LibraryListTab.Type.PERSONAL)
    private val kids = LibraryListTab("local:list:a", "Family night", LibraryListTab.Type.EXTERNAL)

    private fun entry(t: Title, lists: Map<String, Long>) = LibraryEntry(
        id = t.id, type = t.type, name = t.name,
        poster = SampleArtwork.poster(t.name, t.hue), posterShape = PosterShape.POSTER,
        background = SampleArtwork.backdrop(t.name, t.hue), logo = null,
        description = null, releaseInfo = t.year, imdbRating = null, genres = listOf(t.genre),
        addonBaseUrl = null, listKeys = lists.keys, listedAt = lists.values.max(), listAddedAt = lists,
        imdbId = t.id
    )

    private fun library(): LibraryViewModelTestFixture {
        val f = LibraryViewModelTestFixture(scope = LibraryListScope.WATCHLIST)
        f.source.value = LibrarySourceMode.MDBLIST
        f.tabs.value = listOf(watchlist, sciFi, awards, weekend, kids)
        val all = films + shows
        f.items.value = all.mapIndexed { i, t ->
            val lists = buildMap {
                put(watchlist.key, 1_000L - i)
                if (t.genre == "Science Fiction") put(sciFi.key, 500L - i)
                if (t.year == "2023") put(awards.key, 400L - i)
                if (t.type == "series") put(weekend.key, 300L - i)
                if (t.genre == "Animation" || t.name == "Mad Max: Fury Road") put(kids.key, 200L - i)
            }
            entry(t, lists)
        }
        // A few films whose Best match is saved, so they wear the "● 4K DV" chip.
        val now = System.currentTimeMillis()
        f.bestMatches.value = mapOf(
            "tt15239678" to listOf("4K", "DV"),
            "tt15398776" to listOf("4K", "HDR"),
            "tt9362722" to listOf("1080p"),
            "tt1856101" to listOf("4K", "DV"),
            "tt6751668" to listOf("4K")
        ).entries.associate { (id, labels) ->
            BestMatchCacheDataStore.contentKey("movie", id) to CachedBestMatch(labels, isCached = true, savedAtMs = now)
        }
        val day = 24L * 60 * 60 * 1000
        f.watched.value = (films.take(5) + shows.take(4)).mapIndexed { i, t ->
            WatchedItem(
                contentId = t.id, contentType = t.type, title = t.name,
                season = if (t.type == "series") 1 else null, episode = if (t.type == "series") 4 + i else null,
                watchedAt = now - (i * 6L + 1) * day, poster = SampleArtwork.poster(t.name, t.hue)
            )
        }
        return f
    }

    private fun showLibrary(f: LibraryViewModelTestFixture) {
        compose.setContent {
            CompositionLocalProvider(LocalParentalTitleDialogHost provides {}) {
                FetchTheme { LibraryScreen(viewModel = f.viewModel, onNavigateToDetail = { _, _, _ -> }) }
            }
        }
        settle()
    }

    @Test
    fun watchlist() {
        showLibrary(library())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        shoot("library-1-watchlist")
    }

    @Test
    fun watchlistReadyToPlay() {
        val f = library()
        showLibrary(f)
        compose.runOnUiThread { f.viewModel.onToggleReadyOnly() }
        settle()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        shoot("library-2-ready-to-play")
    }

    @Test
    fun genrePanelOpen() {
        showLibrary(library())
        focus(hasText("Genre", substring = true))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        // Only the open panel lists the genres; no title is named after one.
        waitFor(hasText("Thriller"))
        shoot("library-6-genre-panel")
    }

    @Test
    fun listsAsTiles() {
        showLibrary(library())
        openTab("Lists")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        shoot("library-3-lists")
    }

    @Test
    fun listOpened() {
        showLibrary(library())
        openTab("Lists")
        focus(hasContentDescription("Sci-fi to rewatch", substring = true))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        // The summary names the opened list; the tiles show its name without the count after it.
        waitFor(hasText("Sci-fi to rewatch · ", substring = true))
        settle()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        shoot("library-4-list-opened")
    }

    @Test
    fun history() {
        showLibrary(library())
        openTab("History")
        // History loads off the main thread; wait for its cards before moving onto them. Dune is
        // on both tabs, so Interstellar, saved but never watched, must also be gone.
        waitFor(hasText("Dune: Part Two"))
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(hasText("Interstellar"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        settle()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        shoot("library-5-history")
    }

    @Test
    fun servers() {
        fun preview(t: Title) = MetaPreview(
            id = t.id, type = if (t.type == "movie") ContentType.MOVIE else ContentType.SERIES, name = t.name,
            poster = SampleArtwork.poster(t.name, t.hue), posterShape = PosterShape.POSTER,
            background = null, logo = null, description = null, releaseInfo = t.year, imdbRating = null,
            genres = listOf(t.genre)
        )
        fun row(id: String, name: String, titles: List<Title>, type: ContentType) = CatalogRow(
            addonId = "server.plex", addonName = "Living room Plex", addonBaseUrl = "https://example.invalid",
            catalogId = id, catalogName = name, type = type, items = titles.map(::preview), hasMore = true
        )
        val shelves = listOf(
            ServerShelf("plex:1", "Movies", row = row("movies", "Movies", films.drop(4) + films.take(4), ContentType.MOVIE)),
            ServerShelf("plex:2", "TV Shows", row = row("shows", "TV Shows", shows, ContentType.SERIES))
        )
        val viewModel = mockk<ServersViewModel>(relaxed = true) {
            every { servers } returns MutableStateFlow(ServersUiState())
            every { this@mockk.shelves } returns MutableStateFlow(shelves)
            every { watchedMovieIds } returns MutableStateFlow(emptySet())
            every { watchedSeriesIds } returns MutableStateFlow(emptySet())
            every { cardWidthDp } returns MutableStateFlow(126)
            every { cardCornerRadiusDp } returns MutableStateFlow(12)
            every { focusedShelfKey } returns null
            every { focusedIndexes } returns mutableMapOf()
            every { posterOptions } returns mockk(relaxed = true) {
                every { state } returns MutableStateFlow(com.fetch.tv.ui.components.posteroptions.PosterOptionsState())
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalParentalTitleDialogHost provides {}) {
                FetchTheme {
                    ServersScreen(
                        viewModel = viewModel,
                        onNavigateToDetail = { _, _, _ -> },
                        onNavigateToCatalogSeeAll = { _, _, _ -> },
                        onNavigateToSettings = {}
                    )
                }
            }
        }
        settle()
        shoot("servers-page")
    }

    private fun waitFor(matcher: androidx.compose.ui.test.SemanticsMatcher) {
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openTab(label: String) {
        focus(hasText(label))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        settle()
    }

    private fun focus(matcher: androidx.compose.ui.test.SemanticsMatcher) {
        compose.onAllNodes(matcher, useUnmergedTree = false)[0].requestFocus()
        settle()
    }

    private fun settle() {
        repeat(5) {
            compose.mainClock.advanceTimeBy(800)
            compose.waitForIdle()
        }
    }

    private fun press(keyCode: Int) {
        compose.runOnUiThread {
            compose.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            compose.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
        settle()
    }

    private fun shoot(name: String) {
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            root.draw(canvas)
            // Filter panels are popups in windows of their own: draw each open window over the
            // screen at its place, as the TV composites them.
            for (view in windowRoots()) {
                if (view === root || !view.isShown) continue
                val at = IntArray(2).also(view::getLocationOnScreen)
                canvas.save()
                canvas.translate(at[0].toFloat(), at[1].toFloat())
                view.draw(canvas)
                canvas.restore()
            }
        }
        val out = File(outDir!!, "$name.png")
        out.parentFile?.mkdirs()
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("Wrote $out (${bitmap.width}x${bitmap.height})")
    }

    @Suppress("UNCHECKED_CAST")
    private fun windowRoots(): List<android.view.View> {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        val field = global.getDeclaredField("mViews").apply { isAccessible = true }
        return (field.get(instance) as List<android.view.View>).toList()
    }
}
