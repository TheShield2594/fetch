package com.fetch.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.accessibility.ScreenReader
import com.fetch.desktop.i18n.tr
import kotlinx.coroutines.delay

/**
 * A short note over the picture for what a key just did (#763): the volume, a seek, the speed,
 * a track. Keys show this instead of bringing back the whole control bar.
 */
@Stable
class PlayerToast {
    var text: String? by mutableStateOf(null)
        private set

    /** Bumped on each [show], so the same text shown twice stays up for its full time again. */
    var shownAt by mutableStateOf(0L)
        private set

    fun show(text: String) {
        this.text = text
        shownAt = System.nanoTime()
    }

    fun hide() {
        text = null
    }

    companion object {
        const val VISIBLE_MS = 1_200L
    }
}

/** [toast]'s note, at the top of the picture, fading after [PlayerToast.VISIBLE_MS]. */
@Composable
fun PlayerToastView(toast: PlayerToast, modifier: Modifier = Modifier) {
    LaunchedEffect(toast.shownAt) {
        if (toast.text == null) return@LaunchedEffect
        delay(PlayerToast.VISIBLE_MS)
        toast.hide()
    }
    // Said again when the same note is shown again.
    LaunchedEffect(toast.shownAt) { toast.text?.let(ScreenReader::announce) }
    // The last text stays while it fades out.
    var last by remember { mutableStateOf("") }
    toast.text?.let { last = it }
    AnimatedVisibility(toast.text != null, enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        Text(
            last,
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.72f))
                .padding(horizontal = 18.dp, vertical = 10.dp)
        )
    }
}

/** The `?` sheet (#763): every key the player answers to, from [PlayerKeys.Help]. A click anywhere closes it. */
@Composable
fun ShortcutHelpOverlay(onClose: () -> Unit) {
    PanelLayer(onDismiss = onClose, passKeys = true) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
                .clickAway(onClose),
            contentAlignment = Alignment.Center
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.widthIn(max = 620.dp).clip(RoundedCornerShape(16.dp)).background(FetchPalette.SurfaceRaised)
                    .verticalScroll(rememberScrollState()).padding(28.dp)
            ) {
                Text(tr("Keyboard shortcuts"), color = FetchPalette.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                PlayerKeys.Help.forEach { (keys, what) ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(keys, color = FetchPalette.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(180.dp))
                        Text(tr(what), color = FetchPalette.TextSecondary, fontSize = 15.sp)
                    }
                }
                Text(tr("Press ? or Esc to close."), color = FetchPalette.TextMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}
