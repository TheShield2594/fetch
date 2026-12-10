import type { LRUCache } from "lru-cache";
import type { MetadataType } from "@prisma/client";
import type { FastifyBaseLogger } from "fastify";
import { prisma } from "./prisma.js";
import { getTmdb } from "./tmdb-client.js";
import { fetchMetadata } from "./metadata.js";
import { isImdbId } from "./content-id.js";
import { getRpdbApiKey, withRpdbPoster } from "./rpdb.js";
import { getLanguageSetting, getRegionSetting } from "./settings.js";
import type { IntegrationOwner } from "./owner-keys.js";
import { castCache, collectionCache, collectionRefCache, detailRefetchCooldownCache, episodesCache, logoCache, seasonsCache, specialsCache, videosCache, watchProvidersCache } from "./cache.js";
import { getCachedShowDetails } from "./upcoming-episodes.js";
import { coalesce } from "./coalesce.js";
import { emptyWatchProviders, type CollectionRef, type Credits, type TitleCollection, type EpisodeInfo, type SeasonInfo, type TitleVideo, type WatchProviders } from "../tmdb.js";

/** For an answer given before the region is known (a bad type, a failure). */
const EMPTY_PROVIDERS: WatchProviders = emptyWatchProviders(null);

/**
 * Maps an IMDb ID to the TMDB ID everything else is keyed on, backfilling the
 * metadata row from TMDB when we have never seen the title before.
 *
 * Four routes needed this and each did it inline, so a cold detail panel ran the
 * same `findUnique` four times and could start four identical backfills against
 * TMDB. Coalescing collapses that to one lookup and one backfill that the rest
 * wait on.
 */
export function resolveTmdbId(
  type: MetadataType,
  imdbId: string,
  log?: FastifyBaseLogger
): Promise<number | null> {
  return coalesce(`tmdbId:${type}:${imdbId}`, async () => {
    const existing = await prisma.metadata.findUnique({
      where: { imdbId_type: { imdbId, type } },
      select: { tmdbId: true },
    });
    if (existing?.tmdbId) return existing.tmdbId;

    await coalesce(`detailMeta:${type}:${imdbId}`, () => fetchMetadata(type, imdbId, log)).catch((err) =>
      log?.warn({ imdbId, type, err }, "Background metadata fetch failed")
    );

    const backfilled = await prisma.metadata.findUnique({
      where: { imdbId_type: { imdbId, type } },
      select: { tmdbId: true },
    });
    return backfilled?.tmdbId ?? null;
  });
}

/**
 * The shape every TMDB-backed section shares: read the cache, resolve the TMDB
 * ID, then fetch under a coalesced guard, re-checking the cache inside it
 * because the ID resolution is itself an await another caller may have used to
 * get there first. Any upstream failure degrades to `fallback` rather than
 * propagating — one empty section beats a panel that won't open.
 */
async function loadCached<T extends NonNullable<unknown>>(
  cache: LRUCache<string, T>,
  cacheKey: string,
  type: MetadataType,
  imdbId: string,
  fetchFrom: (tmdbId: number) => Promise<T>,
  fallback: T,
  log?: FastifyBaseLogger
): Promise<T> {
  const cached = cache.get(cacheKey);
  if (cached !== undefined) return cached;

  const tmdbId = await resolveTmdbId(type, imdbId, log);
  if (!tmdbId) return fallback;

  return coalesce(cacheKey, async () => {
    const raced = cache.get(cacheKey);
    if (raced !== undefined) return raced;
    try {
      const value = await fetchFrom(tmdbId);
      cache.set(cacheKey, value);
      return value;
    } catch {
      return fallback;
    }
  });
}

export function loadCast(
  type: MetadataType,
  imdbId: string,
  log?: FastifyBaseLogger
): Promise<Credits> {
  return loadCached(
    castCache,
    `cast:${type}:${imdbId}`,
    type,
    imdbId,
    async (tmdbId) => (await getTmdb()).getCast(type, tmdbId),
    { cast: [], director: null },
    log
  );
}

/**
 * One `/tv/{id}` read fills both the seasons and the specials caches. A read
 * that failed throws instead, so neither cache keeps "none" for a show TMDB
 * just didn't answer for: the caller serves its fallback and the next open
 * asks again.
 */
async function fetchSeasonList(tmdbId: number, imdbId: string) {
  const list = await (await getTmdb()).getSeasonList(tmdbId);
  if (list.failed) throw new Error("TMDB's season list couldn't be read");
  specialsCache.set(`specials:${imdbId}`, list.specials?.episodeCount ?? 0);
  seasonsCache.set(`seasons:${imdbId}`, list.seasons);
  return list;
}

export function loadSeasons(imdbId: string, log?: FastifyBaseLogger): Promise<SeasonInfo[]> {
  return loadCached(
    seasonsCache,
    `seasons:${imdbId}`,
    "series",
    imdbId,
    async (tmdbId) => (await fetchSeasonList(tmdbId, imdbId)).seasons,
    [],
    log
  );
}

/**
 * A series' specials (#1308) — TMDB's season 0 — as their episode count, or
 * null for none. Asked after the seasons, which usually fill it on the way.
 */
export async function loadSpecials(imdbId: string, log?: FastifyBaseLogger): Promise<{ episodeCount: number } | null> {
  await loadSeasons(imdbId, log);
  const count = await loadCached(
    specialsCache,
    `specials:${imdbId}`,
    "series",
    imdbId,
    async (tmdbId) => (await fetchSeasonList(tmdbId, imdbId)).specials?.episodeCount ?? 0,
    0,
    log
  );
  return count > 0 ? { episodeCount: count } : null;
}

export function loadEpisodes(
  imdbId: string,
  seasonNumber: number,
  log?: FastifyBaseLogger
): Promise<EpisodeInfo[]> {
  return loadCached(
    episodesCache,
    `episodes:${imdbId}:${seasonNumber}`,
    "series",
    imdbId,
    async (tmdbId) => (await getTmdb()).getSeasonEpisodes(tmdbId, seasonNumber),
    [],
    log
  );
}

export async function loadProviders(
  type: MetadataType,
  imdbId: string,
  owner: IntegrationOwner,
  log?: FastifyBaseLogger
): Promise<WatchProviders> {
  // The region is part of the cache key, so it has to be resolved before the
  // key exists — unlike the others, this one cannot be a pure delegation. It
  // is the asking account's region.
  const region = await getRegionSetting(owner);
  return loadCached(
    watchProvidersCache,
    // `v2`: entries cached before rent, buy and the region were part of the
    // answer would otherwise be served without them until they expired.
    `providers:v2:${type}:${imdbId}:${region}`,
    type,
    imdbId,
    async (tmdbId) => (await getTmdb()).getWatchProviders(type, tmdbId, region),
    emptyWatchProviders(region),
    log
  );
}

/** The title's YouTube trailers, best first; none when TMDB has none or can't be asked (#1093). */
export async function loadVideos(type: MetadataType, imdbId: string, log?: FastifyBaseLogger): Promise<TitleVideo[]> {
  const language = await getLanguageSetting();
  return loadCached(
    videosCache,
    `videos:${language}:${type}:${imdbId}`,
    type,
    imdbId,
    async (tmdbId) => (await getTmdb()).getVideos(type, tmdbId),
    [],
    log
  );
}

/** The title's logo art, in the install's language where TMDB has one (#1115). */
export async function loadLogo(type: MetadataType, imdbId: string, log?: FastifyBaseLogger): Promise<string | null> {
  const language = await getLanguageSetting();
  const { logo } = await loadCached(
    logoCache,
    `logo:${language}:${type}:${imdbId}`,
    type,
    imdbId,
    async (tmdbId) => ({ logo: await (await getTmdb()).getLogo(type, tmdbId) }),
    { logo: null },
    log
  );
  return logo;
}

/**
 * The franchise a film is part of, with its films in release order (#1015);
 * null for a film in none, or when TMDB can't be asked.
 *
 * The franchise is stored on the film's metadata row when its details are
 * fetched. A row from before that column has none, and a detail-complete row
 * isn't refetched, so a null there is asked of TMDB once (cached) and written
 * back.
 */
export async function loadCollection(imdbId: string, log?: FastifyBaseLogger): Promise<TitleCollection | null> {
  const row = await prisma.metadata.findUnique({
    where: { imdbId_type: { imdbId, type: "movie" } },
    select: { collectionId: true, collectionName: true },
  });
  let ref: CollectionRef | null =
    row?.collectionId && row.collectionName ? { id: row.collectionId, name: row.collectionName } : null;
  if (!ref) {
    ({ ref } = await loadCached(
      collectionRefCache,
      `collectionRef:${imdbId}`,
      "movie",
      imdbId,
      async (tmdbId) => ({ ref: await (await getTmdb()).getMovieCollectionRef(tmdbId) }),
      { ref: null },
      log
    ));
    if (ref) {
      const found = ref;
      void prisma.metadata
        .updateMany({ where: { imdbId, type: "movie" }, data: { collectionId: found.id, collectionName: found.name } })
        .catch((err: unknown) => log?.warn({ imdbId, err }, "Saving the film's franchise failed"));
    }
  }
  if (!ref) return null;

  const language = await getLanguageSetting();
  const key = `collection:${language}:${ref.id}`;
  const cached = collectionCache.get(key);
  if (cached) return cached.collection;
  const collectionId = ref.id;
  return coalesce(key, async () => {
    const raced = collectionCache.get(key);
    if (raced) return raced.collection;
    try {
      const collection = await (await getTmdb()).getCollection(collectionId);
      collectionCache.set(key, { collection });
      return collection;
    } catch (err) {
      log?.warn({ imdbId, collectionId, err }, "Franchise fetch failed");
      return null;
    }
  });
}

export type NextEpisode = { season: number; episode: number; name: string; airDate: string };

/** When a series' next episode airs, from TMDB's show details; null when none is scheduled (#1115). */
export async function loadNextEpisode(imdbId: string, log?: FastifyBaseLogger): Promise<NextEpisode | null> {
  const tmdbId = await resolveTmdbId("series", imdbId, log);
  if (!tmdbId) return null;
  const details = await getCachedShowDetails(await getTmdb(), tmdbId);
  const next = details?.nextEpisodeToAir;
  if (!next?.air_date) return null;
  return { season: next.season_number, episode: next.episode_number, name: next.name, airDate: next.air_date };
}

/**
 * The row behind `GET /meta/:type/:imdbId`, with the RPDB poster substitution
 * applied. Returns null when TMDB has nothing under this ID and type.
 */
export async function loadMeta(type: MetadataType, imdbId: string, log?: FastifyBaseLogger) {
  const [existing, rpdbKey] = await Promise.all([
    prisma.metadata.findUnique({ where: { imdbId_type: { imdbId, type } } }),
    getRpdbApiKey(),
  ]);

  // A row that is merely present isn't enough: a row predating a full sync is
  // missing the fields the detail panel wants, and has to be refetched.
  //
  // Which fields count is not the same for both types. `network` is only ever
  // populated for series — TMDB has no such concept for a film — so requiring it
  // unconditionally meant every movie failed this check and re-hit TMDB on every
  // single request, which is the opposite of what the check is for. Certification
  // and status are excluded outright: plenty of legitimate titles have no
  // certification in the configured region, and treating a genuine null as
  // incomplete puts those rows into the same permanent refetch loop.
  const isDetailComplete =
    existing != null &&
    existing.runtime != null &&
    existing.releaseDate != null &&
    (existing.type !== "series" || existing.network != null) &&
    // OMDb scores exist for IMDb ids only, so a `tmdb:` title never gains them.
    (!isImdbId(imdbId) || existing.imdbRating != null || existing.rtScore != null || existing.mcScore != null);

  const withPoster = <T extends { poster: string | null }>(row: T) => ({
    ...row,
    poster: withRpdbPoster(imdbId, row.poster, rpdbKey),
  });

  if (isDetailComplete) return withPoster(existing);

  // "Incomplete" is not always something a refetch can fix. With no OMDb key
  // saved every IMDb title lacks all three scores; TMDB carries no episode
  // runtime for a good share of series; some films have no release date. Each
  // of those failed the check above on every open, so every open of them ran
  // `/find`, the details request and an OMDb call before the panel could draw —
  // and the rest of the bundle queued behind it. One attempt per cooldown is
  // enough to pick up what has since been filled in upstream.
  const cooldownKey = `${type}:${imdbId}`;
  if (existing && detailRefetchCooldownCache.has(cooldownKey)) return withPoster(existing);

  let metadata: Awaited<ReturnType<typeof fetchMetadata>>;
  try {
    // Coalesced: the bundle's other sections resolve the TMDB id at the same
    // moment, and for a title with no row yet that is this same fetch.
    metadata = await coalesce(`detailMeta:${cooldownKey}`, () => fetchMetadata(type, imdbId, log));
  } catch (error) {
    // A row to show beats a panel that won't open because TMDB is having a
    // moment. Not parked: the next open asks again.
    if (existing) return withPoster(existing);
    throw error;
  }
  detailRefetchCooldownCache.set(cooldownKey, true);

  if (!metadata) {
    // TMDB has nothing for it, or can't be asked (an anime catalog's id): what
    // the row already holds, such as the name and poster the TV sent, is the panel.
    return existing ? withPoster(existing) : null;
  }

  const fresh = await prisma.metadata.findUnique({ where: { imdbId_type: { imdbId, type } } });
  return fresh ? withPoster(fresh) : withPoster(metadata);
}

export { EMPTY_PROVIDERS };
