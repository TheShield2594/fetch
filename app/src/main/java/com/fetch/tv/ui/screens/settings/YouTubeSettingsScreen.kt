package com.fetch.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.Alignment
import com.fetch.tv.data.youtube.SponsorBlockCategory
import com.fetch.tv.data.youtube.YouTubeAccount
import com.fetch.tv.data.youtube.YouTubeInnerTube
import com.fetch.tv.ui.screens.youtube.sponsorBlockCategoryLabel
import com.fetch.tv.ui.screens.youtube.sponsorBlockModeLabel
import com.fetch.tv.ui.components.LoadingIndicator
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fetch.tv.R
import com.fetch.tv.data.youtube.YouTubeService
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.util.rememberRawSvgPainter

@Composable
fun YouTubeSettingsContent(
    viewModel: YouTubeSettingsViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val signedInCount by viewModel.signedIn.collectAsStateWithLifecycle()
    var showSignInDialog by remember { mutableStateOf(false) }
    var showChannelPicker by remember { mutableStateOf(false) }
    var showSponsorBlockModes by remember { mutableStateOf(false) }
    var justSignedIn by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    val signedIn = state.mode == YouTubeConnectionMode.SIGNED_IN
    // Signing in or out swaps the whole list, removing the focused row; focus then goes to the
    // first row of the new list (#887). Holds the signed-in state to wait for.
    val accountRowFocusRequester = remember { FocusRequester() }
    val signInRowFocusRequester = remember { FocusRequester() }
    var focusWhenSignedIn by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(signedIn, showSignInDialog, focusWhenSignedIn) {
        val target = focusWhenSignedIn ?: return@LaunchedEffect
        if (showSignInDialog || signedIn != target) return@LaunchedEffect
        (if (target) accountRowFocusRequester else signInRowFocusRequester).requestFocusAfterFrames()
        focusWhenSignedIn = null
    }

    LaunchedEffect(signedInCount) {
        if (signedInCount > 0 && showSignInDialog) {
            showSignInDialog = false
            // Said on the page, under the account row, rather than in a toast (#897).
            justSignedIn = true
        }
    }

    if (confirmSignOut) {
        SettingsConfirmDialog(
            heading = stringResource(R.string.youtube_sign_out_confirm_title),
            message = stringResource(R.string.youtube_sign_out_confirm_message),
            confirmText = stringResource(R.string.youtube_sign_out_title),
            onConfirm = {
                confirmSignOut = false
                justSignedIn = false
                focusWhenSignedIn = false
                viewModel.onSignOutClick()
            },
            onDismiss = { confirmSignOut = false }
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsDetailHeader(
            title = stringResource(R.string.youtube_name),
            subtitle = stringResource(R.string.youtube_settings_subtitle)
        )

        SettingsGroupCard(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val listState = rememberLazyListState()
            SettingsRowTargetScroller(listState)
            val focusModifier = if (initialFocusRequester != null) {
                Modifier.focusRequester(initialFocusRequester)
            } else {
                Modifier
            }
            Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = FetchTheme.spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (signedIn) {
                        item(key = "youtube_account") {
                            SettingsActionRow(
                                title = stringResource(R.string.youtube_account_title),
                                subtitle = stringResource(
                                    R.string.youtube_signed_in_as,
                                    state.accountName ?: stringResource(R.string.youtube_account_fallback)
                                ) + "\n" + stringResource(R.string.youtube_switch_channel_hint),
                                value = state.accountHandle,
                                onClick = {
                                    showChannelPicker = true
                                    viewModel.loadAccounts()
                                },
                                leadingRawIconRes = R.raw.youtube_logo,
                                modifier = focusModifier.focusRequester(accountRowFocusRequester)
                            )
                        }
                        if (justSignedIn) {
                            item(key = "youtube_signed_in_message") {
                                SettingsNote(
                                    text = stringResource(R.string.youtube_signed_in_toast),
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                        }
                        item(key = "youtube_sponsor_block") {
                            SettingsToggleRow(
                                title = stringResource(R.string.youtube_sponsor_block_title),
                                subtitle = stringResource(R.string.youtube_sponsor_block_subtitle),
                                checked = state.sponsorBlockEnabled,
                                onToggle = viewModel::onSponsorBlockToggle
                            )
                        }
                        item(key = "youtube_sponsor_block_categories") {
                            SettingsActionRow(
                                title = stringResource(R.string.youtube_sponsor_block_categories_title),
                                // Off with SponsorBlock: the subtitle says why (#888).
                                subtitle = stringResource(
                                    if (state.sponsorBlockEnabled) R.string.youtube_sponsor_block_categories_subtitle
                                    else R.string.youtube_sponsor_block_categories_needs_enable
                                ),
                                onClick = { showSponsorBlockModes = true },
                                enabled = state.sponsorBlockEnabled
                            )
                        }
                        item(key = "youtube_quality") {
                            SettingsActionRow(
                                title = stringResource(R.string.youtube_quality_title),
                                subtitle = stringResource(R.string.youtube_quality_subtitle),
                                value = stringResource(R.string.youtube_quality_value, state.maxVideoHeight),
                                onClick = viewModel::onQualityClick
                            )
                        }
                        item(key = "youtube_autoplay") {
                            SettingsToggleRow(
                                title = stringResource(R.string.youtube_autoplay_title),
                                subtitle = stringResource(R.string.youtube_autoplay_subtitle),
                                checked = state.autoplayEnabled,
                                onToggle = viewModel::onAutoplayToggle
                            )
                        }
                        item(key = "youtube_watch_history") {
                            SettingsToggleRow(
                                title = stringResource(R.string.youtube_watch_history_title),
                                subtitle = stringResource(R.string.youtube_watch_history_subtitle),
                                checked = state.watchHistoryEnabled,
                                onToggle = viewModel::onWatchHistoryToggle
                            )
                        }
                        item(key = "youtube_show_shorts") {
                            SettingsToggleRow(
                                title = stringResource(R.string.youtube_show_shorts_title),
                                subtitle = stringResource(R.string.youtube_show_shorts_subtitle),
                                checked = state.feedFilter.showShorts,
                                onToggle = viewModel::onShowShortsToggle
                            )
                        }
                        item(key = "youtube_show_live") {
                            SettingsToggleRow(
                                title = stringResource(R.string.youtube_show_live_title),
                                subtitle = stringResource(R.string.youtube_show_live_subtitle),
                                checked = state.feedFilter.showLive,
                                onToggle = viewModel::onShowLiveToggle
                            )
                        }
                        item(key = "youtube_hide_watched") {
                            SettingsToggleRow(
                                title = stringResource(R.string.youtube_hide_watched_title),
                                subtitle = stringResource(R.string.youtube_hide_watched_subtitle),
                                checked = state.feedFilter.hideWatched,
                                onToggle = viewModel::onHideWatchedToggle
                            )
                        }
                        item(key = "youtube_home_row") {
                            SettingsToggleRow(
                                title = stringResource(R.string.youtube_home_row_title),
                                subtitle = stringResource(R.string.youtube_home_row_subtitle),
                                checked = state.homeRowEnabled,
                                onToggle = viewModel::onHomeRowToggle
                            )
                        }
                        item(key = "youtube_dearrow") {
                            SettingsToggleRow(
                                title = stringResource(R.string.youtube_dearrow_title),
                                subtitle = stringResource(R.string.youtube_dearrow_subtitle),
                                checked = state.deArrowEnabled,
                                onToggle = viewModel::onDeArrowToggle
                            )
                        }
                        item(key = "youtube_return_dislike") {
                            SettingsToggleRow(
                                title = stringResource(R.string.youtube_return_dislike_title),
                                subtitle = stringResource(R.string.youtube_return_dislike_subtitle),
                                checked = state.returnDislikeEnabled,
                                onToggle = viewModel::onReturnDislikeToggle
                            )
                        }
                        item(key = "youtube_sign_out") {
                            SettingsActionRow(
                                title = stringResource(R.string.youtube_sign_out_title),
                                subtitle = stringResource(R.string.youtube_sign_out_subtitle),
                                onClick = { confirmSignOut = true },
                                enabled = !state.isLoading,
                                leadingIcon = Icons.AutoMirrored.Filled.Logout
                            )
                        }
                    } else {
                        item(key = "youtube_sign_in") {
                            SettingsActionRow(
                                title = stringResource(R.string.youtube_sign_in_title),
                                subtitle = stringResource(R.string.youtube_sign_in_subtitle),
                                onClick = {
                                    focusWhenSignedIn = true
                                    showSignInDialog = true
                                    if (state.mode == YouTubeConnectionMode.SIGNED_OUT) viewModel.onSignInClick()
                                },
                                leadingRawIconRes = R.raw.youtube_logo,
                                modifier = focusModifier.focusRequester(signInRowFocusRequester)
                            )
                        }
                    }
                    item(key = "youtube_note") {
                        SettingsNote(text = stringResource(R.string.youtube_settings_note))
                    }
                    state.statusMessage?.takeIf { !showSignInDialog }?.let { message ->
                        item(key = "youtube_status") { SettingsNote(text = message) }
                    }
                }
                SettingsVerticalScrollIndicators(state = listState)
            }
        }
    }

    if (showChannelPicker && signedIn) {
        YouTubeChannelPickerDialog(
            state = state,
            onSelect = { account ->
                viewModel.onAccountSelected(account)
                showChannelPicker = false
            },
            onRetry = viewModel::loadAccounts,
            onDismiss = { showChannelPicker = false }
        )
    }

    if (showSponsorBlockModes && signedIn) {
        YouTubeSponsorBlockModesDialog(
            state = state,
            onCycle = viewModel::onSponsorBlockModeClick,
            onDismiss = { showSponsorBlockModes = false }
        )
    }

    if (showSignInDialog && !signedIn) {
        YouTubeSignInDialog(
            state = state,
            onStartSignIn = viewModel::onSignInClick,
            onRetryPolling = viewModel::onRetryPolling,
            onDismiss = {
                // Cancelled: the sign-in row is still there, so focus goes back to it.
                focusWhenSignedIn = false
                showSignInDialog = false
                viewModel.onCancelSignIn()
            }
        )
    }
}

/** Picks which of the Google account's channels Fetch acts as, like SmartTube's account list. */
@Composable
private fun YouTubeChannelPickerDialog(
    state: YouTubeSettingsUiState,
    onSelect: (YouTubeAccount) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    val firstFocus = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    FetchDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.youtube_channel_picker_title),
        subtitle = stringResource(R.string.youtube_channel_picker_subtitle),
        width = 640.dp
    ) {
        when {
            state.isLoadingAccounts -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                LoadingIndicator(modifier = Modifier.size(28.dp))
            }
            // A failed or empty load: Retry and Close, so the dialog has something to focus.
            state.accounts.isEmpty() -> {
                SettingsNote(text = stringResource(R.string.youtube_channel_picker_failed))
                SettingsDialogActionRow {
                    SettingsDialogActionButton(
                        text = stringResource(R.string.action_close),
                        onClick = onDismiss
                    )
                    SettingsDialogActionButton(
                        text = stringResource(R.string.action_retry),
                        onClick = onRetry,
                        modifier = Modifier.focusRequester(retryFocus),
                        primary = true
                    )
                }
                LaunchedEffect(Unit) { retryFocus.requestFocusAfterFrames() }
            }
            else -> {
                LazyColumn(
                    // Fits under FetchDialog's 492dp cap with the padding, title and subtitle at 1.3x text.
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
                ) {
                    itemsIndexed(state.accounts, key = { index, account -> "${account.pageId}_$index" }) { index, account ->
                        val selected = account.pageId == state.selectedPageId
                        SettingsActionRow(
                            title = account.name ?: stringResource(R.string.youtube_account_fallback),
                            subtitle = account.handle ?: account.email,
                            value = if (selected) stringResource(R.string.youtube_channel_current) else null,
                            onClick = { onSelect(account) },
                            trailingIcon = if (selected) Icons.Default.Check else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier
                        )
                    }
                }
                // The list lays its rows out after this runs, so retry over a few frames.
                LaunchedEffect(Unit) { firstFocus.requestFocusAfterFrames() }
            }
        }
    }
}

/** Each kind of SponsorBlock segment and what happens with it; selecting one steps to the next choice. */
@Composable
private fun YouTubeSponsorBlockModesDialog(
    state: YouTubeSettingsUiState,
    onCycle: (SponsorBlockCategory) -> Unit,
    onDismiss: () -> Unit
) {
    val firstFocus = remember { FocusRequester() }
    FetchDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.youtube_sponsor_block_categories_title),
        subtitle = stringResource(R.string.youtube_sponsor_block_categories_dialog_subtitle),
        width = 640.dp
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
        ) {
            itemsIndexed(SponsorBlockCategory.entries, key = { _, category -> category.name }) { index, category ->
                val mode = state.sponsorBlockModes[category] ?: category.defaultMode
                SettingsActionRow(
                    title = sponsorBlockCategoryLabel(category).replaceFirstChar { it.titlecase() },
                    subtitle = null,
                    value = sponsorBlockModeLabel(mode),
                    onClick = { onCycle(category) },
                    modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier
                )
            }
        }
        LaunchedEffect(Unit) { firstFocus.requestFocusAfterFrames() }
    }
}

@Composable
private fun YouTubeSignInDialog(
    state: YouTubeSettingsUiState,
    onStartSignIn: () -> Unit,
    onRetryPolling: () -> Unit,
    onDismiss: () -> Unit
) {
    FetchDialog(
        onDismiss = onDismiss,
        title = "",
        width = 720.dp,
        titleTextAlign = TextAlign.Center,
        suppressFirstKeyUp = false,
        scrollable = true
    ) {
        val displayUrl = state.verificationUrl ?: YouTubeInnerTube.ACTIVATION_URL
        TrackingDeviceAuthContent(
            providerName = stringResource(R.string.youtube_name),
            logo = rememberRawSvgPainter(R.raw.youtube_logo, 40.dp),
            logoContentDescription = stringResource(R.string.cd_youtube_logo),
            qrContentDescription = stringResource(R.string.cd_youtube_qr),
            instruction = stringResource(R.string.youtube_sign_in_instruction),
            userCode = state.userCode,
            displayUrl = displayUrl,
            // The activate page doesn't take the code in its address, so the QR opens the page.
            qrUrl = displayUrl,
            expiresAtEpochMs = state.codeExpiresAtMillis,
            isLoading = state.isLoading,
            isPolling = state.isPolling,
            credentialsConfigured = true,
            statusMessage = state.statusMessage,
            errorMessage = state.errorMessage,
            missingCredentialsMessage = "",
            onStartConnection = onStartSignIn,
            onRetryPolling = onRetryPolling,
            onDismiss = onDismiss,
            logoLabel = stringResource(R.string.youtube_name)
        )
    }
}
