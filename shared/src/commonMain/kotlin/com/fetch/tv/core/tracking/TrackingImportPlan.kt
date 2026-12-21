package com.fetch.tv.core.tracking

import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.domain.model.WatchedItem

/**
 * One-off import of watch state from another connected source into the source of truth.
 *
 * The watch progress source picked in Settings is the only thing Continue Watching, watched
 * marks and resume points are read from; nothing merges sources at read time. To bring history
 * kept elsewhere along, the user imports it once: every title the other source has watched is
 * marked watched in the source of truth (marks are only ever added), and every resume point is
 * copied unless the source of truth already has something at least as recent for that title.
 */
data class TrackingImportSnapshot(
    val watched: List<WatchedItem> = emptyList(),
    val inProgress: List<WatchProgress> = emptyList(),
    /** Series whose watched episodes the source holds but couldn't be read out. */
    val unreadable: Int = 0
)

/** What an import copies, and how many it leaves (moved from the Android TV's TrackingImport.kt for the Apple TV). */
data class TrackingImportPlan(
    val watched: List<WatchedItem>,
    val watchedSkipped: Int,
    val progress: List<WatchProgress>,
    val progressSkipped: Int
)

/** Decides what to copy. Pure, so the timestamp rules are testable without a provider. */
fun planTrackingImport(
    source: TrackingImportSnapshot,
    target: TrackingImportSnapshot
): TrackingImportPlan {
    val targetWatched = TrackingImportIndex(target.watched) { WatchKey(it.contentId, it.season, it.episode) }
    val targetProgress = TrackingImportIndex(target.inProgress) { WatchKey(it.contentId, it.season, it.episode) }
    val sourceWatched = TrackingImportIndex(source.watched) { WatchKey(it.contentId, it.season, it.episode) }

    var watchedSkipped = 0
    val watched = mutableListOf<WatchedItem>()
    latestBy(source.watched, { WatchKey(it.contentId, it.season, it.episode) }, WatchedItem::watchedAt)
        .forEach { item ->
            val key = WatchKey(item.contentId, item.season, item.episode)
            if (item.isWholeSeriesMark() || ServerItemRef.isServerId(item.contentId) ||
                targetWatched.find(key).isNotEmpty()
            ) {
                watchedSkipped++
            } else {
                watched += item
            }
        }

    var progressSkipped = 0
    val progress = mutableListOf<WatchProgress>()
    latestBy(
        source.inProgress.filter { it.isInProgress() },
        { WatchKey(it.contentId, it.season, it.episode) },
        WatchProgress::lastWatched
    ).forEach { item ->
        val key = WatchKey(item.contentId, item.season, item.episode)
        val finishedInSource = sourceWatched.find(key).any { mark ->
            mark.watchedAt > 0L && mark.watchedAt >= item.lastWatched
        }
        val targetHasNewer = targetProgress.find(key).any { existing ->
            !isStrictlyNewer(item.lastWatched, existing.lastWatched)
        } || targetWatched.find(key).any { mark ->
            !isStrictlyNewer(item.lastWatched, mark.watchedAt)
        }
        if (finishedInSource || targetHasNewer || ServerItemRef.isServerId(item.contentId) ||
            (item.season == null) != (item.episode == null)
        ) {
            progressSkipped++
        } else {
            progress += item
        }
    }
    return TrackingImportPlan(watched, watchedSkipped, progress, progressSkipped)
}

/**
 * Whether [candidate] may replace [existing]. An unknown time (0) on either side never wins, so
 * data in the source of truth whose age can't be told is left alone.
 */
private fun isStrictlyNewer(candidate: Long, existing: Long): Boolean =
    candidate > 0L && existing > 0L && candidate > existing

private fun WatchedItem.isWholeSeriesMark(): Boolean =
    episode == null && !contentType.trim().lowercase().let { it == "movie" || it == "film" }

private fun <T> latestBy(items: List<T>, key: (T) -> WatchKey, time: (T) -> Long): List<T> {
    val index = TrackingImportIndex(emptyList(), key)
    val kept = mutableListOf<T>()
    items.sortedByDescending(time).forEach { item ->
        if (index.find(key(item)).isEmpty()) {
            index.add(item)
            kept += item
        }
    }
    return kept
}

private data class WatchKey(val contentId: String, val season: Int?, val episode: Int?)

/**
 * Looks titles up by any id they share: one source may know a show as `tt123` and another as
 * `tmdb:456` plus `imdb:tt123`, so each entry is indexed under every id its content id carries.
 */
private class TrackingImportIndex<T>(items: List<T>, private val key: (T) -> WatchKey) {
    private val byAlias = mutableMapOf<Triple<String, Int?, Int?>, MutableList<T>>()

    init {
        items.forEach(::add)
    }

    fun add(item: T) {
        val key = key(item)
        aliases(key.contentId).forEach { alias ->
            byAlias.getOrPut(Triple(alias, key.season, key.episode), ::mutableListOf) += item
        }
    }

    fun find(key: WatchKey): List<T> = aliases(key.contentId)
        .flatMap { alias -> byAlias[Triple(alias, key.season, key.episode)].orEmpty() }
        .distinct()
}

fun trackingImportAliases(contentId: String): Set<String> = aliases(contentId)

private fun aliases(contentId: String): Set<String> {
    val trimmed = contentId.trim()
    if (trimmed.isEmpty()) return emptySet()
    val ids = parseTrackingExternalIds(trimmed)
    return buildSet {
        add(trimmed.lowercase())
        ids.imdb?.takeIf(String::isNotBlank)?.let { add("imdb:${it.lowercase()}") }
        ids.tmdb?.let { add("tmdb:$it") }
        ids.tvdb?.takeIf(String::isNotBlank)?.let { add("tvdb:${it.lowercase()}") }
        ids.trakt?.let { add("trakt:$it") }
        ids.simkl?.let { add("simkl:$it") }
        ids.mal?.let { add("mal:$it") }
        ids.anidb?.let { add("anidb:$it") }
        ids.anilist?.let { add("anilist:$it") }
        ids.kitsu?.let { add("kitsu:$it") }
        ids.mdblist?.takeIf(String::isNotBlank)?.let { add("mdblist:${it.lowercase()}") }
    }
}
