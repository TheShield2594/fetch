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
                    "next_episode_threshold_percent_v2":{"type":"float","value":97.7},
                    "still_watching_enabled":{"type":"boolean","value":false},
                    "still_watching_episode_threshold":{"type":"int","value":9},
                    "post_play_recommendations_enabled":{"type":"boolean","value":false},
                    "post_play_movie_threshold_percent":{"type":"int","value":60},
                    "best_match_preview_enabled":{"type":"boolean","value":false},
                    "ready_check_enabled":{"type":"boolean","value":false}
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
                stillWatching = false,
                stillWatchingAfter = 6,
                postPlay = false,
                postPlayMovieThresholdPercent = 80,
                bestMatchPreview = false,
                readyCheck = false,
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

    @Test
    fun `still watching asks after the set number of episodes in a row`() {
        val on = PlayerExtrasSettings(stillWatching = true, stillWatchingAfter = 3)
        assertEquals(3, StillWatching.askAfter(on, kidsAutoplayCap = null))
        assertEquals(true, StillWatching.mayAutoplay(2, on, kidsAutoplayCap = null))
        assertEquals(false, StillWatching.mayAutoplay(3, on, kidsAutoplayCap = null))
    }

    @Test
    fun `still watching turned off never asks without a kids cap`() {
        val off = PlayerExtrasSettings(stillWatching = false)
        assertEquals(null, StillWatching.askAfter(off, kidsAutoplayCap = null))
        assertEquals(true, StillWatching.mayAutoplay(50, off, kidsAutoplayCap = null))
    }

    @Test
    fun `a kids cap asks even with the setting off and at whichever comes first`() {
        assertEquals(2, StillWatching.askAfter(PlayerExtrasSettings(stillWatching = false), kidsAutoplayCap = 2))
        assertEquals(2, StillWatching.askAfter(PlayerExtrasSettings(stillWatchingAfter = 4), kidsAutoplayCap = 2))
        assertEquals(3, StillWatching.askAfter(PlayerExtrasSettings(stillWatchingAfter = 3), kidsAutoplayCap = 5))
    }

    @Test
    fun `the switches are written as the Android TV stores them and other keys are kept`() {
        val before = settings(
            """{"version":1,"features":{
              "player_settings":{
                "next_episode_threshold_mode":{"type":"string","value":"PERCENTAGE"},
                "next_episode_threshold_percent_v2":{"type":"float","value":95.0},
                "post_play_movie_threshold_percent":{"type":"int","value":90}
              },
              "animeskip_settings":{"animeskip_enabled":{"type":"boolean","value":true}},
              "other":{"x":{"type":"int","value":1}}
            }}"""
        )
        val wanted = SyncedPlayerExtras.from(before).copy(
            skipButton = false,
            autoSkip = setOf(SkipSegmentKind.RECAP, SkipSegmentKind.MOVIE_CREDITS),
            autoPlayNextEpisode = false,
            countdownSeconds = 99,
            stillWatching = false,
            stillWatchingAfter = 4,
            postPlay = false,
            bestMatchPreview = false,
            readyCheck = false,
        )
        val after = SyncedPlayerExtras.with(before, wanted)

        assertEquals(wanted.copy(countdownSeconds = 15), SyncedPlayerExtras.from(after))
        val features = after["features"]!!.jsonObject
        assertEquals(before["features"]!!.jsonObject["other"], features["other"])
        assertEquals(before["features"]!!.jsonObject["animeskip_settings"], features["animeskip_settings"])
        assertEquals(before["version"], after["version"])
        val player = features["player_settings"]!!.jsonObject
        assertEquals(
            settings("""{"type":"string_set","value":["movie-credits","recap"]}"""),
            player["auto_skip_segment_types"]
        )
        assertEquals(settings("""{"type":"int","value":15}"""), player["auto_play_countdown_seconds"])
        assertEquals(settings("""{"type":"boolean","value":false}"""), player["skip_intro_enabled"])
        // The threshold is written back as read: within the Android TV's limits (95 reads as 97).
        assertEquals(settings("""{"type":"float","value":97.0}"""), player["next_episode_threshold_percent_v2"])
        assertEquals(settings("""{"type":"string","value":"PERCENTAGE"}"""), player["next_episode_threshold_mode"])
        assertEquals(settings("""{"type":"int","value":90}"""), player["post_play_movie_threshold_percent"])
    }

    @Test
    fun `the Up Next threshold and movie timing are written as the Android TV stores them`() {
        val before = settings(
            """{"features":{"player_settings":{
                "next_episode_threshold_mode":{"type":"string","value":"PERCENTAGE"},
                "next_episode_threshold_percent_v2":{"type":"float","value":98.5}
            }}}"""
        )
        val wanted = SyncedPlayerExtras.from(before).copy(
            threshold = NextEpisodeCardRules.Threshold.MinutesBeforeEnd(1.3f),
            postPlayMovieThresholdPercent = 120,
        )
        val after = SyncedPlayerExtras.with(before, wanted)
        val player = after["features"]!!.jsonObject["player_settings"]!!.jsonObject

        assertEquals(settings("""{"type":"string","value":"MINUTES_BEFORE_END"}"""), player["next_episode_threshold_mode"])
        assertEquals(settings("""{"type":"float","value":1.5}"""), player["next_episode_threshold_minutes_before_end_v2"])
        // The percentage, not chosen now, keeps its value for when it is chosen again.
        assertEquals(settings("""{"type":"float","value":98.5}"""), player["next_episode_threshold_percent_v2"])
        assertEquals(settings("""{"type":"int","value":100}"""), player["post_play_movie_threshold_percent"])
        assertEquals(NextEpisodeCardRules.Threshold.MinutesBeforeEnd(1.5f), SyncedPlayerExtras.from(after).threshold)

        val back = SyncedPlayerExtras.with(after, SyncedPlayerExtras.from(after).copy(threshold = NextEpisodeCardRules.Threshold.Percent(98.5f)))
        assertEquals(NextEpisodeCardRules.Threshold.Percent(98.5f), SyncedPlayerExtras.from(back).threshold)
        assertEquals(
            settings("""{"type":"float","value":1.5}"""),
            back["features"]!!.jsonObject["player_settings"]!!.jsonObject["next_episode_threshold_minutes_before_end_v2"]
        )
    }

    @Test
    fun `the Android TV's auto-play source rules are read with its defaults and limits`() {
        val defaults = SyncedPlayerExtras.from(JsonObject(emptyMap()))
        assertEquals(false, defaults.preloadNextEpisode)
        assertEquals(false, defaults.reuseLastLink)
        assertEquals(24, defaults.reuseLastLinkCacheHours)
        assertEquals(true, defaults.preferBingeGroup)
        assertEquals(true, defaults.nextEpisodeFallback)
        assertEquals(false, defaults.reuseBingeGroup)
        assertEquals(true, defaults.startEarly)
        assertEquals(true, defaults.nextSourceOnFailure)
        // The Android TV waits 3 s while nothing is stored.
        assertEquals(3, defaults.sourceTimeoutSeconds)

        val read = SyncedPlayerExtras.from(
            settings(
                """{"features":{"player_settings":{
                  "preload_next_episode_sources":{"type":"boolean","value":true},
                  "stream_auto_play_timeout_seconds":{"type":"int","value":25},
                  "stream_reuse_last_link_enabled":{"type":"boolean","value":true},
                  "stream_reuse_last_link_cache_hours":{"type":"int","value":0},
                  "stream_auto_play_prefer_bingegroup_next_episode":{"type":"boolean","value":false},
                  "stream_auto_play_next_episode_fallback_enabled":{"type":"boolean","value":false},
                  "stream_auto_play_reuse_binge_group":{"type":"boolean","value":true},
                  "stream_auto_play_start_early":{"type":"boolean","value":false},
                  "stream_auto_play_next_source_on_failure":{"type":"boolean","value":false}
                }}}"""
            )
        )
        assertEquals(
            PlayerExtrasSettings(
                preloadNextEpisode = true,
                sourceTimeoutSeconds = 25,
                reuseLastLink = true,
                // At least an hour.
                reuseLastLinkCacheHours = 1,
                preferBingeGroup = false,
                nextEpisodeFallback = false,
                reuseBingeGroup = true,
                startEarly = false,
                nextSourceOnFailure = false,
            ),
            read
        )
    }

    @Test
    fun `saving the Playback switches keeps the auto-play source rules as they were`() {
        val stored = settings(
            """{"features":{"player_settings":{
              "stream_reuse_last_link_enabled":{"type":"boolean","value":true},
              "stream_auto_play_start_early":{"type":"boolean","value":false}
            }}}"""
        )
        val saved = SyncedPlayerExtras.with(stored, SyncedPlayerExtras.from(stored).copy(skipButton = false))
        val read = SyncedPlayerExtras.from(saved)
        assertEquals(true, read.reuseLastLink)
        assertEquals(false, read.startEarly)
        assertEquals(false, read.skipButton)
    }

    @Test
    fun `a Simple profile always goes on to the next episode and never stops to ask`() {
        val stored = PlayerExtrasSettings(
            autoPlayNextEpisode = false,
            nextSourceOnFailure = false,
            nextEpisodeFallback = false,
            stillWatching = true,
            postPlay = true,
            countdownSeconds = 12,
        )
        val simple = stored.forSimpleProfile()
        assertEquals(true, simple.autoPlayNextEpisode)
        assertEquals(true, simple.nextSourceOnFailure)
        assertEquals(true, simple.nextEpisodeFallback)
        assertEquals(false, simple.stillWatching)
        assertEquals(false, simple.postPlay)
        // The rest is the profile's own.
        assertEquals(12, simple.countdownSeconds)
    }
}
