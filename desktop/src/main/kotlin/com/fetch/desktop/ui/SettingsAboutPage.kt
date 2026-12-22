package com.fetch.desktop.ui

import com.fetch.desktop.i18n.tr
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalUriHandler
import com.fetch.desktop.AppInfo
import com.fetch.desktop.AppState
import com.fetch.desktop.UpdateChecker
import com.fetch.desktop.data.AppDirs
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.fetch.desktop.deeplink.LinkRegistration

// Settings › System › About.

@Composable
internal fun AboutPage(state: AppState) {
    val uri = LocalUriHandler.current
    val mpv = rememberMpvPath()
    PageHeader("About", subtitle = "Fetch for desktop")
    SettingsSection(null) {
        SettingsRow(tr("Version %1\$s", AppInfo.version), "Same version as the TV app.")
        SettingsRow(
            "Player",
            when {
                mpv == null -> "Checking…"
                mpv.path != null -> tr("mpv at %1\$s", mpv.path)
                else -> tr("mpv isn't installed, so mpv's window can't play streams (the built-in player still can, with libmpv). Install it: %1\$s.", com.fetch.desktop.player.MpvInstall.command())
            }
        )
        SettingsRow("Settings folder", AppDirs.config.absolutePath)
    }
    SettingsSection("Updates") {
        val s = state.settings
        val updates = state.updates
        SettingsToggle("Check for updates", "Look for a newer Fetch on GitHub at start-up and every few hours. Installing stays with apt, dnf or the tarball.", s.checkForUpdates) { v ->
            state.updateSettings { it.copy(checkForUpdates = v) }
        }
        SettingsToggle("Include beta releases", null, s.betaUpdates) { v -> state.updateSettings { it.copy(betaUpdates = v) } }
        SettingsRow(
            if (updates.checking) "Checking…" else "Check now",
            updates.status,
            onClick = { updates.dismissed = false; updates.check(beta = s.betaUpdates) }
        ) { Chevron() }
        updates.available?.let { update ->
            val clipboard = LocalClipboardManager.current
            if (update.viaApt) {
                SettingsRow(tr("Install Fetch %1\$s with apt", update.version), tr("%1\$s (click to copy)", UpdateChecker.APT_UPGRADE_COMMAND), onClick = {
                    clipboard.setText(AnnotatedString(UpdateChecker.APT_UPGRADE_COMMAND))
                    state.message = "Copied. Run it in a terminal, then restart Fetch."
                }) { Chevron() }
            } else {
                SettingsRow(tr("Download Fetch %1\$s", update.version), update.packageUrl ?: update.pageUrl, onClick = { state.openInBrowser(update.packageUrl ?: update.pageUrl) }) { Chevron() }
            }
        }
    }
    SettingsSection("Links") {
        var status by remember { mutableStateOf<Pair<String?, String?>?>(null) }
        var registering by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        LaunchedEffect(Unit) {
            status = withContext(Dispatchers.IO) { LinkRegistration.status() }
        }
        val ours = LinkRegistration.ENTRY
        val installed = LinkRegistration.launcher != null
        SettingsRow(
            "fetch:// links",
            when {
                !installed -> "Links open Fetch once it's installed from a package or the tarball (not when run from source)."
                status == null -> "Checking…"
                status?.first == ours -> "Open in Fetch: titles and addons."
                else -> tr("Another app opens them (%1\$s).", status?.first ?: tr("none"))
            }
        )
        SettingsRow(
            "stremio:// links",
            when {
                !installed -> "—"
                status?.second == ours -> "Addon install links (such as an addon's Install button) open in Fetch."
                else -> tr("Opened by %1\$s. Fetch can take them over, to install addons from their pages.", status?.second ?: tr("nothing"))
            }
        ) {
            if (installed && status != null && (status?.first != ours || status?.second != ours)) {
                SecondaryButton(if (registering) "Checking…" else "Open with Fetch", enabled = !registering, onClick = {
                    // Writes desktop files and runs xdg-mime: off the UI thread, as the check above.
                    registering = true
                    scope.launch {
                        status = withContext(Dispatchers.IO) {
                            LinkRegistration.register(takeStremio = true)
                            LinkRegistration.status()
                        }
                        registering = false
                    }
                })
            }
        }
    }
    SettingsSection("Legal") {
        var licenses by remember { mutableStateOf(false) }
        SettingsRow("Privacy policy", "No telemetry, no required account.", onClick = { uri.openUri(AppInfo.PRIVACY_URL) }) { Chevron() }
        SettingsRow("Licenses & attribution", null, onClick = { licenses = true }) { Chevron() }
        if (licenses) LicensesDialog(onDismiss = { licenses = false })
        SettingsRow("Source code", AppInfo.REPO_URL, onClick = { uri.openUri(AppInfo.REPO_URL) }) { Chevron() }
    }
}
