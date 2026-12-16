package com.fetch.tv.data.skip

import com.fetch.tv.data.anime.SimklAnimeIds
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where the player's skippable parts come from, as on the TV (SkipIntroRepository) and the
 * desktop (SkipSources): IntroDB for anything with an IMDb id, and for anime also Anime-Skip
 * (when the profile set it up) and AniSkip, merged best-of. Movies use IntroDB only. Anime ids
 * are found through Simkl ([simkl] null without the build's Simkl client id: then only IntroDB
 * answers, and only for IMDb ids). Answers are kept for the session.
 */
class SkipSegmentSources(
    private val introDb: IntroDbSegments,
    private val aniSkip: AniSkipSegments,
    private val animeSkip: AnimeSkipSegments,
    private val simkl: SimklAnimeIds?,
) {
    private val cache = HashMap<String, List<SkipSegment>>()

    /**
     * Segments for [contentId] (`tt…`, `kitsu:…`, `mal:…`); [season]/[episode] from the episode, or
     * null for a movie. [videoId] (`kitsu:123:5`) gives the episode number when [episode] is null.
     * [animeSkipClientId] is Anime-Skip's client id when the profile turned it on. [imdbId] is the
     * title's IMDb id when its own id is another addon's (`custom:123` with `imdb_id`).
     */
    suspend fun segments(
        contentId: String,
        videoId: String?,
        season: Int?,
        episode: Int?,
        isMovie: Boolean,
        animeSkipClientId: String? = null,
        imdbId: String? = null,
    ): List<SkipSegment> {
        val clientId = animeSkipClientId?.trim()?.takeIf { it.isNotEmpty() }
        val key = "$contentId|$videoId|$season|$episode|$isMovie|${clientId != null}|$imdbId"
        cache[key]?.let { return it }
        val parts = contentId.split(':')
        val scheme = parts[0]
        val imdb = scheme.takeIf(::isImdbId) ?: imdbId?.takeIf(::isImdbId)
        val result = when {
            isMovie -> movie(listOfNotNull(contentId, imdb, videoId))
            imdb != null && (scheme == imdb || (scheme != "kitsu" && scheme != "mal")) && season != null && episode != null ->
                imdbEpisode(imdb, season, episode, clientId)
            (scheme == "kitsu" || scheme == "mal") && parts.size >= 2 -> {
                val number = episode ?: videoId?.split(':')?.getOrNull(2)?.toIntOrNull()
                if (number == null) emptyList() else animeEpisode(scheme, parts[1], number, clientId)
            }
            else -> emptyList()
        }
        // Nothing found may be a failed request: asked again next time.
        if (result.isNotEmpty()) cache[key] = result
        return result
    }

    private suspend fun movie(candidates: List<String>): List<SkipSegment> {
        val ids = candidates.distinct()
        val imdb = ids.firstNotNullOfOrNull { id -> id.substringBefore(':').takeIf(::isImdbId) }
            ?: ids.firstNotNullOfOrNull { id ->
                val p = id.split(':')
                if (p.size >= 2 && (p[0] == "mal" || p[0] == "kitsu")) simkl?.entry(p[0], p[1])?.imdb?.takeIf(::isImdbId) else null
            }
            ?: return emptyList()
        return within { introDb.segments(imdb, null, null) }
    }

    /**
     * One provider's answer, or none once [PROVIDER_TIMEOUT_MS] has passed: a provider that
     * stalls doesn't hold back the others' (the player's own limit is longer).
     */
    private suspend fun within(lookup: suspend () -> List<SkipSegment>): List<SkipSegment> =
        withTimeoutOrNull(PROVIDER_TIMEOUT_MS) { lookup() }.orEmpty()

    // Every provider starts at once and its 10 s covers the Simkl lookup it waits on, so the whole
    // answer is in well inside the player's limit and one slow lookup never drops the others'.
    private suspend fun imdbEpisode(imdb: String, season: Int, episode: Int, clientId: String?): List<SkipSegment> = coroutineScope {
        val intro = async { within { introDb.segments(imdb, season, episode) } }
        val anime = async {
            val simkl = simkl ?: return@async null
            val ids = simkl.entryForImdbEpisode(imdb, season)?.takeIf { it.type == "anime" } ?: return@async null
            // The TVDB episode as the anime entry's own episode number. Simkl falls back to the
            // show's first entry when it can't find this season's: its numbering is only trusted
            // when the mapping places the episode or the entry is this season's (as AnimeEntryLookup).
            val number = simkl.episodeMapping(ids.simklId, ids.type)
                .firstOrNull { m -> m.tvdbSeason == season && m.tvdbEpisode == episode }?.animeEpisode
                ?: episode.takeIf { ids.tvdbSeason == season }
                ?: return@async null
            ids to number
        }
        val ani = async {
            within {
                val (ids, number) = anime.await() ?: return@within emptyList()
                ids.mal?.let { aniSkip.segments(it, number) }.orEmpty()
            }
        }
        val skipped = async {
            within {
                val (ids, number) = anime.await() ?: return@within emptyList()
                animeSkipFor(ids.anilist, number, clientId)
            }
        }
        val result = SkipSegment.mergeByPriority(intro.await(), skipped.await(), ani.await())
        anime.cancel()
        result
    }

    private suspend fun animeEpisode(source: String, id: String, episode: Int, clientId: String?): List<SkipSegment> = coroutineScope {
        val ids = async { simkl?.entry(source, id) }
        val ani = async {
            within {
                val mal = if (source == "mal") id.toLongOrNull() else ids.await()?.mal
                mal?.let { aniSkip.segments(it, episode) }.orEmpty()
            }
        }
        val skipped = async { within { animeSkipFor(ids.await()?.anilist, episode, clientId) } }
        val intro = async {
            within {
                val imdb = ids.await()?.imdb ?: return@within emptyList()
                val (s, e) = simkl?.episodeTvdb(source, id, episode) ?: return@within emptyList()
                introDb.segments(imdb, s, e)
            }
        }
        val result = SkipSegment.mergeByPriority(intro.await(), skipped.await(), ani.await())
        ids.cancel()
        result
    }

    private suspend fun animeSkipFor(anilist: Long?, episode: Int, clientId: String?): List<SkipSegment> {
        if (clientId == null || anilist == null) return emptyList()
        return animeSkip.segments(clientId, anilist, episode)
    }

    companion object {
        /** Each provider's share of the player's wait. */
        const val PROVIDER_TIMEOUT_MS = 10_000L
    }
}
