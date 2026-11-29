@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.fetch.tv.ui.screens.player

import com.fetch.tv.ui.theme.FetchTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusRequester.Companion.Cancel
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics

@Composable
fun NextEpisodeEndPromptOverlay(
    nextEpisode: NextEpisodeInfo,
    onContinue: () -> Unit,
    onReturnToDetails: () -> Unit,
    modifier: Modifier = Modifier
) {
    val continueFocusRequester = remember { FocusRequester() }
    val returnFocusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val nextEpisodeText = nextEpisodeEndPromptLabel(nextEpisode)

    LaunchedEffect(nextEpisode.videoId) {
        focusManager.clearFocus(force = true)
        repeat(3) { withFrameNanos { } }
        runCatching { continueFocusRequester.requestFocus() }
    }

    val promptTitle = stringResource(R.string.player_next_episode_prompt_title)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(FetchTheme.colors.Player.ScrimStrong)
            .zIndex(3f)
            // Focus lands on Continue: the pane title and the episode line say what it continues to (#739).
            .semantics { paneTitle = promptTitle },
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.78f)
                .focusGroup()
                .padding(horizontal = FetchTheme.spacing.xxl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg)
        ) {
            Text(
                text = stringResource(R.string.player_next_episode_prompt_title),
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
                color = FetchTheme.colors.Player.TextPrimary,
                textAlign = TextAlign.Center
            )

            Text(
                text = stringResource(R.string.player_next_episode_prompt_message),
                style = MaterialTheme.typography.titleMedium,
                color = FetchTheme.colors.Player.TextTertiary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(FetchTheme.spacing.xxs))

            Text(
                text = stringResource(R.string.next_episode_label),
                style = MaterialTheme.typography.labelLarge,
                color = FetchTheme.colors.Player.TextTertiary,
                textAlign = TextAlign.Center
            )

            Text(
                text = nextEpisodeText,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Medium),
                color = FetchTheme.colors.Player.TextSecondary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                PlayerOverlayButton(
                    text = stringResource(R.string.player_next_episode_prompt_yes),
                    onClick = onContinue,
                    primary = true,
                    modifier = Modifier
                        .focusRequester(continueFocusRequester)
                        .focusProperties {
                            if (isRtl) left = returnFocusRequester else right = returnFocusRequester
                            if (isRtl) right = Cancel else left = Cancel
                        }
                )

                PlayerOverlayButton(
                    text = stringResource(R.string.player_next_episode_prompt_no),
                    onClick = onReturnToDetails,
                    primary = false,
                    modifier = Modifier
                        .focusRequester(returnFocusRequester)
                        .focusProperties {
                            if (isRtl) right = continueFocusRequester else left = continueFocusRequester
                            if (isRtl) left = Cancel else right = Cancel
                        }
                )
            }
        }
    }
}

@Composable
private fun nextEpisodeEndPromptLabel(nextEpisode: NextEpisodeInfo): String {
    if (nextEpisode.isOtherType) return nextEpisode.title
    val episodeCode = stringResource(
        R.string.season_episode_format,
        nextEpisode.season,
        nextEpisode.episode
    )
    return joinPlayerMeta(episodeCode, nextEpisode.title)
}
