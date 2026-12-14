import { MetadataType, WatchEventType } from "@prisma/client";
import type { FastifyPluginAsync } from "fastify";
import { prisma } from "../lib/prisma.js";
import { resolveProfile } from "../lib/profile.js";
import {
  MAX_PLAYBACK_SECONDS,
  SAME_FINISH_WINDOW_MS,
  WATCHED_PROGRESS_PERCENT,
  findWatchBetween,
  resolvePlaybackTarget,
  resolveProgressPercent,
  savePlaybackProgress,
  withoutOvertakenPlayback,
} from "../lib/playback.js";
import { MAX_EPISODE, MAX_SEASON } from "../lib/import-validation.js";
import {
  MAX_IMDB_ID_LENGTH,
  MAX_TITLE_LENGTH,
  MAX_URL_LENGTH,
  NON_BLANK,
  nullable,
  stringParams,
  stringQuery,
  uuidSchema,
} from "../lib/request-schema.js";
import { CONTENT_ID_ERROR, normalizeContentId } from "../lib/content-id.js";
import { rememberClientMetadata } from "../lib/metadata.js";
import { requireProfileId } from "../lib/request-profile.js";

/**
 * Resume points for players — the "continue from 42:10" half of watch tracking,
 * shaped after Trakt's /sync/playback.
 *
 * A player saves where it stopped with `PUT /playback` (or lets
 * `/scrobble/pause` and `/scrobble/stop` do it), asks for it back with
 * `GET /playback/:imdbId` before starting, and the point is cleared by itself
 * once the title is recorded as watched. Marking something watched stays
 * `POST /watch`; nothing here writes history.
 */


const savePlaybackBodySchema = {
  type: "object",
  required: ["type", "imdbId"],
  properties: {
    type: { type: "string", enum: [WatchEventType.movie, WatchEventType.episode] },
    imdbId: { type: "string", pattern: NON_BLANK, maxLength: MAX_IMDB_ID_LENGTH },
    seriesImdbId: nullable({ pattern: NON_BLANK, maxLength: MAX_IMDB_ID_LENGTH }, "string"),
    season: nullable({ minimum: 0, maximum: MAX_SEASON }, "integer"),
    episode: nullable({ minimum: 0, maximum: MAX_EPISODE }, "integer"),
    progress: nullable({ minimum: 0, maximum: 100 }, "number"),
    positionSeconds: nullable({ minimum: 0, maximum: MAX_PLAYBACK_SECONDS }, "integer"),
    durationSeconds: nullable({ minimum: 1, maximum: MAX_PLAYBACK_SECONDS }, "integer"),
    // The title's name and poster, kept for one TMDB can't be asked about.
    name: nullable({ maxLength: MAX_TITLE_LENGTH }, "string"),
    poster: nullable({ maxLength: MAX_URL_LENGTH }, "string"),
  },
} as const;

type SavePlaybackBody = {
  type: WatchEventType;
  imdbId: string;
  seriesImdbId?: string | null;
  season?: number | null;
  episode?: number | null;
  progress?: number | null;
  positionSeconds?: number | null;
  durationSeconds?: number | null;
  name?: string | null;
  poster?: string | null;
};

type PlaybackRow = {
  id: string;
  type: WatchEventType;
  imdbId: string;
  season: number | null;
  episode: number | null;
  progress: number;
  positionSeconds: number | null;
  durationSeconds: number | null;
  pausedAt: Date;
};

type PlaybackMeta = { name: string | null; poster: string | null; background: string | null };

const toPlaybackData = (row: PlaybackRow, meta?: PlaybackMeta) => ({
  id: row.id,
  type: row.type,
  imdbId: row.imdbId,
  season: row.season,
  episode: row.episode,
  progress: row.progress,
  positionSeconds: row.positionSeconds,
  durationSeconds: row.durationSeconds,
  pausedAt: row.pausedAt.toISOString(),
  ...(meta ? { name: meta.name, poster: meta.poster, background: meta.background } : {}),
});

/** A non-negative integer from a query string, `undefined` when absent, `null` when malformed. */
const parseQueryInt = (value: string | undefined): number | null | undefined => {
  if (value === undefined || value === "") return undefined;
  return /^\d+$/.test(value) ? Number(value) : null;
};

// `limit` stays a string the handler clamps, as it always has: a bad one falls
// back to the default rather than being refused.
const listQuerySchema = {
  type: "object",
  properties: {
    type: { type: "string", enum: [WatchEventType.movie, WatchEventType.episode] },
    limit: { type: "string" },
  },
} as const;

const playbackIdParamsSchema = {
  type: "object",
  required: ["id"],
  properties: { id: uuidSchema },
} as const;

const playbackRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  app.get<{ Querystring: { type?: WatchEventType; limit?: string } }>(
    "/playback",
    { schema: { querystring: listQuerySchema } },
    async (request) => {
      const { type } = request.query;
      // Truncated because Prisma rejects a fractional `take`, which made `?limit=1.5` a 500.
      const limit = Math.min(Math.max(Math.trunc(Number(request.query.limit)) || 50, 1), 200);

      const where = { profileId: requireProfileId(request), ...(type ? { type } : {}) };
      // Resume points for something watched since (e.g. finished on Trakt) are
      // dropped and cleared; further reads refill the page they left. Paging is
      // by a (pausedAt, id) cursor, so it moves on whether or not a clear landed.
      type Row = Awaited<ReturnType<typeof prisma.playbackProgress.findMany>>[number];
      const rows: Row[] = [];
      let after: { pausedAt: Date; id: string } | null = null;
      for (let page = 0; page < 5 && rows.length < limit; page++) {
        const fetched: Row[] = await prisma.playbackProgress.findMany({
          where: after
            ? {
                ...where,
                OR: [{ pausedAt: { lt: after.pausedAt } }, { pausedAt: after.pausedAt, id: { lt: after.id } }],
              }
            : where,
          orderBy: [{ pausedAt: "desc" as const }, { id: "desc" as const }],
          take: limit,
        });
        const kept = await withoutOvertakenPlayback(requireProfileId(request), fetched, request.log);
        rows.push(...kept.slice(0, limit - rows.length));
        const last: Row | undefined = fetched[fetched.length - 1];
        if (fetched.length < limit || !last) break;
        after = { pausedAt: last.pausedAt, id: last.id };
      }
      if (rows.length === 0) return { playback: [] };

      // Episodes are stored against the series, so one lookup covers both.
      const metadata = await prisma.metadata.findMany({
        where: { imdbId: { in: [...new Set(rows.map((row) => row.imdbId))] } },
        // The backdrop as well as the poster: a resume card is landscape, and a
        // centre-cropped poster in a 16:9 frame loses most of the picture.
        select: { imdbId: true, name: true, poster: true, background: true },
      });
      const metaByImdbId = new Map(metadata.map((m) => [m.imdbId, m]));

      return {
        playback: rows.map((row) => {
          const meta = metaByImdbId.get(row.imdbId);
          return toPlaybackData(row, {
            name: meta?.name ?? null,
            poster: meta?.poster ?? null,
            background: meta?.background ?? null,
          });
        }),
      };
    }
  );

  /**
   * The resume point for one title, or `{ playback: null }`. An episode is the
   * series id plus `season` and `episode`; without both it is the film.
   */
  app.get<{ Params: { imdbId: string }; Querystring: { season?: string; episode?: string } }>(
    "/playback/:imdbId",
    { schema: { params: stringParams("imdbId"), querystring: stringQuery("season", "episode") } },
    async (request, reply) => {
      const imdbId = request.params.imdbId.trim();
      if (!imdbId || imdbId.length > MAX_IMDB_ID_LENGTH) {
        return reply.code(400).send({ error: "imdbId is required" });
      }
      const season = parseQueryInt(request.query.season);
      const episode = parseQueryInt(request.query.episode);
      if (season === null || episode === null) {
        return reply.code(400).send({ error: "season and episode must be non-negative integers" });
      }
      if ((season === undefined) !== (episode === undefined)) {
        return reply.code(400).send({ error: "season and episode must be given together" });
      }

      const target = resolvePlaybackTarget(
        season === undefined
          ? { type: WatchEventType.movie, imdbId }
          : { type: WatchEventType.episode, imdbId, season, episode }
      )!;
      const row = await prisma.playbackProgress.findUnique({
        where: { profileId_key: { profileId: requireProfileId(request), key: target.key } },
      });
      if (!row) return { playback: null };
      const [kept] = await withoutOvertakenPlayback(requireProfileId(request), [row], request.log);
      return { playback: kept ? toPlaybackData(kept) : null };
    }
  );

  app.put<{ Body: SavePlaybackBody }>(
    "/playback",
    { schema: { body: savePlaybackBodySchema } },
    async (request, reply) => {
      const { type, season, episode, progress, positionSeconds, durationSeconds, name, poster } = request.body;
      const imdbId = normalizeContentId(request.body.imdbId);
      if (!imdbId) return reply.code(400).send({ error: CONTENT_ID_ERROR });
      const seriesImdbId = request.body.seriesImdbId?.trim() ? normalizeContentId(request.body.seriesImdbId) : null;
      if (request.body.seriesImdbId?.trim() && !seriesImdbId) {
        return reply.code(400).send({ error: CONTENT_ID_ERROR.replace("imdbId", "seriesImdbId") });
      }

      if (type === WatchEventType.episode && (season == null || episode == null)) {
        return reply.code(400).send({ error: "season and episode are required for an episode" });
      }
      if (progress == null && (positionSeconds == null || durationSeconds == null)) {
        return reply.code(400).send({ error: "progress, or positionSeconds with durationSeconds, is required" });
      }
      if (positionSeconds != null && durationSeconds != null && positionSeconds > durationSeconds) {
        return reply.code(400).send({ error: "positionSeconds cannot be past durationSeconds" });
      }

      await rememberClientMetadata(
        type === WatchEventType.movie ? imdbId : (seriesImdbId ?? imdbId),
        type === WatchEventType.movie ? MetadataType.movie : MetadataType.series,
        { name, poster }
      );

      // A save queued behind the finish it belongs to — a player's last
      // position report landing after its stop, or a retry of one — would put
      // the title straight back in Continue Watching. Past the watch line, a
      // pause within minutes of a recorded watch of the same title is that
      // save, not a rewatch, and is dropped.
      const percent = resolveProgressPercent({ progress, positionSeconds, durationSeconds });
      if (percent !== null && percent >= WATCHED_PROGRESS_PERCENT) {
        const now = Date.now();
        const finished = await findWatchBetween(
          requireProfileId(request),
          { type, imdbId, seriesImdbId, season, episode },
          new Date(now - SAME_FINISH_WINDOW_MS),
          new Date(now + SAME_FINISH_WINDOW_MS)
        );
        if (finished) return { playback: null };
      }

      const row = await savePlaybackProgress(
        requireProfileId(request),
        { type, imdbId, seriesImdbId, season, episode },
        // A percentage on its own makes any stored position stale, so it is
        // cleared; an unreported duration is kept, since the runtime has not changed.
        { progress, positionSeconds: positionSeconds ?? null, durationSeconds }
      );
      // Both cases that make the helper return null were rejected above.
      return { playback: toPlaybackData(row!) };
    }
  );

  // Takes the row id from the list, as Trakt's DELETE /sync/playback/:id does.
  app.delete<{ Params: { id: string } }>(
    "/playback/:id",
    { schema: { params: playbackIdParamsSchema } },
    async (request, reply) => {
      const { id } = request.params;
      const { count } = await prisma.playbackProgress.deleteMany({ where: { id, profileId: requireProfileId(request) } });
      if (count === 0) return reply.code(404).send({ error: "Playback progress not found" });
      return reply.code(204).send();
    }
  );
};

export default playbackRoutes;
