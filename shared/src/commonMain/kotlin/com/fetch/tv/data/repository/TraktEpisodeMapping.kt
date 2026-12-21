package com.fetch.tv.data.repository

import com.fetch.tv.core.util.SyncLock
import com.fetch.tv.domain.model.Video

// Trakt numbers some shows' episodes differently from the addon a title plays from (anime
// above all: one long Trakt season, or seasons split another way). These rules turn one
// numbering into the other, by a unique episode title, else by position in the season, else by
// position in the whole show. Shared by the Android TV (TraktEpisodeMappingService) and the
// Apple TV (its Trakt scrobbles, marks and reads).

/** One episode in a numbering: the addon's ([videoId] set) or Trakt's. */
data class EpisodeMappingEntry(
    val season: Int,
    val episode: Int,
    val title: String? = null,
    val videoId: String? = null
)

fun remapEpisodeByTitleOrIndex(
    requestedSeason: Int,
    requestedEpisode: Int,
    requestedVideoId: String?,
    requestedTitle: String? = null,
    addonEpisodes: List<EpisodeMappingEntry>,
    traktEpisodes: List<EpisodeMappingEntry>
): EpisodeMappingEntry? {
    return remapEpisodeBetweenLists(
        requestedSeason = requestedSeason,
        requestedEpisode = requestedEpisode,
        requestedVideoId = requestedVideoId,
        requestedTitle = requestedTitle,
        sourceEpisodes = addonEpisodes,
        targetEpisodes = traktEpisodes
    )
}

fun reverseRemapEpisodeByTitleOrIndex(
    requestedSeason: Int,
    requestedEpisode: Int,
    requestedVideoId: String? = null,
    requestedTitle: String? = null,
    addonEpisodes: List<EpisodeMappingEntry>,
    traktEpisodes: List<EpisodeMappingEntry>
): EpisodeMappingEntry? {
    return remapEpisodeBetweenLists(
        requestedSeason = requestedSeason,
        requestedEpisode = requestedEpisode,
        requestedVideoId = requestedVideoId,
        requestedTitle = requestedTitle,
        sourceEpisodes = traktEpisodes,
        targetEpisodes = addonEpisodes
    )
}

/**
 * Whether both numberings have the same seasons with the same number of episodes in each, so
 * an episode's numbers mean the same on both. Per-season counts, not just the season numbers:
 * anime often uses the same season numbers on both sides with different episodes in each.
 */
fun hasSameSeasonStructure(
    addonEpisodes: List<EpisodeMappingEntry>,
    traktEpisodes: List<EpisodeMappingEntry>
): Boolean {
    val addonPerSeason = addonEpisodes.groupBy { it.season }.mapValues { it.value.size }
    val traktPerSeason = traktEpisodes.groupBy { it.season }.mapValues { it.value.size }
    return addonPerSeason == traktPerSeason
}

/**
 * The episode Trakt knows the addon's [season]x[episode] (or [videoId]) as, for a scrobble or a
 * mark; null when the numbers are the same on both sides (send them as they are) or no match is
 * sure. The Android TV's `resolveEpisodeMapping`.
 */
fun traktEpisodeFor(
    season: Int,
    episode: Int,
    videoId: String?,
    title: String?,
    addonEpisodes: List<EpisodeMappingEntry>,
    traktEpisodes: List<EpisodeMappingEntry>
): EpisodeMappingEntry? {
    if (addonEpisodes.isEmpty() || traktEpisodes.isEmpty()) return null
    if (hasSameSeasonStructure(addonEpisodes, traktEpisodes)) return null
    return remapEpisodeByTitleOrIndex(season, episode, videoId, title, addonEpisodes, traktEpisodes)
}

/**
 * The addon's episode for Trakt's [season]x[episode], for a resume point or a watched mark read
 * from Trakt; null when the numbers already mean the same episode or no match is sure. The
 * Android TV's `resolveAddonEpisodeMapping`.
 */
fun addonEpisodeFor(
    season: Int,
    episode: Int,
    title: String?,
    addonEpisodes: List<EpisodeMappingEntry>,
    traktEpisodes: List<EpisodeMappingEntry>
): EpisodeMappingEntry? {
    if (addonEpisodes.isEmpty() || traktEpisodes.isEmpty()) return null
    val addonHasEpisode = addonEpisodes.any { it.season == season && it.episode == episode }
    if (addonHasEpisode && hasSameSeasonStructure(addonEpisodes, traktEpisodes)) return null
    return reverseRemapEpisodeByTitleOrIndex(season, episode, null, title, addonEpisodes, traktEpisodes)
}

/** An addon's episode list as a numbering: numbered seasons only (no specials), in order. */
fun List<Video>.toEpisodeMappingEntries(): List<EpisodeMappingEntry> =
    asSequence()
        .mapNotNull { video ->
            val season = video.season ?: return@mapNotNull null
            val episode = video.episode ?: return@mapNotNull null
            if (season <= 0) return@mapNotNull null
            EpisodeMappingEntry(
                season = season,
                episode = episode,
                title = video.title,
                videoId = video.id.takeIf { it.isNotBlank() }
            )
        }
        .distinctBy { it.videoId ?: "${it.season}:${it.episode}" }
        .sortedWith(compareBy(EpisodeMappingEntry::season, EpisodeMappingEntry::episode))
        .toList()

private fun remapEpisodeBetweenLists(
    requestedSeason: Int,
    requestedEpisode: Int,
    requestedVideoId: String?,
    requestedTitle: String?,
    sourceEpisodes: List<EpisodeMappingEntry>,
    targetEpisodes: List<EpisodeMappingEntry>
): EpisodeMappingEntry? {
    if (sourceEpisodes.isEmpty() || targetEpisodes.isEmpty()) return null

    val orderedSourceEpisodes = sourceEpisodes
        .sortedWith(compareBy(EpisodeMappingEntry::season, EpisodeMappingEntry::episode))
    val orderedTargetEpisodes = targetEpisodes
        .sortedWith(compareBy(EpisodeMappingEntry::season, EpisodeMappingEntry::episode))

    val currentSourceEpisode = requestedVideoId
        ?.takeIf { it.isNotBlank() }
        ?.let { videoId ->
            orderedSourceEpisodes.firstOrNull { it.videoId == videoId }
        }
        ?: orderedSourceEpisodes.firstOrNull {
            it.season == requestedSeason && it.episode == requestedEpisode
        }
        ?: return null

    // Normalized titles are cached so each unique title is computed once, not once per
    // reverseRemap call. For large shows (One Piece: 1181 episodes × 100+ history
    // entries), this avoids ~236,000 redundant regex operations.
    val normalizedTitle = normalizeEpisodeTitle(requestedTitle ?: currentSourceEpisode.title)
    if (isUsefulEpisodeTitle(normalizedTitle)) {
        val titleMatches = orderedTargetEpisodes.filter {
            normalizeEpisodeTitle(it.title) == normalizedTitle
        }
        if (titleMatches.size == 1) {
            return titleMatches.first()
        }
    }

    // Both sides number the same seasons, so an episode keeps its season. Counting across the
    // whole show let small count differences in earlier seasons add up: Trakt's S28E1 became
    // the addon's S28E6 (NuvioTV#3439).
    if (seasonNumbers(orderedSourceEpisodes) == seasonNumbers(orderedTargetEpisodes)) {
        val sourceSeason = orderedSourceEpisodes.filter { it.season == currentSourceEpisode.season }
        val targetSeason = orderedTargetEpisodes.filter { it.season == currentSourceEpisode.season }
        return targetSeason.getOrNull(sourceSeason.indexOf(currentSourceEpisode))
    }

    val sourceIndex = orderedSourceEpisodes.indexOf(currentSourceEpisode)
    if (sourceIndex !in orderedTargetEpisodes.indices) return null

    return orderedTargetEpisodes[sourceIndex]
}

private fun seasonNumbers(episodes: List<EpisodeMappingEntry>): Set<Int> =
    episodes.mapTo(mutableSetOf(), EpisodeMappingEntry::season)

private val NON_ALPHANUMERIC = Regex("[^a-z0-9]+")
private val COLLAPSED_SPACES = Regex("\\s+")
private val NUMBERED_ONLY = listOf(Regex("episode \\d+"), Regex("ep \\d+"), Regex("e \\d+"))
private val normalizedTitleLock = SyncLock()
private val normalizedTitleCache = HashMap<String, String>()

private fun normalizeEpisodeTitle(title: String?): String {
    if (title == null) return ""
    normalizedTitleLock.withLock { normalizedTitleCache[title] }?.let { return it }
    val normalized = title.lowercase()
        .replace(NON_ALPHANUMERIC, " ")
        .trim()
        .replace(COLLAPSED_SPACES, " ")
    normalizedTitleLock.withLock {
        // Bounded: a long session through many shows doesn't grow it for ever.
        if (normalizedTitleCache.size >= MAX_CACHED_TITLES) normalizedTitleCache.clear()
        normalizedTitleCache[title] = normalized
    }
    return normalized
}

private const val MAX_CACHED_TITLES = 20_000

private fun isUsefulEpisodeTitle(normalizedTitle: String): Boolean {
    if (normalizedTitle.isBlank()) return false
    return NUMBERED_ONLY.none { normalizedTitle.matches(it) }
}

/** A show's two numberings: the addon's it plays from, and Trakt's. */
data class ShowNumberings(val addon: List<EpisodeMappingEntry>, val trakt: List<EpisodeMappingEntry>)

/**
 * Trakt's resume points and watched history with each episode of a show in [numberings] (by its
 * IMDb id) turned into the addon's numbers, so Continue Watching, Next Up and watched marks name
 * the episode the addon plays. An episode with no sure match keeps Trakt's numbers, as on the
 * Android TV; shows not in [numberings] are left as they are.
 */
fun remapTraktReads(
    playback: List<com.fetch.tv.data.tracking.RemotePlayback>,
    watched: com.fetch.tv.data.tracking.RemoteWatched,
    numberings: Map<String, ShowNumberings>
): Pair<List<com.fetch.tv.data.tracking.RemotePlayback>, com.fetch.tv.data.tracking.RemoteWatched> {
    if (numberings.isEmpty()) return playback to watched
    fun mapped(show: String, season: Int, episode: Int, title: String?): Pair<Int, Int> {
        val numbering = numberings[show] ?: return season to episode
        val entry = addonEpisodeFor(season, episode, title, numbering.addon, numbering.trakt) ?: return season to episode
        return entry.season to entry.episode
    }
    val points = playback.map { point ->
        val item = point.item
        val season = item.season
        val episode = item.episode
        if (item.isMovie || season == null || episode == null) return@map point
        val (s, e) = mapped(item.imdbId, season, episode, point.episodeTitle)
        if (s == season && e == episode) point else point.copy(item = item.copy(season = s, episode = e))
    }
    val renamed = HashMap<String, String>()
    val episodes = watched.episodes.mapValues { (show, eps) ->
        if (show !in numberings) return@mapValues eps
        eps.mapTo(linkedSetOf()) { (season, episode) ->
            val (s, e) = mapped(show, season, episode, null)
            if (s != season || e != episode) renamed["$show:$season:$episode"] = "$show:$s:$e"
            s to e
        }
    }
    val watchedAt = if (renamed.isEmpty()) watched.watchedAt else watched.watchedAt.entries.associate { (key, at) -> (renamed[key] ?: key) to at }
    return points to watched.copy(episodes = episodes, watchedAt = watchedAt)
}
