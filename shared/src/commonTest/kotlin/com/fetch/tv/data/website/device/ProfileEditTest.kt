package com.fetch.tv.data.website.device

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Apple TV's profile editor, through the website's device profile routes. */
class ProfileEditTest {

    private class MemoryFiles : DeviceFiles {
        val files = HashMap<String, String>()
        override fun read(path: String) = files[path]
        override fun write(path: String, text: String?) {
            if (text == null) files.remove(path) else files[path] = text
        }
    }

    private class MemorySecrets : DeviceSecrets {
        val values = HashMap<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class Website(val route: (method: String, path: String, request: HttpRequest) -> HttpResponse?) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return route(request.method, request.url.removePrefix(API).substringBefore('?'), request) ?: HttpResponse(404, """{"error":"Not found"}""")
        }
    }

    private val files = MemoryFiles()
    private val secrets = MemorySecrets().apply {
        values["website.session"] = """{"serverUrl":"$API","deviceToken":"dt","deviceName":"Apple TV"}"""
    }

    private fun TestScope.account(website: Website) =
        DeviceAccount(files, secrets, website, "Apple TV", now = { BASE_TIME + testScheduler.currentTime }, hubUrl = "https://hub.example/api")

    private fun HttpRequest.header(name: String) = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    private fun HttpRequest.json(): JsonObject = Json.parseToJsonElement(body!!).jsonObject

    @Test
    fun kidsModeTakesThePresetAndSendsItsRulesStampedWithTheSlotsProfile() {
        val edit = ProfileEdit(name = " Sam ").withKids(true).copy(dailyMinutes = 60, bedtimeStartMinute = 20 * 60)
        assertTrue(edit.isRestricted)
        assertEquals("PARENTAL_GUIDANCE", edit.maxRating)
        assertFalse(edit.allowUnrated)

        val body = edit.body(isPrimary = false, expectedProfileId = "p2", changedAtMillis = BASE_TIME)
        assertEquals("Sam", body["name"]!!.jsonPrimitive.content)
        assertEquals("p2", body["expectedProfileId"]!!.jsonPrimitive.content)
        val rules = body["parental"]!!.jsonObject["kidsRules"]!!.jsonObject
        assertEquals(60, rules["dailyMinutes"]!!.jsonPrimitive.content.toInt())
        assertEquals(ProfileEdit.BEDTIME_END_MINUTE, rules["bedtimeEndMinute"]!!.jsonPrimitive.content.toInt())
        assertTrue(rules["updatedAt"]!!.jsonPrimitive.content.startsWith("2027-"))

        // A new profile names no website profile; a grown-up's carries no kids rules; the main
        // profile never reads another's addons.
        val grownUp = ProfileEdit(name = "Me").body(isPrimary = true, expectedProfileId = null, changedAtMillis = BASE_TIME)
        assertEquals(JsonNull, grownUp["expectedProfileId"])
        assertFalse("kidsRules" in grownUp["parental"]!!.jsonObject)
        assertFalse("usesPrimaryAddons" in grownUp)
        assertEquals(JsonNull, grownUp["parental"]!!.jsonObject["maxRating"])
    }

    @Test
    fun aNewProfileGoesInTheFirstFreeSlotAsTheOpenProfile() = runTest {
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"}]}"""
        var profiles = """{"profiles":[{"slot":1,"id":"p1","name":"Me"}]}"""
        val website = Website { method, path, _ ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, profiles)
                "PUT /devices/me/profiles/2" -> {
                    profiles = """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p2","name":"Sam","parental":{"isKidsProfile":true,"maxRating":"PARENTAL_GUIDANCE","allowUnrated":false}}]}"""
                    HttpResponse(201, """{"profile":{"slot":2,"id":"p2","name":"Sam"}}""")
                }
                else -> null
            }
        }
        val account = account(website)
        account.refreshProfiles()
        assertEquals(2, account.freeProfileSlot())

        assertEquals(ProfileChange.SAVED, account.saveProfile(2, ProfileEdit(name = "Sam").withKids(true), actingSlot = 1))
        val put = website.sent.single { it.method == "PUT" }
        assertEquals("p1", put.header("x-profile-id"))
        assertEquals(JsonNull, put.json()["expectedProfileId"])
        val sam = account.profile(2)!!
        assertEquals("p2", sam.websiteId)
        assertTrue(sam.isKidsProfile)
        assertEquals(3, account.freeProfileSlot())
    }

    @Test
    fun theWebsitesRefusalsComeBackAsWhatToDoNext() = runTest {
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"},{"slot":2,"name":"Sam","websiteId":"p2","hasPin":true}]}"""
        val website = Website { method, path, request ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p2","name":"Sam","hasPin":true}]}""")
                // A PIN-protected profile this TV hasn't unlocked: answered, but left out.
                "PUT /devices/me/profiles/2" -> HttpResponse(200, """{"profile":{"slot":2,"id":"p2","name":"Sam","hasPin":true},"applied":false,"code":"profile_verification_required"}""")
                "PUT /devices/me/profiles/1" -> HttpResponse(409, """{"error":"Add another grown-up profile first.","code":"last_grown_up_profile"}""")
                "DELETE /profiles/p2" -> if (request.body?.contains("\"4321\"") == true) HttpResponse(204, "") else HttpResponse(401, """{"error":"Incorrect current PIN"}""")
                "PATCH /profiles/p1" -> HttpResponse(403, """{"error":"Switch to this profile to set its PIN","code":"profile_not_active"}""")
                else -> null
            }
        }
        val account = account(website)
        account.refreshProfiles()

        assertEquals(ProfileChange.PIN_NEEDED, account.saveProfile(2, ProfileEdit(name = "Samuel"), actingSlot = 1))
        assertEquals(ProfileChange.LAST_GROWN_UP, account.saveProfile(1, ProfileEdit(name = "Me").withKids(true), actingSlot = 1))
        assertEquals(ProfileChange.WRONG_PIN, account.deleteProfile(2, "0000"))
        assertEquals(ProfileChange.SAVED, account.deleteProfile(2, "4321"))
        assertEquals(ProfileChange.NOT_THIS_PROFILE, account.setProfilePin(1, "1234", null))
        assertEquals(ProfileChange.FAILED, account.saveProfile(1, ProfileEdit(name = "  "), actingSlot = 1))
    }

    @Test
    fun anApprovedTitleJoinsTheWebsitesListAndIsSentWithEveryField() = runTest {
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"},{"slot":2,"name":"Sam","websiteId":"p2"}]}"""
        // Approved on the website since this Apple TV last read it.
        var titles = """[{"ids":["kitsu:1"],"type":"series","name":"Show","poster":null,"background":null}]"""
        var allowed = true
        val website = Website { method, path, request ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(
                    200,
                    """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p2","name":"Sam","parental":{"isKidsProfile":true,"kidsRules":{"approvedTitles":$titles}}}]}"""
                )
                "PUT /devices/me/profiles/2" -> {
                    // Without a grown-up's say the website keeps the list and still answers.
                    if (allowed) titles = request.json()["parental"]!!.jsonObject["kidsRules"]!!.jsonObject["approvedTitles"].toString()
                    HttpResponse(200, """{"profile":{"slot":2,"id":"p2","name":"Sam"}}""")
                }
                else -> null
            }
        }
        val account = account(website)
        val film = com.fetch.tv.core.parental.ApprovedTitle(ids = listOf("tmdb:603", "tt0133093"), name = "Film")
        assertEquals(ProfileChange.SAVED, account.setTitleApproved(2, film, approved = true, actingSlot = 1))
        val put = website.sent.last { it.method == "PUT" }
        assertEquals("p1", put.header("x-profile-id"))
        assertEquals("p2", put.json()["expectedProfileId"]!!.jsonPrimitive.content)
        assertFalse("name" in put.json())
        assertEquals(
            Json.parseToJsonElement("""[{"ids":["kitsu:1"],"type":"series","name":"Show","poster":null,"background":null},
                {"ids":["tmdb:603","tt0133093"],"type":"movie","name":"Film","poster":null,"background":null}]"""),
            Json.parseToJsonElement(titles)
        )
        assertTrue(account.profile(2)!!.kidsRules!!.isApproved(listOf("tt0133093")))

        allowed = false
        assertEquals(ProfileChange.NEEDS_GROWN_UP, account.setTitleApproved(2, film, approved = false, actingSlot = 1))
        allowed = true
        assertEquals(ProfileChange.SAVED, account.setTitleApproved(2, film.copy(ids = listOf("tt0133093")), approved = false, actingSlot = 1))
        assertFalse(account.profile(2)!!.kidsRules!!.isApproved(listOf("tmdb:603")))
        // A grown-up's profile has no approvals.
        assertEquals(ProfileChange.FAILED, account.setTitleApproved(1, film, approved = true, actingSlot = 1))
    }

    @Test
    fun settingsAreCopiedOnTheWebsiteWithOnlyTheKeysTheTargetLacks() = runTest {
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"},{"slot":2,"name":"Sam","websiteId":"p2"},{"slot":3,"name":"Alex","websiteId":"p3","hasPin":true}]}"""
        val website = Website { method, path, request ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p2","name":"Sam"},{"slot":3,"id":"p3","name":"Alex","hasPin":true}]}""")
                "GET /profiles/p1/settings/tv" -> HttpResponse(200, """{"settings":{"features":{"tmdb_settings":{"tmdb_enabled":{"type":"boolean","value":true}}}},"version":3}""")
                "GET /profiles/p2/settings/tv" -> HttpResponse(200, """{"settings":{"features":{}},"version":8}""")
                "GET /profiles/p3/settings/tv" -> HttpResponse(401, """{"error":"PIN","code":"profile_verification_required"}""")
                "PUT /profiles/p2/settings/tv" -> HttpResponse(200, """{"settings":${request.json()["settings"]},"version":9}""")
                "GET /profiles/p1/provider-keys" -> HttpResponse(200, """{"keys":{"tmdb":"theirs","mdblist":"m"},"version":1}""")
                "GET /profiles/p2/provider-keys" -> HttpResponse(200, """{"keys":{"tmdb":"own"},"version":1}""")
                "PUT /profiles/p2/provider-keys" -> HttpResponse(200, """{"keys":${request.json()["keys"]},"version":2}""")
                else -> null
            }
        }
        val account = account(website)
        account.refreshProfiles()
        assertEquals(ProfileChange.SAVED, account.copySettings(from = 1, to = 2, missingKeys = false))
        assertTrue(website.sent.none { "provider-keys" in it.url })
        assertTrue("tmdb_enabled" in account.settings(2).settings.toString())

        assertEquals(ProfileChange.SAVED, account.copySettings(from = 1, to = 2, missingKeys = true))
        val keys = website.sent.last { it.method == "PUT" }.json()["keys"]!!.jsonObject
        assertEquals("own", keys["tmdb"]!!.jsonPrimitive.content)
        assertEquals("m", keys["mdblist"]!!.jsonPrimitive.content)

        // A PIN not entered here: nothing is written.
        val writes = website.sent.count { it.method == "PUT" }
        assertEquals(ProfileChange.PIN_NEEDED, account.copySettings(from = 3, to = 2, missingKeys = false))
        assertEquals(writes, website.sent.count { it.method == "PUT" })
        assertEquals(ProfileChange.FAILED, account.copySettings(from = 2, to = 2, missingKeys = false))
    }

    private companion object {
        const val API = "https://fetch.example.com/api"
        const val BASE_TIME = 1_800_000_000_000L
    }
}
