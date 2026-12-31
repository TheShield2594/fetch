package com.fetch.tv.core.streams

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SyncedStreamBadgesTest {

    private fun document(vararg entries: Pair<String, JsonObject>) = buildJsonObject {
        put("version", 1)
        put("features", buildJsonObject {
            put(SyncedStreamBadges.FEATURE, JsonObject(entries.toMap()))
        })
    }

    private fun string(value: String) = buildJsonObject { put("type", "string"); put("value", value) }
    private fun boolean(value: Boolean) = buildJsonObject { put("type", "boolean"); put("value", value) }

    private val pack = """{"imports":[{"sourceUrl":"https://example.com/badges.json","filters":[
        {"id":"1","name":"Dolby Vision","pattern":"\\bDV\\b","imageURL":"https://example.com/dv.png"}]}]}"""

    @Test
    fun `nothing synced means the defaults`() {
        assertEquals(StreamBadgeSettings(), SyncedStreamBadges.from(JsonObject(emptyMap())))
        assertEquals(StreamBadgeSettings(), SyncedStreamBadges.from(document()))
    }

    @Test
    fun `reads the packs and the display switches`() {
        val settings = SyncedStreamBadges.from(
            document(
                SyncedStreamBadges.RULES_KEY to string(pack),
                SyncedStreamBadges.FILE_SIZE_KEY to boolean(false),
                SyncedStreamBadges.ADDON_LOGO_KEY to boolean(false),
                SyncedStreamBadges.PLACEMENT_KEY to string("top")
            )
        )
        assertEquals("Dolby Vision", settings.rules.activeImport!!.filters.single().name)
        assertEquals(false, settings.showFileSizeBadges)
        assertEquals(false, settings.showAddonLogo)
        assertEquals(StreamBadgePlacement.TOP, settings.badgePlacement)
    }

    @Test
    fun `reads the older one-pack shape`() {
        val legacy = """{"sourceUrl":"","filters":[{"name":"HDR","pattern":"HDR"}]}"""
        val rules = SyncedStreamBadges.from(document(SyncedStreamBadges.RULES_KEY to string(legacy))).rules
        assertEquals("Local badge rules", rules.activeImport!!.sourceUrl)
        assertEquals("HDR", rules.activeImport!!.filters.single().name)
    }

    @Test
    fun `anything unreadable falls back to its default`() {
        val settings = SyncedStreamBadges.from(
            document(
                SyncedStreamBadges.RULES_KEY to string("not json"),
                SyncedStreamBadges.FILE_SIZE_KEY to string("yes"),
                SyncedStreamBadges.PLACEMENT_KEY to string("SIDEWAYS")
            )
        )
        assertEquals(StreamBadgeSettings(), settings)
    }

    @Test
    fun `the rules in a document the website wrote match a stream`() {
        val doc = Json.parseToJsonElement(
            """{"version":1,"features":{"stream_badge_settings":{"stream_badge_rules":{"type":"string","value":${JsonPrimitive(pack)}}}}}"""
        ).jsonObject
        val filters = StreamBadgeMatcher.compile(SyncedStreamBadges.from(doc).rules)
        assertEquals(1, filters.size)
    }

    @Test
    fun `changed packs are written back and everything else stays`() {
        val doc = document(
            SyncedStreamBadges.RULES_KEY to string(pack),
            SyncedStreamBadges.FILE_SIZE_KEY to boolean(false),
            "from_a_newer_app" to string("kept")
        )
        val second = StreamBadgeImport("https://example.com/two.json", listOf(StreamBadgeFilter(name = "HDR", pattern = "HDR", isEnabled = false)))
        val written = SyncedStreamBadges.with(doc, SyncedStreamBadges.from(doc).rules.upsert(second))
        val read = SyncedStreamBadges.from(written)
        assertEquals(listOf("https://example.com/badges.json" to false, "https://example.com/two.json" to true), read.rules.imports.map { it.sourceUrl to it.isActive })
        assertEquals(false, read.rules.activeImport!!.filters.single().isEnabled)
        assertEquals(false, read.showFileSizeBadges)
        val feature = written["features"]!!.jsonObject[SyncedStreamBadges.FEATURE]!!.jsonObject
        assertEquals(string("kept"), feature["from_a_newer_app"])
        assertEquals(JsonPrimitive("string"), feature[SyncedStreamBadges.RULES_KEY]!!.jsonObject["type"])
        assertEquals(JsonPrimitive(1), written["version"])
    }

    @Test
    fun `removing the last pack leaves no entry as on the Android TV app`() {
        val doc = document(SyncedStreamBadges.RULES_KEY to string(pack), SyncedStreamBadges.FILE_SIZE_KEY to boolean(false))
        val written = SyncedStreamBadges.with(doc, SyncedStreamBadges.from(doc).rules.removeSource("https://example.com/badges.json"))
        assertEquals(document(SyncedStreamBadges.FILE_SIZE_KEY to boolean(false)), written)
    }

    @Test
    fun `a pack is written into settings that hold none`() {
        val import = StreamBadgeImport("https://example.com/a.json", listOf(StreamBadgeFilter(name = "HDR", pattern = "HDR")))
        assertEquals(listOf(import), SyncedStreamBadges.from(SyncedStreamBadges.with(JsonObject(emptyMap()), StreamBadgeRules(listOf(import)))).rules.imports)
    }

    @Test
    fun `the size chip reads as on the Android TV app`() {
        assertNull(streamSizeBadgeLabel(null))
        assertNull(streamSizeBadgeLabel(0))
        assertEquals("SIZE 700 MB", streamSizeBadgeLabel(700L * 1024 * 1024))
        assertEquals("SIZE 4.2 GB", streamSizeBadgeLabel((4.2 * 1024 * 1024 * 1024).toLong()))
        assertEquals("SIZE 12.0 GB", streamSizeBadgeLabel(12L * 1024 * 1024 * 1024))
    }
}
