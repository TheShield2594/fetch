package com.fetch.desktop.ui

import com.fetch.desktop.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/** Where a device-code dialog's QR leads (pure, for tests). */
internal object DeviceCodeQr {
    /** Whether [qrUrl] already holds [code], so scanning it needs no typing. */
    fun carriesCode(qrUrl: String, code: String): Boolean = code.isNotBlank() && qrUrl.contains(code, ignoreCase = true)

    /** Trakt's activation page takes the code in its path (`trakt.tv/activate/CODE`), as the TV's QR does. */
    fun trakt(verificationUrl: String, code: String): String = verificationUrl.trimEnd('/') + "/" + code
}

/**
 * Settings' one device-code sign-in dialog (#900, #904): Trakt and Simkl, MDBList, Plex and
 * YouTube each show a QR, the code beside it and what to do, and wait. [qrUrl] is the provider's
 * page with the code in it where its address can carry one (Trakt, MDBList), else the page
 * itself, and the line under the QR says which. [title], [instructions] and [waiting] are
 * already translated; Open opens [openUrl] (labelled [openLabel], or with its host), Copy code
 * and Cancel are the same everywhere, and Esc cancels.
 */
@Composable
fun DeviceCodeDialog(
    title: String,
    instructions: String,
    code: String,
    waiting: String,
    openUrl: String,
    onCancel: () -> Unit,
    openLabel: String? = null,
    qrUrl: String = openUrl
) {
    val uri = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    val open = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { open.requestFocus() }
    }
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = FetchPalette.SurfaceRaised,
        modifier = Modifier.onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                onCancel()
                true
            } else false
        },
        title = { Text(title, color = FetchPalette.TextPrimary) },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    QrImage(qrUrl, 160.dp, description = tr("QR code for %1\$s", displayHost(qrUrl)))
                    Text(
                        if (DeviceCodeQr.carriesCode(qrUrl, code)) tr("Scan to open it with the code filled in.")
                        else tr("Scan to open it, then enter the code."),
                        color = FetchPalette.TextMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.widthIn(max = 160.dp)
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.widthIn(max = 360.dp)) {
                    Text(instructions, color = FetchPalette.TextSecondary)
                    Text(
                        code,
                        color = FetchPalette.TextPrimary,
                        fontSize = 40.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 6.sp,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(FetchPalette.Background).padding(horizontal = 20.dp, vertical = 10.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
                        Text(waiting, color = FetchPalette.TextMuted)
                    }
                }
            }
        },
        confirmButton = {
            PrimaryButton(
                openLabel ?: tr("Open %1\$s", displayHost(openUrl)),
                icon = null,
                onClick = { uri.openUri(openUrl) },
                modifier = Modifier.focusRequester(open)
            )
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Copy code", onClick = { clipboard.setText(AnnotatedString(code)) })
                SecondaryButton("Cancel", onClick = onCancel)
            }
        }
    )
}

/** A sign-in URL as the dialog shows it: without its scheme or a trailing slash. */
internal fun displayHost(url: String): String = url.removePrefix("https://").removePrefix("http://").trimEnd('/')
