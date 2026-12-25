package com.fetch.desktop.ui

import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.fetch.desktop.tracking.AnimeService
import com.fetch.desktop.tracking.AnimeSignIn
import com.fetch.desktop.tracking.AnimeTrackingState
import com.fetch.desktop.AppState
import com.fetch.desktop.Screen
import com.fetch.desktop.SettingsPage
import com.fetch.desktop.TrackingService

/** Settings › Tracking: connect Trakt and Simkl with a code, and AniList and MyAnimeList through the browser. */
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
    AnimeListsSection(state.animeTracking)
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

/** AniList and MyAnimeList: connect each, disconnect it, and take its list in once. */
@Composable
private fun AnimeListsSection(anime: AnimeTrackingState) {
    SettingsSection("Anime lists") {
        AnimeService.entries.forEach { service ->
            val account = anime.account(service)
            val available = anime.available(service)
            if (account != null) {
                ConnectedAccountRow(
                    service.label,
                    who = account.userName,
                    onDisconnect = { anime.signOut(service) },
                    detail = "Finishing an episode moves your list forward.",
                    actions = {
                        SecondaryButton(
                            if (anime.importing == service) "Importing…" else "Import watched episodes",
                            enabled = anime.importing == null,
                            onClick = { anime.import(service) }
                        )
                    }
                )
            } else {
                SettingsRow(
                    title = service.label,
                    description = if (available) "Not connected" else tr(
                        "This build has no %1\$s client ID. Builds from source read %2\$s from the environment or local.properties.",
                        service.label, if (service == AnimeService.ANILIST) "ANILIST_CLIENT_ID" else "MAL_CLIENT_ID"
                    )
                ) {
                    if (available) PrimaryButton("Connect", icon = null, onClick = { anime.startSignIn(service) })
                }
            }
        }
    }
    anime.signIn?.let { AnimeSignInDialog(it, onSubmit = anime::finishSignIn, onCancel = anime::cancelSignIn) }
}

/** Opens the service's page, and takes the token (AniList) or the code (MyAnimeList) it shows back. */
@Composable
private fun AnimeSignInDialog(signIn: AnimeSignIn, onSubmit: (String) -> Unit, onCancel: () -> Unit) {
    val uri = LocalUriHandler.current
    var text by remember(signIn.url) { mutableStateOf("") }
    val aniList = signIn.service == AnimeService.ANILIST
    val submit = { if (text.isNotBlank() && !signIn.checking) onSubmit(text) }
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = FetchPalette.SurfaceRaised,
        title = { Text(tr("Connect %1\$s", signIn.service.label), color = FetchPalette.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.widthIn(max = 460.dp)) {
                Text(
                    if (aniList) tr("Sign in to AniList in your browser and approve Fetch. Copy the whole token AniList shows you and paste it here.")
                    else tr("Sign in to MyAnimeList in your browser and allow Fetch. Copy the code the page shows you and paste it here within a few minutes."),
                    color = FetchPalette.TextSecondary
                )
                SecondaryButton(tr("Open %1\$s", signIn.service.label), onClick = { uri.openUri(signIn.url) })
                InputField(
                    value = text,
                    onChange = { text = it },
                    placeholder = if (aniList) tr("Token from AniList") else tr("Code from the sign-in page"),
                    secret = aniList,
                    onEnter = submit
                )
                signIn.error?.let { Text(it, color = FetchPalette.Error) }
            }
        },
        confirmButton = {
            PrimaryButton(if (signIn.checking) "Connecting…" else "Connect", icon = null, enabled = text.isNotBlank() && !signIn.checking, onClick = submit)
        },
        dismissButton = { SecondaryButton("Cancel", onClick = onCancel) }
    )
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
