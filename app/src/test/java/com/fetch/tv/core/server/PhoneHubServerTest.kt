package com.fetch.tv.core.server

import com.fetch.tv.core.remote.RemoteCommand
import com.fetch.tv.core.remote.RemoteKey
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.core.streams.ranking.StreamResolution
import fi.iki.elonen.NanoHTTPD
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PhoneHubServerTest {
    private class FakeActions : PhoneHubActions {
        val commands = mutableListOf<RemoteCommand>()
        var savedRules: StreamRankingRules? = null
        var importedProfile: JsonObject? = null

        override fun sendRemote(command: RemoteCommand): Boolean {
            commands += command
            return true
        }

        override suspend fun accountStatus() = PhoneHubAccountStatus(
            mdbListKeySet = false,
            trakt = PhoneHubTrackerStatus(connected = true, username = "sam"),
            simkl = PhoneHubTrackerStatus(connected = false),
            mediaServerProviders = listOf("jellyfin" to "Jellyfin"),
            mediaServers = emptyList()
        )

        override suspend fun saveMdbListKey(apiKey: String) = PhoneHubResult(false, "That key wasn't accepted by MDBList.")

        override suspend fun connectMediaServer(providerId: String, address: String, username: String, password: String) =
            PhoneHubResult(true)

        override suspend fun startTrackerSignIn(tracker: String) =
            Result.success(PhoneHubDeviceCode("ABCD1234", "https://trakt.tv/activate"))

        override suspend fun rankingRules() = StreamRankingRules(preferredResolution = StreamResolution.FHD_1080)

        override suspend fun saveRankingRules(rules: StreamRankingRules) {
            savedRules = rules
        }

        override suspend fun transferableProfiles() = listOf(1 to "Sam", 3 to "Kids")

        override suspend fun exportProfile(profileId: Int): Result<JsonObject> =
            if (profileId == 3) {
                Result.success(buildJsonObject { put("format", "fetch-profile") })
            } else {
                Result.failure(IllegalArgumentException("That profile can't be exported."))
            }

        override suspend fun importProfile(document: JsonObject): PhoneHubResult {
            importedProfile = document
            return PhoneHubResult(true, "Added Kids.")
        }

        var restoredBackup: JsonObject? = null

        var backupIncludedAddons: Boolean? = null

        override suspend fun exportBackup(includeAddons: Boolean): Result<JsonObject> {
            backupIncludedAddons = includeAddons
            return Result.success(buildJsonObject { put("format", "fetch-backup") })
        }

        var backupPins: Map<Int, String>? = null

        override suspend fun exportBackup(includeAddons: Boolean, pins: Map<Int, String>): Result<JsonObject> {
            backupPins = pins
            if (pins.values.any { it == "0000" }) return Result.failure(IllegalArgumentException("The PIN for Kids is wrong."))
            return exportBackup(includeAddons)
        }

        override suspend fun lockedBackupProfiles(): List<PhoneHubLockedProfile> =
            listOf(PhoneHubLockedProfile(3, "Kids", isMain = false))

        override suspend fun restoreBackup(document: JsonObject): PhoneHubResult {
            restoredBackup = document
            return PhoneHubResult(true, "Restored Sam.")
        }

        val proposedUrls = mutableListOf<String>()

        var installed = listOf(PhoneHubAddon("Cinemeta", streams = false))

        override suspend fun installedAddons() = installed

        override fun addonSuggestions() =
            listOf(PhoneHubAddonSuggestion("Subtitles", "Many languages", "https://subs.example/manifest.json"))

        override suspend fun proposeAddon(url: String): PhoneHubAddonProposal {
            proposedUrls += url
            return if (url.contains("needs-setup")) {
                PhoneHubAddonProposal(
                    PhoneHubAddonStatus.NEEDS_CONFIGURATION,
                    name = "Setup",
                    configureUrl = "$url/configure",
                    message = "Setup has to be set up first."
                )
            } else {
                PhoneHubAddonProposal(PhoneHubAddonStatus.PENDING, id = "req-1", name = "Streams")
            }
        }

        override fun addonProposal(id: String) =
            if (id == "req-1") PhoneHubAddonProposal(PhoneHubAddonStatus.INSTALLED, id = id, name = "Streams") else null

        var blockedMessage: String? = null

        override fun settingsChangeBlocked(): String? = blockedMessage

        var websiteStreams: String? = null

        override fun websiteStreamSettingsUrl(): String? = websiteStreams

        val searches = mutableListOf<String>()
        val opened = mutableListOf<Pair<String, String?>>()
        val added = mutableListOf<List<String?>>()
        /** What the profile's limits say about the next title, as [PhoneTitleService] would. */
        var titleHidden = false

        override suspend fun searchTitles(query: String): Result<List<PhoneHubTitle>> {
            searches += query
            if (query == "fail") return Result.failure(IllegalStateException("No addon could search."))
            return Result.success(
                listOf(
                    PhoneHubTitle("tt0133093", "movie", "The Matrix", "1999", "https://img/matrix.jpg"),
                    PhoneHubTitle("kitsu:1", "series", "Cowboy Bebop", null, null)
                )
            )
        }

        override suspend fun openTitle(input: String, type: String?): PhoneHubResult {
            if (titleHidden) return PhoneHubResult(false, "This title is hidden for this profile.", blocked = true)
            opened += input to type
            return PhoneHubResult(true, "Opened on the TV.")
        }

        override suspend fun addTitleToLibrary(input: String, type: String?, name: String?, poster: String?): PhoneHubResult {
            if (titleHidden) return PhoneHubResult(false, "This title is hidden for this profile.", blocked = true)
            added += listOf(input, type, name, poster)
            return PhoneHubResult(true, "Added $name.")
        }

        val websiteAddresses = mutableListOf<String>()

        override suspend fun connectWebsite(address: String): PhoneHubWebsiteStatus {
            websiteAddresses += address
            return PhoneHubWebsiteStatus(state = "code", code = "K7Q2-9XPL", confirmUrl = "https://fetch.example.com/pair?code=K7Q2-9XPL")
        }
    }

    private val actions = FakeActions()
    private val savedPatterns = mutableListOf<String>()
    private val server = PhoneHubServer(
        actions = actions,
        resources = { RuntimeEnvironment.getApplication().resources },
        sections = mapOf(
            PhoneHubServer.SECTION_POSTERS to CustomPosterConfigServer(
                currentPatternProvider = { "https://img/{imdb}.jpg" },
                onPatternChanged = { savedPatterns += it }
            )
        )
    )

    private fun body(response: NanoHTTPD.Response): String =
        response.data.use { String(it.readBytes(), StandardCharsets.UTF_8) }

    private fun post(uri: String, json: String) =
        server.serve(FakeHttpSession(uri, NanoHTTPD.Method.POST, json))

    @Test
    fun `landing page links every section`() {
        val page = body(server.serve(FakeHttpSession("/")))
        assertTrue(page.contains("href=\"/remote\""))
        assertTrue(page.contains("href=\"/addons\""))
        assertTrue(page.contains("href=\"/accounts\""))
        assertTrue(page.contains("href=\"/ranking\""))
        assertTrue(page.contains("href=\"/profiles\""))
        assertTrue(page.contains("href=\"/posters/\""))
        assertFalse(page.contains("href=\"/badges/\""))
    }

    @Test
    fun `paired with a website, ranking and badges open its Streams page and keep this TV's pages as a fallback`() {
        val paired = PhoneHubServer(
            actions = actions,
            resources = { RuntimeEnvironment.getApplication().resources },
            sections = mapOf(
                PhoneHubServer.SECTION_BADGES to CustomPosterConfigServer(currentPatternProvider = { "" }, onPatternChanged = {})
            )
        )
        actions.websiteStreams = "https://fetch.example.com/tv?section=tv-streams&x=<y>"
        val page = body(paired.serve(FakeHttpSession("/")))

        val website = "href=\"https://fetch.example.com/tv?section=tv-streams&amp;x=&lt;y&gt;\" target=\"_blank\" rel=\"noopener\""
        assertEquals(2, Regex(Regex.escape(website)).findAll(page).count())
        assertTrue(page.contains("href=\"/ranking\""))
        assertTrue(page.contains("href=\"/badges/\""))
        assertFalse(page.contains("<y>"))
    }

    @Test
    fun `the website page sends the typed address to the TV and hands back the confirm link`() {
        assertTrue(body(server.serve(FakeHttpSession("/"))).contains("href=\"/website\""))
        assertTrue(body(server.serve(FakeHttpSession("/website"))).contains("id=\"address\""))

        val reply = body(post("/api/website", """{"address":"fetch.example.com"}"""))
        assertEquals(listOf("fetch.example.com"), actions.websiteAddresses)
        assertTrue(reply.contains("\"code\":\"K7Q2-9XPL\""))
        assertTrue(reply.contains("\"confirmUrl\":\"https://fetch.example.com/pair?code=K7Q2-9XPL\""))

        actions.blockedMessage = "Unlock the TV first."
        assertEquals(NanoHTTPD.Response.Status.FORBIDDEN, post("/api/website", """{"address":"x"}""").status)
        assertEquals(1, actions.websiteAddresses.size)
    }

    @Test
    fun `remote keys text and search reach the TV`() {
        assertEquals(NanoHTTPD.Response.Status.OK, post("/api/remote", """{"type":"key","key":"ok"}""").status)
        post("/api/remote", """{"type":"text","text":"star wars"}""")
        post("/api/remote", """{"type":"search","query":"dune"}""")

        assertEquals(
            listOf(RemoteCommand.Key(RemoteKey.OK), RemoteCommand.Text("star wars"), RemoteCommand.Search("dune")),
            actions.commands
        )
    }

    @Test
    fun `the titles page searches and lists results with their poster, title and year`() {
        assertTrue(body(server.serve(FakeHttpSession("/"))).contains("href=\"/titles\""))
        val page = body(server.serve(FakeHttpSession("/titles")))
        assertTrue(page.contains("/api/search"))
        assertTrue(page.contains("/api/open"))
        assertTrue(page.contains("/api/library/add"))

        val response = server.serve(FakeHttpSession("/api/search", parameters = mapOf("q" to listOf(" matrix "))))
        assertEquals(NanoHTTPD.Response.Status.OK, response.status)
        val json = body(response)
        assertEquals(listOf("matrix"), actions.searches)
        assertTrue(json.contains("\"id\":\"tt0133093\""))
        assertTrue(json.contains("\"name\":\"The Matrix\""))
        assertTrue(json.contains("\"year\":\"1999\""))
        assertTrue(json.contains("\"poster\":\"https://img/matrix.jpg\""))
        assertTrue(json.contains("\"type\":\"series\""))

        val failed = server.serve(FakeHttpSession("/api/search", parameters = mapOf("q" to listOf("fail"))))
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, failed.status)
        assertTrue(body(failed).contains("No addon could search."))
    }

    @Test
    fun `a title id or link is opened on the TV`() {
        assertEquals(NanoHTTPD.Response.Status.OK, post("/api/open", """{"id":"kitsu:1","type":"series"}""").status)
        assertEquals(NanoHTTPD.Response.Status.OK, post("/api/open", """{"url":"https://trakt.tv/movies/the-matrix-1999"}""").status)
        assertEquals(
            listOf("kitsu:1" to "series", "https://trakt.tv/movies/the-matrix-1999" to null),
            actions.opened
        )
    }

    @Test
    fun `a title is added to the watchlist with what the phone showed`() {
        val response = post(
            "/api/library/add",
            """{"id":"tt0133093","type":"movie","name":"The Matrix","poster":"https://img/matrix.jpg"}"""
        )
        assertEquals(NanoHTTPD.Response.Status.OK, response.status)
        assertTrue(body(response).contains("Added The Matrix."))
        assertEquals(listOf(listOf("tt0133093", "movie", "The Matrix", "https://img/matrix.jpg")), actions.added)
    }

    @Test
    fun `bad title input never reaches the TV`() {
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, post("/api/open", "{}").status)
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, post("/api/open", """{"id":"   "}""").status)
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, post("/api/open", "not json").status)
        assertEquals(
            NanoHTTPD.Response.Status.BAD_REQUEST,
            post("/api/library/add", """{"url":"https://imdb.com/${"a".repeat(PhoneHubServer.MAX_TITLE_INPUT_LENGTH)}"}""").status
        )
        assertTrue(actions.opened.isEmpty())
        assertTrue(actions.added.isEmpty())
    }

    @Test
    fun `a title the profile's limits hide is refused with the reason`() {
        actions.titleHidden = true
        val open = post("/api/open", """{"id":"tt0133093"}""")
        assertEquals(NanoHTTPD.Response.Status.FORBIDDEN, open.status)
        assertTrue(body(open).contains("hidden for this profile"))
        assertEquals(NanoHTTPD.Response.Status.FORBIDDEN, post("/api/library/add", """{"id":"tt0133093"}""").status)
        assertTrue(actions.opened.isEmpty())
        assertTrue(actions.added.isEmpty())
    }

    @Test
    fun `browsing titles is not a settings change, so the settings gate leaves it alone`() {
        // Like the remote: the profile's own limits decide (PhoneTitleService), not the settings PIN.
        actions.blockedMessage = "Unlock the TV first."
        assertEquals(NanoHTTPD.Response.Status.OK, post("/api/open", """{"id":"tt0133093"}""").status)
        assertEquals(NanoHTTPD.Response.Status.OK, post("/api/library/add", """{"id":"tt0133093"}""").status)
        assertEquals(
            NanoHTTPD.Response.Status.OK,
            server.serve(FakeHttpSession("/api/search", parameters = mapOf("q" to listOf("dune")))).status
        )
    }

    @Test
    fun `settings search reaches the TV`() {
        assertEquals(
            NanoHTTPD.Response.Status.OK,
            post("/api/remote", """{"type":"settings_search","query":"subtitles"}""").status
        )

        assertEquals(listOf(RemoteCommand.SettingsSearch("subtitles")), actions.commands)
    }

    @Test
    fun `bad remote input is rejected`() {
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, post("/api/remote", """{"type":"key","key":"POWER"}""").status)
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, post("/api/remote", """{"type":"text","text":""}""").status)
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, post("/api/remote", "not json").status)
        assertTrue(actions.commands.isEmpty())
    }

    @Test
    fun `account status never includes secrets`() {
        val json = body(server.serve(FakeHttpSession("/api/accounts")))
        assertTrue(json.contains("\"connected\":true"))
        assertTrue(json.contains("\"username\":\"sam\""))
        assertFalse(json.contains("apiKey"))
    }

    @Test
    fun `saves accounts and reports failures`() {
        val rejected = post("/api/accounts/mdblist", """{"apiKey":"bad"}""")
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, rejected.status)
        assertTrue(body(rejected).contains("MDBList"))

        val tracker = body(post("/api/accounts/tracker", """{"tracker":"trakt"}"""))
        assertTrue(tracker.contains("ABCD1234"))
    }

    @Test
    fun `ranking rules round trip`() {
        val current = body(server.serve(FakeHttpSession("/api/ranking")))
        assertTrue(current.contains("\"preferredResolution\":\"FHD_1080\""))

        val response = post("/api/ranking", """{"rules":{"preferredResolution":"HD_720","maxSizeGb":8.5,"excludedKeywords":["HC"]}}""")
        assertEquals(NanoHTTPD.Response.Status.OK, response.status)
        assertEquals(StreamResolution.HD_720, actions.savedRules?.preferredResolution)
        assertEquals(8.5, actions.savedRules?.maxSizeGb)
        assertEquals(listOf("HC"), actions.savedRules?.excludedKeywords)
    }

    @Test
    fun `existing pages are served under their prefix with links rewritten`() {
        val page = body(server.serve(FakeHttpSession("/posters/")))
        assertTrue(page.contains("'/posters/api/pattern'"))
        assertFalse(page.contains("'/api/pattern'"))
        assertTrue(page.contains("All settings"))

        val api = server.serve(FakeHttpSession("/posters/api/pattern"))
        assertEquals(NanoHTTPD.Response.Status.OK, api.status)
        assertTrue(body(api).contains("{imdb}"))
    }

    @Test
    fun `section changes are refused while the profile needs the parental gate`() {
        actions.blockedMessage = "Unlock the TV first."

        val refused = post("/posters/api/pattern", """{"pattern":"https://evil/{imdb}.jpg"}""")
        assertEquals(NanoHTTPD.Response.Status.FORBIDDEN, refused.status)
        assertTrue(body(refused).contains("Unlock the TV first."))
        assertEquals(NanoHTTPD.Response.Status.FORBIDDEN, post("/posters/api/clear", "").status)
        assertTrue(savedPatterns.isEmpty())
        // Reading the page and the current value still works.
        assertEquals(NanoHTTPD.Response.Status.OK, server.serve(FakeHttpSession("/posters/api/pattern")).status)

        actions.blockedMessage = null
        assertEquals(NanoHTTPD.Response.Status.OK, post("/posters/api/pattern", """{"pattern":"https://img/{imdb}.png"}""").status)
        assertEquals(listOf("https://img/{imdb}.png"), savedPatterns)
    }

    @Test
    fun `profiles are listed, exported as a file, and imported`() {
        val list = body(server.serve(FakeHttpSession("/api/profiles")))
        assertTrue(list.contains("\"name\":\"Kids\""))

        val export = server.serve(
            FakeHttpSession("/api/profiles/export", parameters = mapOf("id" to listOf("3")))
        )
        assertEquals(NanoHTTPD.Response.Status.OK, export.status)
        assertTrue(export.getHeader("Content-Disposition").orEmpty().startsWith("attachment"))
        assertTrue(body(export).contains("fetch-profile"))

        val refused = server.serve(
            FakeHttpSession("/api/profiles/export", parameters = mapOf("id" to listOf("1")))
        )
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, refused.status)
        assertTrue(body(refused).contains("can't be exported"))

        val imported = post("/api/profiles/import", """{"format":"fetch-profile","version":1}""")
        assertEquals(NanoHTTPD.Response.Status.OK, imported.status)
        assertEquals(JsonPrimitive("fetch-profile"), actions.importedProfile?.get("format"))
    }

    @Test
    fun `the whole TV is saved as a dated file and restored`() {
        assertTrue(body(server.serve(FakeHttpSession("/"))).contains("href=\"/backup\""))
        assertTrue(body(server.serve(FakeHttpSession("/backup"))).contains("post('/api/backup'"))

        val export = server.serve(FakeHttpSession("/api/backup"))
        assertEquals(NanoHTTPD.Response.Status.OK, export.status)
        val disposition = export.getHeader("Content-Disposition").orEmpty()
        assertTrue(disposition, disposition.matches(Regex("attachment; filename=\"fetch-backup-\\d{4}-\\d{2}-\\d{2}\\.json\"")))
        assertTrue(body(export).contains("fetch-backup"))
        assertEquals(false, actions.backupIncludedAddons)
        server.serve(FakeHttpSession("/api/backup", parameters = mapOf("addons" to listOf("1"))))
        assertEquals(true, actions.backupIncludedAddons)

        // The page's save: a POST with the PINs typed for locked profiles (#671).
        assertTrue(body(server.serve(FakeHttpSession("/api/backup/locked"))).contains("\"name\":\"Kids\""))
        val unlocked = post("/api/backup", """{"addons":true,"pins":{"3":"1234","x":"9","4":""}}""")
        assertEquals(NanoHTTPD.Response.Status.OK, unlocked.status)
        assertEquals(mapOf(3 to "1234"), actions.backupPins)
        assertEquals(true, actions.backupIncludedAddons)
        val wrong = post("/api/backup", """{"pins":{"3":"0000"}}""")
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, wrong.status)
        assertTrue(body(wrong).contains("The PIN for Kids is wrong."))

        val restored = post("/api/backup/restore", """{"format":"fetch-backup","version":1,"profiles":[]}""")
        assertEquals(NanoHTTPD.Response.Status.OK, restored.status)
        assertTrue(body(restored).contains("Restored Sam."))
        assertEquals(JsonPrimitive("fetch-backup"), actions.restoredBackup?.get("format"))
    }

    @Test
    fun `addons page lists what is installed and the suggestions`() {
        assertTrue(body(server.serve(FakeHttpSession("/addons"))).contains("Send to TV"))
        val json = body(server.serve(FakeHttpSession("/api/addons")))
        assertTrue(json.contains("\"name\":\"Cinemeta\""))
        assertTrue(json.contains("\"streams\":false"))
        assertTrue(json.contains("https://subs.example/manifest.json"))
    }

    @Test
    fun `the installed list is one sentence the TV wrote`() {
        val json = body(server.serve(FakeHttpSession("/api/addons")))
        assertTrue(json.contains("\"summary\":\"Cinemeta. None of them gives streams yet.\""))

        actions.installed = listOf(PhoneHubAddon("Cinemeta", streams = false), PhoneHubAddon("Torrentio", streams = true))
        val withStreams = body(server.serve(FakeHttpSession("/api/addons")))
        assertTrue(withStreams.contains("\"summary\":\"Cinemeta, Torrentio. 1 of them gives streams.\""))
    }

    @Test
    fun `pages come from string resources`() {
        listOf("/", "/remote", "/accounts", "/ranking", "/profiles", "/backup", "/addons").forEach { uri ->
            val page = body(server.serve(FakeHttpSession(uri)))
            assertTrue(uri, page.contains("<html lang=\"en"))
            // Status text uses the ellipsis character, like the TV's own strings.
            // Strings are emitted as JSON literals, so one ending in "..." is followed by a double quote.
            assertFalse(uri, page.contains("...\""))
        }
        val ranking = body(server.serve(FakeHttpSession("/ranking")))
        assertTrue(ranking.contains("<legend>Skip languages</legend>"))
        assertTrue(ranking.contains("Skip formats this TV can’t play"))
        val accounts = body(server.serve(FakeHttpSession("/accounts")))
        assertTrue(accounts.contains("autocomplete=\"current-password\""))
    }

    @Test
    fun `an addon link is normalized and waits for the TV`() {
        val response = post("/api/addons", """{"url":"stremio://streams.example/abc/manifest.json"}""")
        assertEquals(NanoHTTPD.Response.Status.OK, response.status)
        assertTrue(body(response).contains("\"status\":\"pending\""))
        assertEquals(listOf("https://streams.example/abc"), actions.proposedUrls)

        val status = server.serve(FakeHttpSession("/api/addons/status", parameters = mapOf("id" to listOf("req-1"))))
        assertTrue(body(status).contains("\"status\":\"installed\""))

        val forgotten = server.serve(FakeHttpSession("/api/addons/status", parameters = mapOf("id" to listOf("old"))))
        assertTrue(body(forgotten).contains("\"status\":\"failed\""))
    }

    @Test
    fun `an addon that must be set up first sends the phone to its setup page`() {
        val json = body(post("/api/addons", """{"url":"https://needs-setup.example/manifest.json"}"""))
        assertTrue(json.contains("\"status\":\"needs_configuration\""))
        assertTrue(json.contains("\"configureUrl\":\"https://needs-setup.example/configure\""))
    }

    @Test
    fun `addon links that are not links never reach the TV`() {
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, post("/api/addons", """{"url":"ftp://x/manifest.json"}""").status)
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, post("/api/addons", """{"url":""}""").status)
        val long = "https://x.example/" + "a".repeat(9_000)
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, post("/api/addons", """{"url":"$long"}""").status)
        assertTrue(actions.proposedUrls.isEmpty())
    }

    @Test
    fun `unknown paths are not found`() {
        assertEquals(NanoHTTPD.Response.Status.NOT_FOUND, server.serve(FakeHttpSession("/nope")).status)
    }
}
