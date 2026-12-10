package com.fetch.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.AppState
import com.fetch.desktop.AvailableUpdate
import com.fetch.desktop.InstallStep
import com.fetch.desktop.UpdateChecker
import com.fetch.desktop.i18n.tr

// The update banner and Settings › About's Updates rows, in one place for both About pages.

/** Where a browser saves a download: XDG's download folder as `~/…`, else ~/Downloads. */
private val downloadFolder: String by lazy {
    val home = System.getProperty("user.home").orEmpty()
    val dirs = java.io.File(home, ".config/user-dirs.dirs")
    val xdg = runCatching { dirs.readLines() }.getOrDefault(emptyList())
        .firstOrNull { it.startsWith("XDG_DOWNLOAD_DIR=") }
        ?.substringAfter('=')?.trim('"')?.replace("\$HOME", "~")
    xdg?.takeIf { it.startsWith("~") || it.startsWith("/") } ?: "~/Downloads"
}

/** The command that installs [update] by hand, for the download path (the browser's folder). */
private fun manualCommand(update: AvailableUpdate): String? =
    UpdateChecker.manualInstallCommand(update, downloadFolder)

/**
 * Over the app, bottom right: a newer Fetch is out (install it, or how to), the one-click
 * install's progress, and once a newer Fetch is on disk, a restart.
 */
@Composable
fun UpdateBannerHost(state: AppState) {
    if (state.playerSession != null) return
    val updates = state.updates
    val installer = state.updateInstaller
    val update = updates.available
    val step = installer.step
    when {
        updates.installedVersion != null -> RestartCard(state, updates.installedVersion!!)
        update != null && (step != null || !updates.hidden) -> UpdateCard(state, update, step)
    }
}

@Composable
private fun BannerFrame(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.BottomEnd) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .widthIn(max = 440.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(FetchPalette.SurfaceRaised)
                .padding(20.dp)
        ) { content() }
    }
}

@Composable
private fun RestartCard(state: AppState, version: String) {
    BannerFrame {
        Text(tr("Fetch %1\$s is installed", version), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Text(tr("Restart Fetch to start using it."), color = FetchPalette.TextSecondary, fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton("Restart now", icon = null, onClick = {
                if (!state.updateInstaller.restart()) state.message = "Close Fetch and open it again to finish."
            })
            SecondaryButton("Later", onClick = { state.updates.markInstalled(null) })
        }
    }
}

@Composable
private fun UpdateCard(state: AppState, update: AvailableUpdate, step: InstallStep?) {
    val updates = state.updates
    val installer = state.updateInstaller
    var notesOpen by remember { mutableStateOf(false) }
    LaunchedEffect(update.version) { installer.prepare(update) }
    val oneClick = installer.installsInOneClick(update)
    BannerFrame {
        Text(tr("Fetch %1\$s is available", update.version), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        update.notes?.let { Text(it, color = FetchPalette.TextSecondary, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        when (step) {
            is InstallStep.Downloading, InstallStep.Verifying, InstallStep.Installing -> {
                InstallProgress(step)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (step is InstallStep.Downloading) SecondaryButton("Cancel", onClick = installer::cancel)
                }
            }
            is InstallStep.Failed -> {
                Text(tr(step.message), color = FetchPalette.TextSecondary, fontSize = 14.sp)
                step.command?.let { CommandBlock(state, it) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (oneClick) PrimaryButton("Try again", icon = null, onClick = { installer.clearFailure(); installer.install(update) })
                    SecondaryButton("Close", onClick = { installer.clearFailure(); updates.later() })
                }
            }
            null -> {
                if (!oneClick) ManualInstructions(state, update)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    when {
                        oneClick -> PrimaryButton("Install and restart", icon = null, onClick = { installer.install(update) })
                        update.repo == null -> PrimaryButton("Download", icon = null, onClick = {
                            state.openInBrowser(update.packageUrl ?: update.pageUrl)
                            updates.acknowledge()
                        })
                    }
                    SecondaryButton("What's new", onClick = { notesOpen = true })
                    SecondaryButton("Later", onClick = updates::later)
                }
                Text(
                    tr("Skip this version"),
                    color = FetchPalette.TextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = updates::skip).padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }
    }
    if (notesOpen) ReleaseNotesDialog(state, update, onDismiss = { notesOpen = false })
}

@Composable
private fun InstallProgress(step: InstallStep) {
    val label = when (step) {
        is InstallStep.Downloading -> step.fraction?.let { tr("Downloading… %1\$s%%", (it * 100).toInt().toString()) } ?: tr("Downloading…")
        InstallStep.Verifying -> tr("Checking the download…")
        else -> tr("Installing… (your system may ask for your password)")
    }
    Text(label, color = FetchPalette.TextSecondary, fontSize = 14.sp)
    val fraction = (step as? InstallStep.Downloading)?.fraction
    if (fraction != null) {
        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(), color = FetchPalette.Accent)
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = FetchPalette.Accent)
    }
}

/** How to install by hand: the repository's command, else the downloaded package's. */
@Composable
private fun ManualInstructions(state: AppState, update: AvailableUpdate) {
    val command = manualCommand(update)
    when {
        command != null && update.repo != null -> Text(tr("Install it from a terminal:"), color = FetchPalette.TextSecondary, fontSize = 14.sp)
        command != null -> Text(tr("Download it, then install it from a terminal:"), color = FetchPalette.TextSecondary, fontSize = 14.sp)
        update.kind == ".tar.gz" -> Text(
            tr("Download it, unpack it over this copy of Fetch and open fetch/bin/fetch."),
            color = FetchPalette.TextSecondary,
            fontSize = 14.sp
        )
    }
    command?.let { CommandBlock(state, it) }
}

/** A terminal command, selectable, with a button that copies it. */
@Composable
private fun CommandBlock(state: AppState, command: String) {
    val clipboard = LocalClipboardManager.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SelectionContainer(Modifier.weight(1f)) {
            Text(
                command,
                color = Color.White,
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(FetchPalette.Surface).padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }
        SecondaryButton("Copy", onClick = {
            clipboard.setText(AnnotatedString(command))
            state.message = "Copied. Run it in a terminal; Fetch offers a restart once it's done."
            state.updates.acknowledge()
        })
    }
}

/** The release's notes, as plain text (Markdown's marks dropped), with a link to the release. */
@Composable
fun ReleaseNotesDialog(state: AppState, update: AvailableUpdate, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FetchPalette.SurfaceRaised,
        title = { Text(tr("What's new in Fetch %1\$s", update.version), color = Color.White) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                SelectionContainer {
                    Text(
                        releaseNotesText(update.releaseNotes) ?: tr("This release has no notes."),
                        color = FetchPalette.TextSecondary,
                        fontSize = 14.sp
                    )
                }
            }
        },
        confirmButton = { PrimaryButton("Close", icon = null, onClick = onDismiss) },
        dismissButton = { SecondaryButton("Open on GitHub", onClick = { state.openInBrowser(update.pageUrl) }) }
    )
}

/** Release notes' Markdown as readable plain text: headings, emphasis and links unmarked, bullets as •. */
fun releaseNotesText(markdown: String?): String? {
    if (markdown.isNullOrBlank()) return null
    return markdown.lines().joinToString("\n") { raw ->
        var line = raw.trimEnd()
        line = line.replace(Regex("^\\s{0,3}#{1,6}\\s+"), "")
        line = line.replace(Regex("^(\\s*)[-*+]\\s+"), "$1• ")
        line = line.replace(Regex("!?\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        line = line.replace(Regex("\\*\\*(.+?)\\*\\*|__(.+?)__")) { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        line = line.replace(Regex("`([^`]*)`"), "$1")
        line = line.replace(Regex("<!--.*?-->"), "")
        line
    }.replace(Regex("\n{3,}"), "\n\n").trim()
}

/** Settings › About's Updates rows, for the full and the Essential page. [beta] shows its toggle. */
@Composable
fun UpdateSettingsRows(state: AppState, beta: Boolean) {
    val s = state.settings
    val updates = state.updates
    val installer = state.updateInstaller
    var notesFor by remember { mutableStateOf<AvailableUpdate?>(null) }
    SettingsToggle(
        "Check for updates",
        "Look for a newer Fetch on GitHub at start-up and every few hours.",
        s.checkForUpdates
    ) { v -> state.updateSettings { it.copy(checkForUpdates = v) } }
    if (beta) SettingsToggle("Include beta releases", null, s.betaUpdates) { v -> state.updateSettings { it.copy(betaUpdates = v) } }
    SettingsRow(
        if (updates.checking) "Checking…" else "Check now",
        updates.status,
        onClick = { updates.unhide(); updates.check(beta = s.betaUpdates) }
    ) { Chevron() }
    updates.installedVersion?.let { version ->
        SettingsRow(tr("Restart to finish installing Fetch %1\$s", version), null, onClick = {
            if (!installer.restart()) state.message = "Close Fetch and open it again to finish."
        }) { Chevron() }
        return
    }
    val update = updates.available ?: return
    LaunchedEffect(update.version) { installer.prepare(update) }
    val clipboard = LocalClipboardManager.current
    val step = installer.step
    when {
        installer.busy -> SettingsRow(tr("Installing Fetch %1\$s…", update.version), tr("See the banner for its progress."))
        installer.installsInOneClick(update) -> SettingsRow(
            tr("Install Fetch %1\$s", update.version),
            (step as? InstallStep.Failed)?.message ?: tr("Downloads, checks and installs it, then offers a restart."),
            onClick = { installer.clearFailure(); updates.unhide(); installer.install(update) },
            descriptionIsError = step is InstallStep.Failed
        ) { Chevron() }
        update.repo != null -> SettingsRow(tr("Install Fetch %1\$s", update.version), tr("%1\$s (click to copy)", update.repo.upgradeCommand), onClick = {
            clipboard.setText(AnnotatedString(update.repo.upgradeCommand))
            updates.acknowledge()
            state.message = "Copied. Run it in a terminal; Fetch offers a restart once it's done."
        }) { Chevron() }
        else -> {
            SettingsRow(tr("Download Fetch %1\$s", update.version), update.packageUrl ?: update.pageUrl, onClick = {
                state.openInBrowser(update.packageUrl ?: update.pageUrl)
                updates.acknowledge()
            }) { Chevron() }
            manualCommand(update)?.let { command ->
                SettingsRow(tr("Then install it"), tr("%1\$s (click to copy)", command), onClick = {
                    clipboard.setText(AnnotatedString(command))
                    state.message = "Copied. Run it in a terminal; Fetch offers a restart once it's done."
                }) { Chevron() }
            }
        }
    }
    SettingsRow(tr("What's new in Fetch %1\$s", update.version), update.notes, onClick = { notesFor = update }) { Chevron() }
    notesFor?.let { ReleaseNotesDialog(state, it, onDismiss = { notesFor = null }) }
}
