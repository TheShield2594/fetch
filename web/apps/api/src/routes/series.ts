import { MetadataType, type Prisma } from "@prisma/client";
import type { FastifyPluginAsync } from "fastify";
import { prisma } from "../lib/prisma.js";
import { isUniqueConstraintError } from "../lib/prisma-tolerant.js";
import { getTmdb } from "../lib/tmdb-client.js";
import { backfillMissingMetadata, hasNoMetadataMatch, rememberNoMetadataMatch, upsertMetadata } from "../lib/metadata.js";
import { upsertSeriesProgressIfNewer } from "../lib/series-progress.js";
import { resolveProfile } from "../lib/profile.js";
import { computeNextEpisode } from "../lib/next-episode.js";
import { getSeasonsForImdbId } from "../lib/seasons.js";
import { droppedSeriesKey, getDroppedSeriesIds } from "../lib/dropped-shows.js";
import { mapWithConcurrency } from "../lib/concurrency.js";
import { MAX_EPISODE, MAX_SEASON } from "../lib/import-validation.js";
import { recordWatchEvent } from "../lib/watch-event.js";
import { removeWatchedFromWatchlist } from "../lib/watchlist-watched.js";
import { queueTraktHistoryRemovals, sendTraktRemovals } from "../lib/trakt-client.js";
import { recordHistoryRemovals } from "../lib/tracker-removals.js";
import { pushHistoryRemovalsToTrackers } from "../lib/trackers.js";
import { getProfileDocument } from "../lib/profile-document.js";
import { awaitingAirCheck, dismissalHides, nextUpDismissalsFromTvSettings } from "../lib/next-up-dismissals.js";
import { getCachedShowDetails } from "../lib/upcoming-episodes.js";
import { requireProfileId } from "../lib/request-profile.js";
import { stringParams, optionalBody, parsedFields } from "../lib/request-schema.js";

const DROPPED_KEY = droppedSeriesKey;

/** How many shows GET /series/progress asks TMDB about at once. */
const SERIES_CONCURRENCY = 8;

/**
 * When a manual mark says the watch happened: `watchedAt` (ISO 8601) and
 * `dateUnknown`, both optional, the same pair `POST /watch` takes. Without
 * them the watch is now, which is all these routes used to be able to say.
 */
// Declared without rules: readWatchTime's sentences say what each one needs.
const WATCH_TIME_FIELDS = parsedFields("watchedAt", "dateUnknown");

function readWatchTime(body: unknown): { watchedAt: Date; dateUnknown: boolean } | { error: string } {
  const b = (body && typeof body === "object" ? body : {}) as { watchedAt?: unknown; dateUnknown?: unknown };
  if (b.dateUnknown !== undefined && typeof b.dateUnknown !== "boolean") {
    return { error: "dateUnknown must be a boolean when provided" };
  }
  if (b.watchedAt === undefined) return { watchedAt: new Date(), dateUnknown: b.dateUnknown === true };
  if (typeof b.watchedAt !== "string") return { error: "watchedAt must be an ISO 8601 string" };
  const watchedAt = new Date(b.watchedAt);
  if (Number.isNaN(watchedAt.getTime())) return { error: "watchedAt must be a valid ISO 8601 date" };
  return { watchedAt, dateUnknown: b.dateUnknown === true };
}

/**
 * The TV's "Next up from the furthest episode" (synced in the profile's TV
 * settings, on by default): Up Next continues after the furthest episode
 * watched rather than the most recent one, so rewatching an early episode of a
 * finished show — or a history import logging one later — doesn't put the
 * show back on Up Next.
 */
export const nextUpFromFurthestEpisode = (settings: unknown): boolean => {
  const features = (settings as { features?: Record<string, Record<string, { value?: unknown }>> } | null)?.features;
  // Home reads it from the layout settings; older TVs kept it with Trakt's.
  const value =
    features?.layout_settings?.next_up_from_furthest_episode?.value ??
    features?.trakt_settings?.next_up_from_furthest_episode?.value;
  return typeof value === "boolean" ? value : true;
};

/** Whether (season, episode) a comes after b; specials (season 0) never count. */
const isLaterEpisode = (a: { season: number; episode: number }, b: { season: number; episode: number }) =>
  a.season > b.season || (a.season === b.season && a.episode > b.episode);

/**
 * Where Up Next continues from: the furthest regular episode watched, unless
 * the profile follows the most recent one (or that one is the furthest anyway).
 */
/**
 * Whether an episode has aired, by TMDB's last aired episode; null when TMDB
 * can't say. Only asked for a show whose dismissal waits on that episode.
 */
const episodeHasAired = async (tmdbId: number | null, season: number, episode: number): Promise<boolean | null> => {
  if (!tmdbId) return null;
  try {
    const details = await getCachedShowDetails(await getTmdb(), tmdbId);
    if (!details) return null;
    const last = details.lastEpisodeToAir;
    if (!last) return false;
    return season < last.season_number || (season === last.season_number && episode <= last.episode_number);
  } catch {
    return null;
  }
};

const nextUpAnchor = (
  fromFurthest: boolean,
  furthest: { season: number; episode: number } | null | undefined,
  last: { season: number; episode: number }
) => (fromFurthest && furthest && isLaterEpisode(furthest, last) ? furthest : last);

/**
 * Deletes a show's episode plays matching `where` — one episode's, or a whole
 * season's — and moves the show's progress back to the latest episode play
 * left, or clears it when none is. Run inside the caller's transaction, and
 * answers with the rows it deleted: read first and deleted by id, so what is
 * returned is exactly what went.
 */
async function removeEpisodePlays(
  tx: Prisma.TransactionClient,
  profileId: string,
  imdbId: string,
  where: { season: number; episode: number | { not: null } }
) {
  const doomed = await tx.watchEvent.findMany({
    where: { profileId, type: "episode", seriesImdbId: imdbId, ...where },
    select: {
      id: true,
      type: true,
      imdbId: true,
      seriesImdbId: true,
      season: true,
      episode: true,
      watchedAt: true,
      dateUnknown: true,
      plays: true,
      note: true,
      traktHistoryId: true,
    },
    orderBy: [{ episode: "asc" }, { watchedAt: "asc" }],
  });
  // Nothing went, so progress has nothing to follow.
  if (doomed.length === 0) return doomed;
  await tx.watchEvent.deleteMany({ where: { id: { in: doomed.map((e) => e.id) } } });
  // Specials (season 0) never set progress (#1308), so taking one away leaves
  // it as it is: recomputing would drop a marker no regular play backs, such
  // as one an import made.
  if (where.season === 0) return doomed;

  const latest = await tx.watchEvent.findFirst({
    where: {
      profileId,
      seriesImdbId: imdbId,
      type: "episode",
      // Specials (season 0) never set progress (#1308).
      season: { gt: 0 },
      episode: { not: null },
    },
    orderBy: { watchedAt: "desc" },
  });

  if (latest && latest.season != null && latest.episode != null) {
    await tx.seriesProgress.upsert({
      where: { profileId_seriesImdbId: { profileId, seriesImdbId: imdbId } },
      update: {
        lastSeason: latest.season,
        lastEpisode: latest.episode,
        lastWatchedAt: latest.watchedAt,
        updatedAt: new Date(),
      },
      create: {
        profileId,
        seriesImdbId: imdbId,
        lastSeason: latest.season,
        lastEpisode: latest.episode,
        lastWatchedAt: latest.watchedAt,
        updatedAt: new Date(),
      },
    });
  } else {
    await tx.seriesProgress.deleteMany({ where: { profileId, seriesImdbId: imdbId } });
  }

  return doomed;
}

/** What a removed play needs to be put back: its date, play count and note. */
const removedPlay = (e: { watchedAt: Date; dateUnknown: boolean; plays: number; note: string | null }) => ({
  watchedAt: e.watchedAt.toISOString(),
  dateUnknown: e.dateUnknown,
  plays: e.plays,
  note: e.note,
});

/** The most episodes one "mark the season watched" takes: a daily show kept as one season runs past a thousand. */
const MAX_WATCH_ALL_EPISODES = 5_000;
/** How many of them are written at once, out of a pool of 10 connections by default. */
const WATCH_ALL_CONCURRENCY = 4;

const seriesRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  app.get<{ Params: { imdbId: string } }>(
    "/show/:imdbId/dropped",
    { schema: { params: stringParams("imdbId") } },
    async (request) => {
      const row = await prisma.kV.findUnique({ where: { key: DROPPED_KEY(requireProfileId(request), request.params.imdbId) } });
      return { dropped: !!row };
    }
  );

  app.post<{ Params: { imdbId: string } }>(
    "/show/:imdbId/drop",
    { schema: { params: stringParams("imdbId") } },
    async (request) => {
      const key = DROPPED_KEY(requireProfileId(request), request.params.imdbId);
      await prisma.kV.upsert({
        where: { key },
        create: { key, value: "true", updatedAt: new Date() },
        update: { value: "true", updatedAt: new Date() },
      });
      return { dropped: true };
    }
  );

  app.delete<{ Params: { imdbId: string } }>(
    "/show/:imdbId/drop",
    { schema: { params: stringParams("imdbId") } },
    async (request) => {
      await prisma.kV.deleteMany({ where: { key: DROPPED_KEY(requireProfileId(request), request.params.imdbId) } });
      return { dropped: false };
    }
  );

  app.get("/series/progress", async (request) => {
    const profileId = requireProfileId(request);
    const allProgressRows = await prisma.seriesProgress.findMany({
      where: { profileId },
      orderBy: { lastWatchedAt: "desc" },
    });

    if (allProgressRows.length === 0) return { progress: [] };

    const droppedIds = await getDroppedSeriesIds(
      profileId,
      allProgressRows.map((p) => p.seriesImdbId)
    );
    const progressRows = allProgressRows.filter((p) => !droppedIds.has(p.seriesImdbId));

    if (progressRows.length === 0) return { progress: [] };

    const imdbIds = progressRows.map((p) => p.seriesImdbId);
    const [metadata, episodeCounts, tvSettings] = await Promise.all([
      prisma.metadata.findMany({
        where: { imdbId: { in: imdbIds }, type: "series" },
        select: { imdbId: true, name: true, poster: true, background: true, totalSeasons: true, totalEpisodes: true, tmdbId: true },
      }),
      prisma.watchEvent.groupBy({
        by: ["seriesImdbId", "season", "episode"],
        where: { profileId, seriesImdbId: { in: imdbIds }, type: "episode" },
        _count: { _all: true },
      }),
      // Not caught: without the profile's settings the list would name the wrong
      // episode and bring dismissed shows back. The page asks again instead.
      getProfileDocument(profileId, "tv-settings"),
    ]);
    const fromFurthest = nextUpFromFurthestEpisode(tvSettings?.document ?? null);
    // Shows removed from Up Next on the TV stay off it here too.
    const dismissals = nextUpDismissalsFromTvSettings(tvSettings?.document ?? null);

    const metaByImdbId = new Map(metadata.map((m) => [m.imdbId, m]));
    const watchedBySeriesId = new Map<string, number>();
    // Same rows, counted per season as well: the card's progress bar is about
    // the season the viewer is in, not the whole series.
    const watchedBySeason = new Map<string, number>();
    const seasonKey = (imdbId: string, season: number) => `${imdbId}:${season}`;
    // Each series' furthest regular episode watched, for "next up from the furthest".
    const furthestBySeriesId = new Map<string, { season: number; episode: number }>();
    for (const row of episodeCounts) {
      // Specials (season 0) count toward nothing here: not "N of M", not next up (#1308).
      if (row.season === 0) continue;
      if (row.season != null && row.season > 0 && row.episode != null) {
        const candidate = { season: row.season, episode: row.episode };
        const seen = furthestBySeriesId.get(row.seriesImdbId!);
        if (!seen || isLaterEpisode(candidate, seen)) furthestBySeriesId.set(row.seriesImdbId!, candidate);
      }
      watchedBySeriesId.set(
        row.seriesImdbId!,
        (watchedBySeriesId.get(row.seriesImdbId!) ?? 0) + 1
      );
      // Both halves, or the group isn't a distinguishable episode: a row with
      // a season but no episode number would otherwise count as one watched
      // episode of that season.
      if (row.season != null && row.episode != null) {
        const key = seasonKey(row.seriesImdbId!, row.season);
        watchedBySeason.set(key, (watchedBySeason.get(key) ?? 0) + 1);
      }
    }

    const SYNC_INLINE_LIMIT = 10;
    // Not the ones TMDB had no match for a while ago: they would be asked again on every read.
    const missingMetaIds = imdbIds.filter((id) => !metaByImdbId.has(id) && !hasNoMetadataMatch(id, MetadataType.series));
    if (missingMetaIds.length > 0) {
      const inlineBatch = missingMetaIds.slice(0, SYNC_INLINE_LIMIT);
      const backgroundBatch = missingMetaIds.slice(SYNC_INLINE_LIMIT);

      try {
        const tmdb = await getTmdb();
        const freshMeta = await Promise.allSettled(
          inlineBatch.map(async (id) => {
            const payload = await tmdb.findByImdbId(MetadataType.series, id);
            if (!payload) {
              rememberNoMetadataMatch(id, MetadataType.series);
              return null;
            }
            await upsertMetadata(payload);
            return payload;
          })
        );

        for (const result of freshMeta) {
          if (result.status === "fulfilled" && result.value) {
            metaByImdbId.set(result.value.imdbId, {
              imdbId: result.value.imdbId,
              name: result.value.name,
              poster: result.value.poster,
              background: result.value.background,
              totalSeasons: result.value.totalSeasons,
              totalEpisodes: result.value.totalEpisodes,
              tmdbId: result.value.tmdbId,
            });
          }
        }

        backfillMissingMetadata(backgroundBatch.map((imdbId) => ({ imdbId, type: MetadataType.series })), request.log);
      } catch { /* TMDB unavailable – return what we have */ }
    }

    // Each show can be a TMDB request, and a library has hundreds.
    const progressWithNulls = await mapWithConcurrency(progressRows, SERIES_CONCURRENCY, async (row) => {
      const meta = metaByImdbId.get(row.seriesImdbId);
      const watchedEpisodes = watchedBySeriesId.get(row.seriesImdbId) ?? null;
      const totalEpisodes = meta?.totalEpisodes ?? null;
      // Fully watched by the same episode count shown on the card — drop
      // from Continue Watching regardless of what the TMDB per-season
      // math below (used only to pick the next episode) concludes, since
      // that math can be wrong or unavailable and never signal completion.
      if (totalEpisodes !== null && watchedEpisodes !== null && watchedEpisodes >= totalEpisodes) {
        return null;
      }
      // One season lookup per series, shared by the next-episode math and
      // the progress bar's season total. When TMDB has nothing to say the
      // total stays null and the client falls back to series-wide numbers.
      const seasons = await getSeasonsForImdbId(row.seriesImdbId, meta?.tmdbId ?? null);
      // Where Up Next continues from: the furthest episode watched, unless the
      // profile follows the most recent one (and that one is the furthest anyway).
      const anchor = nextUpAnchor(fromFurthest, furthestBySeriesId.get(row.seriesImdbId), {
        season: row.lastSeason,
        episode: row.lastEpisode,
      });
      const next = await computeNextEpisode(
        row.seriesImdbId,
        meta?.tmdbId ?? null,
        anchor.season,
        anchor.episode,
        seasons
      );
      // Series is fully watched (no further season exists) — drop from Continue Watching.
      if (!next) return null;
      const dismissal = dismissals.get(row.seriesImdbId);
      if (
        dismissal &&
        dismissalHides(dismissal, {
          seedSeason: anchor.season,
          seedEpisode: anchor.episode,
          season: next.season,
          episode: next.episode,
          hasAired: awaitingAirCheck(dismissal, next.season, next.episode)
            ? await episodeHasAired(meta?.tmdbId ?? null, next.season, next.episode)
            : null,
        })
      ) {
        return null;
      }
      const seasonTotalEpisodes =
        seasons.find((s) => s.seasonNumber === anchor.season)?.episodeCount ?? null;
      return {
        imdbId: row.seriesImdbId,
        seriesImdbId: row.seriesImdbId,
        lastSeason: anchor.season,
        lastEpisode: anchor.episode,
        nextSeason: next.season,
        nextEpisode: next.episode,
        lastWatchedAt: row.lastWatchedAt,
        updatedAt: row.updatedAt,
        name: meta?.name ?? row.seriesImdbId,
        poster: meta?.poster ?? null,
        background: meta?.background ?? null,
        totalSeasons: meta?.totalSeasons ?? null,
        totalEpisodes: meta?.totalEpisodes ?? null,
        watchedEpisodes,
        seasonTotalEpisodes,
        seasonWatchedEpisodes: watchedBySeason.get(seasonKey(row.seriesImdbId, anchor.season)) ?? 0,
      };
    });

    const progress = progressWithNulls.filter((p): p is NonNullable<typeof p> => p !== null);

    return { progress };
  });

  app.get<{ Params: { imdbId: string } }>(
    "/series/progress/:imdbId",
    { schema: { params: stringParams("imdbId") } },
    async (request, reply) => {
      const { imdbId } = request.params;
      const profileId = requireProfileId(request);

      const row = await prisma.seriesProgress.findUnique({
        where: { profileId_seriesImdbId: { profileId, seriesImdbId: imdbId } },
      });
      if (!row) return reply.code(404).send({ error: "No progress found for this series" });

      const [meta, uniqueEpisodes] = await Promise.all([
        prisma.metadata.findUnique({
          where: { imdbId_type: { imdbId, type: "series" } },
          select: { name: true, poster: true, totalSeasons: true, totalEpisodes: true },
        }),
        prisma.watchEvent.groupBy({
          by: ["season", "episode"],
          where: { profileId, seriesImdbId: imdbId, type: "episode" },
        }),
      ]);

      return {
        progress: {
          seriesImdbId: row.seriesImdbId,
          lastSeason: row.lastSeason,
          lastEpisode: row.lastEpisode,
          lastWatchedAt: row.lastWatchedAt,
          updatedAt: row.updatedAt,
          name: meta?.name ?? null,
          poster: meta?.poster ?? null,
          totalSeasons: meta?.totalSeasons ?? null,
          totalEpisodes: meta?.totalEpisodes ?? null,
          // Specials don't count toward "N of M" (#1308).
          watchedEpisodes: uniqueEpisodes.filter((e) => e.season !== 0).length,
        },
      };
    }
  );

  app.post<{ Params: { imdbId: string }; Body: unknown }>(
    "/series/:imdbId/watch-next",
    optionalBody(WATCH_TIME_FIELDS, { params: stringParams("imdbId") }),
    async (request, reply) => {
      const { imdbId } = request.params;
      const profileId = requireProfileId(request);
      const time = readWatchTime(request.body);
      if ("error" in time) return reply.code(400).send({ error: time.error });

      const row = await prisma.seriesProgress.findUnique({
        where: { profileId_seriesImdbId: { profileId, seriesImdbId: imdbId } },
      });
      if (!row) return reply.code(404).send({ error: "No progress found for this series" });

      const meta = await prisma.metadata.findUnique({
        where: { imdbId_type: { imdbId, type: "series" } },
        select: { tmdbId: true, totalEpisodes: true },
      });

      if (meta?.totalEpisodes != null) {
        const watchedEpisodes = await prisma.watchEvent.findMany({
          // Specials (season 0) aren't in TMDB's episode count (#1308).
          where: { profileId, type: "episode", seriesImdbId: imdbId, season: { gt: 0 }, episode: { not: null } },
          select: { season: true, episode: true },
          distinct: ["season", "episode"],
        });
        if (watchedEpisodes.length >= meta.totalEpisodes) {
          return reply.code(409).send({ error: "Series already fully watched" });
        }
      }

      // The same anchor GET /series/progress offers, so the episode marked is
      // the one the card showed. A failed settings read fails the request:
      // guessing the anchor could mark a different episode as watched.
      const [tvSettings, furthestRow] = await Promise.all([
        getProfileDocument(profileId, "tv-settings"),
        prisma.watchEvent.findFirst({
          where: { profileId, type: "episode", seriesImdbId: imdbId, season: { gt: 0 }, episode: { not: null } },
          orderBy: [{ season: "desc" }, { episode: "desc" }],
          select: { season: true, episode: true },
        }),
      ]);
      const furthest =
        furthestRow?.season != null && furthestRow.episode != null
          ? { season: furthestRow.season, episode: furthestRow.episode }
          : null;
      const anchor = nextUpAnchor(nextUpFromFurthestEpisode(tvSettings?.document ?? null), furthest, {
        season: row.lastSeason,
        episode: row.lastEpisode,
      });
      const next = await computeNextEpisode(imdbId, meta?.tmdbId ?? null, anchor.season, anchor.episode);
      if (!next) return reply.code(409).send({ error: "Series already fully watched" });

      const nextSeason = next.season;
      const nextEpisode = next.episode;
      const { watchedAt, dateUnknown } = time;

      try {
        await prisma.watchEvent.create({
          data: {
            type: "episode",
            imdbId,
            seriesImdbId: imdbId,
            season: nextSeason,
            episode: nextEpisode,
            watchedAt,
            dateUnknown,
            plays: 1,
            profileId,
          },
        });
      } catch (error) {
        // Two "watch next" requests racing — a double-tap, or the button and a
        // scrobble for the same episode — both compute the same next episode and
        // both reach this create. The dedup key lets one through; the other is
        // asking for a state that now holds, so it falls through to the progress
        // update rather than returning a 500. Advancing the show once is the
        // point of the route; counting the tap twice never was.
        if (!isUniqueConstraintError(error)) throw error;
      }

      await upsertSeriesProgressIfNewer(profileId, imdbId, {
        lastSeason: nextSeason,
        lastEpisode: nextEpisode,
        lastWatchedAt: watchedAt,
      });

      void removeWatchedFromWatchlist(profileId, [{ type: "series", imdbId }], request.log);

      // Which episode this marked. The client's card can be stale — another
      // device may have moved the show on — so the toast and its Undo name
      // what the server actually recorded, not what the card guessed.
      return reply.send({ season: nextSeason, episode: nextEpisode });
    }
  );

  app.get<{ Params: { imdbId: string } }>(
    "/series/:imdbId/watched-episodes",
    { schema: { params: stringParams("imdbId") } },
    async (request) => {
      const { imdbId } = request.params;
      const profileId = requireProfileId(request);

      // Grouped rather than `distinct`, so each episode carries how many times it
      // has been played: unticking one deletes every play, and the client asks
      // first when that is more than one.
      const groups = await prisma.watchEvent.groupBy({
        by: ["season", "episode"],
        where: { profileId, type: "episode", seriesImdbId: imdbId, season: { not: null }, episode: { not: null } },
        _sum: { plays: true },
      });

      return {
        episodes: groups.map((g) => ({ season: g.season!, episode: g.episode!, plays: g._sum.plays ?? 1 })),
      };
    }
  );

  app.post<{ Params: { imdbId: string; seasonNumber: string; episodeNumber: string }; Body: unknown }>(
    "/series/:imdbId/season/:seasonNumber/episode/:episodeNumber/watch",
    optionalBody(WATCH_TIME_FIELDS, { params: stringParams("imdbId", "seasonNumber", "episodeNumber") }),
    async (request, reply) => {
      const { imdbId } = request.params;
      const seasonNumber = Number(request.params.seasonNumber);
      const episodeNumber = Number(request.params.episodeNumber);
      // Season 0 is the specials (#1308).
      if (!Number.isInteger(seasonNumber) || seasonNumber < 0 || !Number.isInteger(episodeNumber) || episodeNumber < 1) {
        return reply.code(400).send({ error: "season must be 0 or more and episode a positive integer" });
      }
      const time = readWatchTime(request.body);
      if ("error" in time) return reply.code(400).send({ error: time.error });

      await recordWatchEvent({
        type: "episode",
        imdbId,
        seriesImdbId: imdbId,
        season: seasonNumber,
        episode: episodeNumber,
        watchedAt: time.watchedAt,
        dateUnknown: time.dateUnknown,
        source: "manual",
        profileId: requireProfileId(request),
        log: request.log,
      });

      return reply.code(204).send();
    }
  );

  app.delete<{ Params: { imdbId: string; seasonNumber: string; episodeNumber: string } }>(
    "/series/:imdbId/season/:seasonNumber/episode/:episodeNumber/watch",
    { schema: { params: stringParams("imdbId", "seasonNumber", "episodeNumber") } },
    async (request, reply) => {
      const { imdbId } = request.params;
      const seasonNumber = Number(request.params.seasonNumber);
      const episodeNumber = Number(request.params.episodeNumber);
      // Season 0 is the specials (#1308).
      if (!Number.isInteger(seasonNumber) || seasonNumber < 0 || !Number.isInteger(episodeNumber) || episodeNumber < 1) {
        return reply.code(400).send({ error: "season must be 0 or more and episode a positive integer" });
      }

      const profileId = requireProfileId(request);

      // Every play of the episode goes, so the answer says what went: the
      // client offers Undo, and re-creating the plays needs each one's date,
      // play count and note.
      // Off Trakt too, or the next full import would mark it watched again.
      const { removed, traktQueued, unwatched } = await prisma.$transaction(async (tx) => {
        const removed = await removeEpisodePlays(tx, profileId, imdbId, { season: seasonNumber, episode: episodeNumber });
        return {
          removed,
          traktQueued: await queueTraktHistoryRemovals(tx, profileId, removed),
          // Simkl's and MDBList's imports skip it too (#1524).
          unwatched: await recordHistoryRemovals(tx, profileId, removed),
        };
      });
      sendTraktRemovals(profileId, traktQueued, request.log);
      void pushHistoryRemovalsToTrackers(profileId, unwatched, request.log);

      return reply.send({ removed: removed.map(removedPlay) });
    }
  );

  /*
   * Unmarks a whole season (#1309): every play of every one of its episodes,
   * for this profile. Answers like the episode DELETE, with each removed play
   * naming its episode, so the client's Undo can put them all back; an empty
   * `removed` when nothing of the season was watched.
   */
  app.delete<{ Params: { imdbId: string; seasonNumber: string } }>(
    "/series/:imdbId/season/:seasonNumber/watched",
    { schema: { params: stringParams("imdbId", "seasonNumber") } },
    async (request, reply) => {
      const { imdbId } = request.params;
      const seasonNumber = Number(request.params.seasonNumber);
      if (!Number.isInteger(seasonNumber) || seasonNumber < 1) {
        return reply.code(400).send({ error: "seasonNumber must be a positive integer" });
      }

      const profileId = requireProfileId(request);
      const { removed, traktQueued, unwatched } = await prisma.$transaction(async (tx) => {
        const removed = await removeEpisodePlays(tx, profileId, imdbId, { season: seasonNumber, episode: { not: null } });
        return {
          removed,
          traktQueued: await queueTraktHistoryRemovals(tx, profileId, removed),
          unwatched: await recordHistoryRemovals(tx, profileId, removed),
        };
      });
      sendTraktRemovals(profileId, traktQueued, request.log);
      void pushHistoryRemovalsToTrackers(profileId, unwatched, request.log);

      return reply.send({
        removed: removed
          // Never null, by the query; this tells the type so.
          .filter((e): e is typeof e & { episode: number } => e.episode != null)
          .map((e) => ({ episode: e.episode, ...removedPlay(e) })),
      });
    }
  );

  app.post<{
    Params: { imdbId: string; seasonNumber: string };
    Body: { episodeNumbers?: unknown; watchedAtByEpisode?: unknown } | null;
  }>(
    "/series/:imdbId/season/:seasonNumber/watch-all",
    optionalBody(parsedFields("episodeNumbers", "watchedAtByEpisode", "watchedAt", "dateUnknown"), {
      params: stringParams("imdbId", "seasonNumber"),
    }),
    async (request, reply) => {
      const { imdbId } = request.params;
      const seasonNumber = Number(request.params.seasonNumber);
      if (!Number.isInteger(seasonNumber) || seasonNumber < 1) {
        return reply.code(400).send({ error: "seasonNumber must be a positive integer" });
      }

      const body = request.body;
      if (
        !Array.isArray(body?.episodeNumbers) ||
        body.episodeNumbers.length === 0 ||
        !body.episodeNumbers.every((n) => Number.isInteger(n) && n > 0)
      ) {
        return reply.code(400).send({ error: "episodeNumbers must be a non-empty array of positive integers" });
      }
      if (body.episodeNumbers.length > MAX_WATCH_ALL_EPISODES) {
        return reply.code(400).send({ error: `episodeNumbers must have at most ${MAX_WATCH_ALL_EPISODES} episodes` });
      }
      if (seasonNumber > MAX_SEASON || body.episodeNumbers.some((n) => (n as number) > MAX_EPISODE)) {
        return reply.code(400).send({ error: "That season or episode number is too large" });
      }
      const time = readWatchTime(request.body);
      if ("error" in time) return reply.code(400).send({ error: time.error });

      // Per-episode times ("each episode on the day it aired"), overriding the
      // shared one for the episodes they name.
      const byEpisode = new Map<number, Date>();
      const rawByEpisode = body.watchedAtByEpisode;
      if (rawByEpisode !== undefined) {
        if (!rawByEpisode || typeof rawByEpisode !== "object" || Array.isArray(rawByEpisode)) {
          return reply.code(400).send({ error: "watchedAtByEpisode must be an object of episode number to ISO 8601 date" });
        }
        for (const [key, value] of Object.entries(rawByEpisode)) {
          const n = Number(key);
          const at = typeof value === "string" ? new Date(value) : null;
          if (!Number.isInteger(n) || n < 1 || !at || Number.isNaN(at.getTime())) {
            return reply.code(400).send({ error: "watchedAtByEpisode must be an object of episode number to ISO 8601 date" });
          }
          byEpisode.set(n, at);
        }
      }

      const profileId = requireProfileId(request);
      const episodeNumbers = [...new Set(body.episodeNumbers as number[])];

      const existing = await prisma.watchEvent.findMany({
        where: {
          profileId,
          type: "episode",
          seriesImdbId: imdbId,
          season: seasonNumber,
          episode: { in: episodeNumbers },
        },
        select: { episode: true },
      });
      const alreadyWatched = new Set(existing.map((e) => e.episode));
      const toMark = episodeNumbers.filter((n) => !alreadyWatched.has(n));

      const { watchedAt, dateUnknown } = time;
      // A few at a time: each is a transaction of its own, and a long season's
      // all at once would take every database connection.
      await mapWithConcurrency(toMark, WATCH_ALL_CONCURRENCY, (episode) =>
        recordWatchEvent({
          type: "episode",
          imdbId,
          seriesImdbId: imdbId,
          season: seasonNumber,
          episode,
          watchedAt: byEpisode.get(episode) ?? watchedAt,
          dateUnknown: byEpisode.has(episode) ? false : dateUnknown,
          source: "manual",
          profileId,
          log: request.log,
        })
      );

      // recordWatchEvent's per-call progress upsert can race when these run
      // concurrently (e.g. two "no existing row" creates for a brand new
      // series), so re-assert the true maximum once all writes have landed.
      // Use the full requested set (not just toMark) — episodes that were
      // already watched before this call still count toward "furthest watched".
      if (toMark.length > 0) {
        await upsertSeriesProgressIfNewer(profileId, imdbId, {
          lastSeason: seasonNumber,
          lastEpisode: Math.max(...episodeNumbers),
          lastWatchedAt: new Date(
            Math.max(...toMark.map((episode) => (byEpisode.get(episode) ?? watchedAt).getTime()))
          ),
        });
      }

      // `markedEpisodes` names exactly what this call added (#1307), so a
      // client's Undo can take those back and leave earlier plays alone.
      return { marked: toMark.length, total: episodeNumbers.length, markedEpisodes: toMark };
    }
  );
};

export default seriesRoutes;
