package com.fetch.desktop.ui

import androidx.compose.foundation.background
import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.AppState
import com.fetch.desktop.parental.PinGate
import com.fetch.desktop.website.FetchWebsiteState
import com.fetch.desktop.website.WebsitePairing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A code in large monospaced letters on a tinted panel, as the TV shows pairing and sync codes. */
@Composable
private fun BigCode(code: String) {
    Text(
        code,
        color = FetchPalette.Accent,
        fontSize = 30.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        letterSpacing = 4.sp,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(FetchPalette.Accent.copy(alpha = 0.12f)).padding(horizontal = 22.dp, vertical = 12.dp)
    )
}

/**
 * Settings › Account › Fetch website, as on TV: pair this computer with a Fetch website by a
 * code (and a QR code of the website's confirm page) confirmed there; then lists made on the
 * website can be collection sources. Disconnecting keeps everything here as it is.
 */
@Composable
fun FetchWebsiteSection(state: AppState, firstFocus: androidx.compose.ui.focus.FocusRequester? = null) {
    val website = FetchWebsiteState.shared
    LaunchedEffect(Unit) { website.checkSession() }
    val session = website.session
    SettingsSection("Fetch website") {
        if (session != null) {
            // Who, when it last synced, Sync now and Disconnect, as every account (#900).
            ConnectedAccountRow(
                "Fetch website",
                who = session.deviceName + " · " + session.serverUrl,
                lastSyncedAt = state.accountSyncedAt,
                syncing = state.accountSyncing,
                syncError = state.accountSyncError,
                onSyncNow = state::syncAccount,
                onDisconnect = {
                    website.cancelPairing()
                    website.signOut()
                },
                detail = "Profiles, addons, settings, Home rows and Home folders sync with the website, as on TV. " +
                    "Lists made on the website can be added to folder rows (Home › Home folders › Website list)."
            )
            return@SettingsSection
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(20.dp)) {
            if (website.file.signedOutByWebsite && session == null) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        tr("This computer was disconnected from the Fetch website. Pair it again to show its lists here."),
                        color = FetchPalette.Error,
                        modifier = Modifier.weight(1f)
                    )
                    SecondaryButton("Dismiss", onClick = website::dismissSignedOutNotice)
                }
            }
            // Typing the address was chosen over a code from the pairing hub. Kept with the address
            // on the sign-in itself, so leaving the page mid-entry loses neither.
            var manual by website::manualEntry
            // Paired: the website's profiles, addons and settings come down now.
            val onPaired = { java.awt.EventQueue.invokeLater(state::syncAccount) }
            // Nothing is asked of the hub or a website until a button here is pressed, and a
            // code still waiting to be confirmed stops being polled once the page is left.
            DisposableEffect(Unit) { onDispose { website.leavePairingPage() } }
            when (val pairing = website.pairing) {
                WebsitePairing.EnterAddress, is WebsitePairing.Failed -> {
                    if (!manual && pairing !is WebsitePairing.Failed) {
                        Text(
                            tr("Get a code to confirm on your Fetch website, with no address to type. The code comes from watchfetch.tv, which is only contacted when you ask for one."),
                            color = FetchPalette.TextSecondary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PrimaryButton(
                                "Pair with a Fetch website",
                                icon = null,
                                onClick = { website.startHubPairing(onPaired) },
                                modifier = if (firstFocus != null) {
                                    Modifier.focusRequester(firstFocus)
                                } else {
                                    Modifier
                                }
                            )
                            if (firstFocus != null) LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
                            SecondaryButton("Enter the address instead", onClick = { manual = true })
                        }
                        return@Column
                    }
                    var address by website::typedAddress
                    if (pairing is WebsitePairing.Failed && pairing.hubUnavailable) {
                        Text(tr("Couldn’t reach watchfetch.tv to get a code. Enter your Fetch website’s address instead."), color = FetchPalette.TextSecondary)
                    }
                    Text(
                        tr("Enter the address you open your Fetch website at, such as fetch.example.com or 192.168.1.25:7002."),
                        color = FetchPalette.TextSecondary
                    )
                    val continuePairing = {
                        if (address.isNotBlank()) {
                            manual = true
                            website.startPairing(address, onPaired = onPaired)
                        }
                    }
                    InputField(address, { address = it }, "fetch.example.com", Modifier.width(SettingsFieldWidth.Wide), name = tr("Website address"), onEnter = continuePairing)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrimaryButton("Continue", icon = null, enabled = address.isNotBlank(), onClick = continuePairing)
                        SecondaryButton("Use a code instead", onClick = {
                            manual = false
                            website.startHubPairing(onPaired)
                        })
                    }
                    if (pairing is WebsitePairing.Failed && !pairing.hubUnavailable) {
                        Text(tr("Couldn’t reach the website: %1\$s", pairing.message ?: tr("check the address")), color = FetchPalette.Error)
                    }
                }
                WebsitePairing.Starting -> Waiting(tr(if (manual) "Finding your Fetch website…" else "Getting a code…"))
                is WebsitePairing.ConfirmAddress -> {
                    Text(tr("Your code was confirmed. Sign in to this address?"), color = FetchPalette.TextPrimary)
                    Text(pairing.serverUrl, color = FetchPalette.Accent, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(
                        tr("Only sign in if this is your Fetch website. If you don’t recognize the address, choose Cancel."),
                        color = FetchPalette.TextSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrimaryButton("Sign in", icon = null, onClick = { website.acceptWebsite(pairing.serverUrl) })
                        SecondaryButton("Cancel", onClick = website::cancelPairing)
                    }
                }
                is WebsitePairing.Connecting -> Waiting(tr("Code confirmed. Signing in to %1\$s…", pairing.serverUrl))
                is WebsitePairing.ShowingCode -> PairingCode(
                    pairing,
                    onOpen = state::openInBrowser,
                    onCancel = website::cancelPairing,
                    onTypeAddress = {
                        manual = true
                        website.cancelPairing()
                    }
                )
                WebsitePairing.Expired -> {
                    Text(tr("The code expired before it was confirmed."), color = FetchPalette.TextSecondary)
                    SecondaryButton("Get a new code", onClick = {
                        if (manual) website.startPairing(website.typedAddress, onPaired = onPaired) else website.startHubPairing(onPaired)
                    })
                }
                is WebsitePairing.Paired -> Text(tr("Connected as %1\$s", pairing.deviceName), color = FetchPalette.TextPrimary)
            }
        }
    }
}

@Composable
private fun Waiting(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
        Text(text, color = FetchPalette.TextSecondary)
    }
}

@Composable
private fun PairingCode(
    pairing: WebsitePairing.ShowingCode,
    onOpen: (String) -> Unit,
    onCancel: () -> Unit,
    onTypeAddress: () -> Unit
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(pairing) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val left = ((pairing.expiresAtMs - now) / 1000).coerceAtLeast(0)
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
        pairing.confirmUrl?.let { url -> QrImage(url, 150.dp, description = tr("QR code that opens the Fetch website to confirm this computer")) }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                tr(
                    when {
                        pairing.viaHub -> "Open your Fetch website and enter this code under Settings → TVs & Devices, or scan the QR code with your phone. No address needed."
                        pairing.confirmUrl != null -> "Scan the code with your phone, or open the website and enter the code under Settings → TVs & Devices."
                        else -> "Open the website and enter this code under Settings → TVs & Devices."
                    }
                ),
                color = FetchPalette.TextSecondary
            )
            BigCode(pairing.code)
            if (pairing.viaHub) {
                Text(tr("The QR code fills in the first eight characters. Type the last four yourself."), color = FetchPalette.TextSecondary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
                Text(tr("Waiting for the code to be confirmed… Expires in %1\$s", "%d:%02d".format(left / 60, left % 60)), color = FetchPalette.TextMuted)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // On a computer the website is one click away, usually already signed in. For a
                // hub code the link opens watchfetch.tv, which goes on to the website.
                pairing.confirmUrl?.let { url ->
                    PrimaryButton("Confirm in your browser", icon = null, onClick = { onOpen(url) })
                }
                // A hub code has nothing to cancel back to: stopping it is choosing the address.
                if (pairing.viaHub) SecondaryButton("Enter the address instead", onClick = onTypeAddress)
                else SecondaryButton("Cancel", onClick = onCancel)
            }
        }
    }
}

/**
 * The PIN of a website profile that is locked there, asked where one of its lists couldn't load.
 * The website checks it and hands back a profile token, kept for a few hours as on TV; then
 * [onUnlocked] loads the list again.
 */
@Composable
fun WebsiteProfileUnlock(slot: Int, onUnlocked: () -> Unit) {
    val website = FetchWebsiteState.shared
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun unlock() {
        busy = true
        error = null
        scope.launch {
            try {
                val result = website.verifyPin(slot, pin)
                error = when (result) {
                    PinGate.Result.Ok -> null
                    is PinGate.Result.Wrong -> result.message
                    is PinGate.Result.Locked -> tr("That’s a few too many tries. Take a break and try again in %1\$s.", com.fetch.tv.core.profile.PinWait.inWords(result.seconds))
                    null -> tr("Couldn't reach the Fetch website.")
                }
                if (result == PinGate.Result.Ok) onUnlocked()
            } finally {
                busy = false
                pin = ""
            }
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 16.dp)) {
        InputField(pin, { pin = it.take(8) }, tr("PIN"), Modifier.width(220.dp), secret = true, onEnter = { if (pin.length >= 4 && !busy) unlock() })
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton("Unlock", icon = null, enabled = pin.length >= 4 && !busy, onClick = { unlock() })
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
        }
        error?.let { Text(it, color = FetchPalette.Error) }
    }
}
