package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FetchKitTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog"],"types":["movie"],
        "catalogs":[{"type":"movie","id":"top","name":"Popular"}]}"""

    private fun kit(scope: TestScope, answer: (String) -> AddonHttpResponse) =
        FetchKit(AddonClient(AddonTransport { url -> answer(url) }), scope, MemoryFiles(), MemorySecrets(), HttpTransport { error("offline") }, "Apple TV")

    @Test
    fun `an installed addon lists its catalogs and loads a page`() {
        val scope = TestScope()
        val kit = kit(scope) { url ->
            if (url.endsWith("manifest.json")) AddonHttpResponse(200, manifest)
            else AddonHttpResponse(200, """{"metas":[{"id":"tt1","type":"movie","name":"One","poster":"https://img.example/1.jpg","releaseInfo":"2024"}]}""")
        }
        var addon: AddonSummary? = null
        kit.install("stremio://addon.example/manifest.json") { result, error -> assertNull(error); addon = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("https://addon.example/manifest.json", addon!!.manifestUrl)
        assertEquals(listOf("Popular"), addon!!.catalogs.map { it.name })

        var page: CatalogPage? = null
        kit.catalog(addon!!.catalogs.single(), skip = 0, genre = null) { result, error -> assertNull(error); page = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("One"), page!!.titles.map { it.name })
        assertEquals("2024", page!!.titles.single().releaseInfo)
        assertEquals(1, page!!.fetched)
    }

    @Test
    fun `a failure completes with its message - a cancelled call not at all`() {
        val scope = TestScope()
        val kit = kit(scope) { AddonHttpResponse(404, "") }
        var message: String? = null
        kit.install("https://addon.example/manifest.json") { result, error -> assertNull(result); message = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("HTTP 404", message)

        var completed = false
        kit.install("https://addon.example/manifest.json") { _, _ -> completed = true }.cancel()
        scope.testScheduler.advanceUntilIdle()
        assertEquals(false, completed)

        var missing: String? = null
        kit.catalog(CatalogSummary("gone", "movie", "top", "Popular"), 0, null) { _, error -> missing = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("That addon isn't installed", missing)
    }

    private val seriesMeta = """{"meta":{"id":"tt9","type":"series","name":"The Show","videos":[
        {"id":"tt9:1:1","title":"Pilot","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z"},
        {"id":"tt9:1:2","title":"","season":1,"episode":2,"released":"2020-01-08T00:00:00.000Z"},
        {"id":"tt9:0:1","title":"Special","season":0,"episode":1}]}}"""

    private val seriesManifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog","meta","stream"],
        "types":["movie","series"],"idPrefixes":["tt"],"catalogs":[{"type":"movie","id":"top","name":"Popular"},
        {"type":"movie","id":"find","name":"Search","extra":[{"name":"search","isRequired":true}]}]}"""

    private fun showKit(scope: TestScope) = kit(scope) { url ->
        when {
            url.endsWith("manifest.json") -> AddonHttpResponse(200, seriesManifest)
            "/meta/" in url -> AddonHttpResponse(200, seriesMeta)
            "/stream/" in url -> AddonHttpResponse(200, """{"streams":[{"name":"1080p","title":"Show.S01E01.mkv","url":"https://cdn.example/1.mkv"},{"name":"Torrent","infoHash":"abc"}]}""")
            "search=" in url -> AddonHttpResponse(200, """{"metas":[{"id":"tt9","type":"series","name":"The Show"}]}""")
            else -> AddonHttpResponse(200, """{"metas":[{"id":"tt1","type":"movie","name":"One"}]}""")
        }
    }

    @Test
    fun `home leaves out search-only catalogs - search uses them`() {
        val scope = TestScope()
        val kit = showKit(scope)
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        var home: List<CatalogRow>? = null
        kit.home { rows, _ -> home = rows }
        var found: List<CatalogRow>? = null
        kit.search("show") { rows, _ -> found = rows }
        scope.testScheduler.advanceUntilIdle()
        // Named as the Android TV names it by default: the type after it, the addon under it.
        assertEquals(listOf("Popular"), home!!.map { it.title })
        assertEquals(listOf("Movie"), home!!.map { it.typeLabel })
        assertEquals(listOf("Example"), home!!.map { it.addonName })
        assertEquals(listOf("The Show"), found!!.single { it.catalog.id == "find" }.items.map { it.name })
    }

    @Test
    fun `a show's seasons - specials last - and its sources with the unplayable ones explained`() {
        val scope = TestScope()
        val kit = showKit(scope)
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        var detail: MetaDetail? = null
        kit.meta("series", "tt9") { result, _ -> detail = result }
        val answers = mutableListOf<AddonStreams>()
        var done = false
        kit.streams("series", "tt9:1:1", onAnswer = { answers += it }, onDone = { done = true })
        scope.testScheduler.advanceUntilIdle()

        assertEquals(listOf("Season 1", "Specials"), detail!!.seasons.map { it.name })
        assertEquals(listOf("Pilot", "Episode 2"), detail!!.seasons.first().episodes.map { it.title })
        assertEquals("2020-01-01", detail!!.seasons.first().episodes.first().released)
        assertTrue(done)
        val streams = answers.single().streams
        assertEquals("https://cdn.example/1.mkv", streams[0].url)
        assertNull(streams[1].url)
        assertEquals("Torrent: needs a debrid addon", streams[1].unplayableReason)
    }

    @Test
    fun `watching an episode to the end makes the next one Next Up`() {
        val scope = TestScope()
        val kit = showKit(scope)
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        kit.meta("series", "tt9") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()

        kit.recordProgress("tt9", "tt9:1:1", positionMs = 600_000, durationMs = 2_400_000)
        val started = kit.continueWatching().single()
        assertEquals("tt9:1:1", started.videoId)
        assertEquals(600L, kit.resumeSeconds("tt9:1:1"))
        assertEquals(0.25, started.fraction)

        kit.recordProgress("tt9", "tt9:1:1", positionMs = 2_350_000, durationMs = 2_400_000)
        val next = kit.continueWatching().single()
        assertTrue(next.upNext)
        assertEquals("tt9:1:2", next.videoId)
        assertEquals("Next Up · S1 E2", next.label)

        kit.hideFromContinueWatching("tt9")
        assertTrue(kit.continueWatching().isEmpty())
    }

    @Test
    fun `a Next Up episode not aired yet shows as upcoming by default - as on the Android TV`() {
        val scope = TestScope()
        val kit = kit(scope) { url ->
            when {
                url.endsWith("manifest.json") -> AddonHttpResponse(200, seriesManifest)
                "/meta/" in url -> AddonHttpResponse(
                    200,
                    """{"meta":{"id":"tt9","type":"series","name":"The Show","videos":[
                    {"id":"tt9:1:1","title":"Pilot","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z","thumbnail":"https://img.example/1.jpg"},
                    {"id":"tt9:1:2","title":"Later","season":1,"episode":2,"released":"2099-01-08T00:00:00.000Z","thumbnail":"https://img.example/2.jpg"}]}}"""
                )
                else -> AddonHttpResponse(200, """{"metas":[]}""")
            }
        }
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        kit.meta("series", "tt9") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()

        kit.recordProgress("tt9", "tt9:1:1", positionMs = 600_000, durationMs = 2_400_000)
        assertEquals("https://img.example/1.jpg", kit.continueWatching().single().thumbnail)

        kit.recordProgress("tt9", "tt9:1:1", positionMs = 2_350_000, durationMs = 2_400_000)
        val next = kit.continueWatching().single()
        assertTrue(next.upNext)
        assertTrue(next.upcoming)
        assertEquals("2099-01-08", next.airDate)
        // The default order keeps it in Continue Watching rather than a row of its own.
        assertTrue(kit.upcomingEpisodes().isEmpty())
    }

    @Test
    fun `progress for a title whose page wasn't opened is ignored`() {
        val kit = kit(TestScope()) { AddonHttpResponse(500, "") }
        kit.recordProgress("tt1", "tt1", positionMs = 600_000, durationMs = 2_400_000)
        assertTrue(kit.continueWatching().isEmpty())
        assertEquals(0L, kit.resumeSeconds("tt1"))
    }

    @Test
    fun `a paired Apple TV takes each profile's addons and Home layout from the website`() {
        val scope = TestScope()
        val files = MemoryFiles()
        val secrets = MemorySecrets()
        secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val website = HttpTransport { request ->
            when (request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"},{"slot":2,"id":"p2","name":"Alex"}]}""")
                "/profiles/p1/addons" -> HttpResponse(200, """{"addons":[{"manifestUrl":"https://addon.example/manifest.json"}],"updatedAt":"x","version":2}""")
                "/profiles/p2/addons" -> HttpResponse(200, """{"addons":[],"version":0}""")
                "/profiles/p1/home-layout" -> HttpResponse(200, """{"rows":[{"key":"addon:org.example:movie:top","title":"Our picks"}],"version":1}""")
                "/profiles/p1/settings/tv", "/profiles/p2/settings/tv" -> HttpResponse(200, """{"settings":{},"version":0}""")
                "/profiles/p2/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, "{}")
            }
        }
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                if (url.endsWith("manifest.json")) AddonHttpResponse(200, manifest)
                else AddonHttpResponse(200, """{"metas":[{"id":"tt1","type":"movie","name":"One"}]}""")
            }),
            scope, files, secrets, website, "Apple TV"
        )
        assertTrue(kit.isPaired)

        var synced: SyncSummary? = null
        kit.sync("1.0") { result, error -> assertNull(error); synced = result }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(synced!!.addonsChanged)
        assertEquals(listOf("Sam", "Alex"), kit.profiles().map { it.name })

        var loaded: List<AddonSummary>? = null
        kit.loadAddons { result, _ -> loaded = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("https://addon.example/manifest.json"), loaded!!.map { it.manifestUrl })

        var home: List<CatalogRow>? = null
        kit.home { result, _ -> home = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("Our picks"), home!!.map { it.title })

        // Alex has no list on the website and none here: the starter list, which isn't sent up.
        assertTrue(kit.openProfile(2))
        kit.loadAddons { result, _ -> loaded = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(2, kit.currentSlot)
        assertTrue(files.values.containsKey("profiles/2/addons.json"))
    }

    @Test
    fun `a profile that reads a locked primary's addons opens with the list held here`() {
        val scope = TestScope()
        val files = MemoryFiles()
        val secrets = MemorySecrets()
        secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        files.values["addons.json"] = """{"addons":[{"manifestUrl":"https://addon.example/manifest.json"}],"agreedVersion":2,"agreedWith":"p1"}"""
        val website = HttpTransport { request ->
            when (request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam","hasPin":true},{"slot":2,"id":"p2","name":"Alex","usesPrimaryAddons":true}]}""")
                "/profiles/p1/addons" -> HttpResponse(401, """{"error":"Profile locked","code":"PROFILE_LOCKED"}""", mapOf("WWW-Authenticate" to "Profile"))
                "/profiles/p2/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/profiles/p2/settings/tv" -> HttpResponse(200, """{"settings":{},"version":0}""")
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, "{}")
            }
        }
        val kit = FetchKit(AddonClient(AddonTransport { AddonHttpResponse(200, manifest) }), scope, files, secrets, website, "Apple TV")
        var synced: SyncSummary? = null
        kit.sync("1.0") { result, _ -> synced = result }
        scope.testScheduler.advanceUntilIdle()
        assertFalse(kit.canOpenProfile(1))
        assertTrue(kit.openProfile(2))

        kit.sync("1.0") { result, error -> assertNull(error); synced = result }
        scope.testScheduler.advanceUntilIdle()
        assertFalse(synced!!.profileGone)
        assertNull(synced!!.error)
        var loaded: List<AddonSummary>? = null
        kit.loadAddons { result, _ -> loaded = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("https://addon.example/manifest.json"), loaded!!.map { it.manifestUrl })
    }

    @Test
    fun `the main profile's PIN entered for its addons syncs them without opening it`() {
        val scope = TestScope()
        val files = MemoryFiles()
        val secrets = MemorySecrets()
        secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        files.values["addons.json"] = """{"addons":[{"manifestUrl":"https://addon.example/manifest.json"}],"agreedVersion":2,"agreedWith":"p1"}"""
        val website = HttpTransport { request ->
            val token = request.headers.entries.firstOrNull { it.key.equals("x-profile-token", ignoreCase = true) }?.value
            when (request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam","hasPin":true},{"slot":2,"id":"p2","name":"Alex","usesPrimaryAddons":true}]}""")
                "/profiles/p1/verify" ->
                    if (request.body!!.contains("\"1234\"")) HttpResponse(200, """{"profileToken":"pt"}""") else HttpResponse(401, """{"error":"Wrong PIN"}""")
                "/profiles/p1/addons" ->
                    if (token == "pt") {
                        HttpResponse(200, """{"addons":[{"manifestUrl":"https://other.example/manifest.json","enabled":true}],"updatedAt":"2026-12-01T00:00:00Z","version":3}""")
                    } else {
                        HttpResponse(401, """{"error":"Profile locked","code":"PROFILE_LOCKED"}""", mapOf("WWW-Authenticate" to "Profile"))
                    }
                "/profiles/p2/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/profiles/p2/settings/tv" -> HttpResponse(200, """{"settings":{},"version":0}""")
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, "{}")
            }
        }
        val kit = FetchKit(AddonClient(AddonTransport { AddonHttpResponse(200, manifest) }), scope, files, secrets, website, "Apple TV")
        var synced: SyncSummary? = null
        kit.sync("1.0") { result, _ -> synced = result }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(kit.openProfile(2))
        kit.sync("1.0") { result, _ -> synced = result }
        scope.testScheduler.advanceUntilIdle()
        // The list held here stays, and the app is told whose PIN would sync it.
        assertTrue(synced!!.addonsNeedPin)
        assertFalse(synced!!.addonsChanged)
        assertEquals("Sam", kit.addonsPinProfile()?.name)

        var unlocked: UnlockResultSummary? = null
        kit.unlockAddons("0000") { result, _ -> unlocked = result }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(unlocked!!.wrongPin)
        kit.unlockAddons("1234") { result, _ -> unlocked = result }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(unlocked!!.opened)
        assertNull(kit.addonsPinProfile())

        kit.sync("1.0") { result, error -> assertNull(error); synced = result }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(synced!!.addonsChanged)
        assertFalse(synced!!.addonsNeedPin)
        assertFalse(synced!!.profileGone)
        var loaded: List<AddonSummary>? = null
        kit.loadAddons { result, _ -> loaded = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("https://other.example/manifest.json"), loaded!!.map { it.manifestUrl })
        // The main profile still asks for its own PIN on the picker.
        assertFalse(kit.canOpenProfile(1))
    }

    @Test
    fun `playback reaches the website and its resume points come back into Continue Watching`() {
        val scope = TestScope()
        val secrets = MemorySecrets()
        secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val sent = mutableListOf<HttpRequest>()
        val website = HttpTransport { request ->
            sent += request
            when (request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"}]}""")
                "/playback" -> HttpResponse(
                    200,
                    """{"playback":[{"id":"pb-1","type":"movie","imdbId":"tt5","progress":40.0,"positionSeconds":1200,"durationSeconds":3000,"pausedAt":"2026-12-14T20:00:00Z","name":"A Film"}]}"""
                )
                "/watch/state" -> HttpResponse(200, """{"movies":[],"episodes":[],"dropped":[]}""")
                // The Apple TV shows no lists: one that fails can't hold its watch state back.
                "/lists" -> HttpResponse(503, """{"error":"Unavailable"}""")
                else -> HttpResponse(200, "{}")
            }
        }
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                when {
                    url.endsWith("manifest.json") -> AddonHttpResponse(200, seriesManifest)
                    "/meta/" in url -> AddonHttpResponse(200, seriesMeta)
                    else -> AddonHttpResponse(200, """{"metas":[]}""")
                }
            }),
            scope, MemoryFiles(), secrets, website, "Apple TV"
        )
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        kit.meta("series", "tt9") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()

        kit.playbackStarted("tt9", "tt9:1:1", positionMs = 0, durationMs = 2_400_000)
        kit.playbackStopped("tt9", "tt9:1:1", positionMs = 2_390_000, durationMs = 2_400_000)
        scope.testScheduler.advanceUntilIdle()
        val stop = sent.single { it.url.endsWith("/scrobble/stop") }
        assertEquals("p1", stop.headers["x-profile-id"])
        assertTrue(stop.body!!.contains("\"progress\":100"), stop.body)
        assertTrue(sent.any { it.url.endsWith("/scrobble/start") })
        // The finish shows here at once.
        assertEquals("tt9:1:2", kit.continueWatching().single { it.contentId == "tt9" }.videoId)

        var changed: Boolean? = null
        kit.refreshWatchState(force = true) { result, error -> assertNull(error); changed = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(true, changed)
        val film = kit.continueWatching().single { it.contentId == "tt5" }
        assertEquals(0.4, film.fraction, 0.001)
        assertEquals(1200L, kit.resumeSeconds("tt5"))
    }

    @Test
    fun `a stop goes to the profile that played even when another opens before it is sent`() {
        val scope = TestScope()
        val secrets = MemorySecrets()
        secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val sent = mutableListOf<HttpRequest>()
        val website = HttpTransport { request ->
            sent += request
            when (request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"},{"slot":2,"id":"p2","name":"Alex"}]}""")
                else -> HttpResponse(200, "{}")
            }
        }
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                when {
                    url.endsWith("manifest.json") -> AddonHttpResponse(200, seriesManifest)
                    "/meta/" in url -> AddonHttpResponse(200, seriesMeta)
                    else -> AddonHttpResponse(200, """{"metas":[]}""")
                }
            }),
            scope, MemoryFiles(), secrets, website, "Apple TV"
        )
        kit.sync("1.0") { _, _ -> }
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        kit.meta("series", "tt9") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()

        kit.playbackStopped("tt9", "tt9:1:1", positionMs = 2_390_000, durationMs = 2_400_000)
        assertTrue(kit.openProfile(2))
        scope.testScheduler.advanceUntilIdle()
        assertEquals("p1", sent.single { it.url.endsWith("/scrobble/stop") }.headers["x-profile-id"])
    }
}
