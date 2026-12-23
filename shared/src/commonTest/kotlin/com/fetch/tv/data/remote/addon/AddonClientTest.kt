package com.fetch.tv.data.remote.addon

import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.AddonResource
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.ContentType
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AddonClientTest {

    private fun addon(name: String, vararg resources: String) = Addon(
        id = name, name = name, version = "1", description = null, logo = null, baseUrl = "https://$name.example",
        resources = resources.map { AddonResource(it, listOf("movie"), null) },
        types = listOf(ContentType.MOVIE), catalogs = emptyList()
    )

    private class Seen(val name: String, val kind: AddonRequestKind, val outcome: AddonRequestOutcome, val error: String?)

    /** Answers by host (the addon's name); records every URL asked for. */
    private class FakeAddons(private val answer: suspend (host: String, url: String) -> AddonHttpResponse) : AddonTransport {
        val urls = mutableListOf<String>()
        override suspend fun get(url: String): AddonHttpResponse {
            urls += url
            return answer(url.removePrefix("https://").substringBefore('.'), url)
        }
    }

    private fun ok(body: String) = AddonHttpResponse(200, body)

    private fun streams(host: String) = ok("""{"streams":[{"name":"$host 1080p","url":"https://cdn.example/$host.mkv"}]}""")

    @Test
    fun `an addon link is normalized and its manifest read`() = runTest {
        val http = FakeAddons { _, _ ->
            ok("""{"id":"org.example","version":"1.0.0","name":"Example","resources":["stream"],"types":["movie"],"catalogs":[]}""")
        }
        val addon = AddonClient(http).fetchAddon("stremio://example.test/manifest.json")
        assertEquals("https://example.test/manifest.json", http.urls.single())
        assertEquals("org.example", addon.id)
        assertEquals("https://example.test", addon.baseUrl)
    }

    @Test
    fun `a link that isn't an addon says so without a request`() = runTest {
        val http = FakeAddons { _, _ -> error("no request expected") }
        val e = assertFailsWith<IllegalArgumentException> { AddonClient(http).fetchAddon("not a link") }
        assertTrue(e.message!!.startsWith("That isn't an addon link"))
        assertTrue(http.urls.isEmpty())
    }

    @Test
    fun `streams - each addon answers - fails - times out or has none - and health is told which`() = runTest {
        val http = FakeAddons { host, _ ->
            when (host) {
                "good" -> streams(host)
                "down" -> AddonHttpResponse(503, "busy")
                "empty" -> ok("""{"streams":[]}""")
                else -> { delay(60_000); streams(host) }
            }
        }
        val seen = mutableListOf<Seen>()
        val client = AddonClient(http).apply { health = AddonRequestObserver { n, k, o, _, e -> seen += Seen(n, k, o, e) } }
        val results = client.streams(listOf(addon("good", "stream"), addon("down", "stream"), addon("empty", "stream"), addon("slow", "stream"), addon("meta", "meta")), "movie", "tt1")

        assertEquals(listOf("good", "down", "empty", "slow"), results.map { it.addon.name })
        assertEquals("good 1080p", results[0].streams.single().name)
        assertEquals(listOf(null, "HTTP 503", null, "Timed out"), results.map { it.error })
        assertEquals(
            mapOf("good" to AddonRequestOutcome.SUCCESS, "down" to AddonRequestOutcome.ERROR, "empty" to AddonRequestOutcome.EMPTY, "slow" to AddonRequestOutcome.TIMEOUT),
            seen.associate { it.name to it.outcome }
        )
        assertTrue(seen.all { it.kind == AddonRequestKind.STREAM })
    }

    @Test
    fun `streams as answered come fastest first - the stuck one cut off at the timeout`() = runTest {
        val delays = mapOf("fast" to 0L, "slow" to 300L, "stuck" to 5_000L)
        val http = FakeAddons { host, _ -> delay(delays.getValue(host)); streams(host) }
        val answers = AddonClient(http).streamsAsAnswered(listOf(addon("stuck", "stream"), addon("slow", "stream"), addon("fast", "stream")), "movie", "tt1", timeoutMs = 1_000).toList()
        assertEquals(listOf("fast", "slow", "stuck"), answers.map { it.addon.name })
        assertEquals("Timed out", answers.last().error)
        assertEquals("fast 1080p", answers.first().streams.single().name)
    }

    @Test
    fun `streams as answered tell health how each addon did`() = runTest {
        val http = FakeAddons { host, _ ->
            when (host) {
                "good" -> streams(host)
                "down" -> AddonHttpResponse(503, "busy")
                "empty" -> ok("""{"streams":[]}""")
                else -> { delay(60_000); streams(host) }
            }
        }
        val seen = mutableListOf<Seen>()
        val client = AddonClient(http).apply { health = AddonRequestObserver { n, k, o, _, e -> seen += Seen(n, k, o, e) } }
        client.streamsAsAnswered(listOf(addon("good", "stream"), addon("down", "stream"), addon("empty", "stream"), addon("slow", "stream")), "movie", "tt1").toList()
        assertEquals(
            mapOf("good" to AddonRequestOutcome.SUCCESS, "down" to AddonRequestOutcome.ERROR, "empty" to AddonRequestOutcome.EMPTY, "slow" to AddonRequestOutcome.TIMEOUT),
            seen.associate { it.name to it.outcome }
        )
        assertEquals(4, seen.size)
    }

    @Test
    fun `a catalog cut off by its row's deadline is a timeout - one left behind is not noted`() = runTest {
        val http = FakeAddons { _, _ -> delay(60_000); ok("""{"metas":[]}""") }
        val seen = mutableListOf<Seen>()
        val client = AddonClient(http).apply { health = AddonRequestObserver { n, k, o, _, e -> seen += Seen(n, k, o, e) } }
        val catalog = CatalogDescriptor(type = ContentType.MOVIE, id = "top", name = "Top")
        assertNull(withTimeoutOrNull(1_000) { client.catalog(addon("slow", "catalog"), catalog) })
        assertEquals(listOf(AddonRequestOutcome.TIMEOUT), seen.map { it.outcome })

        val left = launch { client.catalog(addon("slow", "catalog"), catalog) }
        delay(10)
        left.cancelAndJoin()
        assertEquals(1, seen.size)
    }

    @Test
    fun `a 204 has no body to read`() = runTest {
        val http = FakeAddons { _, _ -> AddonHttpResponse(204, "") }
        assertEquals("Empty response", AddonClient(http).streams(listOf(addon("a", "stream")), "movie", "tt1").single().error)
    }

    @Test
    fun `subtitles keep their addon - a broken addon or a non-link adds nothing`() = runTest {
        val http = FakeAddons { host, _ ->
            if (host == "broken") ok("nope")
            else ok("""{"subtitles":[{"id":"1","lang":"ENG","url":"https://cdn.example/$host.srt"},{"id":"2","lang":"fre","url":"not-a-link"}]}""")
        }
        val subs = AddonClient(http).subtitlesBySource(listOf(addon("opensubs", "subtitles"), addon("broken", "subtitles"), addon("subdl", "subtitles")), "movie", "tt1")
        assertEquals(
            listOf(SourcedSubtitle("eng", "https://cdn.example/opensubs.srt", "opensubs"), SourcedSubtitle("eng", "https://cdn.example/subdl.srt", "subdl")),
            subs
        )
    }

    @Test
    fun `meta falls through to the next addon - null when none has it`() = runTest {
        val http = FakeAddons { host, _ ->
            when (host) {
                "broken" -> AddonHttpResponse(500, "")
                "missing" -> ok("""{}""")
                else -> ok("""{"meta":{"id":"tt1","type":"movie","name":"The Film"}}""")
            }
        }
        val client = AddonClient(http)
        assertEquals("The Film", client.meta(listOf(addon("broken", "meta"), addon("missing", "meta"), addon("cinemeta", "meta")), "movie", "tt1")?.name)
        assertNull(client.meta(listOf(addon("broken", "meta"), addon("missing", "meta")), "movie", "tt1"))
    }

    @Test
    fun `a catalog page sends its filters and skip - and health hears of it`() = runTest {
        val http = FakeAddons { _, _ -> ok("""{"metas":[{"id":"tt1","type":"movie","name":"One"},{"id":"","type":"movie","name":"No id"}]}""") }
        val seen = mutableListOf<Seen>()
        val client = AddonClient(http).apply { health = AddonRequestObserver { n, k, o, _, e -> seen += Seen(n, k, o, e) } }
        val catalog = CatalogDescriptor(type = ContentType.MOVIE, id = "top", name = "Top")
        val page = client.catalog(addon("cinemeta", "catalog"), catalog, skip = 100, extra = mapOf("genre" to "Action"))
        assertEquals(listOf("tt1"), page.map { it.id })
        assertEquals("https://cinemeta.example/catalog/movie/top/genre=Action&skip=100.json", http.urls.single())
        assertEquals(AddonRequestKind.CATALOG to AddonRequestOutcome.SUCCESS, seen.single().let { it.kind to it.outcome })
    }
}
