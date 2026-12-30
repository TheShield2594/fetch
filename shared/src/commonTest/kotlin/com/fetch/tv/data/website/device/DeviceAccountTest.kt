package com.fetch.tv.data.website.device

import com.fetch.tv.core.parental.ProfilePinHasher
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceAccountTest {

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

    /** A Fetch website at https://fetch.example.com/api, answering by "METHOD path". */
    private class Website(var route: suspend (method: String, path: String, request: HttpRequest) -> HttpResponse?) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            val path = request.url.removePrefix(API).substringBefore('?')
            return route(request.method, path, request) ?: HttpResponse(404, """{"error":"Not found"}""")
        }

        fun sent(method: String, path: String) = sent.filter { it.method == method && it.url.removePrefix(API).substringBefore('?') == path }
    }

    private val files = MemoryFiles()
    private val secrets = MemorySecrets()

    private fun TestScope.account(website: Website) =
        DeviceAccount(files, secrets, website, "Apple TV", now = { BASE_TIME + testScheduler.currentTime }, hubUrl = HUB)

    private fun paired() {
        secrets.values["website.session"] = """{"serverUrl":"$API","deviceToken":"dt","deviceName":"Apple TV"}"""
    }

    private fun putUrls(request: HttpRequest): Set<String> =
        kotlinx.serialization.json.Json.parseToJsonElement(request.body!!).let { body ->
            (body as kotlinx.serialization.json.JsonObject)["addons"]!!.let { it as kotlinx.serialization.json.JsonArray }
                .map { ((it as kotlinx.serialization.json.JsonObject)["manifestUrl"] as kotlinx.serialization.json.JsonPrimitive).content }
                .toSet()
        }

    private fun HttpRequest.header(name: String) = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    @Test
    fun aNewDevicePairsByAddressThenTakesTheWebsitesProfilesAndAddons() = runTest {
        var approved = false
        val website = Website { method, path, _ ->
            when ("$method $path") {
                "GET /health" -> HttpResponse(200, """{"service":"api"}""")
                "POST /devices/pair/start" -> HttpResponse(200, """{"code":"ABCD","pollSecret":"ps","expiresAt":"2030-01-01T00:00:00Z","intervalSec":2}""")
                "GET /devices/pair/poll" -> if (approved) {
                    HttpResponse(200, """{"status":"approved","token":"dt","device":{"id":"d1","name":"Living Room"}}""")
                } else {
                    approved = true
                    HttpResponse(202, "")
                }
                "GET /devices/me/profiles" -> HttpResponse(
                    200,
                    """{"profiles":[{"slot":1,"id":"p1","name":"Sam"},{"slot":3,"id":"p3","name":"Kids","hasPin":true,"usesPrimaryAddons":true,"parental":{"isKidsProfile":true,"maxRating":"PG"}}]}"""
                )
                "GET /profiles/p1/addons" -> HttpResponse(
                    200,
                    """{"addons":[{"manifestUrl":"https://a.example/manifest.json","enabled":true,"name":"A"},{"manifestUrl":"https://b.example/manifest.json","enabled":false}],"updatedAt":"2026-12-01T00:00:00Z","version":4}"""
                )
                else -> null
            }
        }
        val account = account(website)
        // What a fresh install has before it is paired: the starter profile and Cinemeta.
        account.seedAddons(1, listOf(DeviceAddon(CINEMETA)))
        assertFalse(account.isPaired)

        val steps = mutableListOf<PairingStep>()
        val outcome = account.pairWithAddress("https://fetch.example.com/api", steps::add)

        assertEquals(PairingOutcome.Paired("Living Room"), outcome)
        assertEquals("ABCD", assertIs<PairingStep.ShowCode>(steps.single()).code)
        assertTrue(account.isPaired)
        assertEquals("dt", account.session?.deviceToken)

        val profiles = account.refreshProfiles()
        assertEquals(listOf(1, 3), profiles.map { it.slot })
        assertEquals("Sam", profiles[0].name)
        val kids = profiles[1]
        assertTrue(kids.hasPin && kids.isKidsProfile && kids.usesPrimaryAddons)
        assertEquals("PG", kids.maxRating)
        assertEquals("p3", account.knownProfileId(3))

        // The website's list replaces the starter list; the kids profile reads the primary's.
        assertTrue(account.syncAddons(1))
        val expected = listOf(DeviceAddon("https://a.example/manifest.json", true, "A"), DeviceAddon("https://b.example/manifest.json", false))
        assertEquals(expected, account.addons(1))
        assertEquals(expected, account.addons(3))
        assertTrue(website.sent("PUT", "/profiles/p1/addons").isEmpty())
    }

    @Test
    fun pairingThroughTheHubCollectsTheSignInFromTheWebsite() = runTest {
        var hubPolls = 0
        val website = Website { method, path, request ->
            when {
                request.url == "$HUB/hub/pair/start" -> HttpResponse(200, """{"code":"WXYZ","pollSecret":"hs","expiresAt":"2030-01-01T00:00:00Z","intervalSec":1,"linkUrl":"https://watchfetch.tv/link?code=WXYZ"}""")
                request.url == "$HUB/hub/pair/poll" -> if (++hubPolls < 2) HttpResponse(200, """{"status":"pending"}""") else HttpResponse(200, """{"status":"linked","api":"$API","web":"https://fetch.example.com"}""")
                "$method $path" == "GET /devices/pair/poll" -> HttpResponse(200, """{"status":"approved","token":"dt2","device":{"name":"Den"}}""")
                else -> null
            }
        }
        val account = account(website)
        val steps = mutableListOf<PairingStep>()
        assertEquals(PairingOutcome.Paired("Den"), account.pairViaHub(steps::add) { address ->
            // Asked before anything goes to the website.
            assertEquals(API, address)
            assertTrue(website.sent("GET", "/devices/pair/poll").isEmpty())
            true
        })
        assertEquals("https://watchfetch.tv/link?code=WXYZ", assertIs<PairingStep.ShowCode>(steps[0]).link)
        assertEquals(PairingStep.ConfirmAddress(API), steps[1])
        assertEquals(PairingStep.Connecting(API), steps[2])
        assertEquals("dt2", account.session?.deviceToken)
        // The website was asked with the handoff secret, whose hash went to the hub.
        val secret = website.sent("GET", "/devices/pair/poll").single().header("x-pairing-secret")
        assertNotNull(secret)
        assertTrue(website.sent.first().body!!.contains(com.fetch.tv.data.website.PairingHubClient.hash(secret)))
        // The check on the screen goes to the website, and never to the hub or into the QR code.
        val shown = assertIs<PairingStep.ShowCode>(steps[0]).code
        val check = website.sent("GET", "/devices/pair/poll").single().header("x-pairing-check")
        assertNotNull(check)
        assertEquals("WXYZ-$check", shown)
        website.sent.filter { it.url.startsWith(HUB) }.forEach { assertFalse("$it ${it.headers} ${it.body}".contains(check), it.url) }
    }

    @Test
    fun anAddressTurnedDownIsSentNothing() = runTest {
        val website = Website { _, _, request ->
            when (request.url) {
                "$HUB/hub/pair/start" -> HttpResponse(200, """{"code":"WXYZ","pollSecret":"hs","expiresAt":"2030-01-01T00:00:00Z","intervalSec":1}""")
                "$HUB/hub/pair/poll" -> HttpResponse(200, """{"status":"linked","api":"https://other.example/api"}""")
                else -> null
            }
        }
        val account = account(website)
        assertEquals(PairingOutcome.Refused, account.pairViaHub({}) { false })
        assertTrue(website.sent.all { it.url.startsWith(HUB) })
        assertFalse(account.isPaired)
    }

    @Test
    fun anAddressNobodyAnswersAboutExpires() = runTest {
        val website = Website { _, _, request ->
            when (request.url) {
                "$HUB/hub/pair/start" -> HttpResponse(200, """{"code":"WXYZ","pollSecret":"hs","expiresAt":"2030-01-01T00:00:00Z","intervalSec":1}""")
                "$HUB/hub/pair/poll" -> HttpResponse(200, """{"status":"linked","api":"$API"}""")
                else -> null
            }
        }
        assertEquals(PairingOutcome.Expired, account(website).pairViaHub({}) { kotlinx.coroutines.awaitCancellation() })
        assertTrue(website.sent.all { it.url.startsWith(HUB) })
    }

    @Test
    fun anUnreachableHubSaysSoSoTheAddressCanBeUsed() = runTest {
        val account = account(Website { _, _, _ -> throw IllegalStateException("offline") })
        val outcome = assertIs<PairingOutcome.Failed>(account.pairViaHub({}) { true })
        assertTrue(outcome.hubUnavailable)
        assertFalse(account.isPaired)
    }

    @Test
    fun aWebsiteWithoutProfilesIsGivenThisDevicesAndItsAddons() = runTest {
        paired()
        var created = false
        val website = Website { method, path, _ ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, if (created) """{"profiles":[{"slot":1,"id":"p1","name":"Me"}]}""" else """{"profiles":[]}""")
                "PUT /devices/me/profiles/1" -> {
                    created = true
                    HttpResponse(200, """{"profile":{"slot":1,"id":"p1","name":"Me"}}""")
                }
                "GET /profiles/p1/addons" -> HttpResponse(200, """{"addons":[],"version":0}""")
                "PUT /profiles/p1/addons" -> HttpResponse(200, """{"addons":[{"manifestUrl":"$CINEMETA"}],"updatedAt":"2026-12-15T00:00:00Z","version":1}""")
                else -> null
            }
        }
        val account = account(website)
        account.seedAddons(1, listOf(DeviceAddon(CINEMETA)))
        assertEquals(listOf("p1"), account.refreshProfiles().map { it.websiteId })
        assertEquals(1, website.sent("PUT", "/devices/me/profiles/1").size)

        assertFalse(account.syncAddons(1))
        val put = website.sent("PUT", "/profiles/p1/addons").single()
        assertTrue(put.body!!.contains(CINEMETA))
        assertEquals(listOf(DeviceAddon(CINEMETA)), account.addons(1))
    }

    @Test
    fun anAddonAddedBeforePairingJoinsTheWebsitesList() = runTest {
        paired()
        val website = Website { method, path, _ ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"}]}""")
                "GET /profiles/p1/addons" -> HttpResponse(200, """{"addons":[{"manifestUrl":"https://a.example/manifest.json"}],"updatedAt":"x","version":5}""")
                "PUT /profiles/p1/addons" -> HttpResponse(200, """{"addons":[],"updatedAt":"x","version":6}""")
                else -> null
            }
        }
        val account = account(website)
        account.seedAddons(1, listOf(DeviceAddon(CINEMETA)))
        account.setAddons(1, listOf(DeviceAddon(CINEMETA), DeviceAddon("https://mine.example/manifest.json")))
        account.syncAddons(1)
        val put = website.sent("PUT", "/profiles/p1/addons").single()
        assertEquals("\"5\"", put.header("If-Match"))
        // What went up is the merge: the website's A as well as what was added here.
        assertEquals(
            setOf("https://a.example/manifest.json", CINEMETA, "https://mine.example/manifest.json"),
            putUrls(put)
        )
        assertEquals(
            setOf("https://a.example/manifest.json", CINEMETA, "https://mine.example/manifest.json"),
            account.addons(1).map { it.manifestUrl }.toSet()
        )
    }

    @Test
    fun anEmptyListSetOnTheWebsiteNeverWipesTheOneHere() = runTest {
        paired()
        val website = Website { method, path, _ ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"}]}""")
                "GET /profiles/p1/addons" -> HttpResponse(200, """{"addons":[],"updatedAt":"2026-12-01T00:00:00Z","version":3}""")
                else -> null
            }
        }
        val account = account(website)
        files.files["addons.json"] = """{"addons":[{"manifestUrl":"$CINEMETA"}]}"""
        assertFalse(account.syncAddons(1))
        assertEquals(listOf(DeviceAddon(CINEMETA)), account.addons(1))
        assertTrue(website.sent("PUT", "/profiles/p1/addons").isEmpty())
    }

    @Test
    fun aChangeHereGoesUpAsTheNextVersionAndMergesOnAConflict() = runTest {
        paired()
        var conflict = true
        val website = Website { method, path, request ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"}]}""")
                // Since this device last agreed version 2 ([A]), the website added B.
                "GET /profiles/p1/addons" -> HttpResponse(200, """{"addons":[{"manifestUrl":"https://a.example/manifest.json"},{"manifestUrl":"https://b.example/manifest.json"}],"updatedAt":"x","version":3}""")
                "PUT /profiles/p1/addons" -> if (conflict && request.header("If-Match") == "\"2\"") {
                    conflict = false
                    HttpResponse(412, """{"error":"Changed","code":"version_conflict"}""")
                } else {
                    HttpResponse(200, """{"addons":[],"updatedAt":"x","version":4}""")
                }
                else -> null
            }
        }
        val account = account(website)
        val a = DeviceAddon("https://a.example/manifest.json")
        files.files["addons.json"] = """{"addons":[{"manifestUrl":"https://a.example/manifest.json"}],"agreedVersion":2,"agreed":[{"manifestUrl":"https://a.example/manifest.json"}],"agreedWith":"p1"}"""
        // Here, C was added.
        account.setAddons(1, listOf(a, DeviceAddon("https://c.example/manifest.json")))

        account.syncAddons(1)

        val puts = website.sent("PUT", "/profiles/p1/addons")
        assertEquals(listOf("\"2\"", "\"3\""), puts.map { it.header("If-Match") })
        // The retry sends the merge, the website's B included; the first sent only the list here.
        assertEquals(setOf("https://a.example/manifest.json", "https://c.example/manifest.json"), putUrls(puts[0]))
        assertEquals(setOf("https://a.example/manifest.json", "https://b.example/manifest.json", "https://c.example/manifest.json"), putUrls(puts[1]))
        val merged = account.addons(1).map { it.manifestUrl }
        assertEquals(setOf("https://a.example/manifest.json", "https://b.example/manifest.json", "https://c.example/manifest.json"), merged.toSet())
        // Settled: the next sync takes the website's list rather than sending again.
        assertFalse(account.addonsFileForTest().pending)
    }

    @Test
    fun aPinIsCheckedOnlineAndThenTrustedAndKeptForOfflineUse() = runTest {
        paired()
        var online = true
        val website = Website { method, path, request ->
            if (!online) throw IllegalStateException("offline")
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p2","name":"Alex","hasPin":true}]}""")
                "POST /profiles/p2/verify" -> if (request.body!!.contains("1234")) {
                    HttpResponse(200, """{"profileToken":"pt2"}""")
                } else {
                    HttpResponse(401, """{"error":"Wrong PIN"}""")
                }
                else -> null
            }
        }
        val account = account(website)
        account.refreshProfiles()
        assertFalse(account.canOpenWithoutPin(2))
        assertTrue(account.canOpenWithoutPin(1))

        // A PIN checked for something else (a parent adding screen time) opens nothing after.
        assertEquals(UnlockResult.Opened, account.unlock(2, "1234", trust = false))
        assertNull(account.profileToken("p2"))
        assertFalse(account.canOpenWithoutPin(2))

        assertEquals(UnlockResult.WrongPin, account.unlock(2, "0000"))
        assertEquals(UnlockResult.Opened, account.unlock(2, "1234"))
        assertEquals("pt2", account.profileToken("p2"))
        assertTrue(account.canOpenWithoutPin(2))
        assertTrue(ProfilePinHasher.verify("1234", account.profile(2)!!.pinHash!!))

        // Eleven hours on the token is no longer trusted; offline the kept hash checks the PIN.
        testScheduler.advanceTimeBy(DeviceAccount.TOKEN_TRUST_MS + 1)
        assertNull(account.profileToken("p2"))
        online = false
        assertFalse(account.canOpenWithoutPin(2))
        assertEquals(UnlockResult.WrongPin, account.unlock(2, "9999"))
        assertEquals(UnlockResult.Opened, account.unlock(2, "1234", trust = false))
        assertFalse(account.canOpenWithoutPin(2))
        assertEquals(UnlockResult.Opened, account.unlock(2, "1234"))
        // Checked here, it opens without a website token; the website asks again once it's back.
        assertTrue(account.canOpenWithoutPin(2))
        account.forgetProfileAccess(2)
        assertFalse(account.canOpenWithoutPin(2))

        // Forgetting by website profile leaves the others alone.
        assertEquals(UnlockResult.Opened, account.unlock(2, "1234"))
        account.forgetProfileAccess(setOf("p1"))
        assertTrue(account.canOpenWithoutPin(2))
        account.forgetProfileAccess(setOf("p2"))
        assertFalse(account.canOpenWithoutPin(2))
    }

    @Test
    fun aPinNeverEnteredHereCantBeCheckedOffline() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"},{"slot":2,"name":"Alex","websiteId":"p2","hasPin":true}]}"""
        val account = account(Website { _, _, _ -> throw IllegalStateException("offline") })
        assertEquals(UnlockResult.CantCheck, account.unlock(2, "1234"))
    }

    @Test
    fun wrongPinsLockTheProfileForAWhile() = runTest {
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","hasPin":true,"pinHash":"${ProfilePinHasher.hash("1234")}"}]}"""
        val account = account(Website { _, _, _ -> null })
        val results = (1..8).map { account.unlock(1, "0000") }
        val locked = results.filterIsInstance<UnlockResult.LockedOut>()
        assertTrue(locked.isNotEmpty())
        // While locked even the right PIN waits.
        assertIs<UnlockResult.LockedOut>(account.unlock(1, "1234"))
    }

    @Test
    fun aSlotNowHoldingAnotherWebsiteProfileStartsAfresh() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"},{"slot":2,"name":"Old","websiteId":"old"},{"slot":4,"name":"Gone","websiteId":"p4"}]}"""
        files.files["profiles/2/addons.json"] = """{"addons":[{"manifestUrl":"$CINEMETA"}]}"""
        files.files["profiles/2/progress.json"] = "{}"
        files.files["profiles/4/progress.json"] = "{}"
        files.files["profiles/2/live-tv.json"] = """{"enabled":true,"favourites":["addon:x|ch1"]}"""
        files.files["profiles/2/filter-rows.json"] = "{}"
        files.files["profiles/1/live-tv.json"] = """{"enabled":true}"""
        val website = Website { method, path, _ ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"new","name":"New"}]}""")
                else -> null
            }
        }
        secrets.values["website.profile-token.old"] = "${BASE_TIME + 1_000_000}|pt-old"
        files.files["profiles.json"] = files.files["profiles.json"]!!.dropLast(1) + ""","pinFailures":{"2":3},"pinLockedUntil":{"2":${BASE_TIME + 1_000_000}}}"""
        val account = account(website)
        assertEquals(listOf("Me", "New"), account.refreshProfiles().map { it.name })
        // The old profile's token and PIN attempts went with it.
        assertNull(secrets.values["website.profile-token.old"])
        assertNull(account.profilesFile.pinFailures[2])
        assertNull(account.profilesFile.pinLockedUntil[2])
        assertNull(files.files["profiles/2/addons.json"])
        assertNull(files.files["profiles/2/progress.json"])
        assertNull(files.files["profiles/4/progress.json"])
        // Its device-only choices went too; the profile still in its slot keeps its own.
        assertNull(files.files["profiles/2/live-tv.json"])
        assertNull(files.files["profiles/2/filter-rows.json"])
        assertEquals("""{"enabled":true}""", files.files["profiles/1/live-tv.json"])
    }

    @Test
    fun theWebsiteRevokingTheDeviceSignsItOutAndKeepsItsProfiles() = runTest {
        paired()
        secrets.values["website.profile-token.p2"] = "${BASE_TIME + 1_000_000}|pt2"
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"},{"slot":2,"name":"Alex","websiteId":"p2","hasPin":true,"pinHash":"h"}]}"""
        val website = Website { _, _, _ -> HttpResponse(401, "{}", mapOf("WWW-Authenticate" to "Bearer error=\"invalid_token\"")) }
        val account = account(website)
        runCatching { account.refreshProfiles() }
        assertFalse(account.isPaired)
        assertNull(secrets.values["website.session"])
        assertNull(secrets.values["website.profile-token.p2"])
        assertTrue(account.profilesFile.signedOutByWebsite)
        val alex = account.profile(2)!!
        assertEquals("Alex", alex.name)
        assertNull(alex.websiteId)
        assertFalse(alex.hasPin)
    }

    @Test
    fun anAgreementWithAnotherWebsiteProfileIsntReused() = runTest {
        paired()
        val website = Website { method, path, _ ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"}]}""")
                "GET /profiles/p1/addons" -> HttpResponse(200, """{"addons":[{"manifestUrl":"https://b.example/manifest.json"}],"updatedAt":"x","version":2}""")
                "PUT /profiles/p1/addons" -> HttpResponse(200, """{"addons":[],"updatedAt":"x","version":3}""")
                else -> null
            }
        }
        val account = account(website)
        // Agreed at version 2 with another website, and changed since: version 2 here is another list.
        files.files["addons.json"] = """{"addons":[{"manifestUrl":"https://a.example/manifest.json"}],"agreedVersion":2,"agreed":[],"agreedWith":"elsewhere","pending":true}"""
        account.syncAddons(1)
        val put = website.sent("PUT", "/profiles/p1/addons").single()
        assertEquals("\"2\"", put.header("If-Match"))
        // Merged as on a first sync: the website's B stays.
        assertEquals(setOf("https://a.example/manifest.json", "https://b.example/manifest.json"), putUrls(put))
    }

    @Test
    fun aChangeMadeWhileTheListWasOnItsWayIsKept() = runTest {
        paired()
        lateinit var account: DeviceAccount
        val website = Website { method, path, _ ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"}]}""")
                "GET /profiles/p1/addons" -> {
                    // The viewer removes A while the website's list is on its way.
                    account.setAddons(1, emptyList())
                    HttpResponse(200, """{"addons":[{"manifestUrl":"https://a.example/manifest.json"}],"updatedAt":"x","version":4}""")
                }
                else -> null
            }
        }
        account = account(website)
        files.files["addons.json"] = """{"addons":[{"manifestUrl":"https://a.example/manifest.json"}],"agreedVersion":3,"agreed":[{"manifestUrl":"https://a.example/manifest.json"}],"agreedWith":"p1"}"""
        assertFalse(account.syncAddons(1))
        assertEquals(emptyList(), account.addons(1))
        assertTrue(account.addonsFileForTest().pending)
    }

    @Test
    fun aSeedThatMetTheWebsitesOwnListTakesTheMerge() = runTest {
        paired()
        var gets = 0
        val website = Website { method, path, request ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"}]}""")
                // Nothing set at first; by the time the list goes up, B was added there.
                "GET /profiles/p1/addons" -> if (gets++ == 0) {
                    HttpResponse(200, """{"addons":[],"version":0}""")
                } else {
                    HttpResponse(200, """{"addons":[{"manifestUrl":"https://b.example/manifest.json"}],"updatedAt":"x","version":1}""")
                }
                "PUT /profiles/p1/addons" -> if (request.header("If-Match") == "\"0\"") {
                    HttpResponse(412, """{"error":"Changed","code":"version_conflict"}""")
                } else {
                    HttpResponse(200, """{"addons":[],"updatedAt":"x","version":2}""")
                }
                else -> null
            }
        }
        val account = account(website)
        account.seedAddons(1, listOf(DeviceAddon(CINEMETA)))
        assertTrue(account.syncAddons(1))
        assertEquals(setOf(CINEMETA, "https://b.example/manifest.json"), account.addons(1).map { it.manifestUrl }.toSet())
    }

    @Test
    fun aFirstUploadThatStoppedPartWayCarriesOn() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me"},{"slot":2,"name":"Alex"}]}"""
        files.files["profiles/2/progress.json"] = "{}"
        val there = mutableListOf<Int>()
        var failSlot2 = true
        val website = Website { method, path, _ ->
            when {
                method == "GET" && path == "/devices/me/profiles" ->
                    HttpResponse(200, there.joinToString(",", """{"profiles":[""", "]}") { """{"slot":$it,"id":"p$it","name":"N$it"}""" })
                method == "PUT" && path == "/devices/me/profiles/2" && failSlot2 -> throw IllegalStateException("connection lost")
                method == "PUT" && path.startsWith("/devices/me/profiles/") -> {
                    val slot = path.substringAfterLast('/').toInt()
                    there += slot
                    HttpResponse(200, """{"profile":{"slot":$slot,"id":"p$slot","name":"N$slot"}}""")
                }
                else -> null
            }
        }
        val account = account(website)
        runCatching { account.refreshProfiles() }
        assertEquals(listOf(1), there)
        failSlot2 = false
        account.refreshProfiles()
        assertEquals(listOf(1, 2), there)
        assertEquals(listOf("p1", "p2"), account.profiles.map { it.websiteId })
        // Alex's files stayed: the slot was waiting to go up, not deleted on the website.
        assertNotNull(files.files["profiles/2/progress.json"])
    }

    @Test
    fun aSignOutWhileAPinIsCheckedLeavesNoPinState() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"},{"slot":2,"name":"Alex","websiteId":"p2","hasPin":true,"pinHash":"${ProfilePinHasher.hash("1234")}"}]}"""
        val account = account(Website { _, _, _ -> HttpResponse(401, "{}", mapOf("WWW-Authenticate" to "Bearer")) })
        assertEquals(UnlockResult.CantCheck, account.unlock(2, "1234"))
        assertFalse(account.isPaired)
        assertNull(account.profile(2)!!.pinHash)
        assertTrue(account.profilesFile.pinFailures.isEmpty())
    }

    @Test
    fun aPinAnswerForAProfileThatLeftTheSlotChangesNothing() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"},{"slot":2,"name":"Alex","websiteId":"p2","hasPin":true}]}"""
        lateinit var account: DeviceAccount
        var profiles = """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p2","name":"Alex","hasPin":true}]}"""
        val website = Website { method, path, _ ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, profiles)
                "POST /profiles/p2/verify" -> {
                    // Sam takes the slot while Alex's PIN is checked.
                    profiles = """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p9","name":"Sam","hasPin":true}]}"""
                    account.refreshProfiles()
                    HttpResponse(401, """{"error":"Wrong PIN"}""")
                }
                else -> null
            }
        }
        account = account(website)
        assertEquals(UnlockResult.CantCheck, account.unlock(2, "1234"))
        assertEquals("Sam", account.profile(2)!!.name)
        assertNull(account.profilesFile.pinFailures[2])
        assertNull(account.profile(2)!!.pinHash)
    }

    @Test
    fun anAnswerForAProfileThatLeftTheSlotWritesNoneOfItsFiles() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"},{"slot":2,"name":"Alex","websiteId":"p2"}]}"""
        lateinit var account: DeviceAccount
        var profiles = """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p2","name":"Alex"}]}"""
        val website = Website { method, path, _ ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, profiles)
                "GET /profiles/p2/addons" -> {
                    profiles = """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p9","name":"Sam"}]}"""
                    account.refreshProfiles()
                    HttpResponse(200, """{"addons":[{"manifestUrl":"https://a.example/manifest.json"}],"updatedAt":"x","version":4}""")
                }
                "GET /profiles/p2/home-layout" -> HttpResponse(200, """{"rows":[],"version":1}""")
                "GET /profiles/p2/settings/tv" -> {
                    profiles = """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p8","name":"Kim"}]}"""
                    account.refreshProfiles()
                    HttpResponse(200, """{"settings":{},"version":1}""")
                }
                else -> null
            }
        }
        account = account(website)
        account.refreshProfiles()
        assertFalse(account.syncAddons(2))
        assertNull(files.files["profiles/2/addons.json"])
        profiles = """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p2","name":"Alex"}]}"""
        account.refreshProfiles()
        assertFalse(account.pullLayoutAndSettings(2))
        assertNull(files.files["profiles/2/home-layout.json"])
        assertNull(files.files["profiles/2/synced-settings.json"])
    }

    @Test
    fun aSettingsEditIsAppliedAgainToWhatChangedMeanwhile() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"}]}"""
        var remote = """{"settings":{"a":1},"version":4}"""
        var conflicts = 1
        val website = Website { method, path, request ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"}]}""")
                "GET /profiles/p1/settings/tv" -> HttpResponse(200, remote)
                "PUT /profiles/p1/settings/tv" -> if (conflicts-- > 0) {
                    // Another device saved first.
                    remote = """{"settings":{"a":2},"version":5}"""
                    HttpResponse(412, """{"error":"Changed"}""")
                } else {
                    val sent = kotlinx.serialization.json.Json.parseToJsonElement(request.body!!) as kotlinx.serialization.json.JsonObject
                    HttpResponse(200, """{"settings":${sent["settings"]},"version":6}""")
                }
                else -> null
            }
        }
        val account = account(website)
        account.refreshProfiles()

        assertTrue(account.editSettings(1) { kotlinx.serialization.json.JsonObject(it + ("b" to kotlinx.serialization.json.JsonPrimitive(true))) })
        val puts = website.sent("PUT", "/profiles/p1/settings/tv")
        assertEquals(listOf("\"4\"", "\"5\""), puts.map { it.headers["If-Match"] })
        assertEquals("""{"settings":{"a":2,"b":true}}""", puts.last().body)
        assertEquals(DeviceSettings(kotlinx.serialization.json.Json.parseToJsonElement("""{"a":2,"b":true}""") as kotlinx.serialization.json.JsonObject, 6), account.settings(1))
    }

    @Test
    fun aHomeLayoutEditIsAppliedAgainToWhatChangedMeanwhile() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"}]}"""
        var remote = """{"rows":[{"key":"addon:a:movie:one"}],"version":4}"""
        var conflicts = 1
        val website = Website { method, path, request ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"}]}""")
                "GET /profiles/p1/home-layout" -> HttpResponse(200, remote)
                "PUT /profiles/p1/home-layout" -> if (conflicts-- > 0) {
                    // The row was moved on the website first.
                    remote = """{"rows":[{"key":"collection:x"},{"key":"addon:a:movie:one"}],"version":5}"""
                    HttpResponse(412, """{"error":"Changed"}""")
                } else {
                    val sent = kotlinx.serialization.json.Json.parseToJsonElement(request.body!!) as kotlinx.serialization.json.JsonObject
                    HttpResponse(200, """{"rows":${sent["rows"]},"version":6}""")
                }
                else -> null
            }
        }
        val account = account(website)
        account.refreshProfiles()

        assertTrue(account.editHomeLayout(1) { DeviceHomeRows.withShown(it, "addon:a:movie:one", shown = false, shownHere = emptyList()) })
        val puts = website.sent("PUT", "/profiles/p1/home-layout")
        assertEquals(listOf("\"4\"", "\"5\""), puts.map { it.headers["If-Match"] })
        assertEquals(
            DeviceHomeLayout(
                listOf(
                    com.fetch.tv.data.website.api.WebsiteHomeRow("collection:x"),
                    com.fetch.tv.data.website.api.WebsiteHomeRow("addon:a:movie:one", hidden = true)
                ),
                6
            ),
            account.homeLayout(1)
        )
    }

    @Test
    fun aPullThatReadAnOlderVersionKeepsTheEditSavedHereMeanwhile() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"}]}"""
        val website = Website { method, path, _ ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"}]}""")
                "GET /profiles/p1/home-layout" -> HttpResponse(200, """{"rows":[{"key":"addon:a:movie:one"}],"version":4}""")
                "GET /profiles/p1/settings/tv" -> {
                    // The row is hidden from this device while the pull waits for the settings.
                    files.files["home-layout.json"] = """{"rows":[{"key":"addon:a:movie:one","hidden":true}],"version":5}"""
                    HttpResponse(200, """{"settings":{"a":1},"version":2}""")
                }
                else -> null
            }
        }
        val account = account(website)
        account.refreshProfiles()

        assertTrue(account.pullLayoutAndSettings(1))
        assertEquals(
            DeviceHomeLayout(listOf(com.fetch.tv.data.website.api.WebsiteHomeRow("addon:a:movie:one", hidden = true)), 5),
            account.homeLayout(1)
        )
        assertEquals(2, account.settings(1).version)
    }

    @Test
    fun aProfilesApiKeysComeFromTheWebsiteAndLeaveWithTheSignIn() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"},{"slot":2,"name":"Alex","websiteId":"p2"}]}"""
        var keys = """{"keys":{"mdblist_api_key":" mdb-key ","introdb_api_key":""},"readable":true,"version":3}"""
        val website = Website { method, path, _ ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p2","name":"Alex"}]}""")
                "GET /profiles/p1/provider-keys" -> HttpResponse(200, keys)
                else -> null
            }
        }
        val account = account(website)
        account.refreshProfiles()

        assertNull(account.providerKey(1, "mdblist_api_key"))
        assertTrue(account.pullProviderKeys(1))
        assertEquals("mdb-key", account.providerKey(1, "mdblist_api_key"))
        // A blank key is no key; another profile has none of this one's.
        assertNull(account.providerKey(1, "introdb_api_key"))
        assertNull(account.providerKey(2, "mdblist_api_key"))
        // Kept in the Keychain, not in the profile's files.
        assertTrue(secrets.values.keys.any { it.contains("p1") && "mdb-key" in secrets.values[it]!! })
        assertTrue(files.files.values.none { "mdb-key" in it })
        assertFalse(account.pullProviderKeys(1))

        // Keys the website can't decrypt leave the last ones read.
        keys = """{"keys":{},"readable":false,"version":4}"""
        assertFalse(account.pullProviderKeys(1))
        assertEquals("mdb-key", account.providerKey(1, "mdblist_api_key"))

        // Removed on the website: removed here.
        keys = """{"keys":{},"readable":true,"version":5}"""
        assertTrue(account.pullProviderKeys(1))
        assertNull(account.providerKey(1, "mdblist_api_key"))

        keys = """{"keys":{"mdblist_api_key":"mdb-key"},"readable":true,"version":6}"""
        account.pullProviderKeys(1)
        account.signOut()
        assertNull(account.providerKey(1, "mdblist_api_key"))
        assertTrue(secrets.values.values.none { "mdb-key" in it })
    }

    @Test
    fun anApiKeyTypedHereGoesToTheWebsiteWithTheProfilesOtherKeysKept() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"}]}"""
        var stored = """{"keys":{"mdblist_api_key":"mdb-key"},"readable":true,"version":3}"""
        var conflictOnce = true
        val website = Website { method, path, request ->
            when ("$method $path") {
                "GET /devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Me"}]}""")
                "GET /profiles/p1/provider-keys" -> HttpResponse(200, stored)
                "PUT /profiles/p1/provider-keys" -> if (conflictOnce) {
                    conflictOnce = false
                    HttpResponse(412, """{"error":"Changed"}""")
                } else {
                    val keys = Json.parseToJsonElement(request.body!!).jsonObject["keys"]!!.jsonObject
                    stored = """{"keys":$keys,"readable":true,"version":4}"""
                    HttpResponse(200, stored)
                }
                else -> null
            }
        }
        val account = account(website)
        account.refreshProfiles()

        assertTrue(account.setProviderKey(1, "tmdb_api_key", " tmdb-key "))
        assertEquals("tmdb-key", account.providerKey(1, "tmdb_api_key"))
        assertEquals("mdb-key", account.providerKey(1, "mdblist_api_key"))
        assertTrue(account.setProviderKey(1, "mdblist_api_key", ""))
        assertNull(account.providerKey(1, "mdblist_api_key"))
        assertEquals("tmdb-key", account.providerKey(1, "tmdb_api_key"))

        // Keys the website can't read aren't overwritten.
        stored = """{"keys":{},"readable":false,"version":5}"""
        assertFalse(account.setProviderKey(1, "tmdb_api_key", "other"))
    }

    @Test
    fun aProfileDeletedOrReplacedOnTheWebsiteTakesItsApiKeysWithIt() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"},{"slot":2,"name":"Alex","websiteId":"p2"}]}"""
        var profiles = """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p2","name":"Alex"}]}"""
        val website = Website { method, path, _ ->
            when {
                "$method $path" == "GET /devices/me/profiles" -> HttpResponse(200, profiles)
                path.endsWith("/provider-keys") -> HttpResponse(200, """{"keys":{"mdblist_api_key":"key-${path.split('/')[2]}"},"readable":true,"version":1}""")
                else -> null
            }
        }
        val account = account(website)
        account.refreshProfiles()
        assertTrue(account.pullProviderKeys(1))
        assertTrue(account.pullProviderKeys(2))

        // Alex deleted, Me replaced by another profile in the same slot.
        profiles = """{"profiles":[{"slot":1,"id":"p3","name":"Sam"}]}"""
        account.refreshProfiles()
        assertTrue(secrets.values.values.none { "key-p1" in it || "key-p2" in it })
        assertNull(account.providerKey(1, "mdblist_api_key"))

        assertTrue(account.pullProviderKeys(1))
        assertEquals("key-p3", account.providerKey(1, "mdblist_api_key"))
        account.signOut()
        assertTrue(secrets.values.values.none { "key-" in it })
    }

    @Test
    fun simpleIsKeptOnTheDeviceThroughSyncsUntilTheSlotChangesHands() = runTest {
        paired()
        files.files["profiles.json"] = """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1"},{"slot":2,"name":"Gran","websiteId":"p2"}]}"""
        var profiles = """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p2","name":"Gran"}]}"""
        val account = account(Website { method, path, _ -> if ("$method $path" == "GET /devices/me/profiles") HttpResponse(200, profiles) else null })
        account.refreshProfiles()

        assertTrue(account.setSimple(2, true))
        assertFalse(account.setSimple(5, true))
        assertTrue(account.profile(2)!!.isSimple)
        assertFalse(account.profile(1)!!.isSimple)

        // Renamed on the website: still Simple here.
        profiles = """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p2","name":"Granny"}]}"""
        account.refreshProfiles()
        assertTrue(account.profile(2)!!.isSimple)

        // Another website profile in the slot starts as it is.
        profiles = """{"profiles":[{"slot":1,"id":"p1","name":"Me"},{"slot":2,"id":"p9","name":"Sam"}]}"""
        account.refreshProfiles()
        assertFalse(account.profile(2)!!.isSimple)

        assertTrue(account.setSimple(2, true))
        account.setSimple(2, false)
        assertFalse(account.profile(2)!!.isSimple)
    }

    // #1547: a kids profile reads the primary's addons; the primary has a PIN.
    private fun kidsReadingALockedPrimary() {
        paired()
        files.files["profiles.json"] =
            """{"profiles":[{"slot":1,"name":"Me","websiteId":"p1","hasPin":true},{"slot":3,"name":"Kids","websiteId":"p3","usesPrimaryAddons":true}]}"""
    }

    private fun primaryAddonsWebsite(verified: MutableList<String> = mutableListOf()) = Website { method, path, request ->
        when ("$method $path") {
            "GET /devices/me/profiles" -> HttpResponse(
                200,
                """{"profiles":[{"slot":1,"id":"p1","name":"Me","hasPin":true},{"slot":3,"id":"p3","name":"Kids","usesPrimaryAddons":true}]}"""
            )
            "POST /profiles/p1/verify" -> {
                verified += request.body!!
                if (request.body!!.contains("\"1234\"")) HttpResponse(200, """{"profileToken":"pt-addons"}""") else HttpResponse(401, """{"error":"Wrong PIN"}""")
            }
            "GET /profiles/p1/addons" -> if (request.header("x-profile-token") == "pt-addons") {
                HttpResponse(200, """{"addons":[{"manifestUrl":"https://a.example/manifest.json","enabled":true}],"updatedAt":"2026-12-01T00:00:00Z","version":2}""")
            } else {
                HttpResponse(403, """{"error":"PIN required","code":"profile_locked"}""")
            }
            else -> null
        }
    }

    @Test
    fun theMainProfilesPinLetsAProfileThatReadsItsAddonsSyncThemWithoutOpeningIt() = runTest {
        kidsReadingALockedPrimary()
        val account = account(primaryAddonsWebsite())
        account.refreshProfiles()
        assertFalse(account.canSyncAddons(3))
        // A profile with its own list never needs another's PIN.
        assertTrue(account.canSyncAddons(1))

        assertEquals(UnlockResult.WrongPin, account.unlockAddons(3, "0000"))
        assertFalse(account.canSyncAddons(3))
        assertEquals(UnlockResult.Opened, account.unlockAddons(3, "1234"))

        assertTrue(account.canSyncAddons(3))
        assertTrue(account.syncAddons(3))
        assertEquals(listOf(DeviceAddon("https://a.example/manifest.json", true)), account.addons(3))
        // The main profile itself still asks for its PIN on the picker.
        assertFalse(account.canOpenWithoutPin(1))

        // Kept across a restart, as the picker's tokens are, and forgotten with the profile's access.
        val restarted = account(primaryAddonsWebsite())
        assertTrue(restarted.canSyncAddons(3))
        restarted.forgetProfileAccess(setOf("p1"))
        assertFalse(restarted.canSyncAddons(3))
    }

    @Test
    fun theAddonsPinIsForgottenOnSignOutAndAfterTheTrustRunsOut() = runTest {
        kidsReadingALockedPrimary()
        val account = account(primaryAddonsWebsite())
        account.refreshProfiles()
        assertEquals(UnlockResult.Opened, account.unlockAddons(3, "1234"))
        testScheduler.advanceTimeBy(DeviceAccount.TOKEN_TRUST_MS + 1)
        assertFalse(account.canSyncAddons(3))

        assertEquals(UnlockResult.Opened, account.unlockAddons(3, "1234"))
        account.signOut()
        assertTrue(secrets.values.keys.none { it.startsWith("website.addons-token.") })
    }

    @Test
    fun theAddonsPinNeedsTheWebsiteAndCountsTowardsTheLockout() = runTest {
        kidsReadingALockedPrimary()
        val offline = account(Website { _, _, _ -> throw IllegalStateException("offline") })
        // Only the website gives a token: a PIN checked here couldn't sync anything.
        assertEquals(UnlockResult.CantCheck, offline.unlockAddons(3, "1234"))

        val account = account(primaryAddonsWebsite())
        account.refreshProfiles()
        val results = (1..8).map { account.unlockAddons(3, "0000") }
        assertTrue(results.any { it is UnlockResult.LockedOut })
        assertIs<UnlockResult.LockedOut>(account.unlock(1, "1234"))
    }

    @Test
    fun addonAddressesCompareWithoutTheManifestPath() {
        assertEquals(DeviceAccount.addonKey("https://A.example/x/manifest.json"), DeviceAccount.addonKey("https://a.example/x/"))
        assertEquals("https://a.example/x?k=1", DeviceAccount.addonKey("https://a.example/x/manifest.json?k=1"))
    }

    private fun DeviceAccount.addonsFileForTest(): DeviceAddonsFile =
        kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(DeviceAddonsFile.serializer(), files.files["addons.json"]!!)

    private companion object {
        const val API = "https://fetch.example.com/api"
        const val HUB = "https://hub.example/api"
        const val CINEMETA = "https://v3-cinemeta.strem.io/manifest.json"
        const val BASE_TIME = 1_800_000_000_000L
    }
}
