package com.fetch.tv.data.anime

/**
 * An AniList or MyAnimeList account's anime as the watched marks of anime catalogs' video ids,
 * as the Android TV's import reads them (`buildAnimeListSnapshot`). Both only know how far into
 * each entry you are, so an entry at progress 7 marks episodes 1 to 7 (`mal:<id>:1` to
 * `mal:<id>:7`). Each entry is its own title with flat episode numbers, keyed by its
 * MyAnimeList id where it has one (what anime catalogs use) and its AniList id otherwise. A film
 * counts once it is completed or has progress; planned entries mark nothing.
 */
fun animeListWatchedIds(entries: List<AnimeListEntry>): List<String> = buildList {
    for (entry in entries) {
        if (entry.status == AnimeListStatus.PLANNING) continue
        val contentId = entry.malId?.let { "mal:$it" } ?: entry.aniListId?.let { "anilist:$it" } ?: continue
        if (entry.isMovie) {
            if (entry.progress >= 1 || entry.status == AnimeListStatus.COMPLETED) add(contentId)
            continue
        }
        for (episode in 1..entry.progress.coerceAtMost(MAX_ANIME_EPISODES)) add("$contentId:$episode")
    }
}.distinct()

/** Long-running shows reach a few thousand episodes; anything past this is bad data. */
private const val MAX_ANIME_EPISODES = 5_000
