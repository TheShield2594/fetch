import { MetadataType, Prisma, WatchEventType } from "@prisma/client";
import { storedGenreSpellings } from "@fetch/shared/genres";
import type { FastifyPluginAsync } from "fastify";
import { prisma } from "../lib/prisma.js";
import { resolveProfile } from "../lib/profile.js";
import { recordWatchEvent } from "../lib/watch-event.js";
import { SAME_FINISH_WINDOW_MS, findWatchBetween } from "../lib/playback.js";
import { getDroppedSeriesIds } from "../lib/dropped-shows.js";
import { MAX_NOTE_LENGTH } from "../lib/import-validation.js";
import { UUID_V4_PATTERN } from "../lib/types.js";
import { stringParams, stringQuery, uuidSchema, parsedFields, optionalBody } from "../lib/request-schema.js";
import { CONTENT_ID_ERROR, normalizeContentId } from "../lib/content-id.js";
import { rememberClientMetadata } from "../lib/metadata.js";
import { queueTraktHistoryRemovals, sendTraktRemovals } from "../lib/trakt-client.js";
import { recordHistoryRemovals } from "../lib/tracker-removals.js";
import { pushHistoryRemovalsToTrackers } from "../lib/trackers.js";
import {
  DuplicateMergeError,
  listDuplicateGroups,
  MAX_DUPLICATE_GROUP_SIZE,
  MAX_DUPLICATE_GROUPS,
  mergeDuplicateGroups,
  recomputeSeriesProgress,
} from "../lib/watch-duplicates.js";
import { isUniqueConstraintError } from "../lib/prisma-tolerant.js";
import { requireProfileId } from "../lib/request-profile.js";

/**
 * A note is a sentence or two about a watch, and `note` is a `text` column, so
 * without a bound one `PATCH` could store as much as `MAX_BODY_SIZE_MB` allows
 * — per event, on a row the history page loads fifty at a time. The two routes
 * that write one used to disagree about this: `POST /watch` trimmed it and
 * `PATCH /watch/:eventId` took whatever arrived.
 */
const noteTooLongMessage = `note must be at most ${MAX_NOTE_LENGTH.toLocaleString("en-US")} characters`;

/**
 * The most plays one `POST /watch` may record at once (see `plays` there): the
 * column's own range. An Undo puts back whatever count a row had reached, and
 * same-day writes add up, so any lower cap could refuse a row it removed.
 */
const MAX_PLAYS = 2_147_483_647;

/**
 * The id a client gives one manual "mark watched" write (#1532), so it can be
 * sent again after a lost answer without counting a second play. Bounded so a
 * runaway client can't park unbounded junk on the row; a UUID fits with room
 * to spare.
 */
const CLIENT_WRITE_ID_PATTERN = /^[A-Za-z0-9_-]{8,64}$/;

/** How many of a year's most-watched titles the Year in Review carries. */
const MOST_WATCHED_LIMIT = 12;

/** A title search is a few words; anything longer is not one. */
const MAX_HISTORY_QUERY_LENGTH = 100;
/**
 * How many *watched* titles a history search may match before the rest are
 * dropped. The ids go into an `IN (…)`, and a one-letter query on a long
 * history would otherwise put most of it there.
 */
const MAX_HISTORY_QUERY_TITLES = 500;
/** A genre's name is a word or two; anything longer is not one. */
const MAX_HISTORY_GENRE_LENGTH = 50;
/**
 * How many watched titles a genre filter may match. Far above the query cap:
 * a genre is meant to match a large share of a history, and Stats links to it
 * as "everything you watched in Drama". It is only here to keep the `IN (…)`
 * inside Postgres's limit on bound parameters.
 */
const MAX_HISTORY_GENRE_TITLES = 5000;
/**
 * How many watch rows one bulk remove may take out (#1132). The history page
 * asks in chunks of this size, and the cap is still wanted server-side: each
 * id is one more lookup inside the delete's single transaction, so a request
 * has to stay a page's worth, not a decade's.
 */
const MAX_BULK_DELETE_IDS = 200;

/** Whether `Intl` — and so Postgres, which reads the same tz database — knows this zone. */
const isTimeZone = (value: string): boolean => {
  try {
    new Intl.DateTimeFormat("en-US", { timeZone: value });
    return true;
  } catch {
    return false;
  }
};

/**
 * The zone `/watch/stats/pattern` cuts its days and hours in: the one asked
 * for, by its canonical name, or UTC when it is missing or not one `Intl`
 * knows. An offset like "+01:00" is not taken either, though `Intl` accepts
 * it: Postgres reads a bare offset POSIX-style, west of Greenwich positive,
 * which would shift the hours the wrong way.
 */
const patternTimeZone = (value: unknown): string => {
  if (typeof value !== "string" || !value.trim()) return "UTC";
  try {
    const resolved = new Intl.DateTimeFormat(undefined, { timeZone: value.trim() }).resolvedOptions().timeZone;
    return /^[+-]/.test(resolved) ? "UTC" : resolved;
  } catch {
    return "UTC";
  }
};

/**
 * What makes two plays plays of the same thing (#1306): the film, or the
 * show's season and episode. The same grouping the one-per-day index uses.
 */
type PlayKeyFields = { type: WatchEventType; imdbId: string; seriesImdbId: string | null; season: number | null; episode: number | null };
const playKey = (event: PlayKeyFields): string =>
  `${event.type}:${event.seriesImdbId ?? event.imdbId}:${event.season ?? -1}:${event.episode ?? -1}`;

/**
 * The id of the profile's first play of each film or episode on a page of
 * history (#1306), so a row can say it is a rewatch. History is paged, so the
 * page alone can't tell whether an earlier play exists; this asks once per
 * page, for the page's titles only. First means undated plays before dated
 * ones (a "date unknown" mark is what someone logs for a watch long ago),
 * then the earliest date, then the id, so ties still pick one.
 */
async function firstPlayIds(profileId: string, events: PlayKeyFields[]): Promise<Map<string, string>> {
  const keys = new Map(events.map((event) => [playKey(event), event]));
  if (keys.size === 0) return new Map();
  const page = [...keys.values()];
  const rows = await prisma.$queryRaw<{ id: string; type: WatchEventType; title: string; season: number; episode: number }[]>(Prisma.sql`
    SELECT DISTINCT ON (w."type", COALESCE(w."seriesImdbId", w."imdbId"), COALESCE(w."season", -1), COALESCE(w."episode", -1))
      w."id"::text AS "id",
      w."type"::text AS "type",
      COALESCE(w."seriesImdbId", w."imdbId") AS "title",
      COALESCE(w."season", -1) AS "season",
      COALESCE(w."episode", -1) AS "episode"
    FROM "WatchEvent" w
    WHERE w."profileId" = ${profileId}::uuid
      AND (w."type"::text, COALESCE(w."seriesImdbId", w."imdbId"), COALESCE(w."season", -1), COALESCE(w."episode", -1)) IN (
        SELECT * FROM unnest(
          ${page.map((e) => e.type)}::text[],
          ${page.map((e) => e.seriesImdbId ?? e.imdbId)}::text[],
          ${page.map((e) => e.season ?? -1)}::int[],
          ${page.map((e) => e.episode ?? -1)}::int[]
        )
      )
    ORDER BY w."type", COALESCE(w."seriesImdbId", w."imdbId"), COALESCE(w."season", -1), COALESCE(w."episode", -1),
      w."dateUnknown" DESC, w."watchedAt" ASC, w."id" ASC
  `);
  return new Map(
    rows.map((row) => [
      playKey({ type: row.type, imdbId: row.title, seriesImdbId: null, season: row.season, episode: row.episode }),
      row.id,
    ])
  );
}

function serializeWatchEvent<T extends { traktHistoryId: bigint | null }>(event: T) {
  return { ...event, traktHistoryId: event.traktHistoryId != null ? event.traktHistoryId.toString() : null };
}

/**
 * Specials (season 0) are in History but count toward no Stats (#1308). The
 * Prisma filter and the SQL fragment say the same thing; `IS DISTINCT FROM`
 * keeps films and season-less episodes, whose season is null.
 */
const NOT_SPECIAL = { OR: [{ season: null }, { season: { not: 0 } }] } satisfies Prisma.WatchEventWhereInput;
const NOT_SPECIAL_SQL = Prisma.sql`"season" IS DISTINCT FROM 0`;

// Shapes returned by the two aggregate queries behind /watch/stats/detailed.
// The `json_agg` columns arrive already parsed, so they are plain arrays here.
type EventStatsRow = {
  longest_streak: bigint;
  current_streak: bigint;
  monthly: { month: string; movies: number; episodes: number }[] | null;
};

type MetadataStatsRow = {
  genres: { genre: string; count: number }[] | null;
  top_rated: {
    imdbId: string;
    name: string;
    type: string;
    rating: number | null;
    poster: string | null;
  }[] | null;
  // json_build_object's numbers arrive as JS numbers, not bigints.
  top_networks: { network: string; shows: number; episodes: number }[] | null;
  network_coverage: { known: number; total: number } | null;
};

// The one number /watch/stats asks Postgres to total: each event's run
// time — the series row's for an episode — times its plays, summed over all
// history. A bigint, like the streaks, so it is Number()ed on the way out.
type RuntimeStatsRow = {
  total_runtime_minutes: bigint;
};

// One row of /watch/stats/pattern: the plays that fell on one weekday (ISO,
// 1 = Monday) at one hour, local time. SUM over an int is a bigint.
type WatchPatternRow = {
  weekday: number;
  hour: number;
  plays: bigint;
};

const EVENT_ID_PARAMS = { type: "object", required: ["eventId"], properties: { eventId: uuidSchema } } as const;
const BY_EVENT_ID = { schema: { params: EVENT_ID_PARAMS } };

// These bodies' fields are parsed by the handlers, whose sentences name what
// each needs; a missing body reads as an empty one, as it always has.
const EDIT_OPTIONS = optionalBody(parsedFields("note", "watchedAt", "dateUnknown"), { params: EVENT_ID_PARAMS });
const DELETE_MANY_OPTIONS = optionalBody(parsedFields("ids"));
const MERGE_OPTIONS = optionalBody(parsedFields("groups"));

const watchRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  type LogWatchBody = {
    type?: unknown;
    imdbId?: unknown;
    seriesImdbId?: unknown;
    season?: unknown;
    episode?: unknown;
    watchedAt?: unknown;
    dateUnknown?: unknown;
    note?: unknown;
    plays?: unknown;
    name?: unknown;
    poster?: unknown;
    replay?: unknown;
    clientWriteId?: unknown;
  } | null;
  // No body schema: a missing body answers "type and imdbId are required",
  // where a schema would say "body must be an object", and the field checks
  // normalise as well as validate (content ids, dates, play counts).
  app.post<{ Body: LogWatchBody }>("/watch", async (request, reply) => {
    if (!request.body || typeof request.body !== "object") {
      return reply.code(400).send({ error: "type and imdbId are required" });
    }

    const body = request.body;

    if (!Object.values(WatchEventType).includes(body.type as WatchEventType)) {
      return reply.code(400).send({ error: "type must be one of: movie, episode" });
    }

    if (typeof body.imdbId !== "string" || !body.imdbId.trim()) {
      return reply.code(400).send({ error: "imdbId is required" });
    }
    const imdbId = normalizeContentId(body.imdbId);
    if (!imdbId) return reply.code(400).send({ error: CONTENT_ID_ERROR });

    if (
      body.seriesImdbId !== undefined &&
      (typeof body.seriesImdbId !== "string" || !body.seriesImdbId.trim())
    ) {
      return reply.code(400).send({ error: "seriesImdbId must be a non-empty string when provided" });
    }
    const seriesImdbId = body.seriesImdbId === undefined ? undefined : normalizeContentId(body.seriesImdbId);
    if (seriesImdbId === null) return reply.code(400).send({ error: CONTENT_ID_ERROR.replace("imdbId", "seriesImdbId") });

    // A client may name the title, for one TMDB can't be asked about.
    if (body.name !== undefined && body.name !== null && typeof body.name !== "string") {
      return reply.code(400).send({ error: "name must be a string when provided" });
    }
    if (body.poster !== undefined && body.poster !== null && typeof body.poster !== "string") {
      return reply.code(400).send({ error: "poster must be a string when provided" });
    }

    if (
      body.season !== undefined &&
      (!Number.isInteger(body.season) || (body.season as number) < 0)
    ) {
      return reply.code(400).send({ error: "season must be a non-negative integer when provided" });
    }

    if (
      body.episode !== undefined &&
      (!Number.isInteger(body.episode) || (body.episode as number) < 0)
    ) {
      return reply.code(400).send({ error: "episode must be a non-negative integer when provided" });
    }

    let watchedAt: Date;
    if (body.watchedAt !== undefined) {
      if (typeof body.watchedAt !== "string") {
        return reply.code(400).send({ error: "watchedAt must be an ISO 8601 string" });
      }
      watchedAt = new Date(body.watchedAt);
      if (Number.isNaN(watchedAt.getTime())) {
        return reply.code(400).send({ error: "watchedAt must be a valid ISO 8601 date" });
      }
    } else {
      watchedAt = new Date();
    }

    const type = body.type as WatchEventType;
    const season = (body.season as number | undefined) ?? null;
    const episode = (body.episode as number | undefined) ?? null;
    const dateUnknown = body.dateUnknown === true;

    // A client's key for one manual write (#1532); every retry of that write
    // sends the same one. Without it the request behaves exactly as before.
    if (
      body.clientWriteId !== undefined &&
      (typeof body.clientWriteId !== "string" || !CLIENT_WRITE_ID_PATTERN.test(body.clientWriteId))
    ) {
      return reply.code(400).send({ error: "clientWriteId must be 8 to 64 characters from A-Z, a-z, 0-9, _ and - when provided" });
    }
    const clientWriteId = body.clientWriteId;

    if (body.note !== undefined && body.note !== null && typeof body.note !== "string") {
      return reply.code(400).send({ error: "note must be a string when provided" });
    }
    if (typeof body.note === "string" && body.note.length > MAX_NOTE_LENGTH) {
      return reply.code(400).send({ error: noteTooLongMessage });
    }
    const note = typeof body.note === "string" ? body.note.trim() || null : undefined;

    // How many plays this is: one, unless an Undo is putting back a row that
    // had been played more than once on its day. Bounded by what the column
    // holds, so a restore never fails on a count the server itself stored.
    if (
      body.plays !== undefined &&
      (!Number.isInteger(body.plays) || (body.plays as number) < 1 || (body.plays as number) > MAX_PLAYS)
    ) {
      return reply.code(400).send({ error: `plays must be an integer from 1 to ${MAX_PLAYS} when provided` });
    }
    const plays = body.plays as number | undefined;

    await rememberClientMetadata(
      type === WatchEventType.movie ? imdbId : (seriesImdbId ?? imdbId),
      type === WatchEventType.movie ? MetadataType.movie : MetadataType.series,
      { name: body.name, poster: body.poster }
    );

    // `clientWriteId`: a manual mark sent again because the first attempt's
    // answer was lost (#1532). The row it keyed is this profile's, so it is
    // answered without counting again — whether or not the date is known, and
    // independently of `replay`, whose 15-minute window can't cover a mark
    // dated long ago. The unique index on (profileId, clientWriteId) makes the
    // same true for two attempts that race: the loser's create is rejected and
    // `recordWatchEvent` finds the row on its retry.
    if (clientWriteId !== undefined) {
      const seen = await prisma.watchEvent.findFirst({
        where: { profileId: requireProfileId(request), clientWriteId },
      });
      if (seen) return reply.code(200).send({ watchEvent: serializeWatchEvent(seen) });
    }

    // `replay: true`: a client sending again a play it couldn't confirm (the
    // TV's scrobble outbox). The first attempt may have been recorded after
    // all, its answer lost; a play of the same title within minutes of this
    // one is that attempt, and is answered without counting it twice.
    if (body.replay === true && !dateUnknown) {
      const repeated = await findWatchBetween(
        requireProfileId(request),
        { type, imdbId, seriesImdbId, season, episode },
        new Date(watchedAt.getTime() - SAME_FINISH_WINDOW_MS),
        new Date(watchedAt.getTime() + SAME_FINISH_WINDOW_MS)
      );
      if (repeated) return reply.code(200).send({ watchEvent: serializeWatchEvent(repeated) });
    }

    const { watchEvent, wasCreated } = await recordWatchEvent({
      type,
      imdbId,
      seriesImdbId,
      season,
      episode,
      watchedAt,
      dateUnknown,
      note,
      plays,
      clientWriteId,
      source: "manual",
      profileId: requireProfileId(request),
      log: request.log,
    });

    return reply.code(wasCreated ? 201 : 200).send({ watchEvent: serializeWatchEvent(watchEvent) });
  });

  // `WatchEvent.id` is a uuid column, so a malformed id is refused by the
  // params schema (BY_EVENT_ID): Postgres would reject it rather than simply
  // match nothing, an unhandled driver error and a 500 where the caller sent a
  // bad request.
  type PatchBody = { note?: unknown; watchedAt?: unknown; dateUnknown?: unknown } | null;
  app.patch<{ Params: { eventId: string }; Body: PatchBody }>("/watch/:eventId", EDIT_OPTIONS, async (request, reply) => {
    const { eventId } = request.params;
    const profileId = requireProfileId(request);
    const body = request.body;
    if (!body || typeof body !== "object" || (body.note === undefined && body.watchedAt === undefined && body.dateUnknown === undefined)) {
      return reply.code(400).send({ error: "Send at least one of note, watchedAt or dateUnknown" });
    }
    if (body.note !== undefined && body.note !== null && typeof body.note !== "string") {
      return reply.code(400).send({ error: "note must be a string or null" });
    }
    if (typeof body.note === "string" && body.note.length > MAX_NOTE_LENGTH) {
      return reply.code(400).send({ error: noteTooLongMessage });
    }
    // Moving a watch (#1303): the same rules as `POST /watch`, plus no future
    // dates — a minute's grace for a client clock a little ahead of ours.
    let watchedAt: Date | undefined;
    if (body.watchedAt !== undefined) {
      if (typeof body.watchedAt !== "string") {
        return reply.code(400).send({ error: "watchedAt must be an ISO 8601 string" });
      }
      watchedAt = new Date(body.watchedAt);
      if (Number.isNaN(watchedAt.getTime())) {
        return reply.code(400).send({ error: "watchedAt must be a valid ISO 8601 date" });
      }
      if (watchedAt.getTime() > Date.now() + 60_000) {
        return reply.code(400).send({ error: "watchedAt can't be in the future" });
      }
    }
    if (body.dateUnknown !== undefined && typeof body.dateUnknown !== "boolean") {
      return reply.code(400).send({ error: "dateUnknown must be a boolean" });
    }
    const dateUnknown = body.dateUnknown;

    const event = await prisma.watchEvent.findFirst({ where: { id: eventId, profileId } });
    if (!event) return reply.code(404).send({ error: "Watch event not found" });

    // Only what was sent changes; `dateUnknown: true` alone leaves `watchedAt` where it is.
    const data: Prisma.WatchEventUpdateInput = {};
    if (body.note !== undefined) data.note = typeof body.note === "string" ? body.note.trim() || null : null;
    if (watchedAt) data.watchedAt = watchedAt;
    if (dateUnknown !== undefined) data.dateUnknown = dateUnknown;

    const dateChanged =
      (watchedAt !== undefined && watchedAt.getTime() !== event.watchedAt.getTime()) ||
      (dateUnknown !== undefined && dateUnknown !== event.dateUnknown);
    if (!dateChanged) {
      const updated = await prisma.watchEvent.update({ where: { id: eventId }, data });
      return { watchEvent: serializeWatchEvent(updated) };
    }

    // A new date is local only: the row keeps its `traktHistoryId`, and
    // nothing is sent to Trakt, which has no way to move a play — only to
    // remove it and add another, which would hand the play a new id the next
    // import doesn't recognise. An episode's move can change which episode
    // the show was last watched at, and when, so its progress is redone in
    // the same transaction.
    try {
      const updated = await prisma.$transaction(async (tx) => {
        const row = await tx.watchEvent.update({ where: { id: eventId }, data });
        if (row.type === "episode" && row.seriesImdbId) {
          await recomputeSeriesProgress(tx, profileId, row.seriesImdbId);
        }
        return row;
      });
      return { watchEvent: serializeWatchEvent(updated) };
    } catch (err: unknown) {
      // `watchevent_dedup_key`: one row per title per day.
      if (isUniqueConstraintError(err)) {
        return reply.code(409).send({ error: "There's already a watch of this on that day" });
      }
      throw err;
    }
  });

  app.delete<{ Params: { eventId: string } }>("/watch/:eventId", BY_EVENT_ID, async (request, reply) => {
    const { eventId } = request.params;
    const profileId = requireProfileId(request);
    try {
      const { traktQueued, unwatched } = await prisma.$transaction(async (tx) => {
        const event = await tx.watchEvent.findFirst({ where: { id: eventId, profileId } });
        if (!event) throw Object.assign(new Error("not found"), { code: "NOT_FOUND" });

        await tx.watchEvent.delete({ where: { id: eventId } });

        if (event.type === "episode" && event.seriesImdbId) {
          await recomputeSeriesProgress(tx, profileId, event.seriesImdbId);
        }
        // Off Trakt too, or the next full import would bring the play back:
        // queued with the delete, so it is retried until Trakt has it. Simkl's
        // and MDBList's imports skip it by the note (#1524).
        return {
          traktQueued: await queueTraktHistoryRemovals(tx, profileId, [event]),
          unwatched: await recordHistoryRemovals(tx, profileId, [event]),
        };
      });
      sendTraktRemovals(profileId, traktQueued, request.log);
      void pushHistoryRemovalsToTrackers(profileId, unwatched, request.log);
      return reply.code(204).send();
    } catch (err: unknown) {
      if (err instanceof Error && (err as NodeJS.ErrnoException).code === "NOT_FOUND") {
        return reply.code(404).send({ error: "Watch event not found" });
      }
      throw err;
    }
  });

  // The history page's "remove everything I picked" (#1132): one request for
  // many rows instead of a delete per row. Scoped like the single delete —
  // this profile's rows only — and one transaction, so the rows and the
  // series progress they feed agree afterwards. `deleted` says how many rows
  // this profile actually lost, which can be fewer than `ids.length` when
  // the list moved between picking and pressing.
  app.post<{ Body: { ids?: unknown } | null }>("/watch/delete", DELETE_MANY_OPTIONS, async (request, reply) => {
    const profileId = requireProfileId(request);
    const body = request.body;
    const ids = body?.ids;
    if (
      !Array.isArray(ids) ||
      ids.length === 0 ||
      ids.length > MAX_BULK_DELETE_IDS ||
      !ids.every((id) => typeof id === "string" && UUID_V4_PATTERN.test(id))
    ) {
      return reply.code(400).send({
        error: `ids must be 1 to ${MAX_BULK_DELETE_IDS} watch event ids`,
      });
    }
    const deleted = await prisma.$transaction(async (tx) => {
      // Looked up before the delete: which rows went decides which series
      // need their progress wound back, and after the delete that is no
      // longer answerable.
      const rows = await tx.watchEvent.findMany({
        where: { id: { in: ids }, profileId },
        select: { id: true, type: true, imdbId: true, seriesImdbId: true, season: true, episode: true, traktHistoryId: true },
      });
      const result = await tx.watchEvent.deleteMany({ where: { id: { in: ids }, profileId } });
      // The single delete's episode rewind, once per series rather than once
      // per row: a bulk pick can carry every episode of a series, and the
      // series' last row is whichever of them the list still holds after the
      // delete — recomputed once, after all the rows are gone.
      const seriesIds = new Set(
        rows
          .filter((row) => row.type === "episode" && row.seriesImdbId != null)
          .map((row) => row.seriesImdbId!)
      );
      for (const seriesImdbId of seriesIds) {
        await recomputeSeriesProgress(tx, profileId, seriesImdbId);
      }
      // As the single delete: the picked plays leave Trakt's history as well.
      return {
        count: result.count,
        traktQueued: await queueTraktHistoryRemovals(tx, profileId, rows),
        unwatched: await recordHistoryRemovals(tx, profileId, rows),
      };
    });
    sendTraktRemovals(profileId, deleted.traktQueued, request.log);
    void pushHistoryRemovalsToTrackers(profileId, deleted.unwatched, request.log);
    return { deleted: deleted.count };
  });

  // Watches that look like one watch recorded more than once — the same
  // evening on two UTC days, an undated mark next to the dated play, a Trakt
  // row next to a webhook's. Same-day copies can't exist (the dedup index), so
  // these are only ever suggestions for the person to confirm.
  app.get("/watch/duplicates", async (request) => listDuplicateGroups(requireProfileId(request)));

  // Merges the groups the person confirmed: `{ groups: [[id, id, …], …] }`.
  app.post<{ Body: { groups?: unknown } | null }>("/watch/duplicates/merge", MERGE_OPTIONS, async (request, reply) => {
    const body = request.body;
    const groups = body?.groups;
    if (
      !Array.isArray(groups) ||
      groups.length === 0 ||
      groups.length > MAX_DUPLICATE_GROUPS ||
      !groups.every(
        (group) =>
          Array.isArray(group) &&
          group.length >= 2 &&
          group.length <= MAX_DUPLICATE_GROUP_SIZE &&
          group.every((id) => typeof id === "string" && UUID_V4_PATTERN.test(id))
      )
    ) {
      return reply.code(400).send({
        error: `groups must be 1 to ${MAX_DUPLICATE_GROUPS} arrays of 2 to ${MAX_DUPLICATE_GROUP_SIZE} watch event ids`,
      });
    }
    try {
      return await mergeDuplicateGroups(requireProfileId(request), groups as string[][]);
    } catch (error) {
      if (error instanceof DuplicateMergeError) return reply.code(409).send({ error: error.message });
      throw error;
    }
  });

  // Everything the profile has watched, once per title, with the latest watch:
  // what a TV needs to badge posters and work out Next Up, in one request
  // rather than paging /watch/history. Episodes are keyed by their series,
  // and `dropped` names the shows hidden from Continue Watching.
  app.get("/watch/state", async (request) => {
    const rows = await prisma.watchEvent.groupBy({
      by: ["type", "imdbId", "seriesImdbId", "season", "episode"],
      where: { profileId: requireProfileId(request) },
      _max: { watchedAt: true },
    });

    const movies = new Map<string, Date>();
    const episodes = new Map<string, { imdbId: string; season: number; episode: number; watchedAt: Date }>();
    for (const row of rows) {
      const watchedAt = row._max.watchedAt;
      if (!watchedAt) continue;
      if (row.type === "movie") {
        const seen = movies.get(row.imdbId);
        if (!seen || seen < watchedAt) movies.set(row.imdbId, watchedAt);
        continue;
      }
      if (row.season == null || row.episode == null) continue;
      const imdbId = row.seriesImdbId || row.imdbId;
      const key = `${imdbId}:${row.season}:${row.episode}`;
      const seen = episodes.get(key);
      if (!seen || seen.watchedAt < watchedAt) {
        episodes.set(key, { imdbId, season: row.season, episode: row.episode, watchedAt });
      }
    }

    const seriesIds = [...new Set([...episodes.values()].map((entry) => entry.imdbId))];
    const [metadata, dropped] = await Promise.all([
      movies.size + seriesIds.length > 0
        ? prisma.metadata.findMany({
            where: {
              OR: [
                { type: "movie", imdbId: { in: [...movies.keys()] } },
                { type: "series", imdbId: { in: seriesIds } },
              ],
            },
            select: { imdbId: true, type: true, name: true, poster: true },
          })
        : [],
      getDroppedSeriesIds(requireProfileId(request), seriesIds),
    ]);
    const metaByKey = new Map(metadata.map((row) => [`${row.type}:${row.imdbId}`, row]));
    const titled = (type: "movie" | "series", imdbId: string) => {
      const meta = metaByKey.get(`${type}:${imdbId}`);
      return { name: meta?.name ?? null, poster: meta?.poster ?? null };
    };

    return {
      movies: [...movies].map(([imdbId, watchedAt]) => ({
        imdbId,
        watchedAt: watchedAt.toISOString(),
        ...titled("movie", imdbId),
      })),
      episodes: [...episodes.values()].map((entry) => ({
        ...entry,
        watchedAt: entry.watchedAt.toISOString(),
        ...titled("series", entry.imdbId),
      })),
      dropped: [...dropped],
    };
  });

  // Every title the profile has ever watched, as bare ids: films by their own
  // id, episodes by their series, plus any series with a progress row (an
  // import can leave one with no watch event behind it). Discover filters its
  // lead and its "unwatched" rails by this, which /watch/history could only
  // answer by paging through the whole of it. One row per title, so it stays
  // small however long the history is.
  app.get("/watch/titles", async (request) => {
    const profileId = requireProfileId(request);
    const [rows, progress] = await Promise.all([
      prisma.watchEvent.groupBy({
        by: ["type", "imdbId", "seriesImdbId"],
        where: { profileId },
      }),
      prisma.seriesProgress.findMany({ where: { profileId }, select: { seriesImdbId: true } }),
    ]);

    const movies = new Set<string>();
    const series = new Set<string>();
    for (const row of rows) {
      if (row.type === "movie") movies.add(row.imdbId);
      else series.add(row.seriesImdbId || row.imdbId);
    }
    for (const row of progress) series.add(row.seriesImdbId);

    return { movies: [...movies], series: [...series] };
  });

  // Unmarks a film: every play of it goes, as "not watched" means on a TV.
  // Episodes have their own route under /series.
  app.delete<{ Params: { imdbId: string } }>("/watch/movie/:imdbId", { schema: { params: stringParams("imdbId") } }, async (request, reply) => {
    const imdbId = request.params.imdbId.trim();
    if (!imdbId) return reply.code(400).send({ error: "imdbId is required" });
    const profileId = requireProfileId(request);
    // One statement that hands back what it removed, so the Trakt plays
    // removed are exactly the rows deleted here, even if a poll links or adds
    // a play while this runs.
    const { traktQueued, unwatched } = await prisma.$transaction(async (tx) => {
      const deleted = await tx.$queryRaw<{ id: string; traktHistoryId: bigint | null }[]>`
        DELETE FROM "WatchEvent"
        WHERE "profileId" = ${profileId}::uuid AND "type" = 'movie'::"WatchEventType" AND "imdbId" = ${imdbId}
        RETURNING "id", "traktHistoryId"`;
      return {
        traktQueued: await queueTraktHistoryRemovals(tx, profileId, deleted),
        unwatched: deleted.length
          ? await recordHistoryRemovals(tx, profileId, [{ type: "movie", imdbId, seriesImdbId: null, season: null, episode: null }])
          : [],
      };
    });
    sendTraktRemovals(profileId, traktQueued, request.log);
    void pushHistoryRemovalsToTrackers(profileId, unwatched, request.log);
    return reply.code(204).send();
  });

  app.get<{
    Querystring: { limit?: string; offset?: string; imdbId?: string; type?: string; q?: string; before?: string; genre?: string };
  }>(
    "/watch/history",
    // A repeated parameter (`?type=a&type=b`) would parse as an array, and a
    // string method called on one was a 500: the schema refuses it first.
    { schema: { querystring: stringQuery("limit", "offset", "imdbId", "type", "q", "before", "genre") } },
    async (request, reply) => {
      const limit = Math.min(Math.max(Number(request.query.limit) || 50, 1), 200);
      const offset = Math.max(Number(request.query.offset) || 0, 0);

      const imdbId = request.query.imdbId?.trim();
      // Filtering here rather than client-side: the client paginates, so a
      // filter applied to the loaded page only searches the rows already
      // fetched and reports "nothing" for a type that's further back.
      //
      // An unrecognised type is rejected rather than ignored, which is what
      // every other route does with one. Silently dropping the filter answers a
      // typo with a full unfiltered page — the caller's mistake looks like data.
      const rawType = request.query.type?.trim();
      if (rawType !== undefined && rawType !== "" && rawType !== "movie" && rawType !== "episode") {
        return reply.code(400).send({ error: "type must be one of: movie, episode" });
      }
      const type = rawType === "movie" || rawType === "episode" ? rawType : undefined;

      // Where the page starts in time: everything strictly before this instant.
      // It is what lets a client open the list at a given month instead of
      // paging through every event since — the offset then counts from there.
      const rawBefore = request.query.before?.trim();
      let before: Date | undefined;
      if (rawBefore) {
        before = new Date(rawBefore);
        if (Number.isNaN(before.getTime())) {
          return reply.code(400).send({ error: "before must be an ISO 8601 date" });
        }
      }

      // A search within history is a search over titles, and an event carries
      // none — the name lives on the metadata row of the film or the series. So
      // the text is resolved to ids first and the events filtered by those.
      const q = request.query.q?.trim();
      if (q && q.length > MAX_HISTORY_QUERY_LENGTH) {
        return reply.code(400).send({ error: `q must be at most ${MAX_HISTORY_QUERY_LENGTH} characters` });
      }
      let matchingIds: string[] | undefined;
      if (q) {
        // One query, over the titles this profile has watched. Matching the
        // whole metadata table first and capping that would drop a watched
        // title whenever enough unwatched ones shared the word — the cap has
        // to fall on the answer, not on the haystack.
        //
        // `%`, `_` and `\` are escaped so they are searched for as typed
        // rather than read as LIKE wildcards.
        const pattern = `%${q.replace(/[\\%_]/g, "\\$&")}%`;
        const matches = await prisma.$queryRaw<{ imdbId: string }[]>(Prisma.sql`
          SELECT m."imdbId"
          FROM "Metadata" m
          WHERE m.name ILIKE ${pattern} ESCAPE '\\'
            AND m.type IN ('movie', 'series')
            AND EXISTS (
              SELECT 1 FROM "WatchEvent" w
              WHERE w."profileId" = ${requireProfileId(request)}::uuid
                AND (w."imdbId" = m."imdbId" OR w."seriesImdbId" = m."imdbId")
            )
          LIMIT ${MAX_HISTORY_QUERY_TITLES}
        `);
        matchingIds = [...new Set(matches.map((m) => m.imdbId))];
        if (matchingIds.length === 0) return { history: [] };
      }

      // Titles of a genre, in the one taxonomy Stats counts genres in: Stats
      // links each genre here, and a filter that knew only the stored spelling
      // would miss the shows filed under "Sci-Fi & Fantasy" that Stats counted
      // as Science Fiction (#1102). Resolved to ids first, like `q`: an event
      // carries no genres, its film's or show's metadata row does.
      const genre = request.query.genre?.trim();
      if (genre && genre.length > MAX_HISTORY_GENRE_LENGTH) {
        return reply.code(400).send({ error: `genre must be at most ${MAX_HISTORY_GENRE_LENGTH} characters` });
      }
      let genreIds: string[] | undefined;
      if (genre) {
        const spellings = storedGenreSpellings(genre);
        const matches = spellings.length === 0 ? [] : await prisma.$queryRaw<{ imdbId: string }[]>(Prisma.sql`
          SELECT m."imdbId"
          FROM "Metadata" m
          WHERE m.type IN ('movie', 'series')
            AND EXISTS (SELECT 1 FROM unnest(m.genres) AS g WHERE lower(g) = ANY(${spellings}::text[]))
            AND EXISTS (
              SELECT 1 FROM "WatchEvent" w
              WHERE w."profileId" = ${requireProfileId(request)}::uuid
                AND (w."imdbId" = m."imdbId" OR w."seriesImdbId" = m."imdbId")
            )
          LIMIT ${MAX_HISTORY_GENRE_TITLES}
        `);
        genreIds = [...new Set(matches.map((m) => m.imdbId))];
        if (genreIds.length === 0) return { history: [] };
      }

      const filters: Prisma.WatchEventWhereInput[] = [];
      if (imdbId) filters.push({ OR: [{ imdbId }, { seriesImdbId: imdbId }] });
      if (matchingIds) filters.push({ OR: [{ imdbId: { in: matchingIds } }, { seriesImdbId: { in: matchingIds } }] });
      if (genreIds) filters.push({ OR: [{ imdbId: { in: genreIds } }, { seriesImdbId: { in: genreIds } }] });

      const events = await prisma.watchEvent.findMany({
        where: {
          profileId: requireProfileId(request),
          ...(type ? { type } : {}),
          ...(before ? { watchedAt: { lt: before } } : {}),
          ...(filters.length > 0 ? { AND: filters } : {}),
        },
        orderBy: { watchedAt: "desc" },
        take: limit,
        skip: offset,
      });

      if (events.length === 0) return { history: [] };

      const movieImdbIds = events.filter((e) => e.type === "movie").map((e) => e.imdbId);
      const seriesImdbIds = events
        .filter((e) => e.type === "episode" && e.seriesImdbId)
        .map((e) => e.seriesImdbId!);
      const allMetadataIds = [...new Set([...movieImdbIds, ...seriesImdbIds])];

      // The profile's own ratings for the titles on this page — the film's, the
      // show's, and any episode's — so a row can show what was thought of it
      // without a request per row.
      // Alongside them, which of the page's plays are firsts (#1306): one
      // query for the page, however many rows it has.
      const [[metadata, ratings], firstPlays] = await Promise.all([
        allMetadataIds.length > 0
          ? Promise.all([
              prisma.metadata.findMany({
                where: { imdbId: { in: allMetadataIds } },
                select: { imdbId: true, type: true, name: true, poster: true, runtime: true },
              }),
              prisma.rating.findMany({
                where: {
                  profileId: requireProfileId(request),
                  imdbId: { in: allMetadataIds },
                  type: { in: ["movie", "series", "episode"] },
                },
                select: { imdbId: true, type: true, season: true, episode: true, rating: true },
              }),
            ])
          : Promise.resolve([[], []] as const),
        firstPlayIds(requireProfileId(request), events),
      ]);

      const metadataByImdbId = new Map(metadata.map((m) => [m.imdbId, m]));
      const ratingByKey = new Map(
        ratings.map((r) => [`${r.type}:${r.imdbId}:${r.season}:${r.episode}`, r.rating])
      );

      const history = events.map((event) => {
        const lookupId =
          event.type === "episode" && event.seriesImdbId ? event.seriesImdbId : event.imdbId;
        const meta = metadataByImdbId.get(lookupId);
        const isEpisode = event.type === "episode";
        return {
          ...serializeWatchEvent(event),
          name: meta?.name ?? null,
          poster: meta?.poster ?? null,
          // Minutes. For an episode this is the show's usual episode length,
          // which is the only runtime the metadata row holds.
          runtime: meta?.runtime ?? null,
          // The rating of the thing this row is a watch of: the film, or this
          // episode. `seriesRating` is the show's, for an episode row.
          rating: isEpisode
            ? (ratingByKey.get(`episode:${lookupId}:${event.season ?? 0}:${event.episode ?? 0}`) ?? null)
            : (ratingByKey.get(`movie:${lookupId}:0:0`) ?? null),
          seriesRating: isEpisode ? (ratingByKey.get(`series:${lookupId}:0:0`) ?? null) : null,
          // Watched before (#1306): this isn't the profile's first play of it.
          rewatch: (firstPlays.get(playKey(event)) ?? event.id) !== event.id,
        };
      });

      return { history };
    }
  );

  /**
   * The months that have history in them, newest first, with a count each.
   *
   * What a "jump to" menu is built from: the list itself is paged 25 rows at a
   * time, so without this the only way to learn that March has anything in it
   * is to scroll there. Months are cut in the caller's time zone (`tz`, an IANA
   * name) so they agree with the day headings the client draws; undated
   * watches belong to no month and are left out.
   */
  app.get<{ Querystring: { tz?: string; type?: string } }>(
    "/watch/history/months",
    { schema: { querystring: stringQuery("tz", "type") } },
    async (request, reply) => {
      const tz = request.query.tz?.trim() || "UTC";
      if (!isTimeZone(tz)) return reply.code(400).send({ error: "tz must be an IANA time zone name" });

      const rawType = request.query.type?.trim();
      if (rawType !== undefined && rawType !== "" && rawType !== "movie" && rawType !== "episode") {
        return reply.code(400).send({ error: "type must be one of: movie, episode" });
      }
      const typeFilter =
        rawType === "movie" || rawType === "episode"
          ? Prisma.sql`AND type = ${rawType}::"WatchEventType"`
          : Prisma.empty;

      const rows = await prisma.$queryRaw<{ month: string; events: number }[]>(Prisma.sql`
        SELECT
          to_char(date_trunc('month', "watchedAt" AT TIME ZONE ${tz}), 'YYYY-MM') AS month,
          COUNT(*)::int AS events
        FROM "WatchEvent"
        WHERE "profileId" = ${requireProfileId(request)}::uuid AND NOT "dateUnknown" ${typeFilter}
        GROUP BY 1
        ORDER BY 1 DESC
      `);

      return { months: rows.map((row) => ({ month: row.month, events: Number(row.events) })) };
    }
  );

  app.get("/watch/stats", async (request) => {
    const profileId = requireProfileId(request);
    const weekAgo = new Date(Date.now() - 7 * 24 * 60 * 60 * 1000);
    const [movieAgg, episodeAgg, playsThisWeek, runtimeStats] = await Promise.all([
      prisma.watchEvent.aggregate({
        where: { profileId, type: "movie" },
        _count: true,
        _sum: { plays: true },
      }),
      prisma.watchEvent.aggregate({
        where: { profileId, type: "episode", ...NOT_SPECIAL },
        _count: true,
        _sum: { plays: true },
      }),
      prisma.watchEvent.count({
        where: { profileId, dateUnknown: false, watchedAt: { gte: weekAgo }, ...NOT_SPECIAL },
      }),
      // Totalled in Postgres (#1316): the events stay in the database rather
      // than loading every one of them to add run times up in Node. Each
      // event joins the one metadata row for the thing watched — a movie to
      // its movie row, an episode to its series row, whose runtime is the
      // show's usual episode length — so a title with both a movie and a
      // series row is not counted twice, and an event whose row has no
      // runtime adds nothing.
      prisma.$queryRaw<RuntimeStatsRow[]>(Prisma.sql`
        SELECT COALESCE(SUM(m.runtime * e.plays), 0) AS total_runtime_minutes
        FROM "WatchEvent" e
        JOIN "Metadata" m
          ON m."imdbId" = CASE WHEN e.type = 'episode' THEN e."seriesImdbId" ELSE e."imdbId" END
         AND m.type = CASE WHEN e.type = 'episode' THEN 'series'::"MetadataType" ELSE 'movie'::"MetadataType" END
        WHERE e."profileId" = ${profileId}::uuid AND e.${NOT_SPECIAL_SQL}
      `),
    ]);

    return {
      totalMovies: movieAgg._count,
      totalEpisodes: episodeAgg._count,
      totalPlays: (movieAgg._sum.plays ?? 0) + (episodeAgg._sum.plays ?? 0),
      playsThisWeek,
      totalRuntimeMinutes: Number(runtimeStats[0]?.total_runtime_minutes ?? 0),
    };
  });

  /**
   * When the profile watches: plays by weekday (Monday first) and by hour of
   * day, in the caller's time zone (`tz`, an IANA name). A missing or unknown
   * zone falls back to UTC rather than failing, and the answer names the zone
   * it used. Undated watches have no weekday or hour and are left out.
   */
  // `tz` falls back to UTC rather than being refused, so it is declared without rules.
  const patternOptions = { schema: { querystring: parsedFields("tz") } };
  app.get<{ Querystring: { tz?: unknown } }>("/watch/stats/pattern", patternOptions, async (request) => {
    const timeZone = patternTimeZone(request.query.tz);

    // One pass, at most 7 × 24 rows: each (weekday, hour) cell, which Node
    // then folds into the two series.
    const rows = await prisma.$queryRaw<WatchPatternRow[]>(Prisma.sql`
      WITH local_watches AS (
        SELECT "watchedAt" AT TIME ZONE ${timeZone} AS local_at, plays
        FROM "WatchEvent"
        WHERE "profileId" = ${requireProfileId(request)}::uuid AND NOT "dateUnknown" AND ${NOT_SPECIAL_SQL}
      )
      SELECT
        EXTRACT(ISODOW FROM local_at)::int AS weekday,
        EXTRACT(HOUR FROM local_at)::int AS hour,
        SUM(plays) AS plays
      FROM local_watches
      GROUP BY 1, 2
    `);

    const weekdays = Array.from({ length: 7 }, () => 0);
    const hours = Array.from({ length: 24 }, () => 0);
    for (const row of rows) {
      const weekday = Number(row.weekday);
      const hour = Number(row.hour);
      const plays = Number(row.plays);
      if (weekday >= 1 && weekday <= 7) weekdays[weekday - 1]! += plays;
      if (hour >= 0 && hour <= 23) hours[hour]! += plays;
    }

    return { weekdays, hours, timeZone };
  });

  app.get("/watch/stats/detailed", async (request) => {
    const profileId = requireProfileId(request);
    const twelveMonthsAgo = new Date();
    twelveMonthsAgo.setUTCMonth(twelveMonthsAgo.getUTCMonth() - 12);
    twelveMonthsAgo.setUTCDate(1);
    twelveMonthsAgo.setUTCHours(0, 0, 0, 0);

    // Everything here is aggregated in Postgres rather than in Node: the inputs
    // (every event in the window, every distinct title ever watched) grow without
    // bound with watch history, but the outputs are fixed-size — 12 monthly
    // buckets, 15 genres, 10 titles, 10 networks. Two round trips: the
    // streaks and months from the events, everything that needs a metadata
    // row in the second.
    const [eventStats, metadataStats] = await Promise.all([
      prisma.$queryRaw<EventStatsRow[]>(Prisma.sql`
        WITH distinct_days AS (
          SELECT DISTINCT DATE("watchedAt" AT TIME ZONE 'UTC') AS day
          FROM "WatchEvent"
          WHERE "profileId" = ${profileId}::uuid AND ${NOT_SPECIAL_SQL}
        ),
        grouped AS (
          SELECT day, day - (ROW_NUMBER() OVER (ORDER BY day))::int * INTERVAL '1 day' AS grp
          FROM distinct_days
        ),
        run_lengths AS (
          SELECT grp, COUNT(*) AS streak_len, MAX(day) AS streak_end
          FROM grouped
          GROUP BY grp
        ),
        monthly AS (
          SELECT
            to_char(date_trunc('month', "watchedAt" AT TIME ZONE 'UTC'), 'YYYY-MM') AS month,
            COALESCE(SUM(plays) FILTER (WHERE type = 'movie'), 0)::int AS movies,
            COALESCE(SUM(plays) FILTER (WHERE type <> 'movie'), 0)::int AS episodes
          FROM "WatchEvent"
          WHERE "profileId" = ${profileId}::uuid AND "watchedAt" >= ${twelveMonthsAgo} AND ${NOT_SPECIAL_SQL}
          GROUP BY 1
        )
        SELECT
          COALESCE((SELECT MAX(streak_len) FROM run_lengths), 0) AS longest_streak,
          COALESCE((SELECT streak_len FROM run_lengths WHERE streak_end = (now() AT TIME ZONE 'UTC')::date), 0) AS current_streak,
          COALESCE((SELECT json_agg(m) FROM monthly m), '[]'::json) AS monthly
      `),
      // Joined on imdbId alone (not imdbId + type) to match the historical
      // behaviour: a title with both a movie and a series metadata row
      // contributes both to the genre histogram and to the top-rated list.
      // The networks join the series row only: a network is a show's.
      prisma.$queryRaw<MetadataStatsRow[]>(Prisma.sql`
        WITH watched AS (
          SELECT DISTINCT "imdbId" AS imdb_id
          FROM "WatchEvent"
          WHERE "profileId" = ${profileId}::uuid AND type = 'movie'
          UNION
          SELECT DISTINCT "seriesImdbId"
          FROM "WatchEvent"
          WHERE "profileId" = ${profileId}::uuid AND type = 'episode' AND "seriesImdbId" IS NOT NULL AND ${NOT_SPECIAL_SQL}
        ),
        watched_metadata AS (
          SELECT m."imdbId", m.name, m.type, m.rating, m.poster, m.genres
          FROM watched w
          JOIN "Metadata" m ON m."imdbId" = w.imdb_id
        ),
        genre_counts AS (
          SELECT genre, COUNT(*)::int AS count
          FROM watched_metadata wm, unnest(wm.genres) AS genre
          GROUP BY genre
          ORDER BY count DESC, genre ASC
          LIMIT 15
        ),
        top_rated AS (
          SELECT "imdbId", name, type, rating, poster
          FROM watched_metadata
          WHERE rating IS NOT NULL
          ORDER BY rating DESC, "imdbId" ASC
          LIMIT 10
        ),
        -- Top networks (#1317): every watched show, its episode plays, and
        -- the network on its series row. A show whose row has no network yet
        -- (filled only once its details have been fetched) is still a
        -- watched show: it counts towards the coverage total.
        watched_shows AS (
          SELECT
            s.series_id,
            s.episodes,
            NULLIF(BTRIM(m.network), '') AS network
          FROM (
            SELECT "seriesImdbId" AS series_id, SUM(plays) AS episodes
            FROM "WatchEvent"
            WHERE "profileId" = ${profileId}::uuid AND type = 'episode' AND "seriesImdbId" IS NOT NULL AND ${NOT_SPECIAL_SQL}
            GROUP BY "seriesImdbId"
          ) s
          LEFT JOIN "Metadata" m ON m."imdbId" = s.series_id AND m.type = 'series'
        ),
        network_counts AS (
          SELECT network, COUNT(*)::int AS shows, SUM(episodes)::int AS episodes
          FROM watched_shows
          WHERE network IS NOT NULL
          GROUP BY network
          ORDER BY episodes DESC, network ASC
          LIMIT 10
        )
        SELECT
          COALESCE((
            SELECT json_agg(
              json_build_object('network', network, 'shows', shows, 'episodes', episodes)
              ORDER BY episodes DESC, network ASC
            )
            FROM network_counts
          ), '[]'::json) AS top_networks,
          (
            SELECT json_build_object(
              'known', COUNT(*) FILTER (WHERE network IS NOT NULL),
              'total', COUNT(*)
            )
            FROM watched_shows
          ) AS network_coverage,
          COALESCE((
            SELECT json_agg(json_build_object('genre', genre, 'count', count) ORDER BY count DESC, genre ASC)
            FROM genre_counts
          ), '[]'::json) AS genres,
          COALESCE((
            SELECT json_agg(
              json_build_object('imdbId', "imdbId", 'name', name, 'type', type, 'rating', rating, 'poster', poster)
              ORDER BY rating DESC, "imdbId" ASC
            )
            FROM top_rated
          ), '[]'::json) AS top_rated
      `),
    ]);

    const monthlyMap = new Map(
      (eventStats[0]?.monthly ?? []).map((row) => [
        row.month,
        { movies: row.movies, episodes: row.episodes },
      ])
    );

    const monthly: { month: string; movies: number; episodes: number }[] = [];
    const now = new Date();
    for (let i = 11; i >= 0; i--) {
      const d = new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth() - i, 1));
      const key = `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, "0")}`;
      const entry = monthlyMap.get(key) ?? { movies: 0, episodes: 0 };
      monthly.push({ month: key, ...entry });
    }

    return {
      monthly,
      genreDistribution: metadataStats[0]?.genres ?? [],
      currentStreak: Number(eventStats[0]?.current_streak ?? 0),
      longestStreak: Number(eventStats[0]?.longest_streak ?? 0),
      topRated: metadataStats[0]?.top_rated ?? [],
      topNetworks: metadataStats[0]?.top_networks ?? [],
      networkCoverage: {
        known: Number(metadataStats[0]?.network_coverage?.known ?? 0),
        total: Number(metadataStats[0]?.network_coverage?.total ?? 0),
      },
    };
  });

  app.get<{ Params: { year: string } }>("/watch/stats/year/:year", { schema: { params: stringParams("year") } }, async (request, reply) => {
    const profileId = requireProfileId(request);
    if (!/^\d{4}$/.test(request.params.year)) {
      return reply.code(400).send({ error: "year must be a valid 4-digit year" });
    }
    const year = Number(request.params.year);
    if (year < 1900) {
      return reply.code(400).send({ error: "year must be a valid 4-digit year" });
    }

    const yearStart = new Date(Date.UTC(year, 0, 1));
    const yearEnd = new Date(Date.UTC(year + 1, 0, 1));

    const [events, topRatings] = await Promise.all([
      prisma.watchEvent.findMany({
        where: { profileId, watchedAt: { gte: yearStart, lt: yearEnd }, ...NOT_SPECIAL },
        select: { type: true, imdbId: true, seriesImdbId: true, watchedAt: true, plays: true },
      }),
      prisma.rating.findMany({
        where: { profileId, ratedAt: { gte: yearStart, lt: yearEnd }, type: { in: ["movie", "series"] } },
        orderBy: { rating: "desc" },
        take: 10,
        select: { imdbId: true, type: true, rating: true },
      }),
    ]);

    const totalMovies = events.filter((e) => e.type === "movie").reduce((sum, e) => sum + e.plays, 0);
    const totalEpisodes = events.filter((e) => e.type === "episode").reduce((sum, e) => sum + e.plays, 0);

    const movieImdbIds = events.filter((e) => e.type === "movie").map((e) => e.imdbId);
    const seriesImdbIds = events
      .filter((e) => e.type === "episode" && e.seriesImdbId)
      .map((e) => e.seriesImdbId!);
    const ratingImdbIds = topRatings.map((r) => r.imdbId);
    const allMetadataIds = [...new Set([...movieImdbIds, ...seriesImdbIds, ...ratingImdbIds])];

    const metadata =
      allMetadataIds.length > 0
        ? await prisma.metadata.findMany({
            where: { imdbId: { in: allMetadataIds } },
            select: { imdbId: true, name: true, type: true, poster: true, genres: true, runtime: true },
          })
        : [];
    const metadataByImdbId = new Map(metadata.map((m) => [m.imdbId, m]));

    let totalRuntimeMinutes = 0;
    const genreCounts = new Map<string, number>();
    for (const event of events) {
      const lookupId = event.type === "episode" && event.seriesImdbId ? event.seriesImdbId : event.imdbId;
      const meta = metadataByImdbId.get(lookupId);
      if (!meta) continue;
      if (meta.runtime) totalRuntimeMinutes += meta.runtime * event.plays;
      for (const genre of meta.genres) {
        genreCounts.set(genre, (genreCounts.get(genre) ?? 0) + event.plays);
      }
    }
    const topGenres = [...genreCounts.entries()]
      .sort((a, b) => b[1] - a[1])
      .slice(0, 5)
      .map(([genre, count]) => ({ genre, count }));

    const monthCounts = new Map<number, number>();
    for (const event of events) {
      const month = event.watchedAt.getUTCMonth();
      monthCounts.set(month, (monthCounts.get(month) ?? 0) + event.plays);
    }
    let busiestMonth: number | null = null;
    let busiestMonthCount = 0;
    for (const [month, count] of monthCounts.entries()) {
      if (count > busiestMonthCount) {
        busiestMonth = month;
        busiestMonthCount = count;
      }
    }

    // What the year was actually spent on: plays per title, episodes counted
    // under their show. The page leads with this artwork, so it is the titles
    // watched — not the titles rated, which is a different and smaller set.
    const playsByTitle = new Map<string, number>();
    for (const event of events) {
      const lookupId = event.type === "episode" && event.seriesImdbId ? event.seriesImdbId : event.imdbId;
      playsByTitle.set(lookupId, (playsByTitle.get(lookupId) ?? 0) + event.plays);
    }
    const mostWatched = [...playsByTitle.entries()]
      .flatMap(([imdbId, plays]) => {
        const meta = metadataByImdbId.get(imdbId);
        // A title with no metadata yet has no name or poster to show.
        return meta && (meta.type === "movie" || meta.type === "series")
          ? [{ imdbId, type: meta.type, name: meta.name, poster: meta.poster, plays }]
          : [];
      })
      .sort((a, b) => b.plays - a.plays || a.imdbId.localeCompare(b.imdbId))
      .slice(0, MOST_WATCHED_LIMIT);

    const topRated = topRatings.map((r) => {
      const meta = metadataByImdbId.get(r.imdbId);
      return {
        imdbId: r.imdbId,
        type: r.type,
        name: meta?.name ?? null,
        poster: meta?.poster ?? null,
        rating: r.rating,
      };
    });

    return {
      year,
      totalMovies,
      totalEpisodes,
      totalRuntimeMinutes,
      topGenres,
      topRated,
      mostWatched,
      busiestMonth,
      busiestMonthCount,
    };
  });
};

export default watchRoutes;
