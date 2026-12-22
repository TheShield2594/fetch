package com.fetch.desktop.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fetch.desktop.AppState
import com.fetch.desktop.Screen
import com.fetch.desktop.SettingsPage
import com.fetch.desktop.checks.CheckKind
import com.fetch.desktop.checks.CheckResult
import com.fetch.desktop.checks.CheckTone
import com.fetch.desktop.checks.SpeedResult
import com.fetch.desktop.checks.StreamSpeedState
import com.fetch.desktop.i18n.tr
import java.util.Locale

/**
 * Settings › Check everything: one row per thing that can quietly stop Fetch working. Everything
 * is checked when the page opens; an amber row opens the page that fixes it, or tries again.
 */
@Composable
fun CheckEverythingPage(state: AppState) {
    val checks = state.checks
    val updates = state.updates
    val checkUpdates = { updates.check(beta = state.settings.betaUpdates) }
    val checkAll = {
        checks.checkAll()
        checkUpdates()
    }
    LaunchedEffect(Unit) { checkAll() }
    PageHeader("Check everything", subtitle = "Green means it’s fine. Amber means it needs you: select the row to fix it.")
    SettingsSection(null) {
        val open: (CheckKind, CheckResult) -> Unit = { kind, result ->
            val fix = result.fix
            if (result.tone == CheckTone.ATTENTION && fix != null) state.navigate(Screen.Settings(fix)) else checks.check(kind)
        }
        checks[CheckKind.SOURCES]?.let { r -> SettingsRow("Sources", r.detail, onClick = { open(CheckKind.SOURCES, r) }) { CheckToneLabel(r.tone) } }
        checks[CheckKind.SYNC]?.let { r -> SettingsRow("Website sync", r.detail, onClick = { open(CheckKind.SYNC, r) }) { CheckToneLabel(r.tone) } }
        checks[CheckKind.SERVERS]?.let { r -> SettingsRow("Media servers", r.detail, onClick = { open(CheckKind.SERVERS, r) }) { CheckToneLabel(r.tone) } }
        checks[CheckKind.TRACKERS]?.let { r -> SettingsRow("Trackers", r.detail, onClick = { open(CheckKind.TRACKERS, r) }) { CheckToneLabel(r.tone) } }
        checks[CheckKind.STORAGE]?.let { r -> SettingsRow("Storage", r.detail, onClick = { open(CheckKind.STORAGE, r) }) { CheckToneLabel(r.tone) } }
        val update = updates.available
        SettingsRow(
            "Updates",
            when {
                updates.checking -> tr("Checking…")
                updates.failed -> tr("Fetch couldn’t check for updates.")
                update != null -> tr("%1\$s is ready to install.", update.version)
                else -> tr("Fetch is up to date.")
            },
            onClick = { if (update != null && !updates.failed) state.navigate(Screen.Settings(SettingsPage.ABOUT)) else checkUpdates() }
        ) {
            CheckToneLabel(
                when {
                    updates.checking -> CheckTone.CHECKING
                    updates.failed || update != null -> CheckTone.ATTENTION
                    else -> CheckTone.GOOD
                }
            )
        }
        checks[CheckKind.CLOCK]?.let { r -> SettingsRow("Computer clock", r.detail, onClick = { open(CheckKind.CLOCK, r) }) { CheckToneLabel(r.tone) } }
    }
    SecondaryButton("Check again", enabled = !checks.checking && !updates.checking, onClick = checkAll)
}

@Composable
private fun CheckToneLabel(tone: CheckTone) = when (tone) {
    CheckTone.CHECKING -> CircularProgressIndicator(Modifier.size(20.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
    CheckTone.GOOD -> Text(tr("Fine"), color = FetchPalette.Success, fontWeight = FontWeight.SemiBold)
    CheckTone.ATTENTION -> Text(tr("Needs you"), color = FetchPalette.Warning, fontWeight = FontWeight.SemiBold)
}

/** Settings › Advanced › Network tests: how fast the last played stream's server sends it here. */
@Composable
internal fun StreamSpeedSection(speed: StreamSpeedState) = SettingsSection("Network tests") {
    val stream = speed.last
    val result = speed.result
    val lines = if (stream == null) {
        listOf(tr("No playback recorded. Play a video to run diagnostic tests on its host."))
    } else listOfNotNull(
        stream.host?.let { tr("Server: %1\$s", it) },
        speed.bitrate?.let { tr("Average Video Bitrate: %1\$s", mbpsLabel(it / 1_000_000.0)) },
        when (result) {
            SpeedResult.Failed -> tr("Connection failed. The last played stream link may have expired or is unreachable. Please play the video again and retry.")
            SpeedResult.TooShort -> tr("This stream is sent in small pieces, so its speed can’t be measured.")
            else -> null
        }
    )
    SettingsRow(
        "Run Last Played Stream Speed Test",
        lines.joinToString("\n").ifBlank { null },
        onClick = if (stream != null) speed::run else null,
        descriptionIsError = result == SpeedResult.Failed
    ) {
        if (speed.running) CircularProgressIndicator(Modifier.size(20.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
        else if (result is SpeedResult.Measured) Text(mbpsLabel(result.mbps), color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold)
        else if (stream != null) Chevron()
    }
}

internal fun mbpsLabel(mbps: Double): String = String.format(Locale.getDefault(), "%.1f Mbps", mbps)
