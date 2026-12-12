import type { FastifyPluginAsync } from "fastify";
import { getTmdb } from "../lib/tmdb-client.js";
import { getLanguageSetting } from "../lib/settings.js";
import { personCache } from "../lib/cache.js";
import { coalesce } from "../lib/coalesce.js";
import { stringParams } from "../lib/request-schema.js";

// A person and their filmography (#1300), for the person view a cast member
// opens. Profile-agnostic, like the rest of the TMDB metadata routes.
const personRoutes: FastifyPluginAsync = async (app) => {
  app.get<{ Params: { tmdbId: string } }>(
    "/person/:tmdbId",
    // A cold person is a fan-out of IMDb-id lookups, so it is held to the same
    // rate as the builder's TMDB search.
    { schema: { params: stringParams("tmdbId") }, config: { rateLimit: { max: 60, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const raw = request.params.tmdbId.trim();
      const tmdbId = /^\d{1,10}$/.test(raw) ? Number(raw) : NaN;
      if (!Number.isSafeInteger(tmdbId) || tmdbId < 1) {
        return reply.code(400).send({ error: "tmdbId must be a positive integer" });
      }

      const key = `person:${await getLanguageSetting()}:${tmdbId}`;
      const cached = personCache.get(key);
      if (cached) return { person: cached.person };

      // No key surfaces as 503 `tmdb_not_configured` from the app's error handler.
      const tmdb = await getTmdb();
      try {
        const person = await coalesce(key, async () => {
          const found = await tmdb.getPerson(tmdbId);
          personCache.set(key, { person: found });
          return found;
        });
        return { person };
      } catch (error) {
        // Matched by name and status rather than `instanceof`, like
        // `isTmdbNotConfiguredError`, so it holds across module copies.
        if (error instanceof Error && error.name === "TmdbHttpError" && (error as { status?: unknown }).status === 404) {
          return reply.code(404).send({ error: "Person not found" });
        }
        request.log.warn({ err: error, tmdbId }, "TMDB person fetch failed");
        return reply.code(502).send({ error: "TMDB didn't answer. Try again in a moment." });
      }
    }
  );
};

export default personRoutes;
