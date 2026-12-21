package com.fetch.tv.kit

import com.fetch.tv.data.history.ProgressFile

/**
 * A list on the Library screen: one of the profile's lists on the Fetch website, Trakt, Simkl or
 * MDBList, or its watch history on this Apple TV. [source] is one of [LibrarySources]; [id] is
 * the list's id there ("watchlist" for a service's watchlist, the status for Simkl's lists).
 */
class LibraryListSummary(
    val source: String,
    val id: String,
    val name: String,
    /**
     * A watchlist (the website's, Trakt's or MDBList's, or Simkl's Plan to watch): on the
     * Library's Watchlist tab, as the Android TV's; every other list is on its Lists tab.
     */
    val watchlist: Boolean = false
)

/**
 * A title in a Library list. [year] is 0 when unknown; [addedAt] is when it was added (or, in
 * the history, last watched), in ms since 1970, 0 when unknown. [watched]: a movie watched to the
 * end, or a show caught up with, on this profile.
 */
class LibraryItemSummary(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val year: Int,
    val addedAt: Long,
    val watched: Boolean,
    /** In progress: how far in, 0 to 1; 0 elsewhere. */
    val progress: Double = 0.0,
    /** In progress and History: the episode, for a show (0 when not one). */
    val season: Int = 0,
    val episode: Int = 0
)

object LibrarySources {
    const val FETCH = "fetch"
    const val TRAKT = "trakt"
    const val SIMKL = "simkl"
    const val MDBLIST = "mdblist"
    const val HISTORY = "history"

    /** The profile's own lists kept on this Apple TV, for a profile without the Fetch website. */
    const val LOCAL = "local"

    /** What this profile has started and not finished, as the Android TV's In progress tab. */
    const val IN_PROGRESS = "in_progress"

    /** A service's watchlist's [LibraryListSummary.id]. */
    const val WATCHLIST = "watchlist"
}

/** The Library's sorts, as the Android TV names them (`LibrarySortOption`). */
object LibrarySorts {
    const val DEFAULT = "default"
    const val ADDED_DESC = "added_desc"
    const val ADDED_ASC = "added_asc"
    const val RELEASED_DESC = "released_desc"
    const val RELEASED_ASC = "released_asc"
    const val TITLE_ASC = "title_asc"
    const val TITLE_DESC = "title_desc"
}

/**
 * [items] of [type] ("all", "movie" or "series"), [watched] ("all", "watched" or "unwatched"),
 * in the order [sort] names ([LibrarySorts]; the list's own order for [LibrarySorts.DEFAULT]).
 * A title with no year or date goes last, whichever way round.
 */
internal fun arrangeLibrary(items: List<LibraryItemSummary>, type: String, sort: String, watched: String): List<LibraryItemSummary> {
    val kept = items.filter { item ->
        val typeOk = when (type) {
            "movie" -> item.type == "movie"
            "series" -> item.type != "movie"
            else -> true
        }
        val watchedOk = when (watched) {
            "watched" -> item.watched
            "unwatched" -> !item.watched
            else -> true
        }
        typeOk && watchedOk
    }
    val byTitle = compareBy<LibraryItemSummary, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
    return when (sort) {
        LibrarySorts.ADDED_DESC -> kept.sortedWith(compareBy<LibraryItemSummary> { it.addedAt == 0L }.thenByDescending { it.addedAt })
        LibrarySorts.ADDED_ASC -> kept.sortedWith(compareBy<LibraryItemSummary> { it.addedAt == 0L }.thenBy { it.addedAt })
        LibrarySorts.RELEASED_DESC -> kept.sortedWith(compareBy<LibraryItemSummary> { it.year == 0 }.thenByDescending { it.year }.then(byTitle))
        LibrarySorts.RELEASED_ASC -> kept.sortedWith(compareBy<LibraryItemSummary> { it.year == 0 }.thenBy { it.year }.then(byTitle))
        LibrarySorts.TITLE_ASC -> kept.sortedWith(byTitle)
        LibrarySorts.TITLE_DESC -> kept.sortedWith(byTitle.reversed())
        else -> kept
    }
}

/**
 * The titles watched on this profile, newest first, once each: what is in progress or Next Up,
 * then what was finished. Hidden ones stay out, as in Continue Watching.
 */
internal fun watchHistory(progress: ProgressFile, poster: (String) -> String?): List<LibraryItemSummary> {
    val seen = HashSet<String>()
    val inProgress = progress.entries.filter { !it.hidden }.map {
        LibraryItemSummary(it.contentId, it.contentType, it.name, it.poster ?: poster(it.contentId), 0, it.lastWatched, isWatched(progress, it.contentId, it.contentType))
    }
    val finished = progress.finished.map {
        LibraryItemSummary(it.contentId, it.contentType, it.name, poster(it.contentId), 0, it.at, isWatched(progress, it.contentId, it.contentType))
    }
    return (inProgress + finished).sortedByDescending { it.addedAt }.filter { seen.add(it.id) }
}

/** A movie watched to the end, or a show watched up to its last episode, on this profile. */
internal fun isWatched(progress: ProgressFile, id: String, type: String): Boolean =
    if (type == "movie") id in progress.watched || progress.finished.any { it.contentId == id }
    else progress.caughtUp.any { it.contentId == id }

/**
 * What the profile has started and not finished on this Apple TV, newest first, once per title
 * at its latest play, as the Android TV's In progress tab (`libraryInProgressItems`): not what
 * was taken off Continue Watching, nor a Next Up episode not started yet.
 */
internal fun inProgressItems(progress: ProgressFile, poster: (String) -> String?): List<LibraryItemSummary> =
    progress.entries
        .filter { !it.hidden && !it.upNext && it.contentId.isNotBlank() }
        .groupBy { it.contentId }
        .values
        .map { entries ->
            val latest = entries.maxBy { it.lastWatched }
            val fraction = when {
                latest.durationMs > 0 -> latest.positionMs.toDouble() / latest.durationMs
                latest.remotePercent != null -> latest.remotePercent!!.toDouble() / 100
                else -> 0.0
            }.coerceIn(0.0, 1.0)
            LibraryItemSummary(
                id = latest.contentId,
                type = latest.contentType,
                name = latest.name.ifBlank { latest.contentId },
                poster = latest.poster ?: poster(latest.contentId),
                year = 0,
                addedAt = latest.lastWatched,
                watched = isWatched(progress, latest.contentId, latest.contentType),
                progress = fraction,
                season = latest.season ?: 0,
                episode = latest.episode ?: 0
            )
        }
        .sortedByDescending { it.addedAt }
