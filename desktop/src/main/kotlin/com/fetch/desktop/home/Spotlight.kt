package com.fetch.desktop.home

import com.fetch.desktop.AppState
import com.fetch.desktop.ui.kidsHome
import com.fetch.tv.core.home.SpotlightRules
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import java.time.LocalDate

/**
 * Home's Spotlight, as on TV: a few titles from the first catalog rows (pinned ones first, hidden
 * ones never, as Home shows them), leading Home while Continue Watching is empty. None on a kids Home.
 */
fun AppState.spotlight(continueWatchingEmpty: Boolean): List<MetaPreview> {
    if (!continueWatchingEmpty || kidsHome) return emptyList()
    val pins = settings.layout.pinnedHomeRows
    val rows = homeRows.sortedBy { row -> pins.indexOf(row.ordered.tvKey).takeIf { it >= 0 } ?: Int.MAX_VALUE }
    return spotlightTitles(rows.map { it.items }, progress, LocalDate.now().toEpochDay())
}

/** [SpotlightRules] over the desktop's titles; watched movies and shows with no episode left are out. */
internal fun spotlightTitles(rows: List<List<MetaPreview>>, progress: ProgressFile, day: Long): List<MetaPreview> {
    val watched = progress.watched.toSet()
    val caughtUp = progress.caughtUp.mapTo(HashSet()) { it.contentId }
    return SpotlightRules.pick(
        rows.map { row ->
            row.map { item ->
                SpotlightRules.Candidate(
                    // By id alone: a Home row's cards are keyed by it, so it can't appear twice.
                    item, item.id, placeholder = false,
                    hasBackdrop = !item.background.isNullOrBlank() || !item.landscapePoster.isNullOrBlank(),
                    hasLogo = !item.logo.isNullOrBlank()
                )
            }
        },
        watched = { item ->
            // By either id, as the history may have come from a tracker under the IMDb one.
            val seen = if (item.type == ContentType.SERIES) caughtUp else watched
            item.id in seen || item.imdbId in seen
        },
        day = day
    )
}
