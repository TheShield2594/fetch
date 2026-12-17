package com.fetch.tv.core.streams.ranking

import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class SyncedRankingRulesTest {

    private fun document(value: String) = Json.parseToJsonElement(
        """{"version":3,"features":{"player_settings":{"stream_ranking_rules":{"type":"string","value":${Json.encodeToString(String.serializer(), value)}}}}}"""
    ).jsonObject

    @Test
    fun readsTheFieldsTheWebsiteSavedOverTheDefaults() {
        val rules = SyncedRankingRules.from(
            document("""{"maxResolution":"FHD_1080","preferredAddons":["Torrentio"],"excludedReleaseGroups":["YIFY"],"someNewerField":1}""")
        )
        assertEquals(StreamResolution.FHD_1080, rules.maxResolution)
        assertEquals(listOf("Torrentio"), rules.preferredAddons)
        assertEquals(listOf("YIFY"), rules.excludedReleaseGroups)
        assertEquals(StreamRankingRules().preferHdr, rules.preferHdr)
    }

    @Test
    fun missingOrUnreadableRulesMeanTheDefaults() {
        assertEquals(StreamRankingRules(), SyncedRankingRules.from(JsonObject(emptyMap())))
        assertEquals(StreamRankingRules(), SyncedRankingRules.from(document("not json")))
        assertEquals(StreamRankingRules(), SyncedRankingRules.from(document("""{"maxResolution":"EIGHT_K"}""")))
    }

    @Test
    fun writingRulesKeepsEverythingElseAndReadsBack() {
        val settings = Json.parseToJsonElement(
            """{"version":3,"features":{"player_settings":{"preferred_audio_language":{"type":"string","value":"en"}},"layout":{"x":{"type":"boolean","value":true}}}}"""
        ).jsonObject
        val rules = StreamRankingRules(preferredAddons = listOf("Torrentio"), excludedReleaseGroups = listOf("YIFY"))
        val written = SyncedRankingRules.with(settings, rules)
        assertEquals(rules, SyncedRankingRules.from(written))
        val features = written["features"]!!.jsonObject
        assertEquals(settings["features"]!!.jsonObject["layout"], features["layout"])
        assertEquals("\"en\"", features["player_settings"]!!.jsonObject["preferred_audio_language"]!!.jsonObject["value"].toString())
        assertEquals("3", written["version"].toString())
        // Written as the website and the Android TV write it: a JSON string, defaults left out.
        val entry = features["player_settings"]!!.jsonObject["stream_ranking_rules"]!!.jsonObject
        assertEquals("\"string\"", entry["type"].toString())
        assertEquals(
            """{"excludedReleaseGroups":["YIFY"],"preferredAddons":["Torrentio"]}""",
            Json.parseToJsonElement(entry["value"].toString()).let { (it as kotlinx.serialization.json.JsonPrimitive).content }
        )
    }
}
