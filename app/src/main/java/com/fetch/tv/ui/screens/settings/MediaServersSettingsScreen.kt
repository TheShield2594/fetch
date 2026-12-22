@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import androidx.annotation.RawRes
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.data.mediaserver.ServerConnection
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.ServerQuality
import com.fetch.tv.data.mediaserver.ServerSignInMethod
import com.fetch.tv.ui.theme.FetchTheme

@Composable
internal fun MediaServersSettingsContent(
    initialFocusRequester: FocusRequester?,
    onOpenServer: (String) -> Unit,
    // From the drill-in host's owner, so Back from a server finds its row wherever it was.
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    viewModel: MediaServersViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val maxBitrateKbps by viewModel.maxBitrateKbps.collectAsStateWithLifecycle()
    var choosingQuality by remember { mutableStateOf(false) }
    var signIn by remember { mutableStateOf<ServerSignInRequest?>(null) }
    val connections = uiState.connections
    val focusModifier = initialFocusRequester?.let { Modifier.focusRequester(it) } ?: Modifier
    val drillIn = LocalSettingsDrillIn.current

    SettingsLazyPage(
        title = stringResource(R.string.settings_media_servers),
        subtitle = stringResource(R.string.settings_media_servers_subtitle),
        listState = listState
    ) {
        item(key = "servers_label") { ServerSectionLabel(stringResource(R.string.servers_section_connected)) }
        if (connections.isEmpty()) {
            item(key = "servers_empty") {
                Text(
                    text = stringResource(R.string.servers_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = FetchTheme.colors.TextSecondary,
                    modifier = Modifier.padding(horizontal = FetchTheme.spacing.sm)
                )
            }
        }
        items(connections, key = { "server_${it.id}" }) { connection ->
            SettingsActionRow(
                title = connection.name,
                subtitle = connection.statusText(
                    providerName = viewModel.provider(connection)?.displayName ?: connection.providerId,
                    failure = uiState.failures[connection.id]
                ),
                onClick = { onOpenServer(connection.id) },
                leadingIcon = Icons.Default.Dns,
                // Back from the server's page lands on its row again.
                modifier = (if (connection == connections.first()) focusModifier else Modifier)
                    .then(drillIn?.let { Modifier.focusRequester(it.openerRequester(connection.id)) } ?: Modifier)
            )
        }
        item(key = "servers_add_label") { ServerSectionLabel(stringResource(R.string.servers_section_add)) }
        items(viewModel.providers, key = { "provider_${it.id}" }) { provider ->
            SettingsActionRow(
                title = provider.displayName,
                subtitle = stringResource(
                    if (provider.signInMethod == ServerSignInMethod.LINK_CODE) {
                        R.string.servers_add_link_description
                    } else {
                        R.string.servers_add_description
                    },
                    provider.displayName
                ),
                onClick = { signIn = ServerSignInRequest(provider) },
                leadingRawIconRes = serverLogoRes(provider.id),
                modifier = if (connections.isEmpty() && provider == viewModel.providers.first()) focusModifier else Modifier
            )
        }
        if (connections.isNotEmpty()) {
            item(key = "servers_playback_label") { ServerSectionLabel(stringResource(R.string.servers_section_playback)) }
            item(key = "servers_quality") {
                SettingsActionRow(
                    title = stringResource(R.string.media_server_quality),
                    subtitle = stringResource(R.string.media_server_quality_subtitle),
                    value = serverQualityLabel(maxBitrateKbps),
                    onClick = { choosingQuality = true }
                )
            }
        }
    }

    if (choosingQuality) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.media_server_quality),
            subtitle = stringResource(R.string.media_server_quality_subtitle),
            options = (ServerQuality.LIMITS_KBPS + null).map { SettingsPickerOption(it, serverQualityLabel(it)) },
            selectedValue = maxBitrateKbps,
            onOptionSelected = { kbps ->
                viewModel.setMaxBitrateKbps(kbps)
                choosingQuality = false
            },
            onDismiss = { choosingQuality = false }
        )
    }

    signIn?.let { request ->
        ServerSignInDialog(
            request = request,
            viewModel = viewModel,
            onConnected = { connection ->
                signIn = null
                onOpenServer(connection.id)
            },
            onDismiss = { signIn = null }
        )
    }
}

@Composable
private fun serverQualityLabel(kbps: Int?): String =
    if (kbps == null) stringResource(R.string.media_server_quality_original) else stringResource(R.string.media_server_quality_mbps, kbps / 1000)

@Composable
internal fun ServerSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = FetchTheme.colors.TextPrimary,
        modifier = Modifier.padding(start = FetchTheme.spacing.sm, top = FetchTheme.spacing.sm)
    )
}

@Composable
internal fun ServerConnection.statusText(providerName: String, failure: ServerFailure?): String {
    val identity = stringResource(R.string.servers_signed_in_as, providerName, userName)
    return listOfNotNull(identity, statusLabel(failure)).joinToString(" · ")
}

@Composable
internal fun ServerConnection.statusLabel(failure: ServerFailure?): String? = when {
    !enabled -> stringResource(R.string.servers_status_disabled)
    failure == ServerFailure.AUTH_REQUIRED -> stringResource(R.string.servers_status_auth)
    failure == ServerFailure.UNREACHABLE -> stringResource(R.string.servers_status_unreachable)
    else -> null
}

@RawRes
internal fun serverLogoRes(providerId: String): Int? = when (providerId) {
    "jellyfin" -> R.raw.jellyfin_logo
    "emby" -> R.raw.emby_logo
    "plex" -> R.raw.plex_logo
    else -> null
}
