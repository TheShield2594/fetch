package com.fetch.desktop.ui

import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.AppState
import com.fetch.tv.data.mediaserver.ServerQuality
import com.fetch.tv.data.mediaserver.client.ServerKind

/** Settings › Content & Discovery › Media servers. */
@Composable
fun MediaServersPage(state: AppState, header: Boolean = true) {
    val servers = state.servers
    var adding by remember { mutableStateOf<ServerKind?>(null) }
    val confirm = rememberConfirm()
    // One Add button, in the header as on every Settings sub-page (#895), picking the kind.
    val add: @Composable () -> Unit = {
        AddMenuButton(
            "Add server",
            listOf(
                "Jellyfin" to { adding = ServerKind.JELLYFIN },
                "Emby" to { adding = ServerKind.EMBY },
                "Plex" to servers::startPlexLink
            )
        )
    }
    if (header) {
        SubPageHeader(tr("Media servers"), onBack = null, fillTitle = true, actions = add)
        Text(tr("Your Jellyfin, Emby and Plex files as sources, ranked first, and your libraries on Home."), color = FetchPalette.TextSecondary)
    } else {
        Row { add() }
    }
    if (servers.accounts.isEmpty()) {
        Text(tr("No servers yet."), color = FetchPalette.TextMuted)
    }
    servers.accounts.forEach { account ->
        SettingsSection(null) {
            SettingsToggle(
                title = account.name,
                description = "${account.kind.label} · ${account.userName} · ${account.address}",
                checked = account.enabled
            ) { servers.setEnabled(account, it) }
            if (account.libraries.isNotEmpty()) {
                SettingsRow("Libraries", "Fetch looks for titles and makes Home rows only in the ones picked.")
                ChipPicker(
                    options = account.libraries.map { DropdownOption(it.id, it.name) },
                    selected = account.libraries.filter { it.selected }.map { it.id },
                    onChange = { picked -> account.libraries.forEach { lib -> if ((lib.id in picked) != lib.selected) servers.setLibrarySelected(account, lib, lib.id in picked) } }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(start = 20.dp, bottom = 16.dp, top = 4.dp)) {
                SecondaryButton("Refresh libraries", onClick = { servers.refreshLibraries(account) })
                SecondaryButton("Remove", icon = FetchIcons.Delete, onClick = {
                    confirm.ask(
                        tr("Remove %1\$s?", account.name),
                        tr("Its files stop being sources and its libraries leave Home. You can add the server again at any time."),
                        "Remove"
                    ) { servers.remove(account) }
                })
            }
        }
    }
    if (servers.accounts.isNotEmpty()) {
        SettingsSection("Playback") {
            SettingsStepper(
                "Media server quality",
                "Original plays the file as it is. A limit makes the server transcode, for slow connections.",
                state.settings.player.serverMaxBitrateKbps,
                (ServerQuality.LIMITS_KBPS + null).map { kbps ->
                    DropdownOption(kbps, kbps?.let { "${it / 1000} Mbps" } ?: "Original")
                }
            ) { kbps -> state.updateSettings { it.copy(player = it.player.copy(serverMaxBitrateKbps = kbps)) } }
        }
    }

    adding?.let { kind ->
        PasswordSignInDialog(state, kind, onDone = {
            adding = null
            servers.clearSignInError()
        })
    }
    servers.plexLink?.let { pending -> PlexLinkDialog(pending.link.code, pending.link.url, onCancel = servers::cancelPlexLink) }
}

@Composable
private fun PasswordSignInDialog(state: AppState, kind: ServerKind, onDone: () -> Unit) {
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val busy = state.servers.signingIn
    // Enter in any field signs in, as the button does (#892).
    val signIn = {
        if (!busy && address.isNotBlank() && user.isNotBlank()) {
            state.servers.signIn(kind, address.trim(), user.trim(), password) { ok -> if (ok) onDone() }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        containerColor = FetchPalette.SurfaceRaised,
        title = { Text(tr("Add %1\$s", kind.label), color = FetchPalette.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.width(420.dp)) {
                DialogField(tr("Server address"), address, { address = it }, placeholder = "http://192.168.1.10:8096", modifier = Modifier.focusRequester(focus), onEnter = signIn)
                DialogField(tr("User name"), user, { user = it }, onEnter = signIn)
                DialogField(tr("Password"), password, { password = it }, secret = true, onEnter = signIn)
                state.servers.signInError?.let { Text(it, color = FetchPalette.Error, fontSize = 14.sp) }
                if (busy) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
                        Text(tr("Signing in…"), color = FetchPalette.TextMuted)
                    }
                }
            }
        },
        confirmButton = {
            PrimaryButton("Sign in", icon = null, enabled = !busy && address.isNotBlank() && user.isNotBlank(), onClick = signIn)
        },
        dismissButton = { SecondaryButton("Cancel", onClick = onDone, enabled = !busy) }
    )
}

@Composable
private fun DialogField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String = "",
    secret: Boolean = false,
    modifier: Modifier = Modifier,
    onEnter: () -> Unit = {}
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = FetchPalette.TextSecondary, fontSize = 13.sp)
        InputField(value, onChange, placeholder, modifier.fillMaxWidth(), secret = secret, name = label, onEnter = onEnter)
    }
}

@Composable
private fun PlexLinkDialog(code: String, url: String, onCancel: () -> Unit) =
    DeviceCodeDialog(
        title = tr("Add Plex"),
        instructions = tr("Open %1\$s, sign in to Plex and enter this code:", url),
        code = code,
        waiting = tr("Waiting for you to enter the code… Fetch adds every server on that account."),
        openUrl = url,
        onCancel = onCancel
    )
