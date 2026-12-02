package com.fetch.tv.ui.screens.player

import androidx.lifecycle.SavedStateHandle
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import org.robolectric.RuntimeEnvironment

/**
 * A [PlayerRuntimeController] for unit tests (#947): every collaborator is a relaxed mock and no
 * player is built, so a test drives the controller's own state machine directly, e.g. by setting
 * its UI state and calling the step it wants to check. Run under Robolectric for the context.
 */
internal object PlayerRuntimeControllerHarness {
    fun create(scope: CoroutineScope, args: Map<String, String> = emptyMap()): PlayerRuntimeController =
        PlayerRuntimeController(
            context = RuntimeEnvironment.getApplication(),
            watchProgressRepository = mockk(relaxed = true),
            metaRepository = mockk(relaxed = true),
            streamRepository = mockk(relaxed = true),
            addonRepository = mockk(relaxed = true),
            subtitleRepository = mockk(relaxed = true),
            parentalGuideRepository = mockk(relaxed = true),
            trackingScrobbleCoordinator = mockk(relaxed = true),
            traktEpisodeMappingService = mockk(relaxed = true),
            skipIntroRepository = mockk(relaxed = true),
            playerSettingsDataStore = mockk(relaxed = true),
            deviceLocalPlayerPreferences = mockk(relaxed = true),
            streamLinkCacheDataStore = mockk(relaxed = true),
            bestMatchCacheDataStore = mockk(relaxed = true),
            episodeQueueStore = mockk(relaxed = true),
            streamBadgeSettingsDataStore = mockk(relaxed = true),
            bingeGroupCacheDataStore = mockk(relaxed = true),
            layoutPreferenceDataStore = mockk(relaxed = true),
            episodeShufflePlayback = mockk(relaxed = true),
            watchedItemsPreferences = mockk(relaxed = true),
            trackPreferenceDataStore = mockk(relaxed = true),
            audioDelayRouteDataStore = mockk(relaxed = true),
            tmdbService = mockk(relaxed = true),
            tmdbMetadataService = mockk(relaxed = true),
            tmdbSettingsDataStore = mockk(relaxed = true),
            youTubeStreamResolver = mockk(relaxed = true),
            streamBadgePresentation = mockk(relaxed = true),
            tvRecommendationManager = mockk(relaxed = true),
            serverPlayback = mockk(relaxed = true),
            serverStreams = mockk(relaxed = true),
            parentalControls = mockk(relaxed = true),
            screenTime = mockk(relaxed = true),
            sleepTimer = mockk(relaxed = true),
            profileId = 1,
            savedStateHandle = SavedStateHandle(mapOf("streamUrl" to "https://example.com/movie.mkv") + args),
            scope = scope
        )
}
