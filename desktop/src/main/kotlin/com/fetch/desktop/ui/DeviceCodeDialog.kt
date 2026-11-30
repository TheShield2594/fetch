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

/**
 * Settings' one device-code sign-in dialog (#904): Trakt and Simkl, MDBList, Plex and YouTube
 * each show a code to enter on a website and wait for it. [title], [instructions] and [waiting]
 * are already translated; the Open button opens [openUrl] and is labelled with [openLabel], or
 * with the URL's host when that is null.
 */
@Composable
fun DeviceCodeDialog(
    title: String,
    instructions: String,
    code: String,
    waiting: String,
    openUrl: String,
    onCancel: () -> Unit,
    openLabel: String? = null
) {
    val uri = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = FetchPalette.SurfaceRaised,
        title = { Text(title, color = FetchPalette.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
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
        },
        confirmButton = {
            PrimaryButton(openLabel ?: tr("Open %1\$s", displayHost(openUrl)), icon = null, onClick = { uri.openUri(openUrl) })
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
