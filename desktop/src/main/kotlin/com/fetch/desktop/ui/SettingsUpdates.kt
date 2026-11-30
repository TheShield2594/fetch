package com.fetch.desktop.ui

import com.fetch.desktop.AppState
import com.fetch.desktop.data.PlayerExtras
import com.fetch.desktop.data.PlayerSettings
import com.fetch.desktop.player.MpvArgs

// What Settings pages and the player's panels share (#904), rather than a private copy each.

/** Changes the player settings and saves them. */
internal fun AppState.updatePlayerSettings(change: (PlayerSettings) -> PlayerSettings) =
    updateSettings { it.copy(player = change(it.player)) }

/** Changes the player's extras (skip, subtitles, audio, trailers) and saves them. */
internal fun AppState.updateExtras(change: (PlayerExtras) -> PlayerExtras) =
    updateSettings { it.copy(player = it.player.copy(extras = change(it.player.extras))) }

/** The subtitle and audio language choices, from mpv's language list. */
internal val LanguageOptions: List<DropdownOption<String?>> =
    MpvArgs.languages.map { DropdownOption<String?>(it.code, it.label) }
