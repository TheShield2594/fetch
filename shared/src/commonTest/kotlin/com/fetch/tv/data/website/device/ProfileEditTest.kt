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

    private companion object {
        const val API = "https://fetch.example.com/api"
        const val BASE_TIME = 1_800_000_000_000L
    }
}
