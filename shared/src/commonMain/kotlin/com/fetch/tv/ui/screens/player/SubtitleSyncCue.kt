package com.fetch.tv.ui.screens.player

/** One line of a subtitle file: when it shows and what it says. */
data class SubtitleSyncCue(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val text: String
)
