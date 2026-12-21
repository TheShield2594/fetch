package com.fetch.tv.core.player

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SyncedPlayerControlsTest {
    private fun settings(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `nothing synced reads as the Android TV's defaults`() {
        val defaults = SyncedPlayerControls.from(JsonObject(emptyMap()))
        assertEquals(PlayerControlSettings(10, 30, 4, 1_500, "device", null), defaults)
    }

    @Test
    fun `stored values go to the nearest choice and languages are normalized`() {
        val read = SyncedPlayerControls.from(
            settings(
                """{"features":{"player_settings":{
                  "seek_back_seconds":{"type":"int","value":12},
                  "seek_forward_seconds":{"type":"int","value":100},
                  "controls_auto_hide_seconds":{"type":"int","value":7},
                  "seek_feedback_linger_ms":{"type":"int","value":2500},
                  "preferred_audio_language":{"type":"string","value":"JA"},
                  "secondary_preferred_audio_language":{"type":"string","value":"device"}
                }}}"""
            )
        )
        assertEquals(PlayerControlSettings(10, 90, 6, 2_000, "ja", null), read)
    }

    @Test
    fun `saving writes only what changed, and no secondary language removes the key`() {
        val before = settings(
            """{"features":{"player_settings":{
              "secondary_preferred_audio_language":{"type":"string","value":"en"},
              "skip_intro_enabled":{"type":"boolean","value":false}
            }}}"""
        )
        val wanted = SyncedPlayerControls.from(before).copy(seekForwardSeconds = 60, secondaryAudioLanguage = null, preferredAudioLanguage = "original")
        val after = SyncedPlayerControls.with(before, wanted)
        assertEquals(wanted, SyncedPlayerControls.from(after))
        val player = after["features"]!!.jsonObject["player_settings"]!!.jsonObject
        assertFalse("secondary_preferred_audio_language" in player)
        assertFalse("seek_back_seconds" in player)
        assertEquals("original", player["preferred_audio_language"]!!.jsonObject["value"]!!.jsonPrimitive.content)
        assertEquals(before, SyncedPlayerControls.with(before, SyncedPlayerControls.from(before)))
    }
}
