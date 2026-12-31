import { MetadataType } from "@prisma/client";
import type { FastifyPluginAsync } from "fastify";
import { prisma } from "../lib/prisma.js";
import { isRecordNotFoundError } from "../lib/prisma-tolerant.js";
import { resolveProfile } from "../lib/profile.js";
import { MAX_EPISODE, MAX_NOTE_LENGTH, MAX_SEASON, MAX_TITLE_ID_LENGTH } from "../lib/import-validation.js";
import { requireProfileId } from "../lib/request-profile.js";
import { nullable } from "../lib/request-schema.js";

// The schemas below say what each request carries (#1434). The enum's failure
// reads "type must be one of: movie, series, season, episode", as before. The
// rules that depend on another field (a season or episode only where the type
// uses one) and the rating's range stay in the handlers, with their own
// sentences.
const RATING_TYPES = ["movie", "series", "season", "episode"] as const;

type RatingBody = {
  imdbId: string;
  type: MetadataType;
  rating: number;
  season?: unknown;
  episode?: unknown;
  note?: string | null;
};
const ratingBodySchema = {
  type: "object",
  required: ["imdbId", "type", "rating"],
  properties: {
    imdbId: { type: "string", maxLength: MAX_TITLE_ID_LENGTH },
    type: { type: "string", enum: RATING_TYPES },
    rating: { type: "number" },
    note: nullable({ maxLength: MAX_NOTE_LENGTH }, "string"),
  },
} as const;

type RatingParams = { type: MetadataType; imdbId: string };
const ratingParamsSchema = {
  type: "object",
  required: ["type", "imdbId"],
  properties: { type: { type: "string", enum: RATING_TYPES }, imdbId: { type: "string" } },
} as const;

type LocationQuery = { season?: string; episode?: string };
const locationQuerySchema = {
  type: "object",
  properties: { season: { type: "string" }, episode: { type: "string" } },
} as const;

type RatingsListQuery = { type?: MetadataType; limit?: string; offset?: string; imdbId?: string };
const ratingsListQuerySchema = {
  type: "object",
  properties: {
    type: { type: "string", enum: RATING_TYPES },
    limit: { type: "string" },
    offset: { type: "string" },
    imdbId: { type: "string" },
  },
} as const;

/**
 * Which of the season/episode columns a rating type actually uses. A season
 * rating is located by its season alone; movie and series ratings by neither,
 * and both pin the unused columns to 0 the way the column defaults do.
 *
 * Season 0 is Specials — a real season a self-hoster can rate — which is why
 * `season` is its own type rather than a series rating carrying a season
 * number: (series, 0, 0) is already the key the show's own rating uses.
 */
const locateRating = (type: MetadataType, season: number, episode: number) => ({
  season: type === "season" || type === "episode" ? season : 0,
  episode: type === "episode" ? episode : 0,
});

/**
 * Rejects a season/episode a rating type needs but hasn't been given.
 *
 * Every handler has to run this, not just the writer: reading or deleting
 * `/ratings/season/tt2` with no `season` used to coerce the missing number to
 * 0, which is Specials — so an omitted parameter silently answered with, or
 * deleted, a real rating for a different thing. The bounds are the columns'
 * own, so a number too large to store is a 400 rather than a failed insert.
 */
const invalidLocation = (type: MetadataType, season: unknown, episode: unknown): string | null => {
  const bounded = (value: unknown, max: number) =>
    Number.isInteger(value) && (value as number) >= 0 && (value as number) <= max;

  if ((type === "season" || type === "episode") && !bounded(season, MAX_SEASON)) {
    return `season must be an integer between 0 and ${MAX_SEASON} when type is ${type}`;
  }
  if (type === "episode" && !bounded(episode, MAX_EPISODE)) {
    return `episode must be an integer between 0 and ${MAX_EPISODE} when type is episode`;
  }
  return null;
};

/**
 * The most ratings one title's read answers with: more episodes than any show
 * has, so nothing real is left out, while one made up to hold a rating for
 * every possible season and episode can't fill the server's memory.
 */
const MAX_TITLE_RATINGS = 20_000;

/** `?season=2` → `2`; absent or unparseable → `null`, which never validates. */
const numericQuery = (raw: string | undefined): number | null => {
  if (raw === undefined || raw.trim() === "") return null;
  const parsed = Number(raw);
  return Number.isFinite(parsed) ? parsed : null;
};

const ratingsRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  app.post<{ Body: RatingBody }>("/ratings", { schema: { body: ratingBodySchema } }, async (request, reply) => {
    const body = request.body;
    const imdbId = body.imdbId.trim();
    if (!imdbId) return reply.code(400).send({ error: "imdbId is required" });
    const type = body.type;

    const locationError = invalidLocation(type, body.season, body.episode);
    if (locationError) return reply.code(400).send({ error: locationError });
    const { season, episode } = locateRating(type, body.season as number, body.episode as number);

    const rating = body.rating;
    if (rating < 1 || rating > 10) {
      return reply.code(400).send({ error: "rating must be a number between 1 and 10" });
    }

    const note = typeof body.note === "string" ? body.note.trim() || null : undefined;

    const roundedRating = Math.round(rating * 10) / 10;
    const profileId = requireProfileId(request);
    const ratedAt = new Date();
    const row = await prisma.rating.upsert({
      where: { profileId_type_imdbId_season_episode: { profileId, type, imdbId, season, episode } },
      create: { profileId, type, imdbId, season, episode, rating: roundedRating, ratedAt, note: note ?? null },
      update: { rating: roundedRating, ratedAt, ...(note !== undefined ? { note } : {}) },
    });

    return reply.code(200).send({ rating: toRatingPayload(row) });
  });

  app.get<{ Params: RatingParams; Querystring: LocationQuery }>(
    "/ratings/:type/:imdbId",
    { schema: { params: ratingParamsSchema, querystring: locationQuerySchema } },
    async (request, reply) => {
      const { type, imdbId } = request.params;
      const queriedSeason = numericQuery(request.query.season);
      const queriedEpisode = numericQuery(request.query.episode);
      const locationError = invalidLocation(type, queriedSeason, queriedEpisode);
      if (locationError) return reply.code(400).send({ error: locationError });
      const { season, episode } = locateRating(type, queriedSeason as number, queriedEpisode as number);

      const row = await prisma.rating.findUnique({
        where: {
          profileId_type_imdbId_season_episode: { profileId: requireProfileId(request), type, imdbId, season, episode },
        },
      });
      if (!row) return reply.code(404).send({ error: "No rating found" });

      return { rating: toRatingPayload(row) };
    }
  );

  app.delete<{ Params: RatingParams; Querystring: LocationQuery }>(
    "/ratings/:type/:imdbId",
    { schema: { params: ratingParamsSchema, querystring: locationQuerySchema } },
    async (request, reply) => {
      const { type, imdbId } = request.params;
      const queriedSeason = numericQuery(request.query.season);
      const queriedEpisode = numericQuery(request.query.episode);
      const locationError = invalidLocation(type, queriedSeason, queriedEpisode);
      if (locationError) return reply.code(400).send({ error: locationError });
      const { season, episode } = locateRating(type, queriedSeason as number, queriedEpisode as number);

      try {
        await prisma.rating.delete({
          where: {
            profileId_type_imdbId_season_episode: { profileId: requireProfileId(request), type, imdbId, season, episode },
          },
        });
      } catch (error) {
        // Deleting a rating that isn't there is a no-op; any other failure is real.
        if (!isRecordNotFoundError(error)) throw error;
      }

      return reply.code(204).send();
    }
  );

  app.get<{ Querystring: RatingsListQuery }>(
    "/ratings",
    { schema: { querystring: ratingsListQuerySchema } },
    async (request) => {
      const typeFilter = request.query.type;
      const imdbId = request.query.imdbId?.trim();
      // A page past the first, for a caller that wants every rating of a kind
      // (the Shelf's "My rating" sort). Like `limit`, a value that isn't a
      // non-negative number is ignored rather than refused.
      const offset = Math.floor(Math.max(Number(request.query.offset) || 0, 0));

      const rows = await prisma.rating.findMany({
        where: {
          profileId: requireProfileId(request),
          ...(typeFilter ? { type: typeFilter } : {}),
          ...(imdbId ? { imdbId } : {}),
        },
        // The rest of the primary key breaks ties, so two pages never share
        // (or both skip) ratings written in the same instant.
        orderBy: [{ updatedAt: "desc" }, { type: "asc" }, { imdbId: "asc" }, { season: "asc" }, { episode: "asc" }],
        // Filtering by title returns every rating for it — the series, its
        // seasons and its episodes — because the seasons panel draws them all
        // at once and a `limit` would silently blank the oldest-rated episodes
        // of a long-running show. MAX_TITLE_RATINGS is above any show's own
        // episode count; the unfiltered list stays capped.
        ...(imdbId
          ? { take: MAX_TITLE_RATINGS }
          : { take: Math.min(Math.max(Number(request.query.limit) || 50, 1), 200), ...(offset ? { skip: offset } : {}) }),
      });

      return { ratings: rows.map(toRatingPayload) };
    }
  );
};

const toRatingPayload = (row: {
  imdbId: string;
  type: MetadataType;
  season: number;
  episode: number;
  rating: number;
  note: string | null;
  ratedAt: Date;
}) => ({
  imdbId: row.imdbId,
  type: row.type,
  season: row.type === "season" || row.type === "episode" ? row.season : undefined,
  episode: row.type === "episode" ? row.episode : undefined,
  rating: row.rating,
  note: row.note,
  ratedAt: row.ratedAt.toISOString(),
});

export default ratingsRoutes;
