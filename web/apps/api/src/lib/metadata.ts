import { publicArtworkUrl } from "./public-artwork.js";
import { prisma } from "./prisma.js";
import { getTmdb } from "./tmdb-client.js";
import { getOmdbApiKey, fetchOmdbRatings, upsertOmdbRatings } from "./omdb.js";
import { mapWithConcurrency } from "./concurrency.js";
import { metadataBackfillCooldownCache } from "./cache.js";
import type { MetadataPayload } from "../tmdb.js";
import type { MetadataType } from "@prisma/client";
import { isImdbId, tmdbIdOf } from "./content-id.js";

export const METADATA_FRESHNESS_MS = 7 * 24 * 60 * 60 * 1000;

export const upsertMetadata = async (metadata: MetadataPayload) => {
  const isDetailedPayload =
    metadata.totalSeasons !== null ||
    metadata.totalEpisodes !== null ||
    metadata.runtime !== null ||
    metadata.certification !== null ||
    metadata.status !== null ||
    metadata.network !== null;

  const update: Record<string, unknown> = {
    tmdbId: metadata.tmdbId,
    name: metadata.name,
    year: metadata.year,
    poster: metadata.poster,
    background: metadata.background,
    description: metadata.description,
    genres: metadata.genres,
    rating: metadata.rating,
    voteCount: metadata.voteCount,
  };

  if (isDetailedPayload) {
    update.totalSeasons = metadata.totalSeasons;
    update.totalEpisodes = metadata.totalEpisodes;
    update.runtime = metadata.runtime;
    update.certification = metadata.certification;
    update.status = metadata.status;
    update.network = metadata.network;
    update.releaseDate = metadata.releaseDate;
  }
  if (metadata.collectionId !== undefined) {
    update.collectionId = metadata.collectionId;
    update.collectionName = metadata.collectionName ?? null;
  }

  return prisma.metadata.upsert({
    where: { imdbId_type: { imdbId: metadata.imdbId, type: metadata.type } },
    create: metadata,
    update,
  });
};

type BackfillLogger = { warn: (obj: object, msg: string) => void };

// Best-effort: the TMDB row is already saved, so failing to look the ratings up is logged,
// not thrown. Saving them is returned unawaited, so a failed write still reaches the caller.
const enrichWithOmdb = async (imdbId: string, type: MetadataType, log?: BackfillLogger) => {
  // OMDb looks titles up by IMDb id only.
  if (!isImdbId(imdbId)) return undefined;
  try {
    const omdbKey = await getOmdbApiKey();
    if (omdbKey) {
      const omdb = await fetchOmdbRatings(imdbId, omdbKey);
      if (omdb) return upsertOmdbRatings(imdbId, type, omdb);
    }
  } catch (err) {
    log?.warn({ imdbId, type, err }, "OMDb enrichment failed");
  }
  return undefined;
};

export const fetchMetadata = async (
  type: MetadataType,
  imdbId: string,
  log?: BackfillLogger
): Promise<MetadataPayload | null> => {
  const tmdb = await getTmdb();
  const metadata = await tmdb.findByImdbId(type, imdbId);

  if (!metadata) return null;

  await upsertMetadata(metadata);
  await enrichWithOmdb(imdbId, type, log);

  return metadata;
};

export const syncMetadata = async (imdbId: string, type: MetadataType, log?: BackfillLogger) => {
  const existing = await prisma.metadata.findUnique({
    where: { imdbId_type: { imdbId, type } },
  });

  if (existing && Date.now() - existing.updatedAt.getTime() < METADATA_FRESHNESS_MS) {
    if (
      existing.imdbRating === null &&
      existing.rtScore === null &&
      existing.mcScore === null
    ) {
      const enriched = await enrichWithOmdb(imdbId, type, log);
      if (enriched) return enriched;
    }
    return existing;
  }

  const tmdb = await getTmdb();
  const payload = await tmdb.findByImdbId(type, imdbId);

  if (!payload) return existing ?? null;

  const row = await upsertMetadata(payload);
  const enriched = await enrichWithOmdb(imdbId, type, log);

  return enriched ?? row;
};

/**
 * Keeps the name and poster a client sent for a title TMDB can't be asked
 * about — one known only by an anime catalog's id, say — so history, lists and
 * Continue Watching show it by name rather than as a bare id. A title TMDB can
 * look up (an IMDb or `tmdb:` id) is left to TMDB. The row is every account's,
 * so what is already there stays: only a missing row or poster is filled in.
 * Best-effort: never throws.
 */
export const rememberClientMetadata = async (
  imdbId: string,
  type: MetadataType,
  sent: { name?: string | null | undefined; poster?: string | null | undefined }
): Promise<void> => {
  if (isImdbId(imdbId) || tmdbIdOf(imdbId) != null) return;
  const name = sent.name?.trim().slice(0, 300);
  if (!name) return;
  // This row is every account's, so not a poster only the sender should have the address of.
  const safePoster = publicArtworkUrl(sent.poster);
  try {
    const { count } = await prisma.metadata.createMany({
      data: [{ imdbId, type, name, poster: safePoster }],
      skipDuplicates: true,
    });
    if (count === 0 && safePoster) {
      await prisma.metadata.updateMany({ where: { imdbId, type, poster: null }, data: { poster: safePoster } });
    }
  } catch {
    /* best-effort: the title still syncs, just without a name */
  }
};

// The metadata sync on add is fire-and-forget, and Trakt sync adds in bulk, so a
// list can hold items whose metadata row was never written — leaving the UI and
// the Stremio catalog with nothing to show but the raw IMDb ID. Repair those on
// read, but bounded and off the response path: a freshly imported list of a few
// thousand items must not turn one list load into a few thousand TMDB requests.
const BACKFILL_MAX_PER_CALL = 25;
const BACKFILL_CONCURRENCY = 4;

const backfillInFlight = new Set<string>();

const backfillKey = (imdbId: string, type: MetadataType) => `${imdbId}:${type}`;

/** Whether TMDB had nothing for this title when it was last asked, not long ago. */
export const hasNoMetadataMatch = (imdbId: string, type: MetadataType): boolean =>
  metadataBackfillCooldownCache.has(backfillKey(imdbId, type));

export const rememberNoMetadataMatch = (imdbId: string, type: MetadataType): void => {
  metadataBackfillCooldownCache.set(backfillKey(imdbId, type), true);
};

export const backfillMissingMetadata = (
  items: { imdbId: string; type: MetadataType }[],
  log?: BackfillLogger
): void => {
  const pending: { imdbId: string; type: MetadataType; key: string }[] = [];

  for (const item of items) {
    if (pending.length >= BACKFILL_MAX_PER_CALL) break;
    const key = backfillKey(item.imdbId, item.type);
    if (backfillInFlight.has(key) || metadataBackfillCooldownCache.has(key)) continue;
    backfillInFlight.add(key);
    pending.push({ ...item, key });
  }

  if (pending.length === 0) return;

  void mapWithConcurrency(pending, BACKFILL_CONCURRENCY, async (item) => {
    try {
      const row = await syncMetadata(item.imdbId, item.type, log);
      // No row means TMDB had no match, not a transient failure — hold off before
      // asking again rather than retrying on every subsequent list load.
      if (!row) metadataBackfillCooldownCache.set(item.key, true);
    } catch (err) {
      metadataBackfillCooldownCache.set(item.key, true);
      log?.warn({ imdbId: item.imdbId, type: item.type, err }, "Metadata backfill failed");
    } finally {
      backfillInFlight.delete(item.key);
    }
  });
};
