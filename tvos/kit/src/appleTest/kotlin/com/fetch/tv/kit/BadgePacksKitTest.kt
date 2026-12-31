package com.fetch.tv.kit

import com.fetch.tv.core.streams.STREAM_BADGE_IMPORT_LIMIT
import com.fetch.tv.core.streams.StreamBadgeFilter
import com.fetch.tv.core.streams.StreamBadgeImport
import com.fetch.tv.core.streams.StreamBadgeRules
import com.fetch.tv.core.streams.SyncedStreamBadges
import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.website.device.DeviceFiles
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings › Playback › Badge packs (#1712): added by address, used one at a time, updated and removed. */
class BadgePacksKitTest {

    private fun pack(name: String) = """{"filters":[{"name":"$name","pattern":"$name","imageURL":"https://img.example/$name.png"}]}"""

    /** Badge packs by address, and a website that keeps a profile's settings and refuses an old version. */
    private class Web(val packs: MutableMap<String, String>, var settings: JsonObject = JsonObject(emptyMap())) : HttpTransport {
        var version = 1
        /** What another device saves just before this one's next save. */
        var otherDevice: JsonObject? = null
        /** Run while a pack is being read. */
        var whileReading: () -> Unit = {}

        override suspend fun execute(request: HttpRequest): HttpResponse {
            packs[request.url]?.let { whileReading(); return HttpResponse(200, it) }
            val path = request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')
            if (path == "/profiles/p1/settings/tv" && request.method == "PUT") {
                otherDevice?.let {
                    settings = it
                    version++
                    otherDevice = null
                }
                if (request.headers["If-Match"] != "\"$version\"") return HttpResponse(412, """{"error":"version_conflict"}""")
                settings = Json.parseToJsonElement(request.body!!).jsonObject["settings"]!!.jsonObject
                version++
            }
            return when (path) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"},{"slot":2,"id":"p2","name":"Kim"}]}""")
                "/profiles/p1/addons" -> HttpResponse(200, """{"addons":[],"updatedAt":"x","version":2}""")
                "/profiles/p1/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/profiles/p1/settings/tv" -> HttpResponse(200, """{"settings":$settings,"version":$version}""")
                "/profiles/p2/addons" -> HttpResponse(200, """{"addons":[],"updatedAt":"x","version":2}""")
                "/profiles/p2/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/profiles/p2/settings/tv" -> if (request.method == "PUT") error("saved to the wrong profile") else HttpResponse(200, """{"settings":{},"version":1}""")
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, """{"error":"not found"}""")
            }
        }
    }

    private fun kit(scope: TestScope, web: Web, paired: Boolean = false): FetchKit {
        val secrets = MemorySecrets()
        if (paired) secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val kit = FetchKit(AddonClient(AddonTransport { AddonHttpResponse(404, "") }), scope, MemoryFiles(), secrets, web, "Apple TV", appVersion = "test")
        kit.guideDispatcher = StandardTestDispatcher(scope.testScheduler)
        if (paired) {
            kit.sync("test") { _, error -> assertNull(error) }
            scope.testScheduler.advanceUntilIdle()
        }
        return kit
    }

    /** The answer and the error of [call]. */
    private fun run(scope: TestScope, call: ((Boolean?, String?) -> Unit) -> FetchRequest): Pair<Boolean?, String?> {
        var answer: Pair<Boolean?, String?> = null to "no answer"
        call { value, error -> answer = value to error }
        scope.testScheduler.advanceUntilIdle()
        return answer
    }

    private val saved = true to null

    private fun url(name: String) = "https://packs.example/$name.json"

    @Test
    fun `a pack added by its address is the one in use and one is used at a time`() {
        val scope = TestScope()
        val kit = kit(scope, Web(mutableMapOf(url("one") to pack("HDR"), url("two") to pack("REMUX"))))
        assertTrue(kit.badgePacks().isEmpty())
        assertEquals(saved, run(scope) { kit.addBadgePack(" ${url("one")} ", it) })
        assertEquals(saved, run(scope) { kit.addBadgePack(url("two"), it) })
        assertEquals(listOf(false, true), kit.badgePacks().map { it.isActive })
        assertEquals("packs.example · one", kit.badgePacks().first().name)
        assertEquals(listOf("HDR"), kit.badgePacks().first().badges.map { it.name })

        assertEquals(saved, run(scope) { kit.useBadgePack(url("one"), it) })
        assertEquals(listOf(true, false), kit.badgePacks().map { it.isActive })

        // The one in use goes, so the one left is used.
        assertEquals(saved, run(scope) { kit.removeBadgePack(url("one"), it) })
        assertEquals(listOf(url("two") to true), kit.badgePacks().map { it.url to it.isActive })
        assertEquals(saved, run(scope) { kit.removeBadgePack(url("two"), it) })
        assertTrue(kit.badgePacks().isEmpty())
    }

    @Test
    fun `what cannot be added says why and changes nothing`() {
        val scope = TestScope()
        val kit = kit(scope, Web(mutableMapOf(url("page") to "<html></html>", url("empty") to """{"filters":[]}""")))
        assertEquals(FetchKit.BADGE_PACK_UNREADABLE, run(scope) { kit.addBadgePack("  ", it) }.second)
        assertEquals("The address must start with http:// or https://.", run(scope) { kit.addBadgePack("packs.example/a.json", it) }.second)
        assertEquals(FetchKit.BADGE_PACK_UNREADABLE, run(scope) { kit.addBadgePack(url("missing"), it) }.second)
        assertEquals(FetchKit.BADGE_PACK_UNREADABLE, run(scope) { kit.addBadgePack(url("page"), it) }.second)
        assertEquals(FetchKit.BADGE_PACK_UNREADABLE, run(scope) { kit.addBadgePack(url("empty"), it) }.second)
        assertTrue(kit.badgePacks().isEmpty())
    }

    @Test
    fun `a fourth pack is refused but one already there is updated`() {
        val scope = TestScope()
        val web = Web(mutableMapOf(url("a") to pack("A1"), url("b") to pack("B1"), url("c") to pack("C1"), url("d") to pack("D1")))
        val kit = kit(scope, web)
        listOf("a", "b", "c").forEach { name -> assertEquals(saved, run(scope) { kit.addBadgePack(url(name), it) }) }
        assertTrue("$STREAM_BADGE_IMPORT_LIMIT" in FetchKit.BADGE_PACKS_FULL)
        assertEquals(STREAM_BADGE_IMPORT_LIMIT, kit.badgePacks().size)
        assertEquals(FetchKit.BADGE_PACKS_FULL, run(scope) { kit.addBadgePack(url("d"), it) }.second)
        web.packs[url("a")] = pack("A2")
        assertEquals(saved, run(scope) { kit.addBadgePack(url("a"), it) })
        assertEquals(listOf("A2", "B1", "C1"), kit.badgePacks().map { it.badges.single().name })
    }

    @Test
    fun `updating a pack leaves which one is in use and a failed update leaves its badges`() {
        val scope = TestScope()
        val web = Web(mutableMapOf(url("a") to pack("A1"), url("b") to pack("B1")))
        val kit = kit(scope, web)
        listOf("a", "b").forEach { name -> run(scope) { kit.addBadgePack(url(name), it) } }
        web.packs[url("a")] = pack("A2")
        assertEquals(saved, run(scope) { kit.updateBadgePack(url("a"), it) })
        assertEquals(listOf("A2" to false, "B1" to true), kit.badgePacks().map { it.badges.single().name to it.isActive })
        web.packs.remove(url("a"))
        assertEquals(FetchKit.BADGE_PACK_UNREADABLE, run(scope) { kit.updateBadgePack(url("a"), it) }.second)
        assertEquals("A2", kit.badgePacks().first().badges.single().name)
    }

    @Test
    fun `packs are saved to the profile over what another device saved meanwhile`() {
        val scope = TestScope()
        val web = Web(mutableMapOf(url("mine") to pack("HDR")))
        val kit = kit(scope, web, paired = true)
        fun import(source: String) = StreamBadgeImport(source, listOf(StreamBadgeFilter(name = "X", pattern = "X")))
        web.otherDevice = SyncedStreamBadges.with(JsonObject(emptyMap()), StreamBadgeRules(listOf(import("pasted:pack-1"))))
        assertEquals(saved, run(scope) { kit.addBadgePack(url("mine"), it) })
        assertEquals(listOf("pasted:pack-1", url("mine")), SyncedStreamBadges.from(web.settings).rules.imports.map { it.sourceUrl })
        assertFalse(kit.badgePacks().first().canUpdate)

        // Others filled the last places meanwhile: theirs stay, and this one isn't added.
        assertEquals(saved, run(scope) { kit.removeBadgePack(url("mine"), it) })
        web.otherDevice = SyncedStreamBadges.with(JsonObject(emptyMap()), StreamBadgeRules((1..3).map { import("pasted:pack-$it") }))
        assertEquals(FetchKit.BADGE_PACKS_FULL, run(scope) { kit.addBadgePack(url("mine"), it) }.second)
        assertEquals(3, SyncedStreamBadges.from(web.settings).rules.imports.size)
    }

    @Test
    fun `a pack read while another profile opens is saved to the profile that asked`() {
        val scope = TestScope()
        val web = Web(mutableMapOf(url("a") to pack("A1")))
        val kit = kit(scope, web, paired = true)
        web.whileReading = { assertTrue(kit.openProfile(2)) }
        assertEquals(saved, run(scope) { kit.addBadgePack(url("a"), it) })
        assertEquals(2, kit.currentSlot)
        assertTrue(kit.badgePacks().isEmpty())
        assertEquals(listOf(url("a")), SyncedStreamBadges.from(web.settings).rules.imports.map { it.sourceUrl })
    }

    @Test
    fun `settings the Apple TV could not keep are not said to be saved`() {
        val full = object : DeviceFiles {
            override fun read(path: String): String? = null
            override fun write(path: String, text: String?) = Unit
        }
        assertFalse(DeviceSettingsStore(full).edit(1) { it })
        assertTrue(DeviceSettingsStore(MemoryFiles()).edit(1) { it })
    }

    @Test
    fun `packs are named after where they came from`() {
        assertEquals("example.com · badges", badgePackName("https://user:secret@example.com:8080/packs/badges.json?key=1#top"))
        assertEquals("example.com", badgePackName("http://example.com/"))
        assertEquals("fetch://custom", badgePackName("fetch://custom"))
    }
}
