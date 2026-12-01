package com.fetch.desktop.sync

import com.fetch.tv.core.streams.StreamBadgeFilter
import com.fetch.tv.core.streams.StreamBadgeImport
import com.fetch.tv.core.streams.StreamBadgePlacement
import com.fetch.tv.core.streams.StreamBadgeRules
import com.fetch.tv.core.streams.StreamBadgeSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamBadgesSyncTest {

    private val rules = StreamBadgeRules(
        imports = listOf(
            StreamBadgeImport(
                sourceUrl = "https://example.com/badges.json",
                filters = listOf(StreamBadgeFilter(id = "4k", name = "4K", pattern = "2160p"))
            )
        )
    )

    private fun blob(rulesJson: String?) = Json.parseToJsonElement(
        """{"version":1,"features":{"stream_badge_settings":{
            ${rulesJson?.let { "\"stream_badge_rules\":{\"type\":\"string\",\"value\":${JsonPrimitive(it)}}," } ?: ""}
            "show_file_size_badges":{"type":"boolean","value":false},
            "stream_badge_placement":{"type":"string","value":"TOP"}}}}"""
    ).jsonObject

    private fun features(blob: JsonObject, feature: String) = blob["features"]!!.jsonObject[feature]!!.jsonObject

    @Test
    fun `the website's badge switches and the TV's packs apply here`() {
        val rulesJson = Json.encodeToString(StreamBadgeRules.serializer(), rules)
        val remote = SyncSettingsBlob.sharedSettings(blob(rulesJson)).streamBadges!!
        val applied = remote.applyTo(StreamBadgeSettings())
        assertFalse(applied.showFileSizeBadges)
        assertTrue("unset keys keep this computer's value", applied.showAddonLogo)
        assertEquals(StreamBadgePlacement.TOP, applied.badgePlacement)
        assertEquals("https://example.com/badges.json", applied.rules.activeImport?.sourceUrl)
    }

    @Test
    fun `a blob without packs leaves this computer's packs alone`() {
        val remote = SyncSettingsBlob.sharedSettings(blob(rulesJson = null)).streamBadges!!
        assertNull(remote.rules)
        val mine = StreamBadgeSettings(rules = rules)
        assertEquals(rules.normalized(), remote.applyTo(mine).rules)
    }

    @Test
    fun `a blob with no badge settings has none`() {
        val empty = Json.parseToJsonElement("""{"version":1,"features":{}}""").jsonObject
        assertNull(SyncSettingsBlob.sharedSettings(empty).streamBadges)
    }

    @Test
    fun `a change here pushes only what changed and keeps the TV's other keys`() {
        val before = RemoteStreamBadges.from(StreamBadgeSettings(rules = rules))
        val after = RemoteStreamBadges.from(StreamBadgeSettings(rules = rules, badgePlacement = StreamBadgePlacement.TOP))
        val diff = after.changedFrom(before)!!
        assertEquals(RemoteStreamBadges(placement = "TOP"), diff)

        val pushed = SyncSettingsBlob.withSharedSettings(blob(rulesJson = "{}"), RemoteSharedSettings(streamBadges = diff))
        val badges = features(pushed, SyncSettingsBlob.STREAM_BADGES)
        assertEquals("TOP", badges["stream_badge_placement"]!!.jsonObject["value"]!!.jsonPrimitive.content)
        assertEquals("false", badges["show_file_size_badges"]!!.jsonObject["value"]!!.jsonPrimitive.content)
        assertTrue(badges.containsKey("stream_badge_rules"))
    }

    @Test
    fun `packs round-trip through the blob and removing the last one removes the key`() {
        val withPacks = SyncSettingsBlob.withSharedSettings(null, RemoteSharedSettings(streamBadges = RemoteStreamBadges(rules = rules)))
        assertEquals(rules.normalized(), SyncSettingsBlob.sharedSettings(withPacks).streamBadges!!.rules)

        val cleared = SyncSettingsBlob.withSharedSettings(withPacks, RemoteSharedSettings(streamBadges = RemoteStreamBadges(rules = StreamBadgeRules())))
        assertFalse(features(cleared, SyncSettingsBlob.STREAM_BADGES).containsKey("stream_badge_rules"))
    }

    @Test
    fun `an unchanged badge state is no change`() {
        val same = RemoteStreamBadges.from(StreamBadgeSettings(rules = rules))
        assertNull(same.changedFrom(same))
        assertNull(RemoteSharedSettings(streamBadges = same).changedFrom(RemoteSharedSettings(streamBadges = same)))
    }
}
