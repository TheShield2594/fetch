package com.fetch.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import com.fetch.desktop.AppState
import com.fetch.desktop.data.AddonStore
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.search.SearchTypeFilter
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The Search page over two addons on this machine that both know a title. */
@OptIn(ExperimentalTestApi::class)
class SearchScreenTest {
    private fun manifest(id: String) = """{"id":"$id","name":"$id","version":"1.0.0","resources":["catalog"],"types":["movie","series"],"catalogs":[
        {"type":"movie","id":"m","name":"Movies","extra":[{"name":"search","isRequired":true}]},
        {"type":"series","id":"s","name":"Shows","extra":[{"name":"search","isRequired":true}]}]}"""

    private fun meta(id: String, type: String, name: String) =
        """{"id":"$id","type":"$type","name":"$name","releaseInfo":"2017","description":"A family with secrets, in a small town with a cave."}"""

    /** Held back until the first addon's answers have been looked at. */
    private val secondAnswers = CountDownLatch(1)

    private fun answer(path: String): String? = when {
        "search=twins" in path && "/catalog/movie/" in path ->
            """{"metas":[${meta("local-1", "movie", if (path.startsWith("/one")) "Twins" else "Twins of Evil")}]}"""
        "search=twins" in path -> """{"metas":[]}"""
        "search=down" in path -> null
        path.endsWith("/manifest.json") -> manifest(if (path.startsWith("/one")) "One" else "Two")
        "/catalog/movie/" in path && path.startsWith("/one") -> """{"metas":[${meta("tt0118929", "movie", "Dark City")}]}"""
        "/catalog/series/" in path -> """{"metas":[${meta("tt5753856", "series", "Dark")}]}"""
        "/catalog/" in path -> """{"metas":[]}"""
        else -> null
    }

    @Test
    fun `one list with each title once, its best match on top, narrowed by a filter`() = withAddons { state ->
        waitUntil("the addons are loaded", timeoutMillis = 10_000) { !state.addonsLoading && state.search.canSearch }
        onNode(hasSetTextAction()).performTextInput("dark")
        // The first answers are on screen, not scrolled off above the spinner, while the second addon is still asked.
        waitUntil(timeoutMillis = 10_000) { state.search.results.rows.size == 2 }
        waitForIdle()
        onNode(hasText("TOP RESULT")).assertIsDisplayed()
        onNode(hasText("From One")).assertIsDisplayed()
        assertTrue(state.search.searching)
        secondAnswers.countDown()
        waitUntil("the search is done", timeoutMillis = 10_000) { !state.search.searching }
        waitForIdle()
        onNode(hasText("From One, Two")).assertExists()
        assertEquals(listOf("Dark City", "Dark"), state.search.results.rows.flatMap { row -> row.items.map { it.name } })
        onNode(hasText("In my library")).assertDoesNotExist()
        onNode(hasText("Series") and hasClickAction()).performClick()
        waitUntil(timeoutMillis = 5_000) { state.search.filter == SearchTypeFilter.SERIES }
        assertEquals(listOf("Dark"), state.search.results.rows.flatMap { row -> row.items.map { it.name } })
        onNode(hasText("Dark City")).assertDoesNotExist()
    }

    @Test
    fun `two titles under one id both show, and a failed search says so whatever the filter`() = withAddons { state ->
        fun shows(text: String) = waitUntil("\"$text\" is on screen", timeoutMillis = 10_000) {
            onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
        secondAnswers.countDown()
        waitUntil("the addons are loaded", timeoutMillis = 10_000) { !state.addonsLoading && state.search.canSearch }
        // Something saved, so "In my library" is offered. The test run's profile is shared, so it's taken out again.
        state.setInLocalLibrary(saved, true)
        try {
            state.search.search("twins")
            waitUntil("the search is done", timeoutMillis = 10_000) { !state.search.searching }
            shows("Twins of Evil")
            assertEquals(2, state.search.results.rows.single().items.size)
            state.search.filter = SearchTypeFilter.IN_LIBRARY
            shows("None of these results are in your library.")
            // Again and again: the page was left blank only now and then.
            repeat(15) {
                state.search.search("down")
                waitUntil("the search failed", timeoutMillis = 10_000) { state.search.failed }
                shows("Couldn’t search")
                state.search.search("twins")
                waitUntil("the search is done", timeoutMillis = 10_000) { !state.search.searching }
                shows("None of these results are in your library.")
            }
        } finally {
            state.setInLocalLibrary(saved, false)
        }
    }

    @Test
    fun `a row never holds a key twice`() {
        val keys = rowKeys(listOf("local-1", "local-1", "local-1\n1", "1:local-1", "0:local-1").map { saved.copy(id = it) })
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `an addon taken out takes its results along`() = withAddons { state ->
        secondAnswers.countDown()
        waitUntil("the addons are loaded", timeoutMillis = 10_000) { !state.addonsLoading && state.search.canSearch }
        state.search.search("dark")
        waitUntil("both answered", timeoutMillis = 10_000) { state.search.results.topSources.size == 2 }
        state.removeAddon(state.addons.last())
        waitUntil("only one is left", timeoutMillis = 10_000) { state.search.results.topSources == listOf("One") }
    }

    private val saved = MetaPreview(
        id = "tt0111161", type = ContentType.MOVIE, name = "Saved", poster = null, posterShape = PosterShape.POSTER, background = null,
        logo = null, description = null, releaseInfo = null, imdbRating = null, genres = emptyList()
    )

    private fun withAddons(check: ComposeUiTest.(AppState) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val threads = Executors.newCachedThreadPool()
        server.executor = threads
        server.createContext("/") { exchange ->
            if (exchange.requestURI.path.startsWith("/two/catalog")) secondAnswers.await(20, TimeUnit.SECONDS)
            val body = answer(exchange.requestURI.toString())?.toByteArray()
            exchange.sendResponseHeaders(if (body == null) 404 else 200, body?.size?.toLong() ?: -1)
            body?.let { exchange.responseBody.use { out -> out.write(it) } }
            exchange.close()
        }
        server.start()
        val home = System.getProperty("user.home")
        System.setProperty("user.home", Files.createTempDirectory("search-screen").toString())
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            AddonStore().save(listOf("$base/one", "$base/two"))
            runComposeUiTest {
                lateinit var state: AppState
                setContent {
                    // As in the app: its work comes back to the thread that draws.
                    val scope = rememberCoroutineScope()
                    state = remember { AppState(scope).apply { refreshAddons() } }
                    FetchTheme { Box(Modifier.fillMaxSize().background(FetchPalette.Background)) { SearchScreen(state) } }
                }
                waitForIdle()
                check(state)
            }
        } finally {
            secondAnswers.countDown()
            server.stop(0)
            threads.shutdownNow()
            System.setProperty("user.home", home)
        }
    }
}
