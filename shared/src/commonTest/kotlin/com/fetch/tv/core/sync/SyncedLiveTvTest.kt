package com.fetch.tv.core.sync

import com.fetch.tv.core.livetv.SportsLeague
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncedLiveTvTest {
    private val nothing = JsonObject(emptyMap())
    private val website = Json.parseToJsonElement(
        """{"features":{"layout_settings":{"a":{"type":"boolean","value":true}},"live_tv_settings":{
            "live_tv_enabled":{"type":"boolean","value":true},
            "live_tv_favourites":{"type":"string_set","value":["s|1","s|2"]},
            "live_tv_favourite_teams":{"type":"string","value":"Bears, Arsenal"},
            "live_tv_league":{"type":"string","value":"NFL"},
            "live_tv_start_on_last_channel":{"type":"boolean","value":true},
            "xmltv_urls":{"type":"string","value":"{\"https://a\":\"https://a/guide.xml\"}"},
            "live_tv_genre:addon:x:tv:y":{"type":"string","value":"Sports"}}}}"""
    ) as JsonObject

    @Test
    fun readsWhatTheAndroidTvSyncs() {
        val live = SyncedLiveTv.from(website)
        assertEquals(
            SyncedLiveTv(
                enabled = true, enabledChosen = true, favourites = setOf("s|1", "s|2"), teams = listOf("Bears", "Arsenal"),
                league = SportsLeague.NFL, startOnLastChannel = true, xmltvUrls = mapOf("https://a" to "https://a/guide.xml"),
                genres = mapOf("addon:x:tv:y" to "Sports")
            ),
            live
        )
        assertEquals(SyncedLiveTv(), SyncedLiveTv.from(null))
        assertFalse(SyncedLiveTv.from(null).enabledChosen)
    }

    @Test
    fun changesKeepWhatAnotherDeviceChose() {
        val changes = LiveTvChanges(
            enabled = false, teams = " ", league = "", favourites = mapOf("s|1" to false, "s|3" to true),
            xmltvUrls = mapOf("https://b" to " https://b/g.xml "), genres = mapOf("addon:x:tv:y" to "", "server:1" to "News")
        )
        val changed = changes.applyTo(website)
        assertEquals(
            SyncedLiveTv(
                enabled = false, enabledChosen = true, favourites = setOf("s|2", "s|3"), startOnLastChannel = true,
                xmltvUrls = mapOf("https://a" to "https://a/guide.xml", "https://b" to "https://b/g.xml"), genres = mapOf("server:1" to "News")
            ),
            SyncedLiveTv.from(changed)
        )
        val features = changed["features"] as JsonObject
        assertEquals((website["features"] as JsonObject)["layout_settings"], features["layout_settings"])
        assertFalse("live_tv_league" in features["live_tv_settings"] as JsonObject)
        assertEquals(nothing, LiveTvChanges().applyTo(nothing))
    }

    @Test
    fun aChoiceChangedAgainWhileSendingIsStillToSend() {
        val sent = LiveTvChanges(enabled = true, favourites = mapOf("a" to true, "b" to true))
        val now = sent.copy(favourites = mapOf("a" to true, "b" to false))
        assertEquals(LiveTvChanges(favourites = mapOf("b" to false)), now.after(sent))
        assertTrue(sent.after(sent).isEmpty)
    }
}
