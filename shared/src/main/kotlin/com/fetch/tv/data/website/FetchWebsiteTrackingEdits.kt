package com.fetch.tv.data.website

import com.fetch.tv.domain.model.LibraryEntryInput
import com.fetch.tv.domain.model.WatchProgress
import java.time.Instant
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// What the TV and desktop apps send the website, and the edits they make to the snapshot they
// hold straight after a write, which the next read confirms.

/** The website's longest position; a duration past it isn't sent. */
private const val MAX_PLAYBACK_SECONDS = 12L * 60 * 60

/**
 * A resume point to `PUT /playback`, in whole seconds when the player knows them. A title without
 * an IMDb id goes under its prefixed id ([fetchWebsiteContentId]), with its name and poster for
 * the website to show, since it may have no other way to find them.
 */
fun fetchWebsitePlaybackBody(progress: WatchProgress): JsonObject? {
    val contentId = fetchWebsiteContentId(progress.contentId) ?: return null
    val isEpisode = progress.season != null && progress.episode != null
    if (!isEpisode && !progress.contentType.equals("movie", ignoreCase = true)) return null
    val durationSeconds = progress.duration / 1000L
    val positionSeconds = progress.position / 1000L
    return buildJsonObject {
        put("type", if (isEpisode) "episode" else "movie")
        put("imdbId", contentId)
        if (isEpisode) {
            put("seriesImdbId", contentId)
            put("season", progress.season)
            put("episode", progress.episode)
        }
        putFetchWebsiteTitle(progress.name.takeIf { it != progress.contentId }, progress.poster)
        if (durationSeconds in 1..MAX_PLAYBACK_SECONDS && positionSeconds in 0..durationSeconds) {
            put("positionSeconds", positionSeconds)
            put("durationSeconds", durationSeconds)
        } else {
            put("progress", (progress.progressPercentage * 100f * 10f).roundToInt() / 10.0)
        }
    }
}

/** The title's name and poster, as the website keeps them for one it can't look up itself. */
fun JsonObjectBuilder.putFetchWebsiteTitle(name: String?, poster: String?) {
    name?.trim()?.takeIf(String::isNotEmpty)?.let { put("name", it.take(MAX_TITLE_LENGTH)) }
    poster?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        ?.takeIf { it.length <= MAX_POSTER_URL_LENGTH }
        ?.let { put("poster", it) }
}

private const val MAX_TITLE_LENGTH = 300
private const val MAX_POSTER_URL_LENGTH = 2_048

/** A resume point held here before the website has given it an id; never sent back to it. */
const val LOCAL_PLAYBACK_ID_PREFIX = "local:"

fun isLocalPlaybackId(id: String): Boolean = id.startsWith(LOCAL_PLAYBACK_ID_PREFIX)

fun FetchWebsiteTrackingSnapshot.withPlayback(entry: WebsitePlayback): FetchWebsiteTrackingSnapshot {
    val others = playback.filterNot { it.imdbId == entry.imdbId && it.season == entry.season && it.episode == entry.episode }
    val previous = playback.firstOrNull { it.imdbId == entry.imdbId && it.season == entry.season && it.episode == entry.episode }
    val merged = previous?.let { entry.copy(id = it.id, name = entry.name ?: it.name, poster = entry.poster ?: it.poster) } ?: entry
    return copy(playback = listOf(merged) + others)
}

fun FetchWebsiteTrackingSnapshot.withListMembership(
    addTo: Collection<String>,
    removeFrom: Collection<String>,
    type: String,
    imdbId: String,
    input: LibraryEntryInput
): FetchWebsiteTrackingSnapshot {
    val added = WebsiteListItem(
        type = type,
        imdbId = imdbId,
        addedAt = Instant.now().toString(),
        title = input.title,
        metadata = WebsiteListItemMetadata(name = input.title, poster = input.poster, year = input.year)
    )
    val updated = listItems.toMutableMap()
    addTo.forEach { listId ->
        val items = updated[listId].orEmpty()
        if (items.none { it.type == type && it.imdbId == imdbId }) updated[listId] = listOf(added) + items
    }
    removeFrom.forEach { listId ->
        updated[listId] = updated[listId].orEmpty().filterNot { it.type == type && it.imdbId == imdbId }
    }
    return copy(listItems = updated)
}

/** A title as the website keys it: [contentId] is the film's id, or for an episode its series' id. */
data class FetchWebsiteTarget(val contentId: String, val season: Int?, val episode: Int?)

/** What the website calls this title once watched; null for one it can't key, or an episode without numbers. */
fun WatchProgress.websiteWatchedTarget(): FetchWebsiteTarget? {
    val websiteId = fetchWebsiteContentId(contentId) ?: return null
    val season = season
    val episode = episode
    if (season != null && episode != null) return FetchWebsiteTarget(websiteId, season, episode)
    if (!contentType.equals("movie", ignoreCase = true)) return null
    return FetchWebsiteTarget(websiteId, null, null)
}

/** One title to show as watched at [watchedAt] (ISO-8601), with the name and poster to show it under. */
data class WatchedTargetEdit(
    val target: FetchWebsiteTarget,
    val watchedAt: String,
    val name: String?,
    val poster: String?
)

fun FetchWebsiteTrackingSnapshot.withWatchedTargets(edits: Collection<WatchedTargetEdit>): FetchWebsiteTrackingSnapshot {
    if (edits.isEmpty()) return this
    var state = watchState
    var resume = playback
    edits.forEach { edit ->
        val target = edit.target
        state = if (target.season == null || target.episode == null) {
            val previous = state.movies.firstOrNull { it.imdbId == target.contentId }
            state.copy(movies = state.movies.filterNot { it.imdbId == target.contentId } +
                WebsiteWatchedMovie(target.contentId, edit.watchedAt, edit.name ?: previous?.name, edit.poster ?: previous?.poster))
        } else {
            val previous = state.episodes.firstOrNull { it.imdbId == target.contentId }
            state.copy(episodes = state.episodes.filterNot {
                it.imdbId == target.contentId && it.season == target.season && it.episode == target.episode
            } + WebsiteWatchedEpisode(
                target.contentId,
                target.season,
                target.episode,
                edit.watchedAt,
                previous?.name ?: edit.name,
                previous?.poster ?: edit.poster
            ))
        }
        // Watching a title clears its resume point, as on the website.
        resume = resume.filterNot { it.imdbId == target.contentId && it.season == target.season && it.episode == target.episode }
    }
    return copy(watchState = state, playback = resume)
}
