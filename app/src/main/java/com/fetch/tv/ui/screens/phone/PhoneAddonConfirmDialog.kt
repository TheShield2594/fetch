package com.fetch.tv.ui.screens.phone

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.server.PhoneAddonRequest
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.components.LoadingIndicator
import com.fetch.tv.ui.screens.settings.SettingsDialogActionButton
import com.fetch.tv.ui.screens.settings.SettingsDialogActionRow
import com.fetch.tv.ui.theme.FetchTheme

/**
 * Asks whoever is at the TV before an addon sent from the phone is installed, showing what its
 * manifest says it provides. Shown wherever the phone hub's code is on screen.
 */
@Composable
fun PhoneAddonConfirmDialog(viewModel: PhoneHubViewModel) {
    val request by viewModel.pendingAddon.collectAsStateWithLifecycle()
    request?.let { pending ->
        PhoneAddonConfirmContent(
            request = pending,
            onConfirm = viewModel::confirmPendingAddon,
            onReject = viewModel::rejectPendingAddon
        )
    }
}

/**
 * The addon install question itself, shared by phone proposals and by stremio:// / fetch://
 * deep links, which another app or a web page can fire without anyone at the TV asking.
 */
@Composable
internal fun PhoneAddonConfirmContent(
    request: PhoneAddonRequest,
    onConfirm: () -> Unit,
    onReject: () -> Unit,
    title: String = stringResource(R.string.phone_addon_confirm_title)
) {
    FetchDialog(
        onDismiss = onReject,
        title = title,
        subtitle = request.name,
        width = 560.dp,
        scrollable = true
    ) {
        request.description?.let { description ->
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = FetchTheme.colors.TextPrimary,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
        }
        val provides = request.resources.map { resourceLabel(it) }
        if (provides.isNotEmpty()) {
            Text(
                text = stringResource(R.string.phone_addon_confirm_provides, provides.joinToString(", ")),
                style = MaterialTheme.typography.bodyMedium,
                color = FetchTheme.colors.TextSecondary
            )
        }
        if (request.catalogCount > 0) {
            Text(
                text = pluralStringResource(R.plurals.phone_addon_confirm_catalogs, request.catalogCount, request.catalogCount),
                style = MaterialTheme.typography.bodyMedium,
                color = FetchTheme.colors.TextSecondary
            )
        }
        // Shown in full: the link is what the viewer is asked to trust, and the dialog scrolls.
        Text(
            text = request.url,
            style = MaterialTheme.typography.bodySmall,
            color = FetchTheme.colors.TextTertiary
        )
        Text(
            text = stringResource(R.string.phone_addon_confirm_trust),
            style = MaterialTheme.typography.bodySmall,
            color = FetchTheme.colors.TextSecondary
        )
        // The buttons stay while installing, so focus stays on Install (now "Installing…").
        // Back is already ignored then: rejectPendingAddon() skips a request that is installing.
        SettingsDialogActionRow {
            if (request.installing) {
                LoadingIndicator(modifier = Modifier.size(18.dp), contentDescription = null)
            }
            SettingsDialogActionButton(
                text = stringResource(R.string.phone_addon_decline),
                onClick = onReject,
                enabled = !request.installing
            )
            SettingsDialogActionButton(
                text = stringResource(if (request.installing) R.string.phone_addon_installing else R.string.phone_addon_install),
                primary = true,
                onClick = { if (!request.installing) onConfirm() }
            )
        }
    }
}

@Composable
private fun resourceLabel(resource: String): String = when (resource) {
    "stream" -> stringResource(R.string.phone_addon_resource_streams)
    "catalog" -> stringResource(R.string.phone_addon_resource_catalogs)
    "meta" -> stringResource(R.string.phone_addon_resource_meta)
    "subtitles" -> stringResource(R.string.phone_addon_resource_subtitles)
    else -> resource
}
