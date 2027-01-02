package com.fetch.desktop.website

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.create
import com.fetch.tv.data.website.api.FetchWebsiteException
import com.fetch.tv.data.website.api.WebsiteAddon
import com.fetch.tv.data.website.api.WebsiteHomeRow
import com.fetch.tv.data.website.api.WebsiteParental
import com.fetch.tv.data.website.api.WebsiteProfile
import com.fetch.tv.data.website.api.WebsiteProfileLockedException
import com.fetch.tv.data.website.api.WebsiteSession
import com.fetch.desktop.addons.SyncCatalogItem
import com.fetch.desktop.addons.SyncHomeCatalogPayload
import com.fetch.desktop.data.DesktopProfile
import com.fetch.desktop.data.ProfileLimits
import com.fetch.desktop.parental.PinGate
import com.fetch.desktop.sync.RemoteAddon
import com.fetch.desktop.sync.RemoteProfile
import com.fetch.desktop.sync.RemoteSharedSettings
import com.fetch.desktop.tracking.FakeHttp
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FetchWebsiteSyncTest {
    private fun paired(fake: FakeHttp, now: () -> Long = { 0L }): FetchWebsiteState {
        val store = WebsiteStore(File(Files.createTempDirectory("web").toFile(), "website.json"))
        store.save(WebsiteFile(WebsiteSession("http://web.test", "tok", "PC")))
        return FetchWebsiteState(store, fake.client, now)
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    // --- Mappings ---

    @Test
    fun `the website's profiles replace the ones here, with its locks and limits`() {
        val local = listOf(
            DesktopProfile(1, "Me", "#1E88E5", pinHash = "local-hash"),
            DesktopProfile(2, "Kid", "#43A047", pinHash = "kid-hash", limits = ProfileLimits(dailyMinutes = 60)),
            DesktopProfile(3, "Guest", "#FB8C00")
        )
        val remote = listOf(
            WebsiteProfile(1, "p-main", "Me", hasPin = false, avatarColorHex = "#E53935"),
            WebsiteProfile(
                2, "p-kid", "Kiddo", hasPin = true, usesPrimaryAddons = true,
                parental = WebsiteParental(isKidsProfile = true, maxRating = "PARENTAL_GUIDANCE", allowUnrated = false)
            ),
            WebsiteProfile(4, "p-new", "New", hasPin = true)
        )
        val merged = FetchWebsiteMappings.mergeProfiles(local, remote)
        assertEquals(listOf(1, 2, 4), merged.map { it.id })
        val (me, kid, new) = merged
        // The website says the main profile has no PIN: the copy here goes.
        assertNull(me.pinHash)
        assertFalse(me.isLocked)
        // An old bright colour arrives in its muted shade.
        assertEquals("#9A3F36", me.colorHex)
        // Locked there, with a PIN here: unlocks offline, no online check needed.
        assertEquals("kid-hash", kid.pinHash)
        assertFalse(kid.serverLocked)
        assertEquals("Kiddo", kid.name)
        // A kids profile follows the website's rules, or the TV's defaults until it holds some.
        assertEquals(com.fetch.tv.core.parental.KidsRules.Default, kid.kidsRules)
        assertNull(me.kidsRules)
        assertNull(new.kidsRules)
        val ruled = com.fetch.tv.core.parental.KidsRules(dailyMinutes = 45, hardStop = true)
        val again = FetchWebsiteMappings.mergeProfiles(merged, remote.map { if (it.slot == 2) it.copy(parental = it.parental.copy(kidsRules = ruled)) else it })
        assertEquals(ruled, again.first { it.id == 2 }.kidsRules)
        assertEquals(ProfileLimits(maxRating = "PARENTAL_GUIDANCE", allowUnrated = false, dailyMinutes = 60, kidsProfile = true), kid.limits)
        // Locked there, never unlocked here: checked online.
        assertTrue(new.serverLocked)
        assertNull(new.pinHash)
    }

    @Test
    fun `an unknown rating from the website is read as the strictest`() {
        val limits = FetchWebsiteMappings.limits(ProfileLimits(), WebsiteParental(maxRating = "SOMETHING_NEW", allowUnrated = true))
        assertEquals("ALL_AGES", limits.maxRating)
        assertTrue(limits.allowUnrated)
        assertEquals(ProfileLimits(), FetchWebsiteMappings.limits(ProfileLimits(maxRating = "TEENS"), WebsiteParental()))
    }

    @Test
    fun `a profile is sent as the TV sends it, without anything the website can't draw`() {
        val body = FetchWebsiteMappings.toWebsiteBody(
            RemoteProfile(2, "Kid", "#43A047", usesPrimaryAddons = false, avatarId = "catalog-7", profileBackgroundId = "bg/../x"),
            ProfileLimits(maxRating = "TEENS", allowUnrated = false, kidsProfile = true)
        )
        assertEquals("Kid", body["name"]!!.jsonPrimitive.content)
        assertEquals("#43A047", body["avatarColorHex"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, body["avatarId"])
        assertEquals(JsonNull, body["profileBackgroundId"])
        assertEquals("false", body["usesPrimaryAddons"]!!.jsonPrimitive.content)
        val parental = body["parental"]!!.jsonObject
        assertEquals("TEENS", parental["maxRating"]!!.jsonPrimitive.content)
        assertEquals("false", parental["allowUnrated"]!!.jsonPrimitive.content)
        assertEquals("true", parental["isKidsProfile"]!!.jsonPrimitive.content)

        val primary = FetchWebsiteMappings.toWebsiteBody(RemoteProfile(1, "Me", "#1E88E5", usesPrimaryAddons = false, avatarId = "fetch:fox"), ProfileLimits())
        assertEquals("fetch:fox", primary["avatarId"]!!.jsonPrimitive.content)
        assertFalse("usesPrimaryAddons" in primary)
        assertEquals(JsonNull, primary["parental"]!!.jsonObject["maxRating"])
    }

    @Test
    fun `addons travel as manifest addresses and come back as base URLs`() {
        val remote = FetchWebsiteMappings.toRemoteAddons(
            listOf(
                WebsiteAddon("https://a.example/manifest.json", enabled = true),
                WebsiteAddon("https://b.example/conf/manifest.json?key=1", enabled = false, name = " ")
            )
        )
        assertEquals(listOf(RemoteAddon("https://a.example", 0, true), RemoteAddon("https://b.example/conf?key=1", 1, false)), remote)
        val sent = FetchWebsiteMappings.toWebsiteAddons(listOf(RemoteAddon("https://b.example/conf?key=1", 1, false, "Mine"), RemoteAddon("https://a.example/", 0)))
        assertEquals(
            listOf(WebsiteAddon("https://a.example/manifest.json"), WebsiteAddon("https://b.example/conf/manifest.json?key=1", false, "Mine")),
            sent
        )
    }

    @Test
    fun `Home rows only the website places keep their place, as do switched-off addons' rows`() {
        val payload = SyncHomeCatalogPayload(
            items = listOf(
                SyncCatalogItem("com.b", "series", "top", enabled = false, order = 1),
                SyncCatalogItem("com.a", "movie", "top", order = 0, customTitle = "Films"),
                SyncCatalogItem("", "", "", order = 2, isCollection = true, collectionId = "c 1")
            )
        )
        val remote = listOf(
            WebsiteHomeRow("continue-watching", source = "builtin"),
            WebsiteHomeRow("addon:com.off:movie:new", hidden = true),
            WebsiteHomeRow("addon:com.gone:movie:new"),
            WebsiteHomeRow("list:l1")
        )
        val rows = FetchWebsiteMappings.toWebsiteRows(payload, remote, installedAddonIds = setOf("com.a", "com.b", "com.off"))
        assertEquals(
            listOf("continue-watching", "addon:com.off:movie:new", "addon:com.a:movie:top", "list:l1", "addon:com.b:series:top", "collection:c%201"),
            rows.map { it.key }
        )
        assertEquals("Films", rows.first { it.key == "addon:com.a:movie:top" }.title)
        assertTrue(rows.first { it.key == "addon:com.b:series:top" }.hidden)
        assertNull(rows.first().source)
    }

    @Test
    fun `the website's Home order becomes the payload, keeping titles from here`() {
        val local = SyncHomeCatalogPayload(
            hideUnreleasedContent = true,
            items = listOf(SyncCatalogItem("com.a", "movie", "top", customTitle = "Films"))
        )
        val rows = listOf(
            WebsiteHomeRow("list:l1"),
            WebsiteHomeRow("collection:c%201", hidden = true),
            WebsiteHomeRow("addon:com.a:movie:top"),
            WebsiteHomeRow("addon:com.new:series:popular%3Aall")
        )
        val payload = FetchWebsiteMappings.fromWebsiteRows(rows, local)
        assertTrue(payload.hideUnreleasedContent)
        assertEquals(
            listOf(
                SyncCatalogItem("", "", "", enabled = false, order = 0, isCollection = true, collectionId = "c 1"),
                SyncCatalogItem("com.a", "movie", "top", order = 1, customTitle = "Films"),
                SyncCatalogItem("com.new", "series", "popular:all", order = 2)
            ),
            payload.items
        )
    }

    @Test
    fun `built-in rows go only to a website that lists them, and come from it once arranged`() {
        fun builtIn(key: String, enabled: Boolean = true) = SyncCatalogItem("", "", "", enabled = enabled, builtIn = key)
        val payload = SyncHomeCatalogPayload(
            items = listOf(builtIn("builtin_watchlist", enabled = false), builtIn("builtin_new_episodes"), SyncCatalogItem("com.a", "movie", "top"))
                .mapIndexed { i, item -> item.copy(order = i) }
        )
        val older = listOf(WebsiteHomeRow("builtin:continue_watching"), WebsiteHomeRow("addon:com.a:movie:top"))
        assertEquals(older, FetchWebsiteMappings.mergeWebsiteRows(older, payload, older, setOf("com.a")))
        val current = older + WebsiteHomeRow("builtin:watchlist", placed = false)
        val merged = FetchWebsiteMappings.mergeWebsiteRows(current, payload, current, setOf("com.a"))
        assertTrue(merged.first { it.key == "builtin:watchlist" }.hidden)
        assertFalse(merged.any { it.key == "builtin:new_episodes" })
        assertEquals(listOf("com.a"), FetchWebsiteMappings.fromWebsiteRows(current, payload).items.map { it.addonId })
        val down = FetchWebsiteMappings.fromWebsiteRows(merged, SyncHomeCatalogPayload()).items.first { it.builtIn.isNotEmpty() }
        assertEquals("builtin_watchlist" to false, down.builtIn to down.enabled)
    }

    @Test
    fun `a catalog row renamed on the website or another device is renamed here`() {
        val local = SyncHomeCatalogPayload(items = listOf(SyncCatalogItem("com.a", "movie", "top", customTitle = "Films")))
        val renamed = FetchWebsiteMappings.fromWebsiteRows(
            listOf(WebsiteHomeRow("addon:com.a:movie:top", title = "Movies", defaultTitle = "Popular")), local
        )
        assertEquals("Movies", renamed.items.single().customTitle)
        val reset = FetchWebsiteMappings.fromWebsiteRows(
            listOf(WebsiteHomeRow("addon:com.a:movie:top", title = "Popular", defaultTitle = "Popular")), local
        )
        assertEquals("", reset.items.single().customTitle)
        val older = FetchWebsiteMappings.fromWebsiteRows(listOf(WebsiteHomeRow("addon:com.a:movie:top", title = "Popular")), local)
        assertEquals("Films", older.items.single().customTitle)
    }

    // --- Transport ---

    private val profilesJson =
        """{"profiles":[{"slot":1,"id":"p-main","name":"Me"},{"slot":2,"id":"p-kid","name":"Kid","hasPin":true}]}"""

    private val lockedJson = """{"error":"Profile PIN verification required","code":"profile_verification_required"}"""

    @Test
    fun `a locked profile has nothing to read until its PIN brings a token, which expires`() = runBlocking {
        var now = 0L
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/profiles/p-kid/verify" -> 200 to """{"profileToken":"pt-1"}"""
                "/profiles/p-kid/addons" ->
                    if (request.header("x-profile-token") == "pt-1") 200 to """{"addons":[{"manifestUrl":"https://a.example/manifest.json"}],"updatedAt":"2026-01-01T00:00:00Z"}"""
                    else 403 to lockedJson
                else -> 404 to "{}"
            }
        }
        val website = paired(fake) { now }
        assertNull(website.sync.addons(2))

        assertEquals(PinGate.Result.Ok, website.verifyPin(2, "1234"))
        assertEquals("""{"pin":"1234"}""", fake.sent.last().body)
        val unlocked = website.sync.addons(2)!!
        assertTrue(unlocked.everSet)
        assertEquals(listOf("https://a.example"), unlocked.addons.map { it.url })

        // The TV's eleven hours, then the PIN is needed again.
        now = FetchWebsiteState.PROFILE_TOKEN_TTL_MS + 1
        assertNull(website.profileToken("p-kid"))
        assertNull(website.sync.addons(2))
    }

    @Test
    fun `a wrong PIN and a lockout are answers, and a profile without a PIN has nothing to check`() = runBlocking {
        var answer = 401 to """{"error":"Incorrect PIN"}"""
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/profiles/p-kid/verify" -> answer
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        assertEquals(PinGate.Result.Wrong("Incorrect PIN"), website.verifyPin(2, "0000"))
        answer = 429 to """{"error":"Too many incorrect attempts. Try again later.","retryAfterSec":120}"""
        assertEquals(PinGate.Result.Locked(120), website.verifyPin(2, "0000"))
        assertNull(website.verifyPin(1, "0000"))
        assertNull(website.profileToken("p-kid"))
    }

    @Test
    fun `a locked profile's list asks for its PIN, then loads with the token`() = runBlocking {
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/profiles/p-kid/verify" -> 200 to """{"profileToken":"pt-9"}"""
                "/stremio/list/l1" ->
                    if (request.header("x-profile-token") == "pt-9") 200 to """{"metas":[{"id":"tt1","type":"movie","name":"One"}]}"""
                    else 403 to lockedJson
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        try {
            website.listItems(2, "l1", listOf("movie"))
            fail("expected the profile to be locked")
        } catch (e: WebsiteProfileLockedException) {
            assertEquals(2, e.slot)
            assertEquals("Kid", e.profileName)
        }
        website.verifyPin(2, "1234")
        assertEquals(listOf("tt1"), website.listItems(2, "l1", listOf("movie")).map { it.id })
    }

    @Test
    fun `settings are written into the website's blob with its version, once more after a race`() = runBlocking {
        var version = 3
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/profiles/p-main/settings/tv" -> when (request.method) {
                    "GET" -> 200 to """{"settings":{"version":1,"features":{"tv_only":{"k":{"type":"int","value":1}}}},"version":$version}"""
                    else -> if (request.header("If-Match") == "\"3\"") {
                        version = 4
                        412 to """{"error":"changed"}"""
                    } else {
                        200 to """{"settings":{},"version":5}"""
                    }
                }
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        assertNotNull(website.sync.pushSharedSettings(1, RemoteSharedSettings(showPosterLabels = false)))
        val puts = fake.sent.filter { it.request.method == "PUT" }
        assertEquals(listOf("\"3\"", "\"4\""), puts.map { it.request.header("If-Match") })
        val features = json(puts.last().body)["settings"]!!.jsonObject["features"]!!.jsonObject
        // The TV's own keys are kept; only the changed one is set.
        assertEquals(1, features["tv_only"]!!.jsonObject.size)
        assertEquals("false", features["layout_settings"]!!.jsonObject["poster_labels_enabled"]!!.jsonObject["value"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a settings push says when nothing was written`() = runBlocking {
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/profiles/p-kid/settings/tv" -> 403 to lockedJson
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        website.sync.profiles()
        // Locked, and a slot with no website profile: a pending change must stay pending.
        assertNull(website.sync.pushSharedSettings(2, RemoteSharedSettings(showPosterLabels = false)))
        assertNull(website.sync.pushSharedSettings(9, RemoteSharedSettings(showPosterLabels = false)))
        assertTrue(fake.sent.none { it.request.method == "PUT" })
    }

    @Test
    fun `a settings push keeps what the website changed since the last sync`() = runBlocking {
        val rules = com.fetch.tv.core.streams.ranking.StreamRankingRules()
        val synced = RemoteSharedSettings(theme = "DARK", rankingRules = rules)
        val base = com.fetch.desktop.sync.SyncSettingsBlob.sharedSlice(com.fetch.desktop.sync.SyncSettingsBlob.withSharedSettings(null, synced))
        // Since then the website changed the ranking rules and the theme.
        val websiteRules = rules.copy(preferHdr = false)
        val stored = com.fetch.desktop.sync.SyncSettingsBlob.withSharedSettings(null, synced.copy(theme = "OCEAN", rankingRules = websiteRules))
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/profiles/p-main/settings/tv" -> if (request.method == "GET") 200 to """{"settings":$stored,"version":3}""" else 200 to """{"settings":{},"version":4}"""
                else -> 404 to "{}"
            }
        }
        val sync = paired(fake).sync
        val asked = mutableListOf<String>()

        // Nothing changed here: nothing is sent.
        val unchanged = sync.pushSharedSettings(1, synced) { id -> asked += id; base }!!
        assertEquals(listOf("p-main"), asked)
        assertEquals("p-main", unchanged.profileId)
        assertTrue(fake.sent.none { it.request.method == "PUT" })

        // Only the poster labels changed here: they go, the website's theme and rules stay.
        val result = sync.pushSharedSettings(1, synced.copy(showPosterLabels = false)) { base }!!
        val sent = com.fetch.desktop.sync.SyncSettingsBlob.sharedSettings(json(fake.sent.single { it.request.method == "PUT" }.body)["settings"]!!.jsonObject)
        assertEquals("OCEAN", sent.theme)
        assertEquals(websiteRules, sent.rankingRules)
        assertEquals(false, sent.showPosterLabels)
        assertEquals(false, com.fetch.desktop.sync.SyncSettingsBlob.sharedSettings(result.base).showPosterLabels)
    }

    // --- API keys ---

    private fun keysFake(stored: String, onPut: (okhttp3.Request) -> Pair<Int, String> = { 200 to """{"keys":{},"version":9}""" }) = FakeHttp { request ->
        when (request.url.encodedPath) {
            "/devices/me/profiles" -> 200 to profilesJson
            "/profiles/p-main/provider-keys" -> if (request.method == "GET") 200 to stored else onPut(request)
            else -> 404 to "{}"
        }
    }

    @Test
    fun `a new computer takes the website's API keys and sends nothing`() = runBlocking {
        val fake = keysFake("""{"keys":{"tmdb_api_key":"t","mdblist_api_key":"m","tv_only_key":"x"},"readable":true,"version":2}""")
        val merged = paired(fake).sync.syncProviderKeys(1, { emptyMap() }) { null }!!.merged
        assertEquals(mapOf("tmdb_api_key" to "t", "mdblist_api_key" to "m"), merged.local)
        assertTrue(fake.sent.none { it.request.method == "PUT" })
    }

    @Test
    fun `a key typed here is saved on the website beside the keys only a TV has`() = runBlocking {
        val fake = keysFake("""{"keys":{"tv_only_key":"x"},"readable":true,"version":2}""")
        val merged = paired(fake).sync.syncProviderKeys(1, { mapOf("tmdb_api_key" to "mine") }) { emptyMap() }!!.merged
        assertEquals(mapOf("tmdb_api_key" to "mine"), merged.local)
        val put = fake.sent.single { it.request.method == "PUT" }
        assertEquals("\"2\"", put.request.header("If-Match"))
        assertEquals(json("""{"keys":{"tv_only_key":"x","tmdb_api_key":"mine"}}"""), json(put.body))
    }

    @Test
    fun `a save that races another device merges again on the newer keys`() = runBlocking {
        var gets = 0
        var puts = 0
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/profiles/p-main/provider-keys" -> when {
                    request.method == "GET" && ++gets == 1 -> 200 to """{"keys":{},"version":3}"""
                    request.method == "GET" -> 200 to """{"keys":{"mdblist_api_key":"theirs"},"version":4}"""
                    ++puts == 1 -> 412 to """{"code":"version_conflict","version":4}"""
                    else -> 200 to """{"keys":{},"version":5}"""
                }
                else -> 404 to "{}"
            }
        }
        val merged = paired(fake).sync.syncProviderKeys(1, { mapOf("tmdb_api_key" to "mine") }) { emptyMap() }!!.merged
        assertEquals(mapOf("tmdb_api_key" to "mine", "mdblist_api_key" to "theirs"), merged.local)
        val sent = fake.sent.filter { it.request.method == "PUT" }
        assertEquals(listOf("\"3\"", "\"4\""), sent.map { it.request.header("If-Match") })
        assertEquals(json("""{"keys":{"tmdb_api_key":"mine","mdblist_api_key":"theirs"}}"""), json(sent.last().body))
    }

    @Test
    fun `the last-synced keys are looked up for the website profile the sync is for`() = runBlocking {
        val fake = keysFake("""{"keys":{},"readable":true,"version":2}""")
        val asked = mutableListOf<String>()
        val result = paired(fake).sync.syncProviderKeys(1, { mapOf("tmdb_api_key" to "mine") }) { id -> asked += id; null }!!
        assertEquals(listOf("p-main"), asked)
        assertEquals("p-main", result.profileId)
        assertEquals(mapOf("tmdb_api_key" to "mine"), result.read)
    }

    @Test
    fun `a website from before it kept API keys is left alone`() = runBlocking {
        val fake = FakeHttp { request ->
            if (request.url.encodedPath == "/devices/me/profiles") 200 to profilesJson else 404 to """{"error":"Not found"}"""
        }
        assertNull(paired(fake).sync.syncProviderKeys(1, { mapOf("tmdb_api_key" to "mine") }) { null })
        assertTrue(fake.sent.none { it.request.method == "PUT" })
    }

    @Test
    fun `a Home layout the website never had is given this computer's`() = runBlocking {
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/profiles/p-main/home-layout" ->
                    if (request.method == "GET") 200 to """{"rows":[{"key":"continue-watching","source":"builtin"}],"version":0}"""
                    else 200 to """{"rows":[],"version":1}"""
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        val local = SyncHomeCatalogPayload(items = listOf(SyncCatalogItem("com.a", "movie", "top")))
        assertNull(website.sync.pullHomeLayout(1, local, setOf("com.a")))
        val put = fake.sent.single { it.request.method == "PUT" }
        assertEquals("\"0\"", put.request.header("If-Match"))
        val rows = json(put.body)["rows"]!!.jsonArray.map { it.jsonObject["key"]!!.jsonPrimitive.content }
        assertEquals(listOf("continue-watching", "addon:com.a:movie:top"), rows)
        assertFalse("source" in json(put.body)["rows"]!!.jsonArray[0].jsonObject)
    }

    @Test
    fun `profiles go to their slots, and the sync is reported`() = runBlocking {
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/devices/me/profiles/1" -> 200 to """{"profile":{"slot":1,"id":"p-main","name":"Me"}}"""
                "/devices/me/profiles/2" -> 200 to """{"profile":{"slot":2,"id":"p-kid","name":"Kiddo","hasPin":true}}"""
                "/devices/me/report" -> 204 to ""
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        website.rememberProfileToken("p-kid", "kid-token")
        website.sync.pushProfiles(listOf(DesktopProfile(1, "Me", "#1E88E5"), DesktopProfile(2, "Kiddo", "#43A047", usesPrimaryAddons = false)))
        val kid = fake.sent.single { it.request.url.encodedPath == "/devices/me/profiles/2" }
        assertEquals("PUT", kid.request.method)
        assertEquals("Kiddo", json(kid.body)["name"]!!.jsonPrimitive.content)
        assertEquals("false", json(kid.body)["usesPrimaryAddons"]!!.jsonPrimitive.content)
        assertFalse("pin" in json(kid.body))
        assertEquals("Kiddo", website.profileFor(2)!!.name)

        website.sync.report(IllegalStateException("boom"))
        val report = json(fake.sent.last().body)
        assertEquals("desktop", report["flavor"]!!.jsonPrimitive.content)
        assertEquals("false", report["ok"]!!.jsonPrimitive.content)
        assertEquals("boom", report["error"]!!.jsonPrimitive.content)
        assertNull(fake.sent.last().request.header("x-profile-id"))

        // Naming the profile the sync was for, so the website can tell it is open here.
        website.sync.report(null, slot = 2)
        assertEquals("/devices/me/report", fake.sent.last().request.url.encodedPath)
        assertEquals("p-kid", fake.sent.last().request.header("x-profile-id"))
    }

    @Test
    fun `a pushed profile names the one in use here, and carries a locked profile's own token`() = runBlocking {
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/devices/me/profiles/1" -> 200 to """{"profile":{"slot":1,"id":"p-main","name":"Me"}}"""
                "/devices/me/profiles/2" -> 200 to """{"profile":{"slot":2,"id":"p-kid","name":"Kiddo","hasPin":true}}"""
                "/devices/me/profiles/3" -> 201 to """{"profile":{"slot":3,"id":"p-new","name":"New"}}"""
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        website.rememberProfileToken("p-kid", "kid-token")
        website.rememberProfileToken("p-main", "main-token")
        website.sync.pushProfiles(
            listOf(DesktopProfile(1, "Me", "#1E88E5"), DesktopProfile(2, "Kiddo", "#43A047"), DesktopProfile(3, "New", "#E53935")),
            actingSlot = 1
        )
        fun put(slot: Int) = fake.sent.single { it.request.url.encodedPath == "/devices/me/profiles/$slot" }.request
        assertEquals("p-main", put(2).header("x-profile-id"))
        assertEquals("main-token", put(2).header("x-profile-token"))
        assertEquals("kid-token", put(2).header("x-target-profile-token"))
        assertEquals("p-main", put(3).header("x-profile-id"))
        assertEquals("main-token", put(3).header("x-profile-token"))
        assertNull(put(3).header("x-target-profile-token"))
        assertEquals("New", website.profileFor(3)!!.name)
    }

    @Test
    fun `a profile the website won't add from a kids profile fails the push, after the rest have gone`() = runBlocking {
        val refused = """{"error":"Switch to a grown-up's profile","code":"parental_authority_required"}"""
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/devices/me/profiles/1" -> 200 to """{"profile":{"slot":1,"id":"p-main","name":"Mine"}}"""
                "/devices/me/profiles/2" -> 200 to """{"profile":{"slot":2,"id":"p-kid","name":"Kid","hasPin":true}}"""
                "/devices/me/profiles/3" -> 403 to refused
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        val failure = runCatching {
            website.sync.pushProfiles(
                listOf(DesktopProfile(3, "New", "#E53935"), DesktopProfile(1, "Mine", "#1E88E5")),
                actingSlot = 2
            )
        }.exceptionOrNull()
        assertTrue((failure as FetchWebsiteException).needsParentalAuthority)
        assertEquals("Mine", website.profileFor(1)!!.name)
        assertNull(website.profiles.firstOrNull { it.slot == 3 })
    }

    @Test
    fun `collections the website never had read as none, so this computer's go up`() = runBlocking {
        var updatedAt = "null"
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/collections" -> 200 to """{"collections":[{"id":"c"}],"updatedAt":$updatedAt}"""
                else -> 404 to "{}"
            }
        }
        val remote = paired(fake).sync.collections(1)
        assertNull(remote.pull())
        assertEquals("p-main", fake.sent.last().request.header("x-profile-id"))
        updatedAt = "\"2026-01-01T00:00:00Z\""
        assertEquals(1, remote.pull()!!.size)
    }

    @Test
    fun `a push over a TV's newer save merges with it instead of replacing it`() = runBlocking {
        // The website holds version 2: the TV added X after this computer pulled version 1.
        var stored = """[{"id":"y","title":"Y"}]"""
        var version = 1
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profilesJson
                request.url.encodedPath != "/collections" -> 404 to "{}"
                request.method == "GET" ->
                    200 to """{"collections":$stored,"updatedAt":"2026-01-01T00:00:00Z","version":$version}"""
                request.header("If-Match") != "\"$version\"" -> 412 to """{"code":"version_conflict","version":$version}"""
                else -> {
                    val buffer = okio.Buffer().also { request.body!!.writeTo(it) }
                    stored = (kotlinx.serialization.json.Json.parseToJsonElement(buffer.readUtf8()) as JsonObject)["collections"].toString()
                    version += 1
                    200 to """{"collections":$stored,"updatedAt":"2026-01-02T00:00:00Z","version":$version}"""
                }
            }
        }
        val remote = paired(fake).sync.collections(1)
        remote.pull()
        remote.agree()
        stored = """[{"id":"y","title":"Y"},{"id":"x","title":"X"}]"""
        version = 2

        val edited = kotlinx.serialization.json.Json.parseToJsonElement("""[{"id":"y","title":"Y renamed"}]""") as JsonArray
        assertEquals(WebsitePush.MERGED, remote.push(edited))

        assertEquals("""[{"id":"y","title":"Y renamed"},{"id":"x","title":"X"}]""", stored)
        assertEquals(3, version)

        // Pushed again before the merged list was pulled: X is still not taken for removed here.
        assertEquals(WebsitePush.MERGED, remote.push(edited))
        assertEquals("""[{"id":"y","title":"Y renamed"},{"id":"x","title":"X"}]""", stored)
    }

    @Test
    fun `an edit here brings in folders the website removed meanwhile, rather than restoring them`() = runBlocking {
        // As the website's editor saves them: without the fields the apps always write.
        var stored = """[{"id":"x","title":"X","folders":[]},{"id":"y","title":"Y","folders":[]}]"""
        var version = 1
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profilesJson
                request.url.encodedPath != "/collections" -> 404 to "{}"
                request.method == "GET" ->
                    200 to """{"collections":$stored,"updatedAt":"2026-01-01T00:00:00Z","version":$version}"""
                request.header("If-Match") != "\"$version\"" -> 412 to """{"code":"version_conflict","version":$version}"""
                else -> {
                    stored = (Json.parseToJsonElement(body(request)) as JsonObject)["collections"].toString()
                    version += 1
                    200 to """{"collections":$stored,"updatedAt":"2026-01-02T00:00:00Z","version":$version}"""
                }
            }
        }
        val dir = java.nio.file.Files.createTempDirectory("collections-website").toFile()
        try {
            val remote = paired(fake).sync.collections(1)
            val http = okhttp3.OkHttpClient()
            val state = com.fetch.desktop.collections.CollectionsState(
                this,
                com.fetch.desktop.collections.CollectionsStore.inProfile(dir),
                com.fetch.desktop.collections.CollectionSourceResolver(
                    addons = { emptyList() },
                    addonClient = AddonClient.create(http),
                    tmdb = com.fetch.tv.data.collections.TmdbCollectionSources(com.fetch.desktop.tmdb.TmdbClient(http, apiKey = { null })),
                    tmdbLanguage = { "en" },
                    trakt = { _, _, _, _, _, _ -> null },
                    localLists = { emptyList() }
                ),
                addons = { emptyList() },
                pushDelayMs = 0,
                website = { remote }
            )
            state.sync(remote)
            assertEquals(listOf("x", "y"), state.collections.map { it.id })

            stored = """[{"id":"y","title":"Y","folders":[]}]"""
            version = 2
            state.setPinned("y", true)
            kotlinx.coroutines.withTimeout(10_000) {
                while (remote.pendingRevision() != null || state.collections.size != 1) kotlinx.coroutines.delay(10)
            }
            assertEquals(listOf("y"), state.collections.map { it.id })
            assertTrue(state.collections.single().pinToTop)
            assertEquals(1, Json.parseToJsonElement(stored).jsonArray.size)

            // And removing the last one on the website empties this computer too.
            stored = "[]"
            version += 1
            val now = version
            state.sync(remote)
            assertTrue(state.collections.isEmpty())
            assertEquals(now, version)
        } finally {
            dir.deleteRecursively()
        }
    }

    // --- Pushes based on what was last agreed (#1522), kept until the website takes them (#1523) ---

    private fun body(request: okhttp3.Request): String = okio.Buffer().also { request.body!!.writeTo(it) }.readUtf8()

    @Test
    fun `an addon push is based on the list last pulled, and merges into a TV's newer save`() = runBlocking {
        var stored = """[{"manifestUrl":"https://a.example/manifest.json"},{"manifestUrl":"https://b.example/manifest.json"}]"""
        var version = 1
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profilesJson
                request.url.encodedPath != "/profiles/p-main/addons" -> 404 to "{}"
                request.method == "GET" -> 200 to """{"addons":$stored,"updatedAt":"2026-01-01T00:00:00Z","version":$version}"""
                request.header("If-Match") != "\"$version\"" -> 412 to """{"code":"version_conflict","addons":$stored,"version":$version}"""
                else -> {
                    stored = json(body(request))["addons"].toString()
                    version += 1
                    200 to """{"addons":$stored,"updatedAt":"2026-01-02T00:00:00Z","version":$version}"""
                }
            }
        }
        val sync = paired(fake).sync
        sync.addons(1)
        sync.agreeAddons(1)
        // Since: a TV added C and switched B off; here, A was removed and D added after B.
        stored = """[{"manifestUrl":"https://a.example/manifest.json"},{"manifestUrl":"https://b.example/manifest.json","enabled":false},""" +
            """{"manifestUrl":"https://c.example/manifest.json"}]"""
        version = 2

        val pushed = sync.pushAddons(1) { agreed -> com.fetch.desktop.sync.SyncMerge.addonsToPush(listOf("https://b.example", "https://d.example"), agreed) }

        assertEquals(WebsitePush.MERGED, pushed)
        val puts = fake.sent.filter { it.request.method == "PUT" }
        assertEquals(listOf("\"1\"", "\"2\""), puts.map { it.request.header("If-Match") })
        val saved = FetchWebsiteMappings.toRemoteAddons(Json.decodeFromString<List<WebsiteAddon>>(stored))
        assertEquals(listOf("https://b.example", "https://d.example", "https://c.example"), saved.map { it.url })
        // B: switched off on the TV and left alone here, so it stays off.
        assertEquals(listOf(false, true, true), saved.map { it.enabled })
        assertEquals(3, version)
    }

    @Test
    fun `an addon push with nothing changed elsewhere goes as the next version`() = runBlocking {
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profilesJson
                request.method == "GET" -> 200 to """{"addons":[{"manifestUrl":"https://a.example/manifest.json"}],"updatedAt":"2026-01-01T00:00:00Z","version":4}"""
                else -> 200 to """{"addons":[{"manifestUrl":"https://b.example/manifest.json"}],"updatedAt":"2026-01-02T00:00:00Z","version":5}"""
            }
        }
        val sync = paired(fake).sync
        sync.addons(1)
        sync.agreeAddons(1)
        assertEquals(WebsitePush.SENT, sync.pushAddons(1) { listOf(RemoteAddon("https://b.example", 0)) })
        assertEquals("\"4\"", fake.sent.last().request.header("If-Match"))
        // The next one is based on what the website saved.
        sync.pushAddons(1) { agreed -> assertEquals(listOf("https://b.example"), agreed.map { it.url }); agreed }
        assertEquals("\"5\"", fake.sent.last().request.header("If-Match"))
    }

    @Test
    fun `a list read but not taken here isn't what the next push is based on`() = runBlocking {
        var version = 1
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profilesJson
                request.method == "GET" -> 200 to """{"addons":[{"manifestUrl":"https://a.example/manifest.json"}],"updatedAt":"2026-01-01T00:00:00Z","version":$version}"""
                else -> 200 to """{"addons":[],"updatedAt":"2026-01-02T00:00:00Z","version":${version + 1}}"""
            }
        }
        val sync = paired(fake).sync
        sync.addons(1)
        sync.agreeAddons(1)
        // A TV saved since; a sync read that list but didn't apply it (a change here was waiting).
        version = 2
        sync.addons(1)
        sync.pushAddons(1) { it }
        assertEquals("\"1\"", fake.sent.first { it.request.method == "PUT" }.request.header("If-Match"))
    }

    @Test
    fun `a push the website can't be asked about fails instead of passing for sent`() = runBlocking {
        val fake = FakeHttp { 503 to """{"error":"Restarting"}""" }
        val sync = paired(fake).sync
        assertNotNull(runCatching { sync.pushAddons(1) { it } }.exceptionOrNull())
        assertNotNull(runCatching { sync.pushHomeLayout(1, SyncHomeCatalogPayload(), emptySet()) }.exceptionOrNull())
        assertNotNull(runCatching { sync.collections(1).push(JsonArray(emptyList())) }.exceptionOrNull())
        assertTrue(fake.sent.none { it.request.method == "PUT" })

        // A slot the website has no profile in isn't written either: the push says so.
        val none = FakeHttp { request ->
            if (request.url.encodedPath == "/devices/me/profiles") 200 to profilesJson else 200 to "{}"
        }
        val other = paired(none).sync
        assertNull(other.collections(3).push(JsonArray(emptyList())))
        assertTrue(none.sent.none { it.request.method == "PUT" })
    }

    @Test
    fun `a Home layout push merges into a TV's newer layout, keeping the row it hid and the move made here`() = runBlocking {
        var stored = """[{"key":"addon:com.a:movie:top"},{"key":"addon:com.b:movie:top"},{"key":"continue-watching","source":"builtin"}]"""
        var version = 1
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profilesJson
                request.url.encodedPath != "/profiles/p-main/home-layout" -> 404 to "{}"
                request.method == "GET" -> 200 to """{"rows":$stored,"version":$version}"""
                request.header("If-Match") != "\"$version\"" -> 412 to """{"code":"version_conflict"}"""
                else -> {
                    stored = json(body(request))["rows"].toString()
                    version += 1
                    200 to """{"rows":$stored,"version":$version}"""
                }
            }
        }
        val sync = paired(fake).sync
        val a = SyncCatalogItem("com.a", "movie", "top", order = 0)
        val b = SyncCatalogItem("com.b", "movie", "top", order = 1)
        sync.pullHomeLayout(1, SyncHomeCatalogPayload(items = listOf(a, b)), setOf("com.a", "com.b"))
        sync.agreeHomeLayout(1)
        // A TV hid B's row; here, B was moved above A.
        stored = """[{"key":"addon:com.a:movie:top"},{"key":"addon:com.b:movie:top","hidden":true},{"key":"continue-watching","source":"builtin"}]"""
        version = 2

        val pushed = sync.pushHomeLayout(1, SyncHomeCatalogPayload(items = listOf(b.copy(order = 0), a.copy(order = 1))), setOf("com.a", "com.b"))

        assertEquals(WebsitePush.MERGED, pushed)
        val rows = Json.parseToJsonElement(stored).jsonArray.map { it.jsonObject }
        assertEquals(listOf("addon:com.b:movie:top", "addon:com.a:movie:top", "continue-watching"), rows.map { it["key"]!!.jsonPrimitive.content })
        assertEquals("true", rows[0]["hidden"]!!.jsonPrimitive.content)
        assertEquals(listOf("\"1\"", "\"2\""), fake.sent.filter { it.request.method == "PUT" }.map { it.request.header("If-Match") })
    }

    @Test
    fun `a profile push sends only what changed here, and names the website profile it is for`() = runBlocking {
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/devices/me/profiles/2" -> 200 to """{"profile":{"slot":2,"id":"p-kid","name":"Kiddo","hasPin":true}}"""
                "/devices/me/profiles/3" -> 201 to """{"profile":{"slot":3,"id":"p-new","name":"New"}}"""
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        website.rememberProfileToken("p-kid", "kid-token")
        val remote = website.sync.profiles()
        website.sync.agreeProfiles(remote)
        val pulled = FetchWebsiteMappings.mergeProfiles(listOf(DesktopProfile(1, "Me", "#1E88E5")), remote)

        website.sync.pushProfiles(pulled.map { if (it.id == 2) it.copy(name = "Kiddo") else it } + DesktopProfile(3, "New", "#E53935"))

        // Unchanged: not sent, so it can't put back what another device changed since.
        assertTrue(fake.sent.none { it.request.url.encodedPath == "/devices/me/profiles/1" })
        val kid = json(fake.sent.single { it.request.url.encodedPath == "/devices/me/profiles/2" }.body)
        assertEquals(setOf("name", "expectedProfileId"), kid.keys)
        assertEquals("p-kid", kid["expectedProfileId"]!!.jsonPrimitive.content)
        // Made here: sent whole, as a new profile.
        val created = json(fake.sent.single { it.request.url.encodedPath == "/devices/me/profiles/3" }.body)
        assertEquals(JsonNull, created["expectedProfileId"])
        assertEquals("New", created["name"]!!.jsonPrimitive.content)
        assertEquals(mapOf(1 to "p-main", 2 to "p-kid", 3 to "p-new"), website.slotProfileIds)
    }

    @Test
    fun `undoing a profile change already sent is sent too`() = runBlocking {
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/devices/me/profiles/2" -> 200 to """{"profile":{"slot":2,"id":"p-kid","name":"Kiddo","hasPin":true}}"""
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        website.rememberProfileToken("p-kid", "kid-token")
        val remote = website.sync.profiles()
        website.sync.agreeProfiles(remote)
        val pulled = FetchWebsiteMappings.mergeProfiles(listOf(DesktopProfile(1, "Me", "#1E88E5")), remote)

        website.sync.pushProfiles(pulled.map { if (it.id == 2) it.copy(name = "Kiddo") else it })
        fake.sent.clear()
        // Back to the name the last pull had: still a change for the website, which holds "Kiddo".
        website.sync.pushProfiles(pulled)
        val kid = json(fake.sent.single { it.request.url.encodedPath == "/devices/me/profiles/2" }.body)
        assertEquals("Kid", kid["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a PIN-protected profile this computer hasn't unlocked is left out, the rest still go, and the push says so`() = runBlocking {
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/devices/me/profiles/1" -> 200 to """{"profile":{"slot":1,"id":"p-main","name":"Mine"}}"""
                "/devices/me/profiles/2" -> 200 to """{"profile":{"slot":2,"id":"p-kid","name":"Kiddo","hasPin":true}}"""
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        val remote = website.sync.profiles()
        website.sync.agreeProfiles(remote)
        val pulled = FetchWebsiteMappings.mergeProfiles(listOf(DesktopProfile(1, "Me", "#1E88E5")), remote)

        val failure = runCatching {
            website.sync.pushProfiles(
                pulled.map {
                    when {
                        it.id == 1 -> it.copy(name = "Mine")
                        it.id == 2 -> it.copy(name = "Kiddo")
                        else -> it
                    }
                },
                actingSlot = 1
            )
        }.exceptionOrNull()

        assertTrue((failure as FetchWebsiteException).isProfileLockedForEdit)
        assertEquals("Kiddo", failure.lockedProfileName)
        assertEquals("Kiddo is PIN-protected on the Fetch website. Open it on this computer and enter its PIN to change it here.", failure.message)
        // The other profile's change still went; the locked one wasn't sent at all.
        assertEquals("/devices/me/profiles/1", fake.sent.single { it.request.method == "PUT" }.request.url.encodedPath)
        assertEquals("Mine", website.profileFor(1)!!.name)
        assertEquals("Kid", website.profileFor(2)!!.name)
    }

    @Test
    fun `an edit answered applied false is reported and not taken for sent`() = runBlocking {
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/devices/me/profiles/2" -> 200 to """{"profile":{"slot":2,"id":"p-kid","name":"Kid","hasPin":true},"applied":false,"code":"profile_verification_required"}"""
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        // The token here has expired on the website: it answers 200 but leaves the edit out.
        website.rememberProfileToken("p-kid", "expired-token")
        val remote = website.sync.profiles()
        website.sync.agreeProfiles(remote)
        val pulled = FetchWebsiteMappings.mergeProfiles(listOf(DesktopProfile(1, "Me", "#1E88E5")), remote)
        val renamed = pulled.map { if (it.id == 2) it.copy(name = "Kiddo") else it }

        val firstFailure = runCatching { website.sync.pushProfiles(renamed) }.exceptionOrNull()
        assertTrue((firstFailure as FetchWebsiteException).isProfileLockedForEdit)
        assertEquals("Kiddo", firstFailure.lockedProfileName)
        assertEquals("/devices/me/profiles/2", fake.sent.single { it.request.method == "PUT" }.request.url.encodedPath)

        fake.sent.clear()
        val secondFailure = runCatching { website.sync.pushProfiles(renamed) }.exceptionOrNull()
        assertTrue((secondFailure as FetchWebsiteException).isProfileLockedForEdit)
        // Not recorded as sent: the same rename goes again, with only what changed.
        val kid = json(fake.sent.single { it.request.url.encodedPath == "/devices/me/profiles/2" }.body)
        assertEquals(setOf("name", "expectedProfileId"), kid.keys)
        assertEquals("Kiddo", kid["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a change to a profile the website has since replaced is dropped, and the slot reads as replaced`() = runBlocking {
        var profiles = profilesJson
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profiles
                "/devices/me/profiles/2" -> 409 to """{"error":"That profile has left this slot","code":"slot_changed"}"""
                else -> 404 to "{}"
            }
        }
        val website = paired(fake)
        website.rememberProfileToken("p-kid", "kid-token")
        website.sync.agreeProfiles(website.sync.profiles())
        val local = FetchWebsiteMappings.mergeProfiles(listOf(DesktopProfile(1, "Me", "#1E88E5")), website.profiles)

        // Doesn't throw: the change was for a profile that is gone.
        website.sync.pushProfiles(local.map { if (it.id == 2) it.copy(name = "Renamed") else it })
        assertEquals("p-kid", json(fake.sent.last().body)["expectedProfileId"]!!.jsonPrimitive.content)

        profiles = """{"profiles":[{"slot":1,"id":"p-other-main","name":"Me"},{"slot":2,"id":"p-other","name":"Other"}]}"""
        // Slot 1 is the main profile's: its data is never cleared.
        assertEquals(setOf(2), website.sync.replacedSlots(website.sync.profiles()))
    }

    @Test
    fun `a change waiting for the website survives a restart, and only the push that carried the last one settles it`() {
        val file = File(Files.createTempDirectory("web").toFile(), "website.json")
        val store = WebsiteStore(file)
        store.save(WebsiteFile(WebsiteSession("http://web.test", "tok", "PC")))
        val website = FetchWebsiteState(store, FakeHttp.always(200).client) { 0L }
        val key = FetchWebsiteState.pendingKey(FetchWebsiteState.PENDING_ADDONS, 2)
        assertNull(website.pendingRevision(key))

        val first = website.markPending(key)
        val second = website.markPending(key)
        website.clearPending(key, first)
        assertNotNull("made again while the first push was out", website.pendingRevision(key))

        val restarted = FetchWebsiteState(WebsiteStore(file), FakeHttp.always(200).client) { 0L }
        assertNotNull(restarted.pendingRevision(key))
        website.clearPending(key, second)
        assertNull(website.pendingRevision(key))

        website.signOut()
        val other = FetchWebsiteState.pendingKey(FetchWebsiteState.PENDING_HOME, 1)
        website.markPending(other)
        website.signOut()
        assertNull(website.pendingRevision(other))
    }

    @Test
    fun `a replaced profile's changes waiting to go up are dropped, and a push already out doesn't settle a later one`() {
        val file = File(Files.createTempDirectory("web").toFile(), "website.json")
        val store = WebsiteStore(file)
        store.save(WebsiteFile(WebsiteSession("http://web.test", "tok", "PC")))
        val website = FetchWebsiteState(store, FakeHttp.always(200).client) { 0L }
        val addons = FetchWebsiteState.pendingKey(FetchWebsiteState.PENDING_ADDONS, 2)
        val home = FetchWebsiteState.pendingKey(FetchWebsiteState.PENDING_HOME, 2)
        val mine = FetchWebsiteState.pendingKey(FetchWebsiteState.PENDING_ADDONS, 1)
        val out = website.markPending(addons)
        website.markPending(home)
        website.markPending(mine)

        website.dropPending(2)
        assertNull(website.pendingRevision(addons))
        assertNull(website.pendingRevision(home))
        assertNotNull("another profile's change stays", website.pendingRevision(mine))
        assertNull(FetchWebsiteState(WebsiteStore(file), FakeHttp.always(200).client) { 0L }.pendingRevision(addons))

        val next = website.markPending(addons)
        website.clearPending(addons, out)
        assertNotNull(website.pendingRevision(addons))
        website.clearPending(addons, next)
        assertNull(website.pendingRevision(addons))
    }

    // --- What was agreed survives a restart (#1530) ---

    private fun pairedAt(file: File, fake: FakeHttp): FetchWebsiteState {
        if (!file.exists()) WebsiteStore(file).save(WebsiteFile(WebsiteSession("http://web.test", "tok", "PC")))
        return FetchWebsiteState(WebsiteStore(file), fake.client) { 0L }
    }

    private fun websiteFile(): File = File(Files.createTempDirectory("web").toFile(), "website.json")

    @Test
    fun `an addon change still waiting after a restart merges with what a TV added meanwhile`() = runBlocking {
        var stored = """[{"manifestUrl":"https://a.example/manifest.json"}]"""
        var version = 1
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profilesJson
                request.url.encodedPath != "/profiles/p-main/addons" -> 404 to "{}"
                request.method == "GET" -> 200 to """{"addons":$stored,"updatedAt":"2026-01-01T00:00:00Z","version":$version}"""
                request.header("If-Match") != "\"$version\"" -> 412 to """{"code":"version_conflict","addons":$stored,"version":$version}"""
                else -> {
                    stored = json(body(request))["addons"].toString()
                    version += 1
                    200 to """{"addons":$stored,"updatedAt":"2026-01-02T00:00:00Z","version":$version}"""
                }
            }
        }
        val file = websiteFile()
        val before = pairedAt(file, fake).sync
        before.addons(1)
        before.agreeAddons(1)
        // Offline, A was switched off here; meanwhile a TV added B. Then this computer restarted.
        stored = """[{"manifestUrl":"https://a.example/manifest.json"},{"manifestUrl":"https://b.example/manifest.json"}]"""
        version = 2
        val after = pairedAt(file, fake).sync

        val pushed = after.pushAddons(1) { agreed -> agreed.map { it.copy(enabled = false) } }

        assertEquals(WebsitePush.MERGED, pushed)
        val saved = FetchWebsiteMappings.toRemoteAddons(Json.decodeFromString<List<WebsiteAddon>>(stored))
        assertEquals(listOf("https://a.example" to false, "https://b.example" to true), saved.map { it.url to it.enabled })
        assertEquals(listOf("\"1\"", "\"2\""), fake.sent.filter { it.request.method == "PUT" }.map { it.request.header("If-Match") })
    }

    @Test
    fun `a Home row change still waiting after a restart keeps the row a TV hid meanwhile`() = runBlocking {
        var stored = """[{"key":"addon:com.a:movie:top"},{"key":"addon:com.b:movie:top"},{"key":"continue-watching","source":"builtin"}]"""
        var version = 1
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profilesJson
                request.url.encodedPath != "/profiles/p-main/home-layout" -> 404 to "{}"
                request.method == "GET" -> 200 to """{"rows":$stored,"version":$version}"""
                request.header("If-Match") != "\"$version\"" -> 412 to """{"code":"version_conflict"}"""
                else -> {
                    stored = json(body(request))["rows"].toString()
                    version += 1
                    200 to """{"rows":$stored,"version":$version}"""
                }
            }
        }
        val a = SyncCatalogItem("com.a", "movie", "top", order = 0)
        val b = SyncCatalogItem("com.b", "movie", "top", order = 1)
        val file = websiteFile()
        val before = pairedAt(file, fake).sync
        before.pullHomeLayout(1, SyncHomeCatalogPayload(items = listOf(a, b)), setOf("com.a", "com.b"))
        before.agreeHomeLayout(1)
        stored = """[{"key":"addon:com.a:movie:top"},{"key":"addon:com.b:movie:top","hidden":true},{"key":"continue-watching","source":"builtin"}]"""
        version = 2
        val after = pairedAt(file, fake).sync

        val pushed = after.pushHomeLayout(1, SyncHomeCatalogPayload(items = listOf(b.copy(order = 0), a.copy(order = 1))), setOf("com.a", "com.b"))

        assertEquals(WebsitePush.MERGED, pushed)
        val rows = Json.parseToJsonElement(stored).jsonArray.map { it.jsonObject }
        assertEquals(listOf("addon:com.b:movie:top", "addon:com.a:movie:top", "continue-watching"), rows.map { it["key"]!!.jsonPrimitive.content })
        assertEquals("true", rows[0]["hidden"]!!.jsonPrimitive.content)
    }

    @Test
    fun `collections still waiting after a restart merge with a TV's newer save, and a list read but not applied isn't the base`() = runBlocking {
        var stored = """[{"id":"y","title":"Y"}]"""
        var version = 1
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profilesJson
                request.url.encodedPath != "/collections" -> 404 to "{}"
                request.method == "GET" ->
                    200 to """{"collections":$stored,"updatedAt":"2026-01-01T00:00:00Z","version":$version}"""
                request.header("If-Match") != "\"$version\"" -> 412 to """{"code":"version_conflict","version":$version}"""
                else -> {
                    stored = (Json.parseToJsonElement(body(request)) as JsonObject)["collections"].toString()
                    version += 1
                    200 to """{"collections":$stored,"updatedAt":"2026-01-02T00:00:00Z","version":$version}"""
                }
            }
        }
        val file = websiteFile()
        val before = pairedAt(file, fake).sync.collections(1)
        before.pull()
        before.agree()
        // A TV added X; a sync here read that but didn't apply it (a change here was waiting).
        stored = """[{"id":"y","title":"Y"},{"id":"x","title":"X"}]"""
        version = 2
        before.pull()
        val after = pairedAt(file, fake).sync.collections(1)

        after.push(Json.parseToJsonElement("""[{"id":"y","title":"Y renamed"}]""") as JsonArray)

        assertEquals("""[{"id":"y","title":"Y renamed"},{"id":"x","title":"X"}]""", stored)
        assertEquals(listOf("\"1\"", "\"2\""), fake.sent.filter { it.request.method == "PUT" }.map { it.request.header("If-Match") })
    }

    @Test
    fun `a profile change still waiting after a restart sends only what changed here`() = runBlocking {
        val fake = FakeHttp { request ->
            when (request.url.encodedPath) {
                "/devices/me/profiles" -> 200 to profilesJson
                "/devices/me/profiles/2" -> 200 to """{"profile":{"slot":2,"id":"p-kid","name":"Kiddo","hasPin":true}}"""
                else -> 404 to "{}"
            }
        }
        val file = websiteFile()
        val before = pairedAt(file, fake)
        val remote = before.sync.profiles()
        before.sync.agreeProfiles(remote)
        val pulled = FetchWebsiteMappings.mergeProfiles(listOf(DesktopProfile(1, "Me", "#1E88E5")), remote)
        val after = pairedAt(file, fake)
        after.rememberProfileToken("p-kid", "kid-token")

        after.sync.pushProfiles(pulled.map { if (it.id == 2) it.copy(name = "Kiddo") else it })

        assertTrue(fake.sent.none { it.request.url.encodedPath == "/devices/me/profiles/1" })
        val kid = json(fake.sent.single { it.request.url.encodedPath == "/devices/me/profiles/2" }.body)
        assertEquals(setOf("name", "expectedProfileId"), kid.keys)
    }

    @Test
    fun `signing out forgets what was agreed, on disk too`() = runBlocking {
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profilesJson
                else -> 200 to """{"addons":[{"manifestUrl":"https://a.example/manifest.json"}],"updatedAt":"2026-01-01T00:00:00Z","version":3}"""
            }
        }
        val file = websiteFile()
        val website = pairedAt(file, fake)
        website.sync.agreeProfiles(website.sync.profiles())
        website.sync.addons(1)
        website.sync.agreeAddons(1)
        assertEquals(3, WebsiteStore(file).loadBases().addons["p-main"]?.version)

        website.signOut()

        assertEquals(SyncBases(), website.bases)
        assertEquals(SyncBases(), WebsiteStore(file).loadBases())
    }

    @Test
    fun `an answer that lands after signing out isn't kept`() = runBlocking {
        lateinit var website: FetchWebsiteState
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profilesJson
                request.method == "GET" -> 200 to """{"addons":[{"manifestUrl":"https://a.example/manifest.json"}],"updatedAt":"2026-01-01T00:00:00Z","version":1}"""
                else -> {
                    // Disconnect is pressed while the push waits for its answer.
                    website.signOut()
                    200 to """{"addons":[{"manifestUrl":"https://b.example/manifest.json"}],"updatedAt":"2026-01-02T00:00:00Z","version":2}"""
                }
            }
        }
        val file = websiteFile()
        website = pairedAt(file, fake)
        website.sync.addons(1)

        website.sync.pushAddons(1) { listOf(RemoteAddon("https://b.example", 0)) }

        assertEquals(SyncBases(), website.bases)
        assertEquals(SyncBases(), WebsiteStore(file).loadBases())
    }

    @Test
    fun `a push from before signing out can't settle a change made after`() {
        val website = pairedAt(websiteFile(), FakeHttp.always(200))
        val key = FetchWebsiteState.pendingKey(FetchWebsiteState.PENDING_ADDONS, 1)
        val before = website.markPending(key)
        website.signOut()
        website.markPending(key)

        website.clearPending(key, before)

        assertNotNull(website.pendingRevision(key))
    }

    @Test
    fun `a three-way addon merge keeps each side's changes`() {
        fun list(vararg entries: Pair<String, Boolean>) = entries.mapIndexed { i, (url, on) -> RemoteAddon(url, i, on) }
        val merged = FetchWebsiteMappings.mergeAddons(
            base = list("https://a" to true, "https://b" to true, "https://c" to true),
            local = list("https://b" to true, "https://a" to true, "https://c" to true),
            remote = list("https://a" to true, "https://b" to false, "https://x" to true)
        )
        // B moved above A here; on the website C was removed, X added and B switched off.
        assertEquals(listOf("https://b" to false, "https://a" to true, "https://x" to true), merged.map { it.url to it.enabled })
        assertEquals(listOf(0, 1, 2), merged.map { it.order })
    }
}
