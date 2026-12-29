@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.data.mediaserver.ServerConnection
import com.fetch.tv.data.mediaserver.ServerLinkCode
import com.fetch.tv.data.mediaserver.ServerProvider
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.components.LoadingIndicator
import com.fetch.tv.ui.theme.FetchTheme

/**
 * Sign-in for providers that use a link code (Plex): the TV shows a code and a QR code, the
 * user approves it on their phone, and Fetch adds the server, asking which one when the
 * account can reach several.
 */
@Composable
internal fun ServerLinkDialog(
    provider: ServerProvider,
    viewModel: MediaServersViewModel,
    onConnected: (ServerConnection) -> Unit,
    onDismiss: () -> Unit,
    // Quick Connect with the server at this address (Jellyfin, #901) rather than a link code.
    quickConnectAddress: String? = null
) {
    val state by viewModel.link.collectAsStateWithLifecycle()
    val start = { viewModel.startLink(provider, onConnected, quickConnectAddress) }

    LaunchedEffect(provider.id, quickConnectAddress) { start() }
    DisposableEffect(Unit) { onDispose { viewModel.cancelLink() } }

    FetchDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.servers_sign_in_title, provider.displayName),
        width = 640.dp,
        scrollable = true
    ) {
        val code = state.code
        val connectingTo = state.connectingTo
        when {
            connectingTo != null -> LinkProgress(stringResource(R.string.servers_link_connecting_to, connectingTo))
            state.loading -> LinkProgress(stringResource(R.string.servers_link_loading))
            state.servers.isNotEmpty() -> {
                LinkMessage(stringResource(R.string.servers_link_choose_server))
                val firstServer = remember { FocusRequester() }
                state.servers.forEachIndexed { index, signIn ->
                    SettingsActionRow(
                        title = signIn.serverName,
                        subtitle = signIn.address,
                        onClick = { viewModel.chooseLinkedServer(provider, signIn, onConnected) },
                        modifier = if (index == 0) Modifier.focusRequester(firstServer) else Modifier
                    )
                }
                LaunchedEffect(state.servers) { runCatching { firstServer.requestFocus() } }
            }
            code != null -> LinkCodeContent(provider, code, quickConnect = quickConnectAddress != null)
            state.quickConnectOff -> LinkMessage(stringResource(R.string.servers_quick_connect_off))
            state.noServers -> LinkMessage(stringResource(R.string.servers_link_no_servers))
            state.expired -> LinkMessage(stringResource(R.string.servers_link_expired))
            else -> Unit
        }
        state.error?.let { failure ->
            Text(
                text = failure.signInMessage(provider),
                style = MaterialTheme.typography.bodySmall,
                color = FetchTheme.colors.Error
            )
        }
        SettingsDialogActionRow {
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            // No servers: a new link once one is added to the account. A failed server choice
            // keeps the list to pick again, so Retry does not restart the whole link (#888).
            if ((state.expired || state.noServers || state.error != null) && state.servers.isEmpty()) {
                SettingsDialogActionButton(text = stringResource(R.string.servers_link_retry), onClick = start, primary = true)
            }
        }
    }
}

/**
 * The same code panel as the other device-code sign-ins (#900). plex.tv/link has no address that
 * carries the code, so the QR code opens the page and the code is typed there from beside it; so
 * does Jellyfin's Quick Connect page.
 */
@Composable
private fun LinkCodeContent(provider: ServerProvider, code: ServerLinkCode, quickConnect: Boolean) {
    DeviceCodePanel(
        instruction = if (quickConnect) {
            stringResource(R.string.servers_quick_connect_instruction, provider.displayName)
        } else {
            stringResource(R.string.servers_link_instruction, code.displayUrl)
        },
        qrUrl = code.qrUrl,
        qrContentDescription = stringResource(R.string.servers_link_qr, provider.displayName),
        userCode = code.code,
        displayUrl = code.displayUrl,
        expiresAtEpochMs = code.expiresAtEpochMs,
        expiresLabel = R.string.servers_link_expires
    )
    LinkProgress(stringResource(R.string.servers_link_waiting))
}

@Composable
private fun LinkProgress(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LoadingIndicator(modifier = Modifier.size(18.dp), contentDescription = null)
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = FetchTheme.colors.TextSecondary
        )
    }
}

@Composable
private fun LinkMessage(text: String) {
    Box(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = FetchTheme.colors.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
