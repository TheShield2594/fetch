package com.fetch.tv.core.tracking

/** One page's pick from [selectNewestHistoryRowPerShow]. */
data class HistoryRowSelection<T>(
    /** At most one row per show: its newest, in page order. */
    val rows: List<T>,
    /** The page reached the cutoff or the show cap: later pages hold nothing more to take. */
    val reachedEnd: Boolean
)

/**
 * Picks the rows of one newest-first history page that become next-up seeds: the first
 * (newest) row of each show not in [alreadySelected], stopping at rows older than
 * [cutoffEpochMs] (null: no cutoff) and once [alreadySelected] plus the picked rows reach
 * [maxShows] shows.
 *
 * The cap counts shows, not rows, so binging one show doesn't use up the budget. Rows
 * [isUsable] rejects (e.g. missing an episode number) are skipped without taking the show's
 * place, so an older usable row of that show can still be picked.
 */
fun <T> selectNewestHistoryRowPerShow(
    page: List<T>,
    alreadySelected: Set<String>,
    cutoffEpochMs: Long?,
    maxShows: Int,
    contentIdOf: (T) -> String,
    watchedAtEpochMsOf: (T) -> Long,
    isUsable: (T) -> Boolean = { true }
): HistoryRowSelection<T> {
    val picked = mutableListOf<T>()
    val pickedIds = HashSet<String>()
    var reachedEnd = false
    for (row in page) {
        val contentId = contentIdOf(row)
        if (contentId.isBlank()) continue
        if (contentId in alreadySelected || contentId in pickedIds) continue
        if (cutoffEpochMs != null && watchedAtEpochMsOf(row) < cutoffEpochMs) {
            reachedEnd = true
            continue
        }
        if (!isUsable(row)) continue
        picked += row
        pickedIds += contentId
        if (alreadySelected.size + picked.size >= maxShows) {
            reachedEnd = true
            break
        }
    }
    return HistoryRowSelection(picked, reachedEnd)
}
