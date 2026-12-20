package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The Apple TV's collections editor, saved to the website as the Android TV's is (#1635). */
class CollectionEditingKitTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog"],"types":["movie"],
        "catalogs":[{"type":"movie","id":"top","name":"popular"},{"type":"movie","id":"find","name":"Search","extra":[{"name":"search","isRequired":true}]}]}"""

    /** The website, holding the collections at [version]; [otherDevice] saves once just before this one's first save. */
    private class Website(var collections: String, var otherDevice: String? = null) : HttpTransport {
        var version = 3
        val puts = mutableListOf<HttpRequest>()

        override suspend fun execute(request: HttpRequest): HttpResponse {
            val path = request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')
            if (path == "/collections" && request.method == "PUT") {
                puts += request
                otherDevice?.let {
                    collections = it
                    version++
                    otherDevice = null
                }
                if (request.headers["If-Match"] != "\"$version\"") return HttpResponse(412, """{"error":"version_conflict"}""")
                collections = (Json.parseToJsonElement(request.body!!).jsonObject["collections"] as JsonArray).toString()
                version++
                return HttpResponse(200, """{"collections":$collections,"version":$version}""")
            }
            return when (path) {
                "/collections" -> HttpResponse(200, """{"collections":$collections,"version":$version}""")
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"}]}""")
                "/profiles/p1/addons" -> HttpResponse(200, """{"addons":[{"manifestUrl":"https://addon.example/manifest.json"}],"updatedAt":"x","version":2}""")
                "/profiles/p1/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/profiles/p1/settings/tv" -> HttpResponse(200, """{"settings":{},"version":1}""")
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, """{"error":"$path"}""")
            }
        }

        fun ids(): List<String> = Json.parseToJsonElement(collections).jsonArray.map { it.jsonObject["id"].toString().trim('"') }
        fun collection(id: String): JsonObject = Json.parseToJsonElement(collections).jsonArray.first { it.jsonObject["id"].toString() == "\"$id\"" }.jsonObject
    }

    private fun kit(scope: TestScope, website: Website): FetchKit {
        val secrets = MemorySecrets()
        secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val kit = FetchKit(
            AddonClient(AddonTransport { AddonHttpResponse(200, manifest) }),
            scope, MemoryFiles(), secrets, website, "Apple TV", appVersion = "test"
        )
        kit.sync("test") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        kit.loadAddons { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        return kit
    }

    private fun edit(scope: TestScope, start: ((List<EditableCollection>?, String?) -> Unit) -> FetchRequest): List<EditableCollection> {
        var result: List<EditableCollection>? = null
        start { list, error -> assertNull(error); result = list }
        scope.testScheduler.advanceUntilIdle()
        return assertNotNull(result)
    }

    @Test
    fun `edits save as the website's next version and keep what another device saved meanwhile`() {
        val scope = TestScope()
        val website = Website(
            collections = """[{"id":"a","title":"Movies","folders":[{"id":"f1","title":"Marvel","futureKey":1}]}]""",
            otherDevice = """[{"id":"a","title":"Movies","folders":[{"id":"f1","title":"Marvel","futureKey":1}]},{"id":"z","title":"From the phone"}]"""
        )
        val kit = kit(scope, website)

        val after = edit(scope) { kit.pinCollection("a", true, it) }
        // The first save met the other device's; the edit went again onto theirs.
        assertEquals(2, website.puts.size)
        assertEquals(listOf("a", "z"), website.ids())
        assertEquals("true", website.collection("a")["pinToTop"].toString())
        assertEquals(listOf("a", "z"), after.map { it.id })
        assertEquals("1", website.collection("a")["folders"]!!.jsonArray[0].jsonObject["futureKey"].toString())
    }

    @Test
    fun `folders take an addon's catalog with its address and only catalogs that list without a search`() {
        val scope = TestScope()
        val website = Website("""[{"id":"a","title":"Movies","folders":[]}]""")
        val kit = kit(scope, website)

        val choices = kit.catalogChoices()
        assertEquals(listOf("Popular"), choices.map { it.name })

        val withFolder = edit(scope) { kit.addFolder("a", "Picks", it) }
        val folder = withFolder.single().folders.single()
        assertEquals("Picks", folder.title)
        val withSource = edit(scope) { kit.addCatalogSource("a", folder.id, choices.single(), it) }
        assertEquals(listOf("Popular"), withSource.single().folders.single().sources.map { it.title })
        val source = website.collection("a")["folders"]!!.jsonArray[0].jsonObject["sources"]!!.jsonArray[0].jsonObject
        assertEquals("\"https://addon.example/manifest.json\"", source["addonUrl"].toString())

        val emptied = edit(scope) { kit.removeSource("a", folder.id, withSource.single().folders.single().sources.single().key, it) }
        assertEquals(emptyList(), emptied.single().folders.single().sources.map { it.title })
        assertEquals(emptyList(), edit(scope) { kit.deleteCollection("a", it) })
    }
}
