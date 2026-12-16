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
    fun `the size chip reads as on the Android TV app`() {
        assertNull(streamSizeBadgeLabel(null))
        assertNull(streamSizeBadgeLabel(0))
        assertEquals("SIZE 700 MB", streamSizeBadgeLabel(700L * 1024 * 1024))
        assertEquals("SIZE 4.2 GB", streamSizeBadgeLabel((4.2 * 1024 * 1024 * 1024).toLong()))
        assertEquals("SIZE 12.0 GB", streamSizeBadgeLabel(12L * 1024 * 1024 * 1024))
    }
}
