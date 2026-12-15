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
}
