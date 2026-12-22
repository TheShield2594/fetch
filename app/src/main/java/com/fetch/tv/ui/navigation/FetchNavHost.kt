package com.fetch.tv.ui.navigation

import com.fetch.tv.ui.theme.FetchMotion
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.components.PlaybackAvailabilityProvider
import com.fetch.tv.ui.components.LocalPlaybackAvailability
import com.fetch.tv.ui.components.canStream
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import com.fetch.tv.R

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.fetch.tv.data.mediaserver.ServerCatalog
import com.fetch.tv.ui.screens.CatalogSeeAllScreen
import com.fetch.tv.ui.screens.detail.MetaDetailsScreen
import com.fetch.tv.ui.screens.home.HomeScreen
import com.fetch.tv.ui.screens.addon.AddonManagerScreen
import com.fetch.tv.ui.screens.addon.CatalogOrderScreen
import com.fetch.tv.ui.screens.library.LibraryScreen
import com.fetch.tv.ui.screens.player.PlaybackRequest
import com.fetch.tv.ui.screens.player.PlaybackRequests
import com.fetch.tv.ui.screens.player.PlayerExitReason
import com.fetch.tv.ui.screens.player.PlayerScreen
import com.fetch.tv.ui.screens.player.PostPlayRecommendation
import com.fetch.tv.ui.screens.player.playerBackOpensCurrentEpisodeStreams
import com.fetch.tv.ui.screens.discover.DiscoverScreen
import com.fetch.tv.ui.screens.search.SearchScreen
import com.fetch.tv.ui.screens.settings.SettingsScreen
import com.fetch.tv.ui.screens.setup.FirstRunWizardScreen
import com.fetch.tv.ui.screens.stream.StreamScreen
import com.fetch.tv.ui.screens.home.ContinueWatchingItem
import com.fetch.tv.ui.screens.cast.CastDetailScreen
import com.fetch.tv.ui.screens.profile.ProfileSelectionMode
import com.fetch.tv.ui.screens.profile.ParentalGuardedRoute
import com.fetch.tv.ui.screens.profile.ProfileSelectionScreen
import com.fetch.tv.ui.screens.tmdb.TmdbEntityBrowseScreen
import com.fetch.tv.ui.screens.home.DetailInitialSeasonState
import com.fetch.tv.ui.screens.home.HeroBackdropState

@Composable
fun FetchNavHost(
    navController: NavHostController,
    startDestination: String = Screen.Home.route,
    hideBuiltInHeaders: Boolean = false
) {
    PlaybackAvailabilityProvider {
        PlaybackNavHost(navController, startDestination, hideBuiltInHeaders)
    }
}

@Composable
private fun PlaybackNavHost(
    navController: NavHostController,
    startDestination: String,
    hideBuiltInHeaders: Boolean
) {
    val playbackAvailability = LocalPlaybackAvailability.current
    val context = LocalContext.current
    fun isStreamToPlayer(from: String, to: String): Boolean {
        return from.startsWith("stream/") && to.startsWith("player/")
    }

    fun isPlayerToStream(from: String, to: String): Boolean {
        return from.startsWith("player/") && to.startsWith("stream/")
    }

    // Transition lambdas aren't composable, so read reduced motion here and capture it.
    val fullMotion = FetchTheme.fullMotion

    NavHost(
        navController = navController,
        startDestination = startDestination,
        enterTransition = {
            val from = initialState.destination.route.orEmpty()
            val to = targetState.destination.route.orEmpty()
            val isAutoPlayNav = targetState.arguments
                ?.getString("autoPlayNav")
                ?.toBooleanStrictOrNull() == true
            if (isStreamToPlayer(from, to) && isAutoPlayNav) {
                EnterTransition.None
            } else {
                if (fullMotion) fadeIn(animationSpec = FetchMotion.enterTween()) else EnterTransition.None
            }
        },
        exitTransition = {
            val from = initialState.destination.route.orEmpty()
            val to = targetState.destination.route.orEmpty()
            val isAutoPlayNav = targetState.arguments
                ?.getString("autoPlayNav")
                ?.toBooleanStrictOrNull() == true
            if (isStreamToPlayer(from, to) && isAutoPlayNav) {
                ExitTransition.None
            } else {
                if (fullMotion) fadeOut(animationSpec = FetchMotion.exitTween()) else ExitTransition.None
            }
        },
        popEnterTransition = {
            val from = initialState.destination.route.orEmpty()
            val to = targetState.destination.route.orEmpty()
            val isAutoPlayNav = initialState.arguments
                ?.getString("autoPlayNav")
                ?.toBooleanStrictOrNull() == true
            if (isPlayerToStream(from, to) && isAutoPlayNav) {
                EnterTransition.None
            } else {
                if (fullMotion) fadeIn(animationSpec = FetchMotion.enterTween()) else EnterTransition.None
            }
        },
        popExitTransition = {
            val from = initialState.destination.route.orEmpty()
            val to = targetState.destination.route.orEmpty()
            val isAutoPlayNav = initialState.arguments
                ?.getString("autoPlayNav")
                ?.toBooleanStrictOrNull() == true
            if (isPlayerToStream(from, to) && isAutoPlayNav) {
                ExitTransition.None
            } else {
                if (fullMotion) fadeOut(animationSpec = FetchMotion.exitTween()) else ExitTransition.None
            }
        }
    ) {
        composable(Screen.ExperienceModeSelection.route) {
            FirstRunWizardScreen(
                onFinished = {
                    navController.navigate(Screen.Home.route) {
                        popUpTo(Screen.ExperienceModeSelection.route) { inclusive = true }
                        launchSingleTop = true
                    }
                }
            )
        }

        composable(Screen.Home.route) {
            fun createContinueWatchingRoute(
                item: ContinueWatchingItem,
                manualSelection: Boolean = false,
                startFromBeginning: Boolean = false
            ): String {
                return when (item) {
                    is ContinueWatchingItem.InProgress -> Screen.Stream.createRoute(
                        videoId = item.progress.videoId,
                        contentType = item.progress.contentType,
                        title = item.progress.name,
                        poster = item.progress.poster,
                        backdrop = item.progress.backdrop,
                        logo = item.progress.logo,
                        season = item.progress.season,
                        episode = item.progress.episode,
                        episodeName = item.progress.episodeTitle,
                        genres = null,
                        year = null,
                        contentId = item.progress.contentId,
                        contentName = item.progress.name,
                        runtime = null,
                        manualSelection = manualSelection,
                        returnToDetailOnBack = item.progress.contentType.equals("series", ignoreCase = true),
                        returnToHomeOnBack = true,
                        startFromBeginning = startFromBeginning,
                        contentLanguage = item.contentLanguage
                    )
                    is ContinueWatchingItem.NextUp -> Screen.Stream.createRoute(
                        videoId = item.info.videoId,
                        contentType = item.info.contentType,
                        title = item.info.name,
                        poster = item.info.poster,
                        backdrop = item.info.backdrop,
                        logo = item.info.logo,
                        season = item.info.season,
                        episode = item.info.episode,
                        episodeName = item.info.episodeTitle,
                        genres = null,
                        year = null,
                        contentId = item.info.contentId,
                        contentName = item.info.name,
                        runtime = null,
                        manualSelection = manualSelection,
                        returnToDetailOnBack = item.info.contentType.equals("series", ignoreCase = true),
                        returnToHomeOnBack = true,
                        startFromBeginning = startFromBeginning,
                        contentLanguage = item.info.contentLanguage
                    )
                }
            }

            HomeScreen(
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    val heroBackdrop = HeroBackdropState.consumeAndClear()
                    val initialSeason = DetailInitialSeasonState.consumeAndClear()
                    navController.navigate(
                        Screen.Detail.createRoute(
                            itemId = itemId,
                            itemType = itemType,
                            addonBaseUrl = addonBaseUrl,
                            heroBackdropUrl = heroBackdrop,
                            initialSeason = initialSeason
                        )
                    )
                },
                onContinueWatchingClick = onContinueWatchingClick@{ item ->
                    if (!playbackAvailability.canStream(item)) {
                        Toast.makeText(context, R.string.playback_unavailable_message, Toast.LENGTH_SHORT).show()
                        return@onContinueWatchingClick
                    }
                    navController.navigate(createContinueWatchingRoute(item))
                },
                onContinueWatchingStartFromBeginning = onContinueWatchingStartFromBeginning@{ item ->
                    if (!playbackAvailability.canStream(item)) {
                        Toast.makeText(context, R.string.playback_unavailable_message, Toast.LENGTH_SHORT).show()
                        return@onContinueWatchingStartFromBeginning
                    }
                    navController.navigate(
                        createContinueWatchingRoute(item, startFromBeginning = true)
                    )
                },
                onContinueWatchingPlayManually = onContinueWatchingPlayManually@{ item ->
                    if (!playbackAvailability.canStream(item)) {
                        Toast.makeText(context, R.string.playback_unavailable_message, Toast.LENGTH_SHORT).show()
                        return@onContinueWatchingPlayManually
                    }
                    navController.navigate(
                        createContinueWatchingRoute(item, manualSelection = true)
                    )
                },
                onNavigateToCatalogSeeAll = { catalogId, addonId, type ->
                    navController.navigate(Screen.CatalogSeeAll.createRoute(catalogId, addonId, type))
                },
                onNavigateToFolderDetail = { collectionId, folderId ->
                    navController.navigate(Screen.FolderDetail.createRoute(collectionId, folderId))
                },
                onPlayCatalogTitle = { itemId, itemType, addonBaseUrl ->
                    // The detail page picks the film or the next episode and hands off to its
                    // Best match at once; Back from playback leaves it again, to this card (#812).
                    val heroBackdrop = HeroBackdropState.consumeAndClear()
                    navController.navigate(
                        Screen.Detail.createRoute(
                            itemId = itemId,
                            itemType = itemType,
                            addonBaseUrl = addonBaseUrl,
                            heroBackdropUrl = heroBackdrop,
                            playOnLoad = true,
                            leaveOnPlaybackReturn = true
                        )
                    )
                },
                onNavigateToAddons = { navController.navigate(Screen.AddonManager.route) },
                onCustomiseHome = { rowKey -> navController.navigate(Screen.CatalogOrder.createRoute(rowKey)) },
                onOpenLiveTvSettings = { navController.openLiveTvSettings() },
                onOpenYouTube = { navController.navigate(Screen.YouTube.route) { launchSingleTop = true } },
                onPlayLiveChannel = { channel ->
                    navController.navigate(Screen.Stream.liveChannelRoute(channel))
                }
            )
        }

        composable(
            route = Screen.Detail.route,
            arguments = listOf(
                navArgument("itemId") { type = NavType.StringType },
                navArgument("itemType") { type = NavType.StringType },
                navArgument("addonBaseUrl") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("returnFocusSeason") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("returnFocusEpisode") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("returnToHomeOnBack") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("heroBackdropUrl") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("playOnLoad") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("manualSelection") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("initialSeason") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("leaveOnPlaybackReturn") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                }
            )
        ) { backStackEntry ->
            val detailArgs = backStackEntry.arguments
            if (ServerCatalog.isCollection(detailArgs?.getString("itemId"), detailArgs?.getString("itemType"))) {
                ServerCatalogDestination(navController, backStackEntry)
                return@composable
            }
            val savedState = backStackEntry.savedStateHandle
            val returnToHomeOnBack = detailArgs
                ?.getString("returnToHomeOnBack")
                ?.toBooleanStrictOrNull() == true
            val returnFocusSeason by savedState.getStateFlow(
                DETAIL_RETURN_FOCUS_SEASON_KEY, detailArgs?.getString("returnFocusSeason")?.toIntOrNull()
            ).collectAsStateWithLifecycle()
            val returnFocusEpisode by savedState.getStateFlow(
                DETAIL_RETURN_FOCUS_EPISODE_KEY, detailArgs?.getString("returnFocusEpisode")?.toIntOrNull()
            ).collectAsStateWithLifecycle()
            val heroRestoreToken by savedState.getStateFlow(
                "heroRestoreToken", 0
            ).collectAsStateWithLifecycle()
            val heroBackdropUrl = detailArgs?.getString("heroBackdropUrl")?.takeIf { it.isNotBlank() }
            val playOnLoad = detailArgs?.getString("playOnLoad")?.toBooleanStrictOrNull() == true
            val manualSelection = detailArgs?.getString("manualSelection")?.toBooleanStrictOrNull() == true
            val leaveOnPlaybackReturn = detailArgs?.getString("leaveOnPlaybackReturn")?.toBooleanStrictOrNull() == true
            DetailChildHost(parentNavController = navController) { childNav ->
            MetaDetailsScreen(
                returnFocusSeason = returnFocusSeason,
                returnFocusEpisode = returnFocusEpisode,
                heroRestoreToken = heroRestoreToken,
                heroBackdropUrl = heroBackdropUrl,
                playOnLoad = playOnLoad,
                playOnLoadManually = manualSelection,
                leaveOnPlaybackReturn = leaveOnPlaybackReturn,
                onReturnFocusConsumed = {
                    savedState[DETAIL_RETURN_FOCUS_SEASON_KEY] = null
                    savedState[DETAIL_RETURN_FOCUS_EPISODE_KEY] = null
                },
                onBackPress = {
                    if (returnToHomeOnBack) {
                        val popped = navController.popBackStack(Screen.Home.route, inclusive = false)
                        if (!popped) {
                            navController.navigate(Screen.Home.route) {
                                launchSingleTop = true
                            }
                        }
                    } else {
                        navController.popBackStack()
                    }
                },
                onNavigateToCastDetail = { personId, personName, preferCrew ->
                    childNav.navigate(Screen.CastDetail.createRoute(personId, personName, preferCrew))
                },
                onNavigateToAddons = { navController.navigate(Screen.AddonManager.route) },
                onNavigateToTmdbEntityBrowse = { entityKind, entityId, entityName, sourceType ->
                    childNav.navigate(
                        Screen.TmdbEntityBrowse.createRoute(
                            entityKind = entityKind,
                            entityId = entityId,
                            entityName = entityName,
                            sourceType = sourceType
                        )
                    )
                },
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    childNav.navigateNestedDetail(itemId, itemType, addonBaseUrl)
                },
                onPlayClick = { videoId, contentType, contentId, title, poster, backdrop, logo, season, episode, episodeName, genres, year, runtime, contentLanguage ->
                    navController.navigate(
                        Screen.Stream.createRoute(
                            videoId = videoId,
                            contentType = contentType,
                            title = title,
                            poster = poster,
                            backdrop = backdrop,
                            logo = logo,
                            season = season,
                            episode = episode,
                            episodeName = episodeName,
                            genres = genres,
                            year = year,
                            contentId = contentId,
                            contentName = title,
                            runtime = runtime,
                            returnToDetailOnBack = contentType.equals("series", ignoreCase = true),
                            contentLanguage = contentLanguage
                        )
                    )
                },
                onPlayManuallyClick = { videoId, contentType, contentId, title, poster, backdrop, logo, season, episode, episodeName, genres, year, runtime, contentLanguage ->
                    navController.navigate(
                        Screen.Stream.createRoute(
                            videoId = videoId,
                            contentType = contentType,
                            title = title,
                            poster = poster,
                            backdrop = backdrop,
                            logo = logo,
                            season = season,
                            episode = episode,
                            episodeName = episodeName,
                            genres = genres,
                            year = year,
                            contentId = contentId,
                            contentName = title,
                            runtime = runtime,
                            manualSelection = true,
                            returnToDetailOnBack = contentType.equals("series", ignoreCase = true),
                            contentLanguage = contentLanguage
                        )
                    )
                },
                onPlayStartFromBeginningClick = { videoId, contentType, contentId, title, poster, backdrop, logo, season, episode, episodeName, genres, year, runtime, contentLanguage ->
                    navController.navigate(
                        Screen.Stream.createRoute(
                            videoId = videoId,
                            contentType = contentType,
                            title = title,
                            poster = poster,
                            backdrop = backdrop,
                            logo = logo,
                            season = season,
                            episode = episode,
                            episodeName = episodeName,
                            genres = genres,
                            year = year,
                            contentId = contentId,
                            contentName = title,
                            runtime = runtime,
                            startFromBeginning = true,
                            returnToDetailOnBack = contentType.equals("series", ignoreCase = true),
                            contentLanguage = contentLanguage
                        )
                    )
                }
            )
            }
        }

        composable(
            route = Screen.Stream.route,
            arguments = listOf(
                navArgument("videoId") { type = NavType.StringType },
                navArgument("contentType") { type = NavType.StringType },
                navArgument("title") { type = NavType.StringType },
                navArgument("poster") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("backdrop") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("logo") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("season") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("episode") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("episodeName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("genres") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("year") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contentId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contentName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("runtime") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("refreshSources") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("manualSelection") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("returnToDetailOnBack") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("returnToHomeOnBack") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("startFromBeginning") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("contentLanguage") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("profileId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            val streamArgs = backStackEntry.arguments
            val streamSavedState = backStackEntry.savedStateHandle
            val restoreSourceSelection by streamSavedState.getStateFlow(
                SOURCE_SELECTION_RESTORE_STATE_KEY, false
            ).collectAsStateWithLifecycle()
            val returnToDetailOnBack = streamArgs
                ?.getString("returnToDetailOnBack")
                ?.toBooleanStrictOrNull() == true
            val returnToHomeOnBack = streamArgs
                ?.getString("returnToHomeOnBack")
                ?.toBooleanStrictOrNull() == true
            val startFromBeginning = streamArgs
                ?.getString("startFromBeginning")
                ?.toBooleanStrictOrNull() == true
            StreamScreen(
                startFromBeginning = startFromBeginning,
                restoreSourceSelection = restoreSourceSelection,
                onSourceSelectionRestoreHandled = {
                    streamSavedState[SOURCE_SELECTION_RESTORE_STATE_KEY] = false
                },
                onBackPress = {
                    val streamContentType = streamArgs?.getString("contentType").orEmpty()
                    val streamContentId = streamArgs?.getString("contentId").orEmpty()
                    val season = streamArgs?.getString("season")?.toIntOrNull()
                    val episode = streamArgs?.getString("episode")?.toIntOrNull()
                    if (streamContentType.equals("series", ignoreCase = true) && streamContentId.isNotBlank()) {
                        val detailEntry = runCatching { navController.getBackStackEntry(Screen.Detail.route) }.getOrNull()
                        if (detailEntry != null) {
                            detailEntry.savedStateHandle[DETAIL_RETURN_FOCUS_SEASON_KEY] = season
                            detailEntry.savedStateHandle[DETAIL_RETURN_FOCUS_EPISODE_KEY] = episode
                            navController.popBackStack(Screen.Detail.route, inclusive = false)
                        } else {
                            navController.navigate(
                                Screen.Detail.createRoute(
                                    itemId = streamContentId,
                                    itemType = streamContentType,
                                    addonBaseUrl = null,
                                    returnFocusSeason = season,
                                    returnFocusEpisode = episode,
                                    returnToHomeOnBack = returnToHomeOnBack,
                                    heroBackdropUrl = streamArgs?.getString("backdrop")
                                )
                            ) {
                                popUpTo(Screen.Stream.route) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    } else {
                        navController.popBackStack()
                    }
                },
                onStreamSelected = { playbackInfo ->
                    playbackInfo.markIfLiveChannel()
                    val streamUrl = playbackInfo.url
                    streamUrl?.let { url ->
                        navController.navigate(
                            Screen.Player.createRoute(
                                requestId = PlaybackRequests.put(
                                    PlaybackRequest(url, playbackInfo.headers.orEmpty(), playbackInfo.sources, autoSelected = playbackInfo.autoSelected)
                                ),
                                title = playbackInfo.title,
                                streamName = playbackInfo.streamName,
                                year = playbackInfo.year,
                                contentId = playbackInfo.contentId,
                                contentType = playbackInfo.contentType,
                                contentName = playbackInfo.contentName,
                                poster = playbackInfo.poster,
                                backdrop = playbackInfo.backdrop,
                                logo = playbackInfo.logo,
                                videoId = playbackInfo.videoId,
                                season = playbackInfo.season,
                                episode = playbackInfo.episode,
                                episodeTitle = playbackInfo.episodeTitle,
                                bingeGroup = playbackInfo.bingeGroup,
                                autoPlayNav = false,
                                returnToDetailOnBack = returnToDetailOnBack,
                                returnToHomeOnBack = returnToHomeOnBack,
                                filename = playbackInfo.filename,
                                videoHash = playbackInfo.videoHash,
                                videoSize = playbackInfo.videoSize,
                                startFromBeginning = startFromBeginning,
                                addonName = playbackInfo.addonName,
                                addonLogo = playbackInfo.addonLogo,
                                streamDescription = playbackInfo.streamDescription,
                                infoHash = playbackInfo.infoHash,
                                fileIdx = playbackInfo.fileIdx,
                                contentLanguage = playbackInfo.contentLanguage,
                                profileId = playbackInfo.profileId,
                                audioDelayMs = playbackInfo.audioDelayMs
                            )
                        )
                    }
                },
                onNavigateToAddons = { navController.navigate(Screen.AddonManager.route) },
                onAutoPlayResolved = { playbackInfo ->
                    playbackInfo.markIfLiveChannel()
                    val autoPlayUrl = playbackInfo.url
                    autoPlayUrl?.let { url ->
                        navController.navigate(
                            Screen.Player.createRoute(
                                requestId = PlaybackRequests.put(
                                    PlaybackRequest(
                                        url,
                                        playbackInfo.headers.orEmpty(),
                                        playbackInfo.sources,
                                        autoSelected = true,
                                        rememberedLive = playbackInfo.rememberedLive
                                    )
                                ),
                                title = playbackInfo.title,
                                streamName = playbackInfo.streamName,
                                year = playbackInfo.year,
                                contentId = playbackInfo.contentId,
                                contentType = playbackInfo.contentType,
                                contentName = playbackInfo.contentName,
                                poster = playbackInfo.poster,
                                backdrop = playbackInfo.backdrop,
                                logo = playbackInfo.logo,
                                videoId = playbackInfo.videoId,
                                season = playbackInfo.season,
                                episode = playbackInfo.episode,
                                episodeTitle = playbackInfo.episodeTitle,
                                bingeGroup = playbackInfo.bingeGroup,
                                autoPlayNav = true,
                                returnToDetailOnBack = returnToDetailOnBack,
                                returnToHomeOnBack = returnToHomeOnBack,
                                filename = playbackInfo.filename,
                                videoHash = playbackInfo.videoHash,
                                videoSize = playbackInfo.videoSize,
                                startFromBeginning = startFromBeginning,
                                addonName = playbackInfo.addonName,
                                addonLogo = playbackInfo.addonLogo,
                                streamDescription = playbackInfo.streamDescription,
                                infoHash = playbackInfo.infoHash,
                                fileIdx = playbackInfo.fileIdx,
                                contentLanguage = playbackInfo.contentLanguage,
                                profileId = playbackInfo.profileId,
                                audioDelayMs = playbackInfo.audioDelayMs
                            )
                        ) {
                            popUpTo(Screen.Stream.route) { inclusive = true }
                        }
                    }
                }
            )
        }

        composable(
            route = Screen.Player.route,
            arguments = listOf(
                navArgument("requestId") { type = NavType.StringType },
                navArgument("title") { type = NavType.StringType },
                navArgument("streamName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("year") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contentId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contentType") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contentName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("poster") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("backdrop") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("logo") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("videoId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("season") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("episode") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("episodeTitle") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("bingeGroup") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("autoPlayNav") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("returnToDetailOnBack") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("returnToHomeOnBack") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("filename") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("videoHash") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("videoSize") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("startFromBeginning") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("addonName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("addonLogo") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("streamDescription") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contentLanguage") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("launchStartedAtMs") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("profileId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("audioDelayMs") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            fun popBackToStream(): Boolean {
                val autoPlayNavigation = backStackEntry.arguments
                    ?.getString("autoPlayNav")
                    ?.toBooleanStrictOrNull() == true
                val restoreEntry = navController.previousBackStackEntry?.takeIf { previousEntry ->
                    shouldArmSourceSelectionRestore(
                        autoPlayNavigation = autoPlayNavigation,
                        previousRoute = previousEntry.destination.route
                    )
                }
                val returnedToStream = navController.popBackStack(Screen.Stream.route, inclusive = false)
                if (returnedToStream && restoreEntry != null) {
                    restoreEntry.savedStateHandle[SOURCE_SELECTION_RESTORE_STATE_KEY] = true
                }
                return returnedToStream
            }

            fun navigateFromPostPlay(
                recommendation: PostPlayRecommendation,
                playOnLoad: Boolean,
                manualSelection: Boolean = false
            ) {
                val returnToHomeOnBack = backStackEntry.arguments
                    ?.getString("returnToHomeOnBack")
                    ?.toBooleanStrictOrNull() == true
                val playbackRootRoute = postPlayRecommendationPopUpRoute(
                    navController.previousBackStackEntry?.destination?.route
                )
                navController.navigate(
                    Screen.Detail.createRoute(
                        itemId = recommendation.id,
                        itemType = recommendation.contentType,
                        addonBaseUrl = recommendation.sourceAddonBaseUrl,
                        returnToHomeOnBack = returnToHomeOnBack,
                        heroBackdropUrl = recommendation.backdrop,
                        playOnLoad = playOnLoad,
                        manualSelection = manualSelection
                    )
                ) {
                    popUpTo(playbackRootRoute) { inclusive = true }
                }
            }

            val simpleProfile = com.fetch.tv.ui.components.LocalSimpleProfile.current
            PlayerScreen(
                // Channel Up/Down, a number or Last in the player (#751): the next channel gets its
                // own stream search in place of this one, so Back still returns to the guide.
                onZapChannel = { channel ->
                    // Auto-play has usually removed the Stream entry already; then pop this Player,
                    // so zapping never stacks players under the guide.
                    val hasStream = runCatching { navController.getBackStackEntry(Screen.Stream.route) }.isSuccess
                    val popTo = if (hasStream) Screen.Stream.route else Screen.Player.route
                    navController.navigate(
                        Screen.Stream.createRoute(
                            videoId = channel.videoId,
                            contentType = channel.type,
                            title = channel.name,
                            poster = channel.logo,
                            logo = channel.logo,
                            contentId = channel.videoId,
                            contentName = channel.name,
                            profileId = backStackEntry.arguments?.getString("profileId")?.toIntOrNull()
                        )
                    ) {
                        popUpTo(popTo) { inclusive = true }
                    }
                },
                // The stream URL lives in PlaybackRequests, which does not survive the process. A
                // player restored after the system killed the app has no stream: resolve it again
                // from the Stream screen (reuse-last-link, auto-play rules or the source list), which
                // resumes from saved progress, instead of replaying an old tokenised URL.
                onStreamUnavailable = { route ->
                    if (route != null) {
                        navController.navigate(route) {
                            popUpTo(Screen.Player.route) { inclusive = true }
                        }
                    } else {
                        navController.popBackStack()
                    }
                },
                onBackPress = { currentVideoId, currentSeason, currentEpisode, autoPlayEnabled, playbackCompleted ->
                    val args = backStackEntry.arguments
                    val initialSeason = args?.getString("season")?.toIntOrNull()
                    val initialEpisode = args?.getString("episode")?.toIntOrNull()
                    val episodeChangedInPlace = (currentSeason != null || currentEpisode != null) &&
                        (currentSeason != initialSeason || currentEpisode != initialEpisode)
                    val returnToDetailOnBack = args?.getString("returnToDetailOnBack")
                        ?.toBooleanStrictOrNull() == true
                    val returnToHomeOnBack = args?.getString("returnToHomeOnBack")
                        ?.toBooleanStrictOrNull() == true
                    val contentType = args?.getString("contentType").orEmpty()
                    val contentId = args?.getString("contentId").orEmpty()
                    val focusSeason = currentSeason ?: initialSeason
                    val focusEpisode = currentEpisode ?: initialEpisode
                    fun returnToDetail() {
                        val detailEntry = navController.backStackEntries()
                            .lastOrNull {
                                val itemId = it.arguments?.getString("itemId").orEmpty()
                                val itemType = it.arguments?.getString("itemType").orEmpty()
                                it.destination.route?.startsWith("detail/") == true &&
                                    itemId == contentId &&
                                    (itemType.isBlank() || contentType.isBlank() || itemType.equals(contentType, ignoreCase = true))
                            }
                        if (detailEntry != null) {
                            detailEntry.savedStateHandle[DETAIL_RETURN_FOCUS_SEASON_KEY] = focusSeason
                            detailEntry.savedStateHandle[DETAIL_RETURN_FOCUS_EPISODE_KEY] = focusEpisode
                            navController.popBackStack(Screen.Detail.route, inclusive = false)
                        } else {
                            navController.navigate(
                                Screen.Detail.createRoute(
                                    itemId = contentId,
                                    itemType = contentType,
                                    addonBaseUrl = null,
                                    returnFocusSeason = focusSeason,
                                    returnFocusEpisode = focusEpisode,
                                    returnToHomeOnBack = returnToHomeOnBack,
                                    heroBackdropUrl = args?.getString("backdrop")
                                )
                            ) {
                                popUpTo(Screen.Player.route) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }

                    when {
                        // A Simple profile always goes Home: no detail page, no list of sources.
                        simpleProfile -> {
                            val popped = navController.popBackStack(Screen.Home.route, inclusive = false)
                            if (!popped) {
                                navController.navigate(Screen.Home.route) { launchSingleTop = true }
                            }
                        }
                        playbackCompleted && contentId.isNotBlank() -> {
                            returnToDetail()
                        }
                        episodeChangedInPlace && autoPlayEnabled -> {
                            // autoplay moved to next episode — skip Stream, go to detail
                            if (returnToDetailOnBack && contentType.equals("series", ignoreCase = true) && contentId.isNotBlank()) {
                                returnToDetail()
                            } else {
                                navController.popBackStack()
                            }
                        }
                        playerBackOpensCurrentEpisodeStreams(episodeChangedInPlace, autoPlayEnabled) -> {
                            // manual stream switch to next episode — go to Stream of current episode
                            val videoId = currentVideoId ?: args?.getString("videoId").orEmpty()
                            if (videoId.isNotBlank() && contentType.isNotBlank()) {
                                navController.navigate(
                                    Screen.Stream.createRoute(
                                        videoId = videoId,
                                        contentType = contentType,
                                        title = args?.getString("title").orEmpty(),
                                        poster = args?.getString("poster"),
                                        backdrop = args?.getString("backdrop"),
                                        logo = args?.getString("logo"),
                                        season = focusSeason,
                                        episode = focusEpisode,
                                        year = args?.getString("year"),
                                        contentId = contentId.takeIf { it.isNotBlank() },
                                        contentName = args?.getString("contentName"),
                                        manualSelection = true,
                                        returnToDetailOnBack = returnToDetailOnBack,
                                        returnToHomeOnBack = returnToHomeOnBack,
                                        profileId = args?.getString("profileId")?.toIntOrNull()
                                    )
                                ) {
                                    popUpTo(Screen.Stream.route) { inclusive = true }
                                    launchSingleTop = true
                                }
                            } else {
                                navController.popBackStack()
                            }
                        }
                        else -> {
                            val returnedToStream = popBackToStream()
                            if (!returnedToStream) {
                                if (returnToDetailOnBack && contentType.equals("series", ignoreCase = true) && contentId.isNotBlank()) {
                                    returnToDetail()
                                } else {
                                    navController.popBackStack()
                                }
                            }
                        }
                    }
                },
                onPlaybackEnded = { nextVideoId, nextSeason, nextEpisode, exitReason ->
                    val args = backStackEntry.arguments
                    val contentType = args?.getString("contentType").orEmpty()
                    val contentId = args?.getString("contentId").orEmpty()
                    val returnToDetailOnBack = args?.getString("returnToDetailOnBack")
                        ?.toBooleanStrictOrNull() == true
                    val returnToHomeOnBack = args?.getString("returnToHomeOnBack")
                        ?.toBooleanStrictOrNull() == true
                    if (nextVideoId != null && nextSeason != null && nextEpisode != null) {
                        val route = Screen.Stream.createRoute(
                            videoId = nextVideoId,
                            contentType = contentType,
                            title = args?.getString("title").orEmpty(),
                            poster = args?.getString("poster"),
                            backdrop = args?.getString("backdrop"),
                            logo = args?.getString("logo"),
                            season = nextSeason,
                            episode = nextEpisode,
                            episodeName = null,
                            genres = null,
                            year = args?.getString("year"),
                            contentId = contentId.takeIf { it.isNotBlank() },
                            contentName = args?.getString("contentName"),
                            runtime = null,
                            returnToDetailOnBack = returnToDetailOnBack,
                            returnToHomeOnBack = returnToHomeOnBack,
                            profileId = args?.getString("profileId")?.toIntOrNull()
                        )
                        navController.navigate(route) {
                            popUpTo(Screen.Player.route) { inclusive = true }
                        }
                    } else if (simpleProfile) {
                        // A Simple profile goes Home when playback ends, as it does on Back.
                        val popped = navController.popBackStack(Screen.Home.route, inclusive = false)
                        if (!popped) {
                            navController.navigate(Screen.Home.route) { launchSingleTop = true }
                        }
                    } else {
                        // Back to the detail page after a still-watching or screen time stop.
                        if (exitReason != null) {
                            val detailEntry = navController.backStackEntries()
                                .lastOrNull { it.destination.route?.startsWith("detail/") == true }
                            if (detailEntry != null) {
                                detailEntry.savedStateHandle[DETAIL_RETURN_FOCUS_SEASON_KEY] = null
                                detailEntry.savedStateHandle[DETAIL_RETURN_FOCUS_EPISODE_KEY] = null
                                val token = (detailEntry.savedStateHandle.get<Int>("heroRestoreToken") ?: 0) + 1
                                detailEntry.savedStateHandle["heroRestoreToken"] = token
                                navController.popBackStack(Screen.Detail.route, inclusive = false)
                            } else {
                                val contentId = args?.getString("contentId").orEmpty()
                                val contentType = args?.getString("contentType").orEmpty()
                                val returnToHomeOnBack = args?.getString("returnToHomeOnBack")
                                    ?.toBooleanStrictOrNull() == true
                                if (contentId.isNotBlank()) {
                                    navController.navigate(
                                        Screen.Detail.createRoute(
                                            itemId = contentId,
                                            itemType = contentType,
                                            addonBaseUrl = null,
                                            returnToHomeOnBack = returnToHomeOnBack,
                                            heroBackdropUrl = args?.getString("backdrop")
                                        )
                                    ) {
                                        popUpTo(Screen.Player.route) { inclusive = true }
                                        launchSingleTop = true
                                    }
                                } else {
                                    val poppedToStream = navController.popBackStack(Screen.Stream.route, inclusive = true)
                                    if (!poppedToStream) {
                                        navController.popBackStack()
                                    }
                                }
                            }
                        } else {
                            val contentId = args?.getString("contentId").orEmpty()
                            val contentType = args?.getString("contentType").orEmpty()
                            val returnToHomeOnBack = args?.getString("returnToHomeOnBack")
                                ?.toBooleanStrictOrNull() == true
                            val focusSeason = args?.getString("season")?.toIntOrNull()
                            val focusEpisode = args?.getString("episode")?.toIntOrNull()
                            if (contentId.isNotBlank()) {
                                val detailEntry = navController.backStackEntries()
                                    .lastOrNull {
                                        val itemId = it.arguments?.getString("itemId").orEmpty()
                                        val itemType = it.arguments?.getString("itemType").orEmpty()
                                        it.destination.route?.startsWith("detail/") == true &&
                                            itemId == contentId &&
                                            (itemType.isBlank() || contentType.isBlank() || itemType.equals(contentType, ignoreCase = true))
                                    }
                                if (detailEntry != null) {
                                    detailEntry.savedStateHandle[DETAIL_RETURN_FOCUS_SEASON_KEY] = focusSeason
                                    detailEntry.savedStateHandle[DETAIL_RETURN_FOCUS_EPISODE_KEY] = focusEpisode
                                    navController.popBackStack(Screen.Detail.route, inclusive = false)
                                } else {
                                    navController.navigate(
                                        Screen.Detail.createRoute(
                                            itemId = contentId,
                                            itemType = contentType,
                                            addonBaseUrl = null,
                                            returnFocusSeason = focusSeason,
                                            returnFocusEpisode = focusEpisode,
                                            returnToHomeOnBack = returnToHomeOnBack,
                                            heroBackdropUrl = args?.getString("backdrop")
                                        )
                                    ) {
                                        popUpTo(Screen.Player.route) { inclusive = true }
                                        launchSingleTop = true
                                    }
                                }
                            } else {
                                val poppedToStream = navController.popBackStack(Screen.Stream.route, inclusive = true)
                                if (!poppedToStream) {
                                    navController.popBackStack()
                                }
                            }
                        }
                    }
                },
                onPlayRecommendation = { recommendation, manualSelection ->
                    navigateFromPostPlay(
                        recommendation = recommendation,
                        playOnLoad = true,
                        manualSelection = manualSelection
                    )
                },
                onOpenRecommendationDetails = { recommendation ->
                    navigateFromPostPlay(
                        recommendation = recommendation,
                        playOnLoad = false
                    )
                },
                onPlayQueueItem = { item ->
                    // A queued title gets its own stream search, the same way Continue Watching starts one.
                    navController.navigate(
                        Screen.Stream.createRoute(
                            videoId = item.videoId,
                            contentType = item.contentType,
                            title = item.name,
                            poster = item.poster,
                            backdrop = item.backdrop,
                            logo = item.logo,
                            season = item.season,
                            episode = item.episode,
                            episodeName = item.episodeTitle,
                            contentId = item.contentId,
                            contentName = item.name,
                            returnToDetailOnBack = item.contentType.equals("series", ignoreCase = true),
                            returnToHomeOnBack = true,
                            profileId = backStackEntry.arguments?.getString("profileId")?.toIntOrNull()
                        )
                    ) {
                        popUpTo(Screen.Player.route) { inclusive = true }
                    }
                },
                onPlaybackErrorBack = onPlaybackErrorBack@{
                    // A Simple profile goes Home from an error too, never to a list of sources.
                    if (simpleProfile) {
                        if (!navController.popBackStack(Screen.Home.route, inclusive = false)) {
                            navController.navigate(Screen.Home.route) { launchSingleTop = true }
                        }
                        return@onPlaybackErrorBack
                    }
                    val returnedToStream = popBackToStream()
                    if (!returnedToStream) {
                        val args = backStackEntry.arguments
                        val videoId = args?.getString("videoId").orEmpty()
                        val contentType = args?.getString("contentType").orEmpty()
                        val title = args?.getString("title").orEmpty()

                        if (videoId.isBlank() || contentType.isBlank() || title.isBlank()) {
                            navController.popBackStack()
                        } else {
                            val route = Screen.Stream.createRoute(
                                videoId = videoId,
                                contentType = contentType,
                                title = title,
                                poster = args?.getString("poster"),
                                backdrop = args?.getString("backdrop"),
                                logo = args?.getString("logo"),
                                season = args?.getString("season")?.toIntOrNull(),
                                episode = args?.getString("episode")?.toIntOrNull(),
                                episodeName = args?.getString("episodeTitle"),
                                genres = null,
                                year = args?.getString("year"),
                                contentId = args?.getString("contentId"),
                                contentName = args?.getString("contentName"),
                                runtime = null,
                                manualSelection = true,
                                returnToDetailOnBack = args?.getString("returnToDetailOnBack")
                                    ?.toBooleanStrictOrNull() == true,
                                returnToHomeOnBack = args?.getString("returnToHomeOnBack")
                                    ?.toBooleanStrictOrNull() == true,
                                profileId = args?.getString("profileId")?.toIntOrNull()
                            )

                            navController.navigate(route) {
                                popUpTo(Screen.Player.route) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }
                }
            )
        }

        composable(Screen.Search.route) { backStackEntry ->
            val searchViewModel: com.fetch.tv.ui.screens.search.SearchViewModel =
                androidx.hilt.navigation.compose.hiltViewModel(backStackEntry)
            SearchScreen(
                viewModel = searchViewModel,
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    val heroBackdrop = HeroBackdropState.consumeAndClear()
                    navController.navigate(
                        Screen.Detail.createRoute(
                            itemId = itemId,
                            itemType = itemType,
                            addonBaseUrl = addonBaseUrl,
                            heroBackdropUrl = heroBackdrop
                        )
                    )
                },
                onNavigateToSeeAll = { catalogId, addonId, type ->
                    navController.navigate(
                        Screen.CatalogSeeAll.createRoute(catalogId, addonId, type, fromSearch = true)
                    )
                },
                onNavigateToAddons = { navController.navigate(Screen.AddonManager.route) },
                onNavigateToPerson = { personId, personName, preferCrew ->
                    navController.navigate(Screen.CastDetail.createRoute(personId, personName, preferCrew))
                }
            )
        }

        composable(Screen.Discover.route) {
            DiscoverScreen(
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    val heroBackdrop = HeroBackdropState.consumeAndClear()
                    navController.navigate(
                        Screen.Detail.createRoute(
                            itemId = itemId,
                            itemType = itemType,
                            addonBaseUrl = addonBaseUrl,
                            heroBackdropUrl = heroBackdrop
                        )
                    )
                },
                // Play/Pause on a card: the detail page picks the film or the next episode and
                // hands off to its Best match at once, then steps aside on Back (#857, #812).
                onPlayTitle = { itemId, itemType, addonBaseUrl ->
                    val heroBackdrop = HeroBackdropState.consumeAndClear()
                    navController.navigate(
                        Screen.Detail.createRoute(
                            itemId = itemId,
                            itemType = itemType,
                            addonBaseUrl = addonBaseUrl,
                            heroBackdropUrl = heroBackdrop,
                            playOnLoad = true,
                            leaveOnPlaybackReturn = true
                        )
                    )
                }
            )
        }

        composable(Screen.Servers.route) {
            com.fetch.tv.ui.screens.servers.ServersScreen(
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    val heroBackdrop = HeroBackdropState.consumeAndClear()
                    navController.navigate(
                        Screen.Detail.createRoute(
                            itemId = itemId,
                            itemType = itemType,
                            addonBaseUrl = addonBaseUrl,
                            heroBackdropUrl = heroBackdrop
                        )
                    )
                },
                onNavigateToCatalogSeeAll = { catalogId, addonId, type ->
                    navController.navigate(Screen.CatalogSeeAll.createRoute(catalogId, addonId, type))
                },
                onNavigateToSettings = { navController.navigate(Screen.Settings.route) { launchSingleTop = true } }
            )
        }

        composable(Screen.Library.route) {
            LibraryScreen(
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    // The backdrop the Library already had for the title, as Discover and Search
                    // hand theirs over (#847).
                    val heroBackdrop = HeroBackdropState.consumeAndClear()
                    navController.navigate(
                        Screen.Detail.createRoute(
                            itemId = itemId,
                            itemType = itemType,
                            addonBaseUrl = addonBaseUrl,
                            heroBackdropUrl = heroBackdrop
                        )
                    )
                },
                onNavigateToSearch = { navController.navigate(Screen.Search.route) { launchSingleTop = true } },
                onNavigateToTrackingSettings = {
                    // Settings opens on its Tracking tab; there is no separate tracking screen.
                    navController.navigate(Screen.Settings.route) { launchSingleTop = true }
                    runCatching {
                        navController.getBackStackEntry(Screen.Settings.route)
                            .savedStateHandle[SETTINGS_OPEN_PAGE_KEY] = com.fetch.tv.ui.screens.settings.SettingsCategory.TRACKING.name
                    }
                },
                onNavigateToCalendar = { navController.navigate(Screen.Calendar.route) { launchSingleTop = true } },
                // OK on In progress resumes as Continue Watching does; Back from playback comes
                // back here rather than to Home (#856).
                onResume = onResume@{ item ->
                    if (!playbackAvailability.canStream(item)) {
                        Toast.makeText(context, R.string.playback_unavailable_message, Toast.LENGTH_SHORT).show()
                        return@onResume
                    }
                    val inProgress = item as? ContinueWatchingItem.InProgress ?: return@onResume
                    val progress = inProgress.progress
                    navController.navigate(
                        Screen.Stream.createRoute(
                            videoId = progress.videoId,
                            contentType = progress.contentType,
                            title = progress.name,
                            poster = progress.poster,
                            backdrop = progress.backdrop,
                            logo = progress.logo,
                            season = progress.season,
                            episode = progress.episode,
                            episodeName = progress.episodeTitle,
                            genres = null,
                            year = null,
                            contentId = progress.contentId,
                            contentName = progress.name,
                            runtime = null,
                            returnToDetailOnBack = progress.contentType.equals("series", ignoreCase = true),
                            returnToHomeOnBack = false,
                            contentLanguage = inProgress.contentLanguage
                        )
                    )
                },
                // Play/Pause on a saved title: the detail page picks the film or the next episode
                // and hands off to its Best match at once, then steps aside on Back (#856, #812).
                onPlayTitle = { itemId, itemType, addonBaseUrl ->
                    val heroBackdrop = HeroBackdropState.consumeAndClear()
                    navController.navigate(
                        Screen.Detail.createRoute(
                            itemId = itemId,
                            itemType = itemType,
                            addonBaseUrl = addonBaseUrl,
                            heroBackdropUrl = heroBackdrop,
                            playOnLoad = true,
                            leaveOnPlaybackReturn = true
                        )
                    )
                }
            )
        }

        composable(Screen.Stats.route) {
            com.fetch.tv.ui.screens.stats.StatsScreen(
                onNavigateToDetail = { itemId, itemType ->
                    navController.navigate(Screen.Detail.createRoute(itemId, itemType))
                },
                onNavigateToSettings = { navController.navigate(Screen.Settings.route) { launchSingleTop = true } },
                onNavigateToSearch = { navController.navigate(Screen.Search.route) { launchSingleTop = true } }
            )
        }

        composable(Screen.Calendar.route) {
            com.fetch.tv.ui.screens.calendar.CalendarScreen(
                onNavigateToDetail = { itemId, itemType ->
                    navController.navigate(Screen.Detail.createRoute(itemId, itemType))
                },
                onNavigateToSettings = { navController.navigate(Screen.Settings.route) { launchSingleTop = true } },
                onNavigateToSearch = { navController.navigate(Screen.Search.route) { launchSingleTop = true } }
            )
        }

        composable(Screen.YouTube.route) {
            ParentalGuardedRoute(onCancel = { navController.popBackStack() }) {
                com.fetch.tv.ui.screens.youtube.YouTubeScreen(
                    onOpenSettings = { navController.navigate(Screen.Settings.route) { launchSingleTop = true } }
                )
            }
        }

        // No parental gate: it's for kids profiles, and only there while their rules allow it
        // (MainActivity leaves it when they stop). The argument opens the view model as YouTube Kids.
        composable(
            Screen.YouTubeKids.route,
            arguments = listOf(
                navArgument(com.fetch.tv.ui.screens.youtube.YouTubeViewModel.KIDS_ARG) {
                    type = NavType.BoolType
                    defaultValue = true
                }
            )
        ) {
            com.fetch.tv.ui.screens.youtube.YouTubeKidsScreen()
        }

        composable(Screen.LiveTv.route) {
            ParentalGuardedRoute(onCancel = { navController.popBackStack() }) {
                com.fetch.tv.ui.screens.livetv.LiveTvScreen(
                    onPlayChannel = { channel ->
                        navController.navigate(Screen.Stream.liveChannelRoute(channel))
                    },
                    onPlayRecording = { recording ->
                        navController.navigate(
                            Screen.Stream.createRoute(
                                videoId = recording.videoId,
                                contentType = "movie",
                                title = recording.title,
                                poster = recording.image,
                                backdrop = recording.image,
                                contentId = recording.videoId,
                                contentName = recording.title
                            )
                        )
                    },
                    onPlayCatchUp = { channel, program ->
                        // No ids: a programme watched again leaves no resume point, history or
                        // scrobble, as a channel doesn't.
                        program.catchUpUrl?.let { url ->
                            navController.navigate(
                                Screen.Player.createRoute(
                                    requestId = PlaybackRequests.put(PlaybackRequest(url)),
                                    title = program.title,
                                    streamName = channel.name,
                                    contentName = program.title,
                                    poster = channel.logo,
                                    logo = channel.logo,
                                    startFromBeginning = true
                                )
                            )
                        }
                    },
                    onOpenSettings = { navController.openLiveTvSettings() }
                )
            }
        }

        composable(Screen.Settings.route) { entry ->
            // A page another screen asked Settings to open on, read once.
            val openPage by entry.savedStateHandle
                .getStateFlow<String?>(SETTINGS_OPEN_PAGE_KEY, null)
                .collectAsStateWithLifecycle()
            ParentalGuardedRoute(onCancel = { navController.popBackStack() }) {
                SettingsScreen(
                    showBuiltInHeader = !hideBuiltInHeaders,
                    openPage = openPage?.let { name ->
                        com.fetch.tv.ui.screens.settings.SettingsCategory.entries.firstOrNull { it.name == name }
                    },
                    onOpenPageHandled = { entry.savedStateHandle[SETTINGS_OPEN_PAGE_KEY] = null },
                    onNavigateToAddons = { navController.navigate(Screen.AddonManager.route) },
                    customiseHomeActions = com.fetch.tv.ui.screens.settings.CustomiseHomeActions(
                        openCustomiseHome = { navController.navigate(Screen.CatalogOrder.createRoute()) },
                        addFilterRow = { navController.navigate(Screen.FilterRowEditor.createRoute()) },
                        addFolderRow = { navController.navigate(Screen.CollectionEditor.createRoute()) },
                        editFilterRows = { navController.navigate(Screen.FilterRows.route) },
                        editFolders = { navController.navigate(Screen.Collections.route) }
                    ),
                    onNavigateToManageProfiles = { navController.navigate(Screen.ManageProfiles.route) },
                    onNavigateToStats = { navController.navigate(Screen.Stats.route) { launchSingleTop = true } },
                    onNavigateToPhoneHub = { navController.navigate(Screen.PhoneHub.route) }
                )
            }
        }

        composable(Screen.PhoneHub.route) {
            ParentalGuardedRoute(onCancel = { navController.popBackStack() }) {
                com.fetch.tv.ui.screens.phone.PhoneHubScreen(
                    onBackPress = { navController.popBackStack() }
                )
            }
        }

        composable(Screen.ManageProfiles.route) {
            ParentalGuardedRoute(onCancel = { navController.popBackStack() }) {
                ProfileSelectionScreen(
                    onProfileSelected = {},
                    screenMode = ProfileSelectionMode.Management,
                    onBackPress = { navController.popBackStack() }
                )
            }
        }

        composable(Screen.AddonManager.route) {
            ParentalGuardedRoute(onCancel = { navController.popBackStack() }) {
                AddonManagerScreen(
                    showBuiltInHeader = !hideBuiltInHeaders,
                    onBackPress = { navController.popBackStack() },
                    onNavigateToCustomiseHome = { navController.navigate(Screen.CatalogOrder.createRoute()) }
                )
            }
        }

        composable(
            route = Screen.CatalogOrder.route,
            arguments = listOf(
                navArgument("focusKey") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            val focusKey = backStackEntry.arguments?.getString("focusKey")?.takeIf { it.isNotBlank() }
            ParentalGuardedRoute(onCancel = { navController.popBackStack() }) {
                CatalogOrderScreen(
                    focusKey = focusKey,
                    onAddCatalogRow = { navController.navigate(Screen.AddonManager.route) },
                    onAddFilterRow = { navController.navigate(Screen.FilterRowEditor.createRoute()) },
                    onAddFolderRow = { navController.navigate(Screen.CollectionEditor.createRoute()) },
                    onEditFilterRows = { navController.navigate(Screen.FilterRows.route) },
                    onEditFolders = { navController.navigate(Screen.Collections.route) },
                    onBackPress = { navController.popBackStack() }
                )
            }
        }

        composable(Screen.FilterRows.route) {
            ParentalGuardedRoute(onCancel = { navController.popBackStack() }) {
                com.fetch.tv.ui.screens.filterrows.FilterRowsScreen(
                    onNavigateToEditor = { rowId ->
                        navController.navigate(Screen.FilterRowEditor.createRoute(rowId))
                    },
                    onBack = { navController.popBackStack() }
                )
            }
        }

        composable(
            route = Screen.FilterRowEditor.route,
            arguments = listOf(
                navArgument("rowId") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) {
            ParentalGuardedRoute(onCancel = { navController.popBackStack() }) {
                com.fetch.tv.ui.screens.filterrows.FilterRowEditorScreen(
                    onBack = { navController.popBackStack() }
                )
            }
        }

        composable(Screen.Collections.route) {
            ParentalGuardedRoute(onCancel = { navController.popBackStack() }) {
                com.fetch.tv.ui.screens.collection.CollectionManagementScreen(
                    onNavigateToEditor = { collectionId ->
                        navController.navigate(Screen.CollectionEditor.createRoute(collectionId))
                    },
                    onBack = { navController.popBackStack() }
                )
            }
        }

        composable(
            route = Screen.CollectionEditor.route,
            arguments = listOf(
                navArgument("collectionId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) {
            // Also reachable from a folder's empty state, so it carries its own gate.
            ParentalGuardedRoute(onCancel = { navController.popBackStack() }) {
                com.fetch.tv.ui.screens.collection.CollectionEditorScreen(
                    onBack = { navController.popBackStack() }
                )
            }
        }

        composable(
            route = Screen.FolderDetail.route,
            arguments = listOf(
                navArgument("collectionId") { type = NavType.StringType },
                navArgument("folderId") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            com.fetch.tv.ui.screens.collection.FolderDetailScreen(
                onEditCollection = {
                    val collectionId = backStackEntry.arguments?.getString("collectionId")
                    navController.navigate(Screen.CollectionEditor.createRoute(collectionId))
                },
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    val heroBackdrop = HeroBackdropState.consumeAndClear()
                    navController.navigate(Screen.Detail.createRoute(itemId, itemType, addonBaseUrl, heroBackdropUrl = heroBackdrop))
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = Screen.CatalogSeeAll.route,
            arguments = listOf(
                navArgument("catalogId") { type = NavType.StringType },
                navArgument("addonId") { type = NavType.StringType },
                navArgument("type") { type = NavType.StringType },
                navArgument("fromSearch") {
                    type = NavType.BoolType
                    defaultValue = false
                }
            )
        ) { backStackEntry ->
            val catalogId = backStackEntry.arguments?.getString("catalogId") ?: ""
            val addonId = backStackEntry.arguments?.getString("addonId") ?: ""
            val type = backStackEntry.arguments?.getString("type") ?: ""
            val fromSearch = backStackEntry.arguments?.getBoolean("fromSearch") ?: false
            if (ServerCatalog.isServerAddonId(addonId) && !fromSearch) {
                ServerCatalogDestination(navController, backStackEntry)
                return@composable
            }

            // When coming from search, get the SearchViewModel from the Search back stack entry
            // so we share the same data (existing results + pagination)
            val searchBackStackEntry = androidx.compose.runtime.remember(backStackEntry, fromSearch) {
                if (fromSearch) {
                    try { navController.getBackStackEntry(Screen.Search.route) } catch (_: Exception) { null }
                } else null
            }
            val searchViewModel: com.fetch.tv.ui.screens.search.SearchViewModel? =
                if (searchBackStackEntry != null) {
                    androidx.hilt.navigation.compose.hiltViewModel<com.fetch.tv.ui.screens.search.SearchViewModel>(searchBackStackEntry)
                } else null
            val homeBackStackEntry = androidx.compose.runtime.remember(backStackEntry) {
                try { navController.getBackStackEntry(Screen.Home.route) } catch (_: Exception) { null }
            }
            val homeViewModel: com.fetch.tv.ui.screens.home.HomeViewModel =
                if (homeBackStackEntry != null) {
                    androidx.hilt.navigation.compose.hiltViewModel(homeBackStackEntry)
                } else {
                    androidx.hilt.navigation.compose.hiltViewModel(backStackEntry)
                }

            CatalogSeeAllScreen(
                catalogId = catalogId,
                addonId = addonId,
                type = type,
                searchViewModel = searchViewModel,
                viewModel = homeViewModel,
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    navController.navigate(Screen.Detail.createRoute(itemId, itemType, addonBaseUrl))
                },
                onBackPress = { navController.popBackStack() }
            )
        }

        composable(
            route = Screen.CastDetail.route,
            arguments = listOf(
                navArgument("personId") { type = NavType.StringType },
                navArgument("personName") { type = NavType.StringType },
                navArgument("preferCrew") {
                    type = NavType.BoolType
                    defaultValue = false
                }
            )
        ) {
            CastDetailScreen(
                onBackPress = { navController.popBackStack() },
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    navController.navigate(Screen.Detail.createRoute(itemId, itemType, addonBaseUrl))
                }
            )
        }

        composable(
            route = Screen.TmdbEntityBrowse.route,
            arguments = listOf(
                navArgument("entityKind") { type = NavType.StringType },
                navArgument("entityId") { type = NavType.IntType },
                navArgument("entityName") { type = NavType.StringType },
                navArgument("sourceType") {
                    type = NavType.StringType
                    defaultValue = "tv"
                }
            )
        ) {
            TmdbEntityBrowseScreen(
                onBackPress = { navController.popBackStack() },
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    navController.navigate(Screen.Detail.createRoute(itemId, itemType, addonBaseUrl))
                }
            )
        }
    }
}

/** Saved-state key on the Settings entry naming the [com.fetch.tv.ui.screens.settings.SettingsCategory] to open. */
private const val SETTINGS_OPEN_PAGE_KEY = "settings_open_page"

/** Settings, on its Live TV page (#1692). */
private fun NavHostController.openLiveTvSettings() {
    navigate(Screen.Settings.route) { launchSingleTop = true }
    runCatching {
        getBackStackEntry(Screen.Settings.route)
            .savedStateHandle[SETTINGS_OPEN_PAGE_KEY] = com.fetch.tv.ui.screens.settings.SettingsCategory.LIVE_TV.name
    }
}

/*
 * Where playback leaves the episode the detail page should focus on return, as Ints in the detail
 * entry's saved state. Not "returnFocusSeason"/"returnFocusEpisode": those are also the route's
 * String arguments, and since Navigation 2.9 an entry's saved state starts out holding its
 * arguments, so reading the route's "" as an Int crashed every detail page as it opened.
 */
internal const val DETAIL_RETURN_FOCUS_SEASON_KEY = "detail_return_focus_season"
internal const val DETAIL_RETURN_FOCUS_EPISODE_KEY = "detail_return_focus_episode"

/**
 * A live channel is marked before every hand-off to the player, wherever it was opened from
 * (#750), so it never gets a resume point or a Continue Watching entry.
 */
private fun com.fetch.tv.ui.screens.stream.StreamPlaybackInfo.markIfLiveChannel() {
    com.fetch.tv.core.livetv.LiveTvChannels.markIfLiveChannel(contentType, contentId, videoId, season, episode)
}
