package com.fetch.tv.data.history

import com.fetch.tv.data.local.NextUpDismissal
import com.fetch.tv.data.local.NextUpDismissals
import com.fetch.tv.data.local.removedProgressDismissal
import kotlinx.datetime.LocalDate

/**
 * The Next Up dismissals a profile syncs, against a [ProgressFile]'s cards (the Apple TV's and the
 * desktop's). The file doesn't keep which episode a card came from, so its dismissals carry no
 * seed and one written on the Android TV is never undone here for a moved seed alone.
 */
object NextUpHiding {
    /** Whether [dismissals] hides [entry]: a Next Up only, never something part watched. */
    fun hides(dismissals: NextUpDismissals, entry: ProgressEntry, today: LocalDate): Boolean =
        entry.upNext && dismissals.hides(
            entry.contentId, seedSeason = null, seedEpisode = null, season = entry.season, episode = entry.episode,
            hasAired = WatchHistory.airDateOf(entry)?.let { it <= today }
        )

    /** What removing [entry]'s card dismisses; null for a movie. */
    fun dismissalOf(entry: ProgressEntry, today: LocalDate, now: Long): NextUpDismissal? {
        if (!entry.upNext) return removedProgressDismissal(entry.contentId, entry.contentType, entry.season, entry.episode, entry.name, now)
        return NextUpDismissal(
            contentId = entry.contentId, season = entry.season, episode = entry.episode,
            hadAired = !WatchHistory.isUpcoming(entry, today), dismissedAtMs = now, title = entry.name.takeIf { it.isNotBlank() }
        )
    }

    /**
     * Of the shows whose card was removed [here] (hidden in [file]), those to show again: their
     * dismissal is gone (restored or played on another device) or no longer holds.
     */
    fun returning(here: Set<String>, file: ProgressFile, dismissals: NextUpDismissals, today: LocalDate): Set<String> =
        here.filterTo(mutableSetOf()) { id ->
            val entry = file.entries.firstOrNull { it.contentId == id }
            if (entry != null && entry.upNext) !hides(dismissals, entry, today) else id.trim() !in dismissals.byContentId
        }
}
