package com.fetch.tv.core.sync

import com.fetch.tv.domain.model.ContinueWatchingCardStyle
import com.fetch.tv.domain.model.ContinueWatchingSortMode
import com.fetch.tv.domain.model.DetailImdbRatingsVisibility
import com.fetch.tv.domain.model.EpisodeOptionsOverlayStyle
import com.fetch.tv.domain.model.HomeImdbRatingsVisibility
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SyncedLayoutSettingsTest {

    private fun settings(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `nothing synced reads as the Android TV's defaults`() {
        val read = SyncedLayoutSettings.of(JsonObject(emptyMap()))
        assertEquals(SyncedLayoutSettings(), read)
        assertEquals(true, read.continueWatchingEnabled)
        assertEquals(ContinueWatchingCardStyle.CARD, read.continueWatchingCardStyle)
        assertEquals(true, read.landscapePosters)
        assertEquals(true, read.showUnairedNextUp)
        assertEquals(CustomPosterScreens.ALL, read.customPosterScreens)
    }

    @Test
    fun `stored values are read as the Android TV stores them`() {
        val read = SyncedLayoutSettings.of(
            settings(
                """{"features":{
                  "layout_settings":{
                    "continue_watching_enabled":{"type":"boolean","value":false},
                    "continue_watching_card_style":{"type":"string","value":"WIDE"},
                    "continue_watching_sort_mode":{"type":"string","value":"SPLIT_UPCOMING"},
                    "use_episode_thumbnails_in_cw":{"type":"boolean","value":false},
                    "blur_continue_watching_next_up":{"type":"boolean","value":true},
                    "blur_unwatched_episodes":{"type":"boolean","value":true},
                    "hide_unreleased_content":{"type":"boolean","value":true},
                    "show_full_release_date":{"type":"boolean","value":false},
                    "poster_labels_enabled":{"type":"boolean","value":false},
                    "modern_landscape_posters_enabled":{"type":"boolean","value":false},
                    "always_show_landscape_clearlogo":{"type":"boolean","value":true},
                    "catalog_addon_name_enabled":{"type":"boolean","value":false},
                    "catalog_type_suffix_enabled":{"type":"boolean","value":false},
                    "follow_addons_order":{"type":"boolean","value":true},
                    "home_imdb_ratings_visibility":{"type":"string","value":"HIDE_ALL"},
                    "detail_imdb_ratings_visibility":{"type":"string","value":"HIDE_ALL"},
                    "custom_poster_url_pattern":{"type":"string","value":"  https://p.example/{imdb_id}.jpg "},
                    "custom_poster_enabled_screens":{"type":"string","value":"home,search,nonsense"},
                    "episode_options_overlay_style":{"type":"string","value":"NONE"},
                    "prefer_external_meta_addon_detail":{"type":"boolean","value":false},
                    "show_unaired_next_up":{"type":"boolean","value":false}
                  },
                  "trakt_settings":{"show_meta_comments":{"type":"boolean","value":false}}
                }}"""
            )
        )
        assertEquals(
            SyncedLayoutSettings(
                continueWatchingEnabled = false,
                continueWatchingCardStyle = ContinueWatchingCardStyle.WIDE,
                continueWatchingSortMode = ContinueWatchingSortMode.SPLIT_UPCOMING,
                episodeThumbnailsInContinueWatching = false,
                blurContinueWatchingNextUp = true,
                blurUnwatchedEpisodes = true,
                hideUnreleasedContent = true,
                showFullReleaseDate = false,
                posterLabels = false,
                landscapePosters = false,
                alwaysShowLandscapeLogo = true,
                catalogAddonName = false,
                catalogTypeSuffix = false,
                followAddonsOrder = true,
                homeRatings = HomeImdbRatingsVisibility.HIDE_ALL,
                // The Android TV reads Hide all here as hiding episodes' ratings.
                detailRatings = DetailImdbRatingsVisibility.HIDE_EPISODES,
                customPosterUrlPattern = "https://p.example/{imdb_id}.jpg",
                customPosterScreens = setOf(CustomPosterScreens.HOME, CustomPosterScreens.SEARCH),
                episodeOptionsOverlay = EpisodeOptionsOverlayStyle.NONE,
                preferExternalMetaAddon = false,
                showUnairedNextUp = false,
                showMetaComments = false,
            ),
            read
        )
        assertEquals("https://p.example/{imdb_id}.jpg", read.customPosterPatternFor(CustomPosterScreens.HOME))
        assertNull(read.customPosterPatternFor(CustomPosterScreens.CONTINUE_WATCHING))
    }

    @Test
    fun `an unknown name reads as the default and none turns custom posters off everywhere`() {
        val read = SyncedLayoutSettings.of(
            settings(
                """{"features":{"layout_settings":{
                    "continue_watching_card_style":{"type":"string","value":"HUGE"},
                    "custom_poster_url_pattern":{"type":"string","value":"https://p.example/{imdb_id}.jpg"},
                    "custom_poster_enabled_screens":{"type":"string","value":"none"}
                }}}"""
            )
        )
        assertEquals(ContinueWatchingCardStyle.CARD, read.continueWatchingCardStyle)
        assertEquals(emptySet(), read.customPosterScreens)
        assertNull(read.customPosterPatternFor(CustomPosterScreens.HOME))
    }
}
