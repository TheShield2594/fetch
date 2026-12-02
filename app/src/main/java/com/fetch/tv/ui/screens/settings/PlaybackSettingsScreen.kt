package com.fetch.tv.ui.screens.settings

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fetch.tv.R
import com.fetch.tv.ui.theme.FetchTheme
import kotlinx.coroutines.delay

/**
 * The playback settings. With a [page], that page as the settings rail opens it: each of its
 * sections the player engine shows, one after another under its own heading. Without one, every
 * section the same way.
 */
@Composable
internal fun PlaybackSettingsContent(
    viewModel: PlaybackSettingsViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null,
    page: PlaybackPage? = null
) {
    // Null until the store has been read, so the first frame never draws default values (#888).
    val loadedPlayerSettings by viewModel.playerSettings.collectAsStateWithLifecycle(initialValue = null)
    val transparentLetterbox by viewModel.transparentLetterbox.collectAsStateWithLifecycle(initialValue = false)
    val installedAddonNames by viewModel.installedAddonNames.collectAsStateWithLifecycle(initialValue = emptyList())
    var openDialog by remember { mutableStateOf<PlaybackDialog?>(null) }
    var memoryUsageTrigger by remember { mutableIntStateOf(0) }
    var showMemoryUsage by remember { mutableStateOf(false) }
    // Writes run in the ViewModel's scope, so leaving the page mid-write does not cancel them (#888).
    val onUpdate: PlaybackSettingsUpdate = remember(viewModel) {
        { block -> viewModel.update(block) }
    }

    LaunchedEffect(memoryUsageTrigger) {
        if (memoryUsageTrigger == 0) return@LaunchedEffect
        showMemoryUsage = true
        delay(2200)
        showMemoryUsage = false
    }

    CompositionLocalProvider(LocalSkipMarkerRows provides { SkipMarkerSettingsGroup() }) {
        val playerSettings = loadedPlayerSettings
        // The memory card floats over the bottom of the list instead of sitting below it, so the
        // list keeps its size while the card fades in and out on memory-slider presses.
        Box(modifier = Modifier.fillMaxSize()) {
            SettingsPage(
                title = stringResource(page?.title ?: R.string.playback_title),
                subtitle = stringResource(page?.description ?: R.string.playback_subtitle),
                initialFocusRequester = initialFocusRequester,
                state = if (playerSettings == null) SettingsPageState.Loading else SettingsPageState.Content
            ) {
                if (playerSettings != null) {
                    val visibleSections = visiblePlaybackSections(playerSettings)
                    PlaybackSettingsSections(
                        playerSettings = playerSettings,
                        transparentLetterbox = transparentLetterbox,
                        onUpdate = onUpdate,
                        onOpenDialog = { openDialog = it },
                        onMemorySettingChanged = { memoryUsageTrigger++ },
                        sections = page?.sections?.filter { it in visibleSections } ?: visibleSections,
                        headed = page?.headsSections ?: true
                    )
                }
            }

            if (playerSettings != null) {
                // The top-level overload: the Column's scoped one would apply through the outer receiver.
                androidx.compose.animation.AnimatedVisibility(
                    visible = showMemoryUsage && (
                        playerSettings.bufferEngineEnabled ||
                            playerSettings.parallelNetworkEnabled ||
                            playerSettings.fetchPerformanceModeEnabled
                        ),
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(FetchTheme.spacing.md)
                ) {
                    PlaybackMemoryUsageCard(settings = playerSettings)
                }
            }
        }
    }

    loadedPlayerSettings?.let { settings ->
        PlaybackSettingsDialogs(
            dialog = openDialog,
            settings = settings,
            installedAddonNames = installedAddonNames,
            onUpdate = onUpdate,
            onDismiss = { openDialog = null }
        )
    }
}
