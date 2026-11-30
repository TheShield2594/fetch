package com.fetch.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * A bar pinned to the bottom of the Settings page (#956), so an editor's Save and Cancel stay in
 * reach however far down its form is scrolled. A page fills it with [PinnedActions]; Settings
 * draws it below the scrolling page.
 */
@Stable
internal class SettingsPinnedBar {
    var content: (@Composable RowScope.() -> Unit)? by mutableStateOf(null)
        internal set
}

/** The bar of the Settings page being shown; null outside Settings. */
internal val LocalSettingsPinnedBar = staticCompositionLocalOf<SettingsPinnedBar?> { null }

/**
 * Puts [content] (Cancel, Save…) in the pinned bar while this is in the composition. Outside
 * Settings, where there is no bar, the buttons are drawn here instead, in a row.
 */
@Composable
internal fun PinnedActions(content: @Composable RowScope.() -> Unit) {
    val bar = LocalSettingsPinnedBar.current
    if (bar == null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content)
        return
    }
    val latest by rememberUpdatedState(content)
    DisposableEffect(bar) {
        val slot: @Composable RowScope.() -> Unit = { latest(this) }
        bar.content = slot
        // Only its own: the next level's actions may already be in.
        onDispose { if (bar.content === slot) bar.content = null }
    }
}

/** Draws [bar]'s actions at the end of a full-width strip, lined up with the page's column. */
@Composable
internal fun PinnedBar(bar: SettingsPinnedBar, modifier: Modifier = Modifier) {
    val content = bar.content ?: return
    Column(modifier.fillMaxWidth().background(FetchPalette.Background)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(FetchPalette.Outline))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = PageGutter, vertical = 14.dp).widthIn(max = 880.dp).fillMaxWidth(),
            content = content
        )
    }
}

/**
 * A page's one Add button when there's more than one kind to add (#895): the primary button,
 * opening a menu of the kinds. [options] are labels (translated here) and what each does.
 */
@Composable
internal fun AddMenuButton(label: String, options: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        PrimaryButton(label, icon = FetchIcons.Add, onClick = { open = true })
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = FetchPalette.SurfaceRaised) {
            options.forEach { (text, action) ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { androidx.compose.material3.Text(com.fetch.desktop.i18n.tr(text), color = FetchPalette.TextPrimary) },
                    onClick = {
                        open = false
                        action()
                    }
                )
            }
        }
    }
}
