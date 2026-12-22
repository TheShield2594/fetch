package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fetch.desktop.AppState
import com.fetch.desktop.i18n.tr

/**
 * [content] behind the main profile's PIN on a limited profile, as on TV: a child could otherwise
 * change addons, sign out or lift their own settings. It locks again when the screen closes.
 */
@Composable
fun ParentGate(state: AppState, content: @Composable () -> Unit) {
    if (!state.settingsGuarded) return content()
    val slot = state.profile.id
    var unlocked by remember(slot) { mutableStateOf(state.parentGate.isUnlocked(slot)) }
    if (unlocked) {
        DisposableEffect(slot) {
            state.parentGate.openScreen(GATE_SETTINGS)
            onDispose { state.parentGate.closeScreen(GATE_SETTINGS) }
        }
        return content()
    }
    val main = state.profiles.primary
    val heading = tr("Enter %1\$s’s PIN to continue.", main.name)
    fun ask() = PinStep.Unlock(main, heading, null) {
        state.parentGate.markUnlocked(slot)
        unlocked = true
    }
    var step by remember(slot) { mutableStateOf<PinStep?>(ask()) }
    Column(
        Modifier.fillMaxSize().padding(PageGutter),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(tr("Settings are locked on this profile"), color = FetchPalette.TextSecondary)
        PrimaryButton("Enter PIN", icon = null, onClick = { step = ask() })
    }
    step?.let { current -> PinFlow(state.profiles, current, onStep = { step = it }) }
}

private const val GATE_SETTINGS = "settings"
