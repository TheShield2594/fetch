import type { FastifyBaseLogger } from "fastify";
import { parseEpisodesResponse, parseSeasonsResponse } from "@fetch/shared";
import { apiGet, type ApiProfile } from "./api-client.js";
import { cacheKeyFor } from "./cache.js";
import type { StremioVideo } from "./stremio-types.js";

/**
 * Episode lists already read, the same for every profile. Only whole ones are
 * kept, so a season that couldn't be read is asked for again. Bounded by the
 * episodes they hold, since one show can have thousands.
 */
const seriesCache = new Map<string, { videos: StremioVideo[]; expiry: number }>();
const SERIES_CACHE_TTL_MS = 30 * 60_000;
const MAX_CACHED_VIDEOS = 50_000;
let cachedVideos = 0;

const forget = (imdbId: string): void => {
  cachedVideos -= seriesCache.get(imdbId)?.videos.length ?? 0;
  seriesCache.delete(imdbId);
};

const remember = (imdbId: string, videos: StremioVideo[]): void => {
  forget(imdbId);
  seriesCache.set(imdbId, { videos, expiry: Date.now() + SERIES_CACHE_TTL_MS });
  cachedVideos += videos.length;
  // Map iterates in insertion order: the oldest go first.
  for (const oldest of seriesCache.keys()) {
    if (cachedVideos <= MAX_CACHED_VIDEOS) break;
    forget(oldest);
  }
};

/**
 * Season reads a minute, over every client. The API lets this service make
 * 1,000 requests a minute for all its users together, the check of their
 * addon keys included, and a show costs one request a season: without a share
 * of its own, one client opening long shows would shut everyone else out. Past
 * it a season is numbered from its episode count, as when it can't be read.
 */
export const SEASON_READS_PER_MINUTE = 400;
let seasonReads = { count: 0, resetAt: 0 };

const takeSeasonRead = (): boolean => {
  const now = Date.now();
  if (now >= seasonReads.resetAt) seasonReads = { count: 0, resetAt: now + 60_000 };
  seasonReads.count += 1;
  return seasonReads.count <= SEASON_READS_PER_MINUTE;
};

const loadsInFlight = new Map<string, Promise<StremioVideo[]>>();

/**
 * A series' episodes as Stremio `videos`, ids `tt…:season:episode`.
 *
 * The manifest answers `meta` for every series id, and in the addon protocol a
 * series meta without `videos` has no seasons or episodes: a client that asks
 * Fetch first (Omni, Nuvio, Vidi, or Stremio with Fetch above Cinemeta) would
 * show a detail page with nothing to play.
 *
 * Season 0 (specials) is left out: the API's episode route takes seasons from 1,
 * and Cinemeta lists specials apart from the numbered seasons too. A season
 * whose episodes can't be read still gets numbered entries from its episode
 * count, so every episode stays playable, only without its title.
 */
export const loadSeriesVideos = (
  imdbId: string,
  scope: ApiProfile,
  logger: FastifyBaseLogger
): Promise<StremioVideo[]> => {
  const cached = seriesCache.get(imdbId);
  if (cached && Date.now() < cached.expiry) return Promise.resolve(cached.videos);
  // Requests for one show at once share one read, each profile its own.
  const key = `${cacheKeyFor(scope)}:${imdbId}`;
  const inFlight = loadsInFlight.get(key);
  if (inFlight) return inFlight;
  const load = readSeriesVideos(imdbId, scope, logger).finally(() => loadsInFlight.delete(key));
  loadsInFlight.set(key, load);
  return load;
};

const readSeriesVideos = async (
  imdbId: string,
  scope: ApiProfile,
  logger: FastifyBaseLogger
): Promise<StremioVideo[]> => {
  let seasons: ReturnType<typeof parseSeasonsResponse>["seasons"];
  try {
    ({ seasons } = await apiGet(`/meta/series/${encodeURIComponent(imdbId)}/seasons`, scope, parseSeasonsResponse));
  } catch (error) {
    logger.warn(error, "Failed to fetch seasons for a series meta");
    return [];
  }

  const numbered = seasons
    .filter((season) => Number.isInteger(season.seasonNumber) && season.seasonNumber >= 1)
    .sort((a, b) => a.seasonNumber - b.seasonNumber);

  let complete = true;
  const perSeason = await Promise.all(
    numbered.map(async (season): Promise<StremioVideo[]> => {
      const { seasonNumber } = season;
      try {
        if (!takeSeasonRead()) throw new Error("Too many seasons read this minute");
        const { episodes } = await apiGet(
          `/meta/series/${encodeURIComponent(imdbId)}/season/${seasonNumber}/episodes`,
          scope,
          parseEpisodesResponse
        );
        const numberedEpisodes = episodes
          .filter((episode) => Number.isInteger(episode.episodeNumber) && episode.episodeNumber >= 1)
          .sort((a, b) => a.episodeNumber - b.episodeNumber);
        if (numberedEpisodes.length > 0) {
          return numberedEpisodes.map((episode) => toVideo(imdbId, seasonNumber, episode.episodeNumber, episode));
        }
      } catch (error) {
        complete = false;
        logger.debug(error, `Failed to fetch episodes for season ${seasonNumber}, numbering them instead`);
      }
      return Array.from({ length: Math.max(0, Math.floor(season.episodeCount)) }, (_, index) =>
        toVideo(imdbId, seasonNumber, index + 1)
      );
    })
  );

  const videos = perSeason.flat();
  if (complete) remember(imdbId, videos);
  return videos;
};

const toVideo = (
  imdbId: string,
  season: number,
  episode: number,
  details?: { name: string; airDate: string | null; still: string | null }
): StremioVideo => {
  const video: StremioVideo = {
    id: `${imdbId}:${season}:${episode}`,
    title: details?.name.trim() || `Episode ${episode}`,
    season,
    episode,
  };
  const released = details?.airDate ? releasedAt(details.airDate) : undefined;
  if (released) video.released = released;
  if (details?.still) video.thumbnail = details.still;
  return video;
};

/** TMDB's `YYYY-MM-DD` air date as the ISO timestamp Stremio expects; undefined when it isn't a date. */
const releasedAt = (airDate: string): string | undefined => {
  const time = Date.parse(/^\d{4}-\d{2}-\d{2}$/.test(airDate) ? `${airDate}T00:00:00.000Z` : airDate);
  return Number.isNaN(time) ? undefined : new Date(time).toISOString();
};
