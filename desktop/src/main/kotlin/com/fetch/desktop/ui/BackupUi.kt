package com.fetch.desktop.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.fetch.desktop.AppState
import com.fetch.desktop.data.PrivateFiles
import com.fetch.desktop.data.RestoreReport
import com.fetch.desktop.i18n.tr
import com.fetch.tv.data.backup.TvBackupFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.time.LocalDate

/** Settings › Profiles › Backup, on the main profile: every profile to a file and back, as the TV's phone page does. */
@Composable
internal fun BackupSection(state: AppState) {
    val scope = rememberCoroutineScope()
    val confirm = rememberConfirm()
    var addons by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // Under the section: it stays, can be long and can name profiles to see to.
    var result by remember { mutableStateOf<String?>(null) }

    fun run(work: suspend () -> String) {
        busy = true
        scope.launch {
            result = try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message?.let { tr(it) } ?: tr("Couldn’t restore the backup.")
            } finally {
                busy = false
            }
        }
    }

    SettingsSection("Backup") {
        SettingsToggle(
            "Include each profile’s addons",
            "A configured addon’s link can hold your debrid or other account key, so keep a backup with addons somewhere private.",
            addons
        ) { addons = it }
        SettingsRow(
            "Save a backup",
            "Every profile’s name and avatar, settings, library, watch history and parental limits, in a file this app or a Fetch TV can restore. Sign-ins, API keys and PINs aren’t in it."
        ) {
            SecondaryButton("Save", enabled = !busy, onClick = {
                chooseFile(tr("Save a backup"), FileDialog.SAVE, "fetch-backup-${LocalDate.now()}.json")?.let { file ->
                    run {
                        val (text, leftOut) = state.exportBackup(addons)
                        withContext(Dispatchers.IO) { PrivateFiles.writeText(file, text) }
                        if (leftOut.isEmpty()) tr("Saved to %1\$s.", file.path)
                        else tr("Saved to %1\$s. Left out because they have a PIN and the main profile has none: %2\$s.", file.path, leftOut.joinToString(", "))
                    }
                }
            })
        }
        SettingsRow(
            "Restore a backup",
            "The main profile restores into this one, and the others into the profile of the same name. Their settings are replaced; their library and history are added to what’s here."
        ) {
            SecondaryButton(if (busy) "Working…" else "Restore", enabled = !busy, onClick = {
                chooseFile(tr("Restore a backup"), FileDialog.LOAD, null)?.let { file ->
                    confirm.ask(
                        tr("Restore %1\$s?", file.name),
                        tr("The settings of the profiles in it are replaced by the backup’s, and their addons when it has them."),
                        "Restore"
                    ) {
                        run {
                            if (file.length() > MAX_BACKUP_BYTES) throw IllegalArgumentException(TvBackupFormat.NOT_A_BACKUP)
                            restoreMessage(state.restoreBackup(withContext(Dispatchers.IO) { file.readText() }))
                        }
                    }
                }
            })
        }
    }
    result?.let { Text(it, color = FetchPalette.TextSecondary) }
}

private const val MAX_BACKUP_BYTES = 64L * 1024 * 1024

/** The desktop's own file window; null when it was closed without a choice. */
private fun chooseFile(title: String, mode: Int, name: String?): File? {
    val dialog = FileDialog(null as Frame?, title, mode)
    dialog.file = name
    dialog.isVisible = true
    val chosen = dialog.file ?: return null
    return File(dialog.directory, chosen)
}

/** What a restore did, in the TV's words. */
internal fun restoreMessage(report: RestoreReport): String = buildList {
    if (report.restored.isNotEmpty()) add(tr("Restored %1\$s.", report.restored.joinToString(", ")))
    if (report.added.isNotEmpty()) add(tr("Added %1\$s.", report.added.joinToString(", ")))
    if (report.settingsNotSaved.isNotEmpty()) {
        add(tr("The settings of %1\$s couldn’t be saved to your Fetch website. Restore again once it can be reached.", report.settingsNotSaved.joinToString(", ")))
    }
    if (report.skipped.isNotEmpty()) {
        add(tr("Left out %1\$s: the profile of that name here has a PIN, or there was no room for another profile.", report.skipped.joinToString(", ")))
    }
    if (report.needPin.isNotEmpty()) {
        add(tr("%1\$s had a PIN where the backup came from. PINs aren’t in a backup, so set one again here.", report.needPin.joinToString(", ")))
    }
    if (report.unreadable > 0) add(tr("Profiles in the backup that couldn’t be read: %1\$d.", report.unreadable))
}.joinToString(" ").ifBlank { tr("Couldn’t restore the backup.") }
