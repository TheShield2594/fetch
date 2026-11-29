package com.fetch.tv.ui.screens.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.core.net.toUri
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.qr.QrCodeGenerator
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.theme.FetchTheme

/**
 * Opens a web link from Settings without assuming the TV has a browser (#879).
 *
 * Many Android TV and Google TV devices have none, so `startActivity(ACTION_VIEW)` there throws
 * [ActivityNotFoundException] from a click handler and closes the app. Instead the link is shown
 * as a code to scan on a phone; "Open in browser" is offered only when something can open it.
 *
 * Usage: `val openLink = rememberSettingsLinkOpener()` then `openLink(title, url)`.
 */
@Composable
internal fun rememberSettingsLinkOpener(): (title: String, url: String) -> Unit {
    var link by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
    link?.let { (title, url) ->
        SettingsLinkDialog(title = title, url = url, onDismiss = { link = null })
    }
    return remember { { title: String, url: String -> link = title to url } }
}

@Composable
internal fun SettingsLinkDialog(title: String, url: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val code = remember(url) { runCatching { QrCodeGenerator.generate(url, 320) }.getOrNull() }
    val canOpen = remember(url) { canOpenUrl(context, url) }
    var openFailed by rememberSaveable(url) { mutableStateOf(false) }

    FetchDialog(
        onDismiss = onDismiss,
        title = title,
        subtitle = stringResource(R.string.settings_link_scan_sub)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
        ) {
            // The code carries its own light quiet zone.
            Box(modifier = Modifier.size(FetchTheme.sizes.settings.qrStandalone)) {
                code?.let { bitmap ->
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = title,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            Text(
                text = url.removePrefix("https://"),
                style = MaterialTheme.typography.labelSmall,
                color = FetchTheme.colors.TextTertiary,
                textAlign = TextAlign.Center
            )
            if (openFailed) {
                Text(
                    text = stringResource(R.string.error_open_browser_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = FetchTheme.colors.Error,
                    textAlign = TextAlign.Center
                )
            }
        }
        SettingsDialogActionRow {
            if (canOpen) {
                SettingsDialogActionButton(
                    text = stringResource(R.string.settings_link_open_in_browser),
                    onClick = {
                        if (openUrlSafely(context, url)) onDismiss() else openFailed = true
                    }
                )
            }
            SettingsDialogActionButton(
                text = stringResource(R.string.action_close),
                onClick = onDismiss,
                primary = true
            )
        }
    }
}

private fun viewIntent(url: String): Intent =
    Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)

/** Whether any activity can open [url]. Needs the `https` VIEW `<queries>` entry on Android 11+. */
internal fun canOpenUrl(context: Context, url: String): Boolean = runCatching {
    context.packageManager.queryIntentActivities(viewIntent(url), PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()
}.getOrDefault(false)

/** Starts a viewer for [url]; false instead of a crash when nothing can open it. */
internal fun openUrlSafely(context: Context, url: String): Boolean = try {
    context.startActivity(viewIntent(url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
