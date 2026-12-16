package com.fetch.tv.data.anime

import com.fetch.tv.core.tracking.TrackingMediaReference

/** An anime entry (one season, cour, film or OVA) by whichever ids are known, and the episode of it. */
data class AnimeTarget(val aniListId: Long?, val malId: Long?, val episode: Int)

data class FlatAnimeEpisode(val source: String, val id: Long, val episode: Int)

/**
 * The entry and episode an anime catalog's video id names: `kitsu:1376:7` is episode 7 of
 * kitsu:1376. Only anime-database prefixes count; IMDb video ids carry season and episode.
 */
fun flatAnimeEpisode(media: TrackingMediaReference): FlatAnimeEpisode? {
    val videoId = media.catalog?.videoId?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val parts = videoId.split(':')
    if (parts.size != 3) return null
    val source = parts[0].lowercase()
    if (source !in ANIME_SOURCES) return null
    val id = parts[1].toLongOrNull() ?: return null
    val episode = parts[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
    return FlatAnimeEpisode(source, id, episode)
}

private val ANIME_SOURCES = setOf("anilist", "mal", "kitsu")
