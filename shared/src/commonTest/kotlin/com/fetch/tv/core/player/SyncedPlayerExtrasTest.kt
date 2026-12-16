package com.fetch.tv.core.player

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class SyncedPlayerExtrasTest {

    private fun settings(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `nothing synced reads as the Android TV's defaults`() {
        assertEquals(PlayerExtrasSettings(), SyncedPlayerExtras.from(JsonObject(emptyMap())))
    }

    @Test
    fun `the Android TV's stored values are read with its limits`() {
        val read = SyncedPlayerExtras.from(
            settings(
                """{"features":{
                  "player_settings":{
                    "skip_intro_enabled":{"type":"boolean","value":false},
                    "auto_skip_segment_types":{"type":"string_set","value":["intro","movie-credits","nonsense"]},
                    "stream_auto_play_next_episode_enabled":{"type":"boolean","value":false},
                    "auto_play_countdown_seconds":{"type":"int","value":40},
                    "next_episode_threshold_mode":{"type":"string","value":"PERCENTAGE"},
                    "next_episode_threshold_percent_v2":{"type":"float","value":97.7}
                  },
                  "animeskip_settings":{"animeskip_enabled":{"type":"boolean","value":true}}
                }}"""
            )
        )
        assertEquals(
            PlayerExtrasSettings(
                skipButton = false,
                autoSkip = setOf(SkipSegmentKind.INTRO, SkipSegmentKind.MOVIE_CREDITS),
                autoPlayNextEpisode = false,
                countdownSeconds = 15,
                threshold = NextEpisodeCardRules.Threshold.Percent(97.5f),
                animeSkipEnabled = true,
            ),
            read
        )
    }

    @Test
    fun `minutes before the end fall back to the older key`() {
        val read = SyncedPlayerExtras.from(
            settings(
                """{"features":{"player_settings":{
                  "next_episode_threshold_mode":{"type":"string","value":"MINUTES_BEFORE_END"},
                  "next_episode_threshold_minutes_before_end":{"type":"int","value":3}
                }}}"""
            )
        )
        assertEquals(NextEpisodeCardRules.Threshold.MinutesBeforeEnd(3f), read.threshold)
    }
}
