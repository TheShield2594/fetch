package com.fetch.desktop.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fetch.desktop.AppState
import com.fetch.desktop.i18n.tr
import com.fetch.desktop.typeLabel

/** Layout › Hidden titles, as the TV's: "Hide watched titles", and the "Not interested" ones to bring back. */
@Composable
fun HiddenTitlesSection(state: AppState) {
    var open by remember { mutableStateOf(false) }
    val hidden = state.titleVisibility.state
    SettingsSection("Hidden titles") {
        SettingsToggle(
            "Hide watched titles",
            "Leave watched movies and finished shows out of Home rows and See all. Continue Watching, your library and your lists still show them",
            hidden.hideWatched
        ) { state.setHideWatched(it) }
        SettingsRow("Not interested", "Titles you hid from Home rows, See all, Search and More like this") {
            if (hidden.titles.isEmpty()) Text(tr("None"), color = FetchPalette.TextMuted)
            else SecondaryButton(tr("Show %1\$d", hidden.titles.size), onClick = { open = true })
        }
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            containerColor = FetchPalette.SurfaceRaised,
            title = { Text(tr("Not interested"), color = FetchPalette.TextPrimary) },
            text = {
                if (hidden.titles.isEmpty()) Text(tr("Nothing hidden"), color = FetchPalette.TextSecondary)
                else LazyColumn(Modifier.widthIn(min = 420.dp).heightIn(max = 480.dp)) {
                    items(hidden.titles, key = { "${it.type}|${it.ids.first()}" }) { title ->
                        SettingsRow(title.name, typeLabel(title.type)) {
                            SecondaryButton("Restore", onClick = { state.restoreTitle(title) })
                        }
                    }
                }
            },
            confirmButton = { PrimaryButton("Done", icon = null, onClick = { open = false }) }
        )
    }
}

/** "Hidden from Up Next": shows removed from Continue Watching, on any of the profile's devices. */
@Composable
fun HiddenNextUpRow(state: AppState) {
    var open by remember { mutableStateOf(false) }
    val shows = state.nextUpDismissals.all
    SettingsRow(
        "Hidden from Up Next",
        "Shows you removed from Continue Watching. Ones removed from this version on come back on their own when you watch more or a new episode airs; ones removed before need Restore."
    ) {
        if (shows.isEmpty()) Text(tr("None"), color = FetchPalette.TextMuted)
        else SecondaryButton(tr("Show %1\$d", shows.size), onClick = { open = true })
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            containerColor = FetchPalette.SurfaceRaised,
            title = { Text(tr("Hidden from Up Next"), color = FetchPalette.TextPrimary) },
            text = {
                if (shows.isEmpty()) Text(tr("No shows are hidden from Up Next."), color = FetchPalette.TextSecondary)
                else LazyColumn(Modifier.widthIn(min = 420.dp).heightIn(max = 480.dp)) {
                    items(shows, key = { it.contentId }) { show ->
                        val name = show.title ?: state.progress.entries.firstOrNull { it.contentId == show.contentId }?.name ?: show.contentId
                        SettingsRow(name) { SecondaryButton("Restore", onClick = { state.restoreNextUp(show.contentId) }) }
                    }
                }
            },
            confirmButton = { PrimaryButton("Done", icon = null, onClick = { open = false }) }
        )
    }
}
