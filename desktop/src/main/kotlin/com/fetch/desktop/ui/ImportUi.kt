package com.fetch.desktop.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fetch.desktop.AppState
import com.fetch.desktop.i18n.tr
import com.fetch.desktop.tracking.HistoryImportState
import com.fetch.desktop.tracking.ImportPlace
import com.fetch.desktop.tracking.ImportStatus
import com.fetch.desktop.tracking.StremioLink
import com.fetch.tv.core.tracking.StremioLinkException

/** Settings › Tracking › Import: where to copy watch history from, as on the TV apps. */
@Composable
fun ImportPage(state: AppState) {
    val import = state.historyImport
    val target = tr(import.target.inSentence)
    SubPageHeader(tr("Import"), onBack = state::back)
    Text(
        tr("Titles watched there are marked watched in %1\$s. Resume points are copied unless %1\$s has a newer one. Nothing is removed.", target),
        color = FetchPalette.TextSecondary
    )
    SettingsSection(tr("Import into %1\$s", target)) {
        import.sources.filter { it != ImportPlace.STREMIO }.forEach { place ->
            SettingsRow(place.label, onClick = { import.start(place) }) { ImportRowEnd(import, place) }
        }
        // Always offered: a Stremio account can be imported without connecting anything.
        SettingsRow("Stremio account", "Signs in with a code, reads your library once, then signs out.", onClick = { import.start(ImportPlace.STREMIO) }) {
            ImportRowEnd(import, ImportPlace.STREMIO)
        }
    }
    StremioDialogs(import)
    ImportOutcome(import)
}

@Composable
private fun ImportRowEnd(import: HistoryImportState, place: ImportPlace) {
    if (import.running?.source == place) {
        Text(tr("Importing…"), color = FetchPalette.TextSecondary)
        CircularProgressIndicator(Modifier.size(20.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
    } else if (import.running == null) {
        Chevron()
    }
}

@Composable
private fun StremioDialogs(import: HistoryImportState) {
    when (val link = import.stremioLink) {
        null -> Unit
        is StremioLink.Waiting -> link.code?.let { code ->
            DeviceCodeDialog(
                title = tr("Stremio account"),
                instructions = tr("Scan the code or open the link on your phone, sign in to Stremio and approve. Fetch reads your Stremio library once, then signs out."),
                code = code.code,
                waiting = tr("Waiting for you to approve…"),
                openUrl = code.link,
                onCancel = import::cancelStremio
            )
        }
        is StremioLink.Failed -> ImportDialog(
            title = tr("Stremio account"),
            text = when (link.reason) {
                StremioLinkException.Reason.NETWORK -> tr("Couldn’t reach Stremio. Check your connection and try again.")
                StremioLinkException.Reason.EXPIRED -> tr("The code wasn’t approved in time. Try again for a new one.")
            },
            onDismiss = import::cancelStremio,
            onRetry = { import.start(ImportPlace.STREMIO) }
        )
    }
}

@Composable
private fun ImportOutcome(import: HistoryImportState) {
    when (val status = import.status) {
        is ImportStatus.Done -> ImportDialog(tr("Import finished"), importSummary(status), import::acknowledge)
        is ImportStatus.Failed -> ImportDialog(
            tr("Import failed"),
            if (status.source == ImportPlace.STREMIO) tr("Fetch couldn’t read your Stremio library or write to %1\$s. Try again.", tr(status.target.inSentence))
            else tr("Fetch couldn’t read %1\$s or write to %2\$s. Check that both are connected and try again.", tr(status.source.inSentence), tr(status.target.inSentence)),
            import::acknowledge
        )
        else -> Unit
    }
}

@Composable
private fun ImportDialog(title: String, text: String, onDismiss: () -> Unit, onRetry: (() -> Unit)? = null) = AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = FetchPalette.SurfaceRaised,
    title = { Text(title, color = FetchPalette.TextPrimary) },
    text = { Text(text, color = FetchPalette.TextSecondary) },
    confirmButton = {
        if (onRetry != null) PrimaryButton("Try again", icon = null, onClick = onRetry)
        else PrimaryButton("OK", icon = null, onClick = onDismiss)
    },
    dismissButton = { if (onRetry != null) SecondaryButton("Cancel", onClick = onDismiss) }
)

/** The TV's summary lines: where from and into, then each count. */
internal fun importSummary(done: ImportStatus.Done): String = with(done.result) {
    val target = tr(done.target.inSentence)
    listOfNotNull(
        tr("From %1\$s into %2\$s", tr(done.source.inSentence), target),
        tr("Watched: %1\$d imported, %2\$d skipped", watchedImported, watchedSkipped),
        tr("Resume points: %1\$d imported, %2\$d skipped", progressImported, progressSkipped),
        if (failed > 0) tr("Not accepted by %1\$s: %2\$d", target, failed) else null,
        if (unreadable > 0) {
            tr("Episode history for %1\$d shows couldn’t be read: none of your sources had their episode list. Their last watched episode was still imported where Fetch could tell which it was.", unreadable)
        } else null,
        if (done.signOutUnconfirmed) tr("Stremio didn’t confirm the sign-out. The import still finished.") else null
    ).joinToString("\n")
}
