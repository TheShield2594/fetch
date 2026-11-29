package com.fetch.tv.ui.screens.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.screens.phone.PhoneHubViewModel
import com.fetch.tv.ui.theme.FetchTheme

/**
 * "Or type it on your phone" beside a text field (#901): a code for the phone hub, so a key,
 * address or password needn't be typed letter by letter with the remote. The hub runs while
 * this is shown, and the code opens the phone's keyboard, which types into whichever field is
 * selected on the TV, so the text appears in the field as it is typed.
 */
@Composable
internal fun PhoneTypingHint(
    modifier: Modifier = Modifier,
    viewModel: PhoneHubViewModel = hiltViewModel()
) {
    DisposableEffect(viewModel) {
        viewModel.onScreenOpened()
        onDispose { viewModel.onScreenClosed() }
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val qr by viewModel.remoteQrCode.collectAsStateWithLifecycle()
    // No network or no free port: the field still works, so the hint just stays away.
    if (state.error != null) return

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
    ) {
        // The code carries its own light quiet zone, so it scans on a dark dialog as it is.
        Box(modifier = Modifier.size(FetchTheme.sizes.settings.qrInline), contentAlignment = Alignment.Center) {
            qr?.let { bitmap ->
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.settings_phone_typing_title),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xxs)
        ) {
            Text(
                text = stringResource(R.string.settings_phone_typing_title),
                style = MaterialTheme.typography.bodyMedium,
                color = FetchTheme.colors.TextPrimary
            )
            Text(
                text = stringResource(R.string.settings_phone_typing_keyboard),
                style = MaterialTheme.typography.bodySmall,
                color = FetchTheme.colors.TextSecondary
            )
        }
    }
}

