package com.fetch.desktop.ui

import androidx.compose.ui.input.key.key
import com.fetch.desktop.i18n.tr
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.fetch.desktop.AppState
import com.fetch.desktop.data.AmbientSettings
import com.fetch.tv.domain.model.AmbientFace

// Settings › Home: Appearance and Layout.

@Composable
internal fun AppearancePage(state: AppState) {
    // Themes (with Custom), contrast, AMOLED and font: ThemeSettingsUi.kt.
    ThemeSettingsContent(state)
    AmbientSettingsSection(state)
}

/** Ambient Mode, as the TV's settings: on, after how long, artwork or clock, and which catalogs. */
@Composable
private fun AmbientSettingsSection(state: AppState) {
    val a = state.settings.ambient
    val update: (AmbientSettings) -> Unit = { new -> state.updateSettings { it.copy(ambient = new) } }
    SettingsSection("Ambient Mode") {
        SettingsToggle("Ambient Mode", "Fill the window with backdrops after a while with no mouse or keyboard input. Never during playback.", a.enabled) {
            update(a.copy(enabled = it))
        }
        if (a.enabled) {
            SettingsStepper(
                "Start After",
                "How long to wait before Ambient Mode starts.",
                a.timeoutMinutes,
                listOf(1, 2, 5, 10, 15, 30).map { DropdownOption(it, if (it == 1) "1 minute" else tr("%1\$d minutes", it)) }
            ) { update(a.copy(timeoutMinutes = it)) }
            SettingsSegmented(
                "Show",
                "Artwork from your catalogs, or a clock with what to resume.",
                a.face,
                listOf(DropdownOption(AmbientFace.ARTWORK, "Artwork"), DropdownOption(AmbientFace.CLOCK, "Clock"))
            ) { update(a.copy(face = it)) }
            if (a.face == AmbientFace.ARTWORK) {
                SettingsRow("Catalogs", "Choose up to 3 Home rows to take artwork from. None: the first row.")
                ChipPicker(
                    options = state.rows.map { DropdownOption(it.key, "${it.catalog.name} · ${it.addon.displayName}") },
                    selected = a.catalogKeys,
                    onChange = { update(a.copy(catalogKeys = it.take(3))) },
                    ordered = true
                )
            }
        }
    }
}

@Composable
internal fun LayoutPage(state: AppState) {
    val s = state.settings
    PageHeader("Layout")
    SettingsSection("Home") {
        SettingsToggle("Show Catalog Type", "Add “- Movies” or “- Series” to row titles.", s.showCatalogType) { v ->
            state.updateSettings { it.copy(showCatalogType = v) }
        }
        SettingsToggle("Show Addon Name", "Name the addon beside each row title.", s.showAddonName) { v ->
            state.updateSettings { it.copy(showAddonName = v) }
        }
        SettingsToggle("Hide unreleased content", "Leave titles that aren't out yet off Home's rows.", s.hideUnreleased) { v ->
            state.updateSettings { it.copy(hideUnreleased = v) }
        }
    }
    // One section per subject (#894): Continue Watching, the hero, posters, trailers and the
    // detail page follow.
    LayoutExtrasSections(state)
    SettingsSection("Navigation") {
        SettingsSegmented(
            "Discover Location",
            "Where Discover lives.",
            s.discoverInSidebar,
            listOf(DropdownOption(false, "In Search"), DropdownOption(true, "Show in Side Panel"))
        ) { v -> state.updateSettings { it.copy(discoverInSidebar = v) } }
    }
}
