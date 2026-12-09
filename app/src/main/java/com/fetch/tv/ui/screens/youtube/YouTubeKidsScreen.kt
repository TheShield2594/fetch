package com.fetch.tv.ui.screens.youtube

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.data.local.KidsRules
import com.fetch.tv.data.local.ProfileRestrictions
import com.fetch.tv.ui.components.ErrorState
import com.fetch.tv.ui.components.LoadingIndicator
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import com.fetch.tv.ui.screens.settings.SettingsChoiceChip
import com.fetch.tv.ui.theme.FetchTheme

/**
 * YouTube Kids (#972), for a kids profile whose parent turned it on in the profile's kids rules:
 * the kids home's tabs and their videos, nothing else. There is no search, no sign-in, no channel
 * or playlist to open, and no long-press menu; picking a video only plays it. The player has no
 * like, subscribe, channel, Save or comments, and Up Next is the feed's next video.
 *
 * If the feed can't be loaded it says so and offers Retry; it never shows regular YouTube instead.
 */
@Composable
fun YouTubeKidsScreen(viewModel: YouTubeViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val kids = state.kids ?: return
    val firstTabFocus = remember { FocusRequester() }
    val firstCardFocus = remember { FocusRequester() }
    val videos = kids.currentVideos

    // Without tabs to start on, the first card takes focus once it shows, so OK plays straight away.
    LaunchedEffect(kids.selectedTab, videos.isNotEmpty()) {
        if (videos.isNotEmpty() && kids.tabs.isEmpty()) firstCardFocus.requestFocusAfterFrames()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FetchTheme.colors.Background)
            .padding(top = FetchTheme.spacing.screen.vertical),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = FetchTheme.spacing.screen.horizontal),
            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
        ) {
            Text(
                text = stringResource(R.string.nav_youtube_kids),
                style = MaterialTheme.typography.headlineSmall,
                color = FetchTheme.colors.TextPrimary
            )
            // The feed is YouTube's curation, not a promise: say whose choice it is.
            Text(
                text = stringResource(R.string.youtube_kids_curated),
                style = MaterialTheme.typography.bodyMedium,
                color = FetchTheme.colors.TextSecondary
            )
        }

        if (kids.tabs.isNotEmpty()) {
            Row(
                modifier = Modifier.padding(horizontal = FetchTheme.spacing.screen.horizontal),
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                kids.tabs.forEachIndexed { index, tab ->
                    SettingsChoiceChip(
                        label = tab.title,
                        selected = kids.selectedTab == index,
                        onClick = { viewModel.selectKidsTab(index) },
                        modifier = if (index == kids.selectedTab) Modifier.focusRequester(firstTabFocus) else Modifier
                    )
                }
            }
            LaunchedEffect(Unit) { firstTabFocus.requestFocusAfterFrames() }
        }

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            when {
                kids.isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    LoadingIndicator()
                }
                kids.failed || videos.isEmpty() -> ErrorState(
                    message = stringResource(R.string.youtube_kids_unavailable),
                    onRetry = viewModel::retryKids,
                    requestInitialFocus = kids.tabs.isEmpty()
                )
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(KIDS_GRID_COLUMNS),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = FetchTheme.spacing.screen.horizontal,
                        end = FetchTheme.spacing.screen.horizontal,
                        top = FetchTheme.spacing.xs,
                        bottom = FetchTheme.spacing.xxl
                    ),
                    horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xl)
                ) {
                    itemsIndexed(videos, key = { _, video -> video.videoId }) { index, video ->
                        // No long-press: there is no menu on YouTube Kids.
                        YouTubeVideoCard(
                            video = video,
                            onClick = { viewModel.play(video) },
                            modifier = Modifier.fillMaxWidth(),
                            cardModifier = if (index == 0) Modifier.focusRequester(firstCardFocus) else Modifier
                        )
                    }
                }
            }
        }
    }

    state.playback?.let { playback ->
        YouTubePlayerOverlay(
            playback = playback,
            onProgress = viewModel::onPlaybackProgress,
            onSelectCaption = viewModel::selectCaption,
            onToggleCaptions = viewModel::toggleCaptions,
            onPlayNext = viewModel::playNext,
            onAutoplayNext = viewModel::autoplayNext,
            onDismiss = viewModel::closePlayback,
            onRetry = viewModel::retryPlayback,
            // Hidden in kids mode; and the view model ignores them there too.
            onRate = {},
            onToggleSubscription = {},
            onOpenChannel = {},
            onLoadPlaylists = {},
            onTogglePlaylist = {},
            onCreatePlaylist = { _, _ -> },
            playbackSpeed = state.playbackSpeed,
            onSetSpeed = viewModel::setPlaybackSpeed,
            onResumed = viewModel::onResumed,
            onPlaybackError = viewModel::onPlaybackError,
            onSetQuality = viewModel::setQuality,
            onSetAudioTrack = viewModel::setAudioTrack,
            onPlayingChanged = viewModel::onPlayingChanged,
            onScreenTimeExit = viewModel::onScreenTimeExit,
            onScreenTimeGranted = viewModel::onScreenTimeGranted,
            kidsMode = true
        )
    }
}

private const val KIDS_GRID_COLUMNS = 4

/**
 * Whether YouTube Kids is in the sidebar: on a restricted profile whose kids rules turn it on.
 * Turning on "Approved titles only" turns the rule off, and the parent may turn it back on.
 */
internal fun youTubeKidsInSidebar(restrictions: ProfileRestrictions, kidsRules: KidsRules?): Boolean =
    restrictions.isRestricted && kidsRules?.youTubeKids == true
