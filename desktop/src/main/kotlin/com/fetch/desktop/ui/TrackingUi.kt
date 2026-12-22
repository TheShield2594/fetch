package com.fetch.desktop.ui

import com.fetch.desktop.i18n.tr
import androidx.compose.runtime.Composable
import com.fetch.desktop.AppState
import com.fetch.desktop.Screen
import com.fetch.desktop.SettingsPage
import com.fetch.desktop.TrackingService

/** Settings › Tracking: connect Trakt and Simkl with a code, as on the TV app. */
@Composable
fun TrackingPage(state: AppState, header: Boolean = true) {
    val tracking = state.tracking
    if (header) PageHeader(
        "Tracking",
        subtitle = "Sync Continue Watching, what you've watched and your watchlist, and scrobble what you play in mpv."
    )
    SettingsSection(null) {
        TrackingService.entries.forEach { service ->
            val account = tracking.account(service)
            val available = tracking.available(service)
            // Connected: who, when it last synced, Sync now and Disconnect, as every account (#900).
            // One sync covers every connected service.
            if (account != null) {
                ConnectedAccountRow(
                    service.label,
                    who = account.userName,
                    lastSyncedAt = tracking.lastSyncedAt,
                    syncing = tracking.syncing,
                    onSyncNow = state::syncTracking,
                    onDisconnect = { tracking.signOut(service) }
                )
            } else {
                SettingsRow(
                    title = service.label,
                    description = if (!available) {
                        "This build has no ${service.label} client ID. Builds from source read " +
                            (if (service == TrackingService.TRAKT) "TRAKT_CLIENT_ID" else "SIMKL_CLIENT_ID") +
                            " from the environment or local.properties."
                    } else "Not connected"
                ) {
                    if (available) PrimaryButton("Connect", icon = null, onClick = { tracking.signIn(service, onSignedIn = state::syncTracking) })
                }
            }
        }
    }
    TrackingOptionsSection(state)
    SettingsSection(null) {
        SettingsRow(
            "Import from another source",
            tr("Copy watched history and resume points from another connected service, or from a Stremio account, into %1\$s, your source of truth.", tr(state.historyImport.target.inSentence)),
            onClick = { state.navigate(Screen.Settings(SettingsPage.IMPORT)) }
        ) { Chevron() }
    }
    tracking.pending?.let { pending -> SignInDialog(pending.service, pending.code.userCode, pending.code.verificationUrl, onCancel = tracking::cancelSignIn) }
}

@Composable
private fun SignInDialog(service: TrackingService, code: String, url: String, onCancel: () -> Unit) =
    DeviceCodeDialog(
        title = tr("Connect %1\$s", service.label),
        instructions = tr("Open %1\$s and enter this code:", url),
        code = code,
        waiting = tr("Waiting for you to enter the code…"),
        openUrl = url,
        onCancel = onCancel,
        // Trakt's page takes the code in its address, so its QR needs no typing; Simkl's doesn't.
        qrUrl = if (service == TrackingService.TRAKT) DeviceCodeQr.trakt(url, code) else url
    )
