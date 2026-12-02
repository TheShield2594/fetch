@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.BuildConfig
import com.fetch.tv.R
import com.fetch.tv.core.player.LastPlaybackDiagnostics
import com.fetch.tv.core.qr.QrCodeGenerator
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.updater.UpdateViewModel

/**
 * Advanced › Diagnostics › "Copy diagnostics to your phone" (#902). The phone hub has no way to
 * send text to the phone (its pages only send to the TV), so the report is shown as a QR code of
 * plain text: the phone's camera reads it and offers to copy it, ready to paste into a report.
 */
@Composable
internal fun DiagnosticsToPhoneDialog(
    diagnostics: LastPlaybackDiagnostics,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val updateViewModel: UpdateViewModel = hiltViewModel(context as ComponentActivity)
    val updateChannel = updateViewModel.uiState.collectAsStateWithLifecycle().value.updateChannel.storedValue
    val report = remember(diagnostics, updateChannel) { diagnosticsReport(diagnostics, updateChannel) }
    val code = remember(report) { runCatching { QrCodeGenerator.generate(report, 640, margin = 1) }.getOrNull() }
    FetchDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.advanced_diagnostics_to_phone),
        subtitle = stringResource(R.string.first_run_phone_step_scan),
        scrollable = true
    ) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(modifier = Modifier.size(FetchTheme.sizes.settings.qrDense)) {
                code?.let { bitmap ->
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.advanced_diagnostics_to_phone),
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
        // The same text, to read or photograph when no phone is at hand.
        Text(
            text = report,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = FetchTheme.colors.TextSecondary
        )
        SettingsDialogActionRow {
            SettingsDialogActionButton(text = stringResource(R.string.action_close), onClick = onDismiss, primary = true)
        }
    }
}

/**
 * The report a problem needs: the build, the device and how the last playback went. Left in
 * English as a log is, and without the stream's address or headers, which can carry keys.
 */
internal fun diagnosticsReport(
    diagnostics: LastPlaybackDiagnostics,
    updateChannel: String,
    versionName: String = BuildConfig.VERSION_NAME,
    versionCode: Int = BuildConfig.VERSION_CODE,
    device: String = deviceName(),
    androidRelease: String = Build.VERSION.RELEASE.orEmpty(),
    sdk: Int = Build.VERSION.SDK_INT
): String = buildString {
    appendLine("Fetch $versionName ($versionCode, $updateChannel)")
    appendLine("$device, Android $androidRelease (API $sdk)")
    if (diagnostics.timestampMs <= 0L) {
        append("Last playback: none")
        return@buildString
    }
    appendLine("Last playback: ${diagnostics.result}")
    listOfNotNull(diagnostics.videoResolution, diagnostics.videoCodec, diagnostics.videoHdrType)
        .takeIf { it.isNotEmpty() }
        ?.let { appendLine("Video: ${it.joinToString(" ")}") }
    if (diagnostics.firstFrameMs >= 0) appendLine("First frame: ${diagnostics.firstFrameMs} ms")
    appendLine("Rebuffers: ${diagnostics.rebufferCount} (${diagnostics.rebufferTotalMs} ms)")
    appendLine(
        "Display: DV ${diagnostics.displayDv.yesNo()}, HDR10 ${diagnostics.displayHdr10.yesNo()}, " +
            "HDR10+ ${diagnostics.displayHdr10Plus.yesNo()}"
    )
    if (diagnostics.dv7ModeRequested.isNotEmpty()) {
        appendLine(
            "DV: ${diagnostics.dvSourceProfile ?: "-"}, ${diagnostics.dv7ModeRequested} → " +
                "${diagnostics.dv7ModeEffective}${diagnostics.dv7AutoDecision?.let { " ($it)" }.orEmpty()}"
        )
    }
    append(
        "Buffer engine ${diagnostics.bufferEngineEnabled.yesNo()}, parallel network " +
            "${diagnostics.parallelNetworkEnabled.yesNo()}, VOD cache ${diagnostics.vodCacheState.ifEmpty { "-" }}"
    )
}

private fun Boolean.yesNo(): String = if (this) "yes" else "no"
