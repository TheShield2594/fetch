package com.fetch.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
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
import com.fetch.tv.domain.search.SearchTypeFilter
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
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
        path.endsWith("/manifest.json") -> manifest(if (path.startsWith("/one")) "One" else "Two")
        "/catalog/movie/" in path && path.startsWith("/one") -> """{"metas":[${meta("tt0118929", "movie", "Dark City")}]}"""
        "/catalog/series/" in path -> """{"metas":[${meta("tt5753856", "series", "Dark")}]}"""
        "/catalog/" in path -> """{"metas":[]}"""
        else -> null
    }

    @Test
    fun `one list with each title once, its best match on top, narrowed by a filter`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val threads = Executors.newCachedThreadPool()
        server.executor = threads
        server.createContext("/") { exchange ->
            if (exchange.requestURI.path.startsWith("/two/catalog")) secondAnswers.await(20, TimeUnit.SECONDS)
            val body = answer(exchange.requestURI.path)?.toByteArray()
            exchange.sendResponseHeaders(if (body == null) 404 else 200, body?.size?.toLong() ?: -1)
            body?.let { exchange.responseBody.use { out -> out.write(it) } }
            exchange.close()
        }
        server.start()
        val home = System.getProperty("user.home")
        System.setProperty("user.home", Files.createTempDirectory("search-screen").toString())
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            AddonStore().save(listOf("$base/one", "$base/two"))
            val state = AppState(scope).apply { refreshAddons() }
            runComposeUiTest {
                setContent {
                    FetchTheme { Box(Modifier.fillMaxSize().background(FetchPalette.Background)) { SearchScreen(state) } }
                }
                waitUntil(timeoutMillis = 10_000) { !state.addonsLoading && state.search.canSearch }
                onNode(hasSetTextAction()).performTextInput("dark")
                // The first answers are on screen, not scrolled off above the spinner, while the second addon is still asked.
                waitUntil(timeoutMillis = 10_000) { state.search.results.rows.size == 2 }
                waitForIdle()
                onNode(hasText("TOP RESULT")).assertIsDisplayed()
                onNode(hasText("From One")).assertIsDisplayed()
                assertTrue(state.search.searching)
                secondAnswers.countDown()
                waitUntil(timeoutMillis = 10_000) { !state.search.searching }
                waitForIdle()
                onNode(hasText("From One, Two")).assertExists()
                assertEquals(listOf("Dark City", "Dark"), state.search.results.rows.flatMap { row -> row.items.map { it.name } })
                onNode(hasText("In my library")).assertDoesNotExist()
                onNode(hasText("Series") and hasClickAction()).performClick()
                waitUntil(timeoutMillis = 5_000) { state.search.filter == SearchTypeFilter.SERIES }
                assertEquals(listOf("Dark"), state.search.results.rows.flatMap { row -> row.items.map { it.name } })
                onNode(hasText("Dark City")).assertDoesNotExist()
            }
        } finally {
            scope.cancel()
            secondAnswers.countDown()
            server.stop(0)
            threads.shutdownNow()
            System.setProperty("user.home", home)
        }
    }
}
