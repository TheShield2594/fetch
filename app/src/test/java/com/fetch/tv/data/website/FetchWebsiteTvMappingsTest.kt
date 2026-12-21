package com.fetch.tv.data.website

import com.fetch.tv.core.sync.SyncCatalogItem
import com.fetch.tv.core.sync.SyncHomeCatalogPayload
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FetchWebsiteTvMappingsTest {

    // ─── Addons ───

    @Test
    fun `an addon base URL becomes its manifest address, query kept after it`() {
        assertEquals(
            "https://torrentio.example/debrid=KEY/manifest.json",
            FetchWebsiteTvMappings.toManifestUrl("https://torrentio.example/debrid=KEY/")
        )
        assertEquals(
            "https://addon.example/manifest.json?token=abc",
            FetchWebsiteTvMappings.toManifestUrl("https://addon.example?token=abc")
        )
        assertEquals(
            "https://addon.example/manifest.json",
            FetchWebsiteTvMappings.toManifestUrl("https://addon.example/manifest.json")
        )
    }

    @Test
    fun `a manifest address comes back as the base URL the TV stores`() {
        assertEquals("https://torrentio.example/debrid=KEY", FetchWebsiteTvMappings.toTvAddonUrl("https://torrentio.example/debrid=KEY/manifest.json"))
        assertEquals("https://addon.example?token=abc", FetchWebsiteTvMappings.toTvAddonUrl("https://addon.example/manifest.json?token=abc"))
    }

    // ─── Home layout ───

    private fun catalog(addonId: String, type: String, catalogId: String, enabled: Boolean = true, order: Int = 0, customTitle: String = "") =
        SyncCatalogItem(addonId = addonId, type = type, catalogId = catalogId, enabled = enabled, order = order, customTitle = customTitle)

    private fun collection(id: String, order: Int = 0) =
        SyncCatalogItem(addonId = "", type = "", catalogId = "", order = order, isCollection = true, collectionId = id)

    @Test
    fun `row keys match the website's, encodeURIComponent included`() {
        assertEquals("addon:org.x%3Ay:movie:top%20rated", FetchWebsiteTvMappings.rowKey(catalog("org.x:y", "movie", "top rated")))
        assertEquals("collection:abc", FetchWebsiteTvMappings.rowKey(collection("abc")))
        assertEquals("a-_.!~*'()%2F%C3%A9", FetchWebsiteTvMappings.encodeUriComponent("a-_.!~*'()/é"))
    }

    @Test
    fun `a push sends the TV's order and keeps the rows only the website places`() {
        val payload = SyncHomeCatalogPayload(
            items = listOf(
                catalog("com.cinemeta", "series", "top", order = 1, enabled = false),
                catalog("com.cinemeta", "movie", "top", order = 0, customTitle = "Films"),
                collection("c1", order = 2)
            )
        )
        val remote = listOf(
            WebsiteHomeRow(key = "builtin:continue_watching", source = "builtin"),
            WebsiteHomeRow(key = "addon:com.cinemeta:movie:top", source = "addon"),
            WebsiteHomeRow(key = "list:l1", hidden = true, title = "Watchlist", source = "list")
        )

        val rows = FetchWebsiteTvMappings.toWebsiteRows(payload, remote, installedAddonIds = setOf("com.cinemeta"))

        assertEquals(
            listOf(
                "builtin:continue_watching" to false,
                "addon:com.cinemeta:movie:top" to false,
                "list:l1" to true,
                "addon:com.cinemeta:series:top" to true,
                "collection:c1" to false
            ),
            rows.map { it.key to it.hidden }
        )
        assertEquals("Films", rows.first { it.key == "addon:com.cinemeta:movie:top" }.title)
        // What the website calls a row's source is never sent back.
        assertEquals(listOf<String?>(null), rows.map { it.source }.distinct())
    }

    @Test
    fun `rows of an addon the TV left out stay while it is installed, and go once it is removed`() {
        val payload = SyncHomeCatalogPayload(items = listOf(catalog("com.cinemeta", "movie", "top")))
        val remote = listOf(
            WebsiteHomeRow(key = "addon:com.torrentio:movie:popular", hidden = true),
            WebsiteHomeRow(key = "addon:com.cinemeta:movie:top"),
            WebsiteHomeRow(key = "addon:com.removed:series:new")
        )

        val rows = FetchWebsiteTvMappings.toWebsiteRows(payload, remote, installedAddonIds = setOf("com.cinemeta", "com.torrentio"))

        assertEquals(
            listOf("addon:com.torrentio:movie:popular" to true, "addon:com.cinemeta:movie:top" to false),
            rows.map { it.key to it.hidden }
        )
    }

    @Test
    fun `a pull takes the website's order and visibility, keeping titles renamed on the TV`() {
        val local = SyncHomeCatalogPayload(
            hideUnreleasedContent = true,
            items = listOf(catalog("com.cinemeta", "movie", "top", customTitle = "Films"), collection("c1", order = 1))
        )
        val rows = listOf(
            WebsiteHomeRow(key = "list:l1"),
            WebsiteHomeRow(key = "collection:c1", hidden = true),
            WebsiteHomeRow(key = "addon:com.cinemeta:movie:top"),
            WebsiteHomeRow(key = "addon:com.new%3Aaddon:series:latest")
        )

        val payload = FetchWebsiteTvMappings.fromWebsiteRows(rows, local)

        assertEquals(true, payload.hideUnreleasedContent)
        assertEquals(
            listOf("collection:c1", "addon:com.cinemeta:movie:top", "addon:com.new%3Aaddon:series:latest"),
            payload.items.map { FetchWebsiteTvMappings.rowKey(it) }
        )
        assertEquals(listOf(0, 1, 2), payload.items.map { it.order })
        assertEquals(false, payload.items[0].enabled)
        assertEquals("Films", payload.items[1].customTitle)
        assertEquals("com.new:addon", payload.items[2].addonId)
    }

    @Test
    fun `a pull takes a catalog row's name from the website once it says what the row's own name is`() {
        val local = SyncHomeCatalogPayload(
            items = listOf(
                catalog("com.cinemeta", "movie", "top", customTitle = "Films"),
                catalog("com.cinemeta", "series", "top", order = 1),
                catalog("com.cinemeta", "movie", "year", customTitle = "By year", order = 2)
            )
        )
        val rows = listOf(
            // Renamed back on the website: the TV's own name goes.
            WebsiteHomeRow(key = "addon:com.cinemeta:movie:top", title = "Popular", defaultTitle = "Popular"),
            // Renamed on the website.
            WebsiteHomeRow(key = "addon:com.cinemeta:series:top", title = "Shows", defaultTitle = "Popular"),
            // An older website, or a row it can't resolve: the TV's name stands.
            WebsiteHomeRow(key = "addon:com.cinemeta:movie:year", title = "Year")
        )

        val payload = FetchWebsiteTvMappings.fromWebsiteRows(rows, local)

        assertEquals(listOf("", "Shows", "By year"), payload.items.map { it.customTitle })
    }

    @Test
    fun `a push does not send back the website's own names for the rows it keeps`() {
        val remote = listOf(WebsiteHomeRow(key = "list:l1", title = "Watchlist", source = "list", defaultTitle = "Watchlist"))
        val rows = FetchWebsiteTvMappings.toWebsiteRows(SyncHomeCatalogPayload(), remote, installedAddonIds = emptySet())
        assertEquals(listOf(WebsiteHomeRow(key = "list:l1", title = "Watchlist")), rows)
    }

    // ─── The TV's own rows (#1683) ───

    private val builtIns = listOf("builtin_live_now", "builtin_watchlist", "builtin_new_episodes")

    private fun builtIn(key: String, order: Int, enabled: Boolean = true) =
        SyncCatalogItem(addonId = "", type = "", catalogId = "", enabled = enabled, order = order, builtIn = key)

    /** The website's layout before anybody arranged the TV's rows. */
    private fun undecided(vararg others: String) =
        listOf(WebsiteHomeRow("builtin:continue_watching")) +
            builtIns.map { WebsiteHomeRow(it.replaceFirst('_', ':'), placed = false) } +
            others.map { WebsiteHomeRow(it) }

    private val top = "addon:com.cinemeta:movie:top"

    @Test
    fun `built-in rows go only to a website that lists them`() {
        val payload = SyncHomeCatalogPayload(items = listOf(catalog("com.cinemeta", "movie", "top"), builtIn(builtIns[0], 1)))
        val older = listOf(WebsiteHomeRow("builtin:continue_watching"), WebsiteHomeRow(top))
        val ids = setOf("com.cinemeta")
        assertEquals(older, FetchWebsiteTvMappings.toWebsiteRows(payload, older, ids))
        assertEquals(older, FetchWebsiteTvMappings.mergeWebsiteRows(older, payload, older, ids))
        assertEquals(null, FetchWebsiteTvMappings.withUnplacedBuiltIns(older, payload, ids))
        assertTrue(FetchWebsiteTvMappings.toWebsiteRows(payload, undecided(top), ids).any { it.key == "builtin:live_now" })
    }

    @Test
    fun `a pull takes the built-in rows somebody arranged and leaves the rest to this TV`() {
        val rows = listOf(
            WebsiteHomeRow("builtin:continue_watching"),
            WebsiteHomeRow("builtin:watchlist", placed = false),
            WebsiteHomeRow(top),
            WebsiteHomeRow("builtin:live_now", hidden = true),
            WebsiteHomeRow("builtin:from_a_newer_tv")
        )
        val items = FetchWebsiteTvMappings.fromWebsiteRows(rows, SyncHomeCatalogPayload()).items
        assertEquals(listOf("com.cinemeta_movie_top" to true, "builtin_live_now" to false), items.map { it.homeKey to it.enabled })
    }

    @Test
    fun `this TV's own place for a row nobody arranged goes up, and nothing else of the layout changes`() {
        val remote = undecided("addon:com.cinemeta:series:top", top)
        // This TV still has the catalogs the other way round, and Live now off and last.
        val local = SyncHomeCatalogPayload(
            items = listOf(
                builtIn(builtIns[1], 0),
                builtIn(builtIns[2], 1),
                catalog("com.cinemeta", "movie", "top", order = 2),
                catalog("com.cinemeta", "series", "top", order = 3),
                builtIn(builtIns[0], 4, enabled = false)
            )
        )
        val rows = FetchWebsiteTvMappings.withUnplacedBuiltIns(remote, local, setOf("com.cinemeta"))!!
        assertEquals(
            listOf(
                "builtin:continue_watching" to false,
                "builtin:watchlist" to false,
                "builtin:new_episodes" to false,
                "addon:com.cinemeta:series:top" to false,
                top to false,
                "builtin:live_now" to true
            ),
            rows.map { it.key to it.hidden }
        )
    }

    @Test
    fun `a TV that has the built-in rows where they start has nothing to send`() {
        val local = SyncHomeCatalogPayload(
            items = builtIns.mapIndexed { index, key -> builtIn(key, index) } + catalog("com.cinemeta", "movie", "top", order = 3)
        )
        assertEquals(null, FetchWebsiteTvMappings.withUnplacedBuiltIns(undecided(top), local, setOf("com.cinemeta")))
    }

    // ─── Settings ───

    private val json = Json

    private fun blob(text: String): JsonObject = json.parseToJsonElement(text) as JsonObject

    private fun value(blob: JsonObject, feature: String, key: String): String? =
        ((blob["features"] as JsonObject)[feature] as? JsonObject)?.get(key)?.let { (it as JsonObject)["value"].toString() }

    @Test
    fun `a change on either side survives the other's`() {
        val base = blob("""{"version":1,"features":{"player_settings":{"a":{"type":"int","value":1},"b":{"type":"int","value":1}}}}""")
        val local = blob("""{"version":1,"features":{"player_settings":{"a":{"type":"int","value":2},"b":{"type":"int","value":1}}}}""")
        val remote = blob("""{"version":1,"features":{"player_settings":{"a":{"type":"int","value":1},"b":{"type":"int","value":3}}}}""")

        val merged = FetchWebsiteTvMappings.mergeSettings(base, local, remote)

        assertEquals("2", value(merged, "player_settings", "a"))
        assertEquals("3", value(merged, "player_settings", "b"))
    }

    @Test
    fun `a key reset on the TV is removed, one the TV never had is kept`() {
        val base = blob("""{"features":{"player_settings":{"size":{"type":"int","value":120}}}}""")
        val local = blob("""{"features":{"player_settings":{}}}""")
        val remote = blob("""{"features":{"player_settings":{"size":{"type":"int","value":120},"from_a_newer_tv":{"type":"boolean","value":true}}}}""")

        val merged = FetchWebsiteTvMappings.mergeSettings(base, local, remote)

        assertEquals(null, value(merged, "player_settings", "size"))
        assertEquals("true", value(merged, "player_settings", "from_a_newer_tv"))
    }

    @Test
    fun `features and fields this TV doesn't sync are the website's untouched`() {
        val local = blob("""{"version":1,"features":{"player_settings":{"a":{"type":"int","value":2}}}}""")
        val remote = blob("""{"version":2,"features":{"future_settings":{"x":{"type":"string","value":"y"}}},"extra":true}""")

        val merged = FetchWebsiteTvMappings.mergeSettings(base = null, local = local, remote = remote)

        assertEquals("\"y\"", value(merged, "future_settings", "x"))
        assertEquals("2", value(merged, "player_settings", "a"))
        assertEquals("true", merged["extra"].toString())
        assertEquals("2", merged["version"].toString())
    }

    @Test
    fun `a first sync keeps the website's value for a key both sides hold, and the TV's for the rest`() {
        val local = blob("""{"features":{"player_settings":{"size":{"type":"int","value":90},"bold":{"type":"boolean","value":true},"same":{"type":"int","value":1}}}}""")
        val remote = blob("""{"features":{"player_settings":{"size":{"type":"int","value":120},"same":{"type":"int","value":1},"web_only":{"type":"int","value":3}}}}""")

        val merged = FetchWebsiteTvMappings.mergeSettings(base = null, local = local, remote = remote)

        assertEquals("120", value(merged, "player_settings", "size"))
        assertEquals("true", value(merged, "player_settings", "bold"))
        assertEquals("3", value(merged, "player_settings", "web_only"))
        assertEquals(
            listOf("player_settings/size"),
            FetchWebsiteTvMappings.firstSyncDifferences(local, remote)
        )
    }

    @Test
    fun `a first sync against an empty website document changes nothing on the TV`() {
        val local = blob("""{"features":{"player_settings":{"size":{"type":"int","value":90}}}}""")
        val remote = blob("""{}""")

        val merged = FetchWebsiteTvMappings.mergeSettings(base = null, local = local, remote = remote)

        assertEquals("90", value(merged, "player_settings", "size"))
        assertEquals(emptyList<String>(), FetchWebsiteTvMappings.firstSyncDifferences(local, remote))
    }

    @Test
    fun `a key this TV never syncs keeps the website's value instead of reading as removed`() {
        val base = blob("""{"features":{"mdblist_settings":{"mdblist_api_key":{"type":"string","value":"k"},"enabled":{"type":"boolean","value":true}}}}""")
        val local = blob("""{"features":{"mdblist_settings":{"enabled":{"type":"boolean","value":true}}}}""")
        val remote = base

        val merged = FetchWebsiteTvMappings.mergeSettings(base, local, remote) { feature, key ->
            feature == "mdblist_settings" && key == "mdblist_api_key"
        }

        assertEquals("\"k\"", value(merged, "mdblist_settings", "mdblist_api_key"))
    }

    private fun rulesBlob(feature: String, key: String, rules: String): JsonObject = buildJsonObject {
        put("features", buildJsonObject {
            put(feature, buildJsonObject {
                put(key, buildJsonObject {
                    put("type", JsonPrimitive("string"))
                    put("value", JsonPrimitive(rules))
                })
            })
        })
    }

    private fun rules(blob: JsonObject, feature: String, key: String): JsonObject {
        val entry = ((blob["features"] as JsonObject)[feature] as JsonObject)[key] as JsonObject
        assertEquals("\"string\"", entry["type"].toString())
        return json.parseToJsonElement((entry["value"] as JsonPrimitive).content) as JsonObject
    }

    @Test
    fun `a ranking edit on the website survives a release group preferred on the TV`() {
        val key = "stream_ranking_rules"
        val base = rulesBlob("player_settings", key, """{"preferredReleaseGroups":["A"]}""")
        val local = rulesBlob("player_settings", key, """{"preferredReleaseGroups":["A","TVGROUP"]}""")
        val remote = rulesBlob("player_settings", key, """{"preferredReleaseGroups":["A"],"maxResults":5,"preferHdr":false}""")

        val merged = FetchWebsiteTvMappings.mergeSettings(base, local, remote)

        assertEquals(
            json.parseToJsonElement("""{"preferredReleaseGroups":["A","TVGROUP"],"maxResults":5,"preferHdr":false}"""),
            rules(merged, "player_settings", key)
        )
    }

    @Test
    fun `badge rules changed on both sides merge by filter id`() {
        val key = "stream_badge_rules"
        val feature = "stream_badge_settings"
        val base = rulesBlob(feature, key, """{"imports":[{"sourceUrl":"u","filters":[{"id":"1","isEnabled":true},{"id":"2","isEnabled":true}],"isActive":true}]}""")
        val local = rulesBlob(feature, key, """{"imports":[{"sourceUrl":"u","filters":[{"id":"1","isEnabled":false},{"id":"2","isEnabled":true}],"isActive":true}]}""")
        val remote = rulesBlob(feature, key, """{"imports":[{"sourceUrl":"u","filters":[{"id":"1","isEnabled":true},{"id":"2","isEnabled":false}],"isActive":true}]}""")

        val merged = FetchWebsiteTvMappings.mergeSettings(base, local, remote)

        assertEquals(
            json.parseToJsonElement("""{"imports":[{"sourceUrl":"u","filters":[{"id":"1","isEnabled":false},{"id":"2","isEnabled":false}],"isActive":true}]}"""),
            rules(merged, feature, key)
        )
    }

    @Test
    fun `rules that aren't JSON fall back to the TV's value`() {
        val key = "stream_ranking_rules"
        val base = rulesBlob("player_settings", key, """{"maxResults":0}""")
        val local = rulesBlob("player_settings", key, """{"maxResults":3}""")
        val remote = rulesBlob("player_settings", key, "not json")

        val merged = FetchWebsiteTvMappings.mergeSettings(base, local, remote)

        assertEquals(json.parseToJsonElement("""{"maxResults":3}"""), rules(merged, "player_settings", key))
    }

    @Test
    fun `rules only the website changed are taken whole`() {
        val key = "stream_ranking_rules"
        val base = rulesBlob("player_settings", key, """{"maxResults":0}""")
        val remote = rulesBlob("player_settings", key, """{"maxResults":5}""")

        val merged = FetchWebsiteTvMappings.mergeSettings(base, base, remote)

        assertEquals(remote, merged)
    }
}
