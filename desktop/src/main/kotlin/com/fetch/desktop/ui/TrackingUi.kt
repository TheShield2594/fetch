package com.fetch.desktop.ui

import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fetch.desktop.AppState
import com.fetch.desktop.TrackingService
import java.text.DateFormat
import java.util.Date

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
            SettingsRow(
                title = service.label,
                description = when {
                    account != null -> "Connected" + (account.userName?.let { " as $it" } ?: "")
                    !available -> "This build has no ${service.label} client ID. Builds from source read " +
                        (if (service == TrackingService.TRAKT) "TRAKT_CLIENT_ID" else "SIMKL_CLIENT_ID") +
                        " from the environment or local.properties."
                    else -> "Not connected"
                }
            ) {
                when {
                    account != null -> SecondaryButton("Disconnect", onClick = { tracking.signOut(service) })
                    available -> PrimaryButton("Connect", icon = null, onClick = { tracking.signIn(service, onSignedIn = state::syncTracking) })
                }
            }
        }
    }
    if (tracking.connected.isNotEmpty()) {
        SettingsSection("Sync") {
            SettingsRow(
                "Sync now",
                when {
                    tracking.syncing -> "Syncing…"
                    tracking.lastSyncedAt != null -> "Last synced " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(tracking.lastSyncedAt!!))
                    else -> "Fetch syncs when it starts."
                },
                onClick = state::syncTracking
            ) {
                if (tracking.syncing) CircularProgressIndicator(Modifier.size(22.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
            }
        }
    }
    TrackingOptionsSection(state)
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
        onCancel = onCancel
    )
