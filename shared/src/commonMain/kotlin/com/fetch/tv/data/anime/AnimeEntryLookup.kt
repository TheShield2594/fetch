package com.fetch.tv.data.anime

import com.fetch.tv.core.tracking.TrackingMediaKind
import com.fetch.tv.core.tracking.TrackingMediaReference

/**
 * Finds the AniList (and MyAnimeList) entry for what is playing, by the Android TV's
 * `AnimeEntryResolver` rules, for the Apple TV. Both services keep each season as its own entry
 * with its own episode numbers, so:
 *
 * - anime catalog ids (`anilist:`, `mal:`, `kitsu:`) already name that entry, and their video
 *   ids (`kitsu:1376:7`) carry the entry's own episode number;
 * - an IMDb series episode goes through Simkl's anime mapping, which picks the entry that owns
 *   the season and renumbers the episode;
 * - anything Simkl doesn't know as anime isn't anime, and is left alone.
 *
 * A missing AniList or MyAnimeList id is filled in from the other through AniList's public API.
 * Without [simkl] (no Simkl client id in the build), only anime catalog titles are found.
 */
class AnimeEntryLookup(private val aniList: AniListClient, private val simkl: SimklAnimeIds?) {
    private val aniListByMal = HashMap<Long, Long>()
    private val malByAniList = HashMap<Long, Long>()

    /** The entry with its AniList id, for AniList. */
    suspend fun forAniList(media: TrackingMediaReference, token: String?): AnimeTarget? {
        val target = resolve(media) ?: return null
        if (target.aniListId != null) return target
        val malId = target.malId ?: return null
        val id = aniListByMal[malId] ?: aniList.mediaIdForMal(token, malId)?.also { aniListByMal[malId] = it }
        return id?.let { target.copy(aniListId = it) }
    }

    /** The entry with its MyAnimeList id, for MyAnimeList. */
    suspend fun forMal(media: TrackingMediaReference): AnimeTarget? {
        val target = resolve(media) ?: return null
        if (target.malId != null) return target
        val aniListId = target.aniListId ?: return null
        val id = malByAniList[aniListId] ?: aniList.malIdForMedia(aniListId)?.also { malByAniList[aniListId] = it }
        return id?.let { target.copy(malId = it) }
    }

    private suspend fun resolve(media: TrackingMediaReference): AnimeTarget? {
        val flat = flatAnimeEpisode(media)
        val isMovie = media.kind == TrackingMediaKind.MOVIE ||
            media.catalog?.contentType?.trim()?.lowercase() in MOVIE_TYPES
        // An anime catalog numbers episodes within the entry, whatever season it reports.
        val episode = flat?.episode ?: media.episode?.number ?: if (isMovie) 1 else null

        val aniListId = flat?.takeIf { it.source == "anilist" }?.id ?: media.ids.anilist
        val malId = flat?.takeIf { it.source == "mal" }?.id ?: media.ids.mal
        val kitsu = flat?.takeIf { it.source == "kitsu" }?.id ?: media.ids.kitsu
        if (episode != null && (aniListId != null || malId != null || kitsu != null)) {
            if (aniListId != null || malId != null) return AnimeTarget(aniListId, malId, episode)
            val ids = simkl?.entry("kitsu", kitsu.toString()) ?: return null
            return target(ids, episode)
        }

        val simkl = simkl ?: return null
        val imdb = media.ids.imdb?.takeIf(String::isNotBlank) ?: return null
        return if (isMovie) {
            val ids = simkl.entry("imdb", imdb, movie = true)?.takeIf { it.type == "anime" } ?: return null
            target(ids, 1)
        } else {
            val season = media.episode?.season ?: return null
            val number = media.episode.number
            val ids = simkl.entryForImdbEpisode(imdb, season)?.takeIf { it.type == "anime" } ?: return null
            // Simkl falls back to the show's first entry when it can't find the one owning this
            // season. Only trust the numbering when the episode mapping places this episode, or the
            // entry is known to be this season's: otherwise S2E3 would move season 1 to episode 3.
            val animeEpisode = simkl.episodeMapping(ids.simklId, ids.type)
                .firstOrNull { it.tvdbSeason == season && it.tvdbEpisode == number }
                ?.animeEpisode
                ?: number.takeIf { ids.tvdbSeason == season }
                ?: return null
            target(ids, animeEpisode)
        }
    }

    private fun target(ids: SimklAnimeEntryIds, episode: Int): AnimeTarget? {
        if (ids.anilist == null && ids.mal == null) return null
        return AnimeTarget(ids.anilist, ids.mal, episode)
    }

    private companion object {
        val MOVIE_TYPES = setOf("movie", "film")
    }
}
