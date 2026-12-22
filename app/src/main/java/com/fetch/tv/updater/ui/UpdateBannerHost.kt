package com.fetch.tv.updater.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fetch.tv.R
import com.fetch.tv.ui.screens.ambient.LocalAmbientIdleController
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.updater.UpdateUiState
import com.fetch.tv.updater.WhatsNewPolicy
import kotlinx.coroutines.delay

/**
 * Whether an update's dialog is open over the screens, or What's new is about to be: a screen's
 * own unasked-for dialog waits for it.
 */
val LocalUpdateDialogShowing = compositionLocalOf { false }

@Composable
fun UpdateBannerHost(
    state: UpdateUiState,
    onDismissBanner: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onDismissUnknownSources: () -> Unit,
    onOpenUnknownSources: () -> Unit,
    onFeedbackShown: () -> Unit,
    // Whether the "What's new" card may open now: Home is up and the startup splash is gone.
    whatsNewAllowed: Boolean,
    onDismissWhatsNew: () -> Unit,
    onLoadInstalledNotes: () -> Unit,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showReleaseNotes by remember { mutableStateOf(false) }
    var showInstalledNotes by remember { mutableStateOf(false) }
    // Ambient mode closing the card isn't someone dismissing it: it comes back next launch.
    var whatsNewHiddenThisSession by remember { mutableStateOf(false) }
    var whatsNewSettled by remember { mutableStateOf(false) }
    val ambientController = LocalAmbientIdleController.current
    val whatsNewLines = WhatsNewPolicy.lines(stringArrayResource(R.array.whats_new_lines).asList())

    // Let Home take focus and the splash finish fading before a dialog opens over it.
    LaunchedEffect(whatsNewAllowed) {
        whatsNewSettled = false
        if (whatsNewAllowed) {
            delay(WHATS_NEW_SETTLE_MS)
            whatsNewSettled = true
        }
    }

    LaunchedEffect(state.update?.tag) {
        showReleaseNotes = false
    }

    LaunchedEffect(state.feedbackMessage) {
        val message = state.feedbackMessage ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        onFeedbackShown()
    }

    DisposableEffect(lifecycleOwner, state.showUnknownSourcesDialog) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && state.showUnknownSourcesDialog) {
                onInstall()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val update = state.update
    val whatsNewWaiting = state.whatsNewPending && whatsNewLines.isNotEmpty() && !whatsNewHiddenThisSession
    val dialogShowing = whatsNewWaiting || (showReleaseNotes && update != null) || showInstalledNotes ||
        state.showUnknownSourcesDialog
    val showBanner = state.showBanner && update != null
    val fullMotion = FetchTheme.fullMotion

    Column(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = showBanner,
            // Reduced motion: the banner appears and goes without sliding or fading.
            enter = if (fullMotion) {
                expandVertically(
                    expandFrom = Alignment.Top,
                    animationSpec = tween(durationMillis = 300)
                ) + fadeIn(animationSpec = tween(durationMillis = 180))
            } else {
                EnterTransition.None
            },
            exit = if (fullMotion) {
                shrinkVertically(
                    shrinkTowards = Alignment.Top,
                    animationSpec = tween(durationMillis = 240)
                ) + fadeOut(animationSpec = tween(durationMillis = 150))
            } else {
                ExitTransition.None
            }
        ) {
            update?.let {
                UpdateBanner(
                    state = state,
                    update = it,
                    onDownload = onDownload,
                    onCancelDownload = onCancelDownload,
                    onInstall = onInstall,
                    onShowReleaseNotes = { showReleaseNotes = true },
                    onDismiss = onDismissBanner
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            CompositionLocalProvider(LocalUpdateDialogShowing provides dialogShowing) { content() }
        }
    }

    if (showReleaseNotes && update != null) {
        UpdateReleaseNotesDialog(
            update = update,
            onDismiss = { showReleaseNotes = false }
        )
    }

    if (
        whatsNewWaiting && whatsNewAllowed && whatsNewSettled && !showReleaseNotes && !state.showUnknownSourcesDialog
    ) {
        WhatsNewDialog(
            lines = whatsNewLines,
            onSeeEverything = {
                onDismissWhatsNew()
                onLoadInstalledNotes()
                showInstalledNotes = true
            },
            onDismiss = {
                if (ambientController?.isShowing?.value == true) {
                    whatsNewHiddenThisSession = true
                } else {
                    onDismissWhatsNew()
                }
            }
        )
    }

    if (showInstalledNotes) {
        InstalledReleaseNotesDialog(state = state, onDismiss = { showInstalledNotes = false })
    }

    if (state.showUnknownSourcesDialog) {
        UpdateUnknownSourcesDialog(
            onOpenSettings = onOpenUnknownSources,
            onDismiss = onDismissUnknownSources
        )
    }
}

private const val WHATS_NEW_SETTLE_MS = 1_200L
