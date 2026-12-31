import { rpdbKeyFor } from "../lib/rpdb.js";
import type { FastifyPluginAsync } from "fastify";
import type { EpisodesResponse, SeasonsResponse } from "@fetch/shared";
import { requireAdmin } from "../lib/request-auth.js";
import { prisma } from "../lib/prisma.js";
import { getTmdb } from "../lib/tmdb-client.js";
import { rethrowIfTmdbNotConfigured } from "../lib/tmdb-errors.js";
import { markDeprecated } from "../lib/deprecation.js";
import { upsertMetadata, syncMetadata, METADATA_FRESHNESS_MS } from "../lib/metadata.js";
import { getOmdbApiKey, fetchOmdbRatings, upsertOmdbRatings } from "../lib/omdb.js";
import { getMetadataType } from "../lib/types.js";
import {
  EMPTY_PROVIDERS,
  loadCast,
  loadCollection,
  loadEpisodes,
  loadLogo,
  loadMeta,
  loadNextEpisode,
  loadProviders,
  loadSeasons,
  loadSpecials,
  loadVideos,
} from "../lib/detail.js";
import { loadRecommendations } from "../lib/recommendations.js";
import { droppedSeriesKey } from "../lib/dropped-shows.js";
import { resolveProfile } from "../lib/profile.js";
import { ownerForRequest } from "../lib/integration-owner.js";
import { requireProfileId } from "../lib/request-profile.js";
import { stringParams, stringQuery } from "../lib/request-schema.js";

type TitleType = "movie" | "series";
const TITLE_TYPES: TitleType[] = ["movie", "series"];

/**
 * `/meta/:type/:imdbId`. The type is refused as it always was ("type must be
 * one of: movie, series"); a blank id is the handler's to refuse, since a
 * pattern's message would word it differently.
 */
const titleParamsSchema = {
  type: "object",
  required: ["type", "imdbId"],
  properties: { type: { type: "string", enum: TITLE_TYPES }, imdbId: { type: "string" } },
} as const;

/** Types only: the handler keeps its own "is required" and "must be one of" answers. */
const syncBodySchema = {
  type: "object",
  properties: { imdbId: { type: "string" }, type: { type: "string" } },
} as const;

/** Resolves to `fallback` instead of rejecting, for the bundle's optional sections. */
const settled = <T,>(work: Promise<T>, fallback: T): Promise<T> => work.catch(() => fallback);

/** How long the detail bundle waits on "More like this" before answering without it. */
const RECOMMENDATIONS_GRACE_MS = 250;
/** The same for a film's franchise, which is a fan-out like the rail when not cached. */
const COLLECTION_GRACE_MS = 250;

const withGrace = <T,>(work: Promise<T>, ms: number): Promise<T | undefined> =>
  Promise.race([
    work,
    new Promise<undefined>((resolve) => {
      setTimeout(() => resolve(undefined), ms).unref();
    }),
  ]);

const metadataRoutes: FastifyPluginAsync = async (app) => {
  app.get<{ Params: { type: TitleType; imdbId: string } }>(
    "/meta/:type/:imdbId",
    { schema: { params: titleParamsSchema } },
    async (request, reply) => {
      const { type } = request.params;

      const imdbId = request.params.imdbId.trim();
      if (!imdbId) {
        return reply.code(400).send({ error: "imdbId is required" });
      }

      try {
        const meta = await loadMeta(type, imdbId, await rpdbKeyFor(request), request.log);
        if (!meta) return reply.code(404).send({ error: "Metadata not found" });
        return meta;
      } catch (error) {
        rethrowIfTmdbNotConfigured(error);
        request.log.error(error, "Metadata fetch failed");
        return reply.code(500).send({ error: "Metadata fetch failed" });
      }
    }
  );

  app.get<{ Params: { type: string; imdbId: string } }>(
    "/meta/:type/:imdbId/cast",
    // Checked by hand, so the 400 for a bad type carries the deprecation headers too.
    { schema: { params: stringParams("type", "imdbId") } },
    async (request, reply) => {
      // The detail panel's bundle route returns the cast with everything else it
      // needs, so nothing in this repository calls this route any more; api.md
      // still documents it, so it answers with deprecation headers (lib/deprecation.ts).
      markDeprecated(reply);
      const type = getMetadataType(request.params.type);
      if (!type) return reply.code(400).send({ error: "type must be one of: movie, series" });

      return loadCast(type, request.params.imdbId.trim(), request.log);
    }
  );

  app.get<{ Params: { imdbId: string } }>(
    "/meta/series/:imdbId/seasons",
    { schema: { params: stringParams("imdbId") } },
    async (request): Promise<SeasonsResponse> => {
      return { seasons: await loadSeasons(request.params.imdbId.trim(), request.log) };
    }
  );

  app.get<{ Params: { imdbId: string; seasonNumber: string } }>(
    "/meta/series/:imdbId/season/:seasonNumber/episodes",
    { schema: { params: stringParams("imdbId", "seasonNumber") } },
    async (request, reply) => {
      const imdbId = request.params.imdbId.trim();
      const seasonNumber = Number(request.params.seasonNumber);
      // Season 0 is the specials (#1308), listed in the title panel's own section.
      if (!Number.isInteger(seasonNumber) || seasonNumber < 0) {
        return reply.code(400).send({ error: "seasonNumber must be a non-negative integer" });
      }

      const body: EpisodesResponse = { episodes: await loadEpisodes(imdbId, seasonNumber, request.log) };
      return body;
    }
  );

  app.get<{ Params: { type: string; imdbId: string } }>(
    "/meta/:type/:imdbId/providers",
    // An unknown type answers with no providers rather than a 400, as it always has.
    { schema: { params: stringParams("type", "imdbId") } },
    async (request) => {
      const type = getMetadataType(request.params.type);
      if (!type) return { providers: EMPTY_PROVIDERS };
      return {
        providers: await loadProviders(type, request.params.imdbId.trim(), await ownerForRequest(request), request.log),
      };
    }
  );

  // A title's trailers (#1093). Asked by the panel after the bundle, and only
  // drawn as a button: nothing from YouTube loads until it is pressed.
  app.get<{ Params: { type: TitleType; imdbId: string } }>(
    "/meta/:type/:imdbId/videos",
    { schema: { params: titleParamsSchema } },
    async (request, reply) => {
      const { type } = request.params;
      const imdbId = request.params.imdbId.trim();
      if (!imdbId) return reply.code(400).send({ error: "imdbId is required" });
      return { videos: await settled(loadVideos(type, imdbId, request.log), []) };
    }
  );

  // A film's franchise (#1015). The bundle carries it when it is quick; when
  // it isn't, the bundle says `collectionPending` and the panel asks here.
  app.get<{ Params: { imdbId: string } }>(
    "/meta/movie/:imdbId/collection",
    { schema: { params: stringParams("imdbId") }, config: { rateLimit: { max: 60, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const imdbId = request.params.imdbId.trim();
      if (!imdbId) return reply.code(400).send({ error: "imdbId is required" });
      return { collection: await settled(loadCollection(imdbId, request.log), null) };
    }
  );

  // Everything the detail panel needs, in one round trip.
  //
  // Opening a title used to cost six parallel requests — meta, cast, providers,
  // recommendations, and for a series seasons and dropped-state — each paying
  // its own HTTP overhead and each independently resolving the same TMDB ID.
  // Parallel is not free on a phone: they queue behind the connection limit, and
  // the panel could only fill in as the slowest of six arrived. Server-side the
  // work is unchanged and still concurrent, but it is now one request, one ID
  // resolution and one response the client can render in a single pass.
  //
  // The per-section routes stay: the season-episode list is still fetched on
  // demand when a season is expanded, and a bundle is the wrong shape for that.
  app.get<{ Params: { type: TitleType; imdbId: string } }>(
    "/meta/:type/:imdbId/bundle",
    // Needed for the dropped flag, which is per-profile. The rest of this
    // plugin is profile-agnostic, so the hook is scoped to this one route.
    {
      preHandler: resolveProfile,
      schema: { params: titleParamsSchema },
      // One is dozens of TMDB requests when nothing about the title is cached.
      config: { rateLimit: { max: 120, timeWindow: "1 minute" } },
    },
    async (request, reply) => {
      const { type } = request.params;

      const imdbId = request.params.imdbId.trim();
      if (!imdbId) return reply.code(400).send({ error: "imdbId is required" });

      const isSeries = type === "series";
      const profileId = requireProfileId(request);

      // `meta` is the panel — without it there is nothing to render, so its
      // rejection is allowed to surface as a 500. The other five are sections
      // within it, and each already degrades to an empty result of its own
      // accord; `settled` covers the paths that get past those guards (a
      // database blip inside the dropped lookup, an upstream throwing before its
      // own try block) so one failing row cannot take the whole panel with it.
      //
      // All six start together. `meta` used to be awaited first, so a title
      // whose row needed a TMDB refetch held every other section back until
      // that had finished.
      const recommendationsWork = settled(loadRecommendations(request.params.type, type, imdbId, request.log), { metas: [] });
      const [meta, cast, providers, seasons, specials, dropped, recommendations, logo, nextEpisode, collection] = await Promise.all([
        loadMeta(type, imdbId, await rpdbKeyFor(request), request.log),
        settled(loadCast(type, imdbId, request.log), { cast: [], director: null }),
        settled(
          ownerForRequest(request).then((owner) => loadProviders(type, imdbId, owner, request.log)),
          EMPTY_PROVIDERS
        ),
        isSeries ? settled(loadSeasons(imdbId, request.log), []) : Promise.resolve([]),
        isSeries ? settled(loadSpecials(imdbId, request.log), null) : Promise.resolve(null),
        isSeries
          ? settled(
              prisma.kV
                .findUnique({ where: { key: droppedSeriesKey(profileId, imdbId) } })
                .then((row) => !!row),
              false
            )
          : Promise.resolve(false),
        // The one section that is a fan-out rather than a request: a list call
        // and then an IMDb-id lookup per result, twenty-one requests when none
        // of it is cached. It sits at the very bottom of the panel, so it gets
        // a short grace period — enough for a cached answer — and after that
        // the panel is sent without it and fetches the rail on its own. The
        // work carries on regardless and fills the cache that request reads.
        Promise.race([
          recommendationsWork,
          new Promise<null>((resolve) => {
            setTimeout(() => resolve(null), RECOMMENDATIONS_GRACE_MS).unref();
          }),
        ]),
        // The header's extras (#1115). Either failing leaves it as it was.
        settled(loadLogo(type, imdbId, request.log), null),
        isSeries ? settled(loadNextEpisode(imdbId, request.log), null) : Promise.resolve(null),
        // A film's franchise (#1015), given the same grace as the rail.
        isSeries
          ? Promise.resolve(null)
          : withGrace(settled(loadCollection(imdbId, request.log), null), COLLECTION_GRACE_MS),
      ]);
      if (!meta) return reply.code(404).send({ error: "Metadata not found" });

      return {
        // Added to the meta rather than beside it: they describe the title,
        // and a client that predates them ignores fields it doesn't read.
        meta: { ...meta, logo, nextEpisode },
        collection: collection ?? null,
        collectionPending: collection === undefined,
        cast: cast.cast,
        director: cast.director,
        providers,
        recommendations: recommendations?.metas ?? [],
        // A separate flag rather than a null rail, so a client that predates it
        // still reads an array.
        recommendationsPending: recommendations === null,
        seasons,
        // Season 0, apart from `seasons` so nothing that counts seasons meets it (#1308).
        specials,
        dropped,
      };
    }
  );

  app.post<{ Body: { imdbId?: string; type?: string } }>(
    "/metadata/sync",
    { schema: { body: syncBodySchema } },
    async (request, reply) => {
      const imdbId = request.body.imdbId?.trim();
      if (!imdbId) {
        return reply.code(400).send({ error: "imdbId is required" });
      }

      const type = getMetadataType(request.body.type ?? "");
      if (!type) {
        return reply.code(400).send({ error: "type must be one of: movie, series" });
      }

      try {
        const metadata = await syncMetadata(imdbId, type, request.log);
        if (!metadata) {
          return reply.code(404).send({ error: "Metadata not found on TMDB" });
        }
        return metadata;
      } catch (error) {
        rethrowIfTmdbNotConfigured(error);
        request.log.error(error, "Metadata sync failed");
        return reply.code(500).send({ error: "Metadata sync failed" });
      }
    }
  );

  app.post<{ Querystring: { limit?: string } }>(
    "/metadata/refresh-all",
    { preHandler: requireAdmin, schema: { querystring: stringQuery("limit") } },
    async (request, reply) => {
      const rawLimit = parseInt(request.query.limit ?? "50", 10);
      const limit = isNaN(rawLimit) || rawLimit < 1 ? 50 : Math.min(rawLimit, 500);
      // Stalest first: a successful refresh bumps `updatedAt`, so repeated runs walk through
      // the whole library instead of refreshing the same heap-order rows every time.
      const [allMetadata, total] = await Promise.all([
        prisma.metadata.findMany({
          select: { imdbId: true, type: true },
          orderBy: [{ updatedAt: "asc" }, { imdbId: "asc" }, { type: "asc" }],
          take: limit,
        }),
        prisma.metadata.count(),
      ]);

      if (allMetadata.length === 0) {
        return reply.send({ refreshed: 0, processed: 0, total, limit });
      }

      const BATCH_SIZE = 5;
      const BATCH_DELAY_MS = 500;
      let tmdb: Awaited<ReturnType<typeof getTmdb>>;
      try {
        tmdb = await getTmdb();
      } catch (error) {
        rethrowIfTmdbNotConfigured(error);
        request.log.error(error, "TMDB initialization failed for metadata refresh");
        return reply.code(500).send({ error: "TMDB initialization failed" });
      }

      const omdbKey = await getOmdbApiKey();
      let refreshed = 0;
      const notRefreshed: typeof allMetadata = [];

      for (let i = 0; i < allMetadata.length; i += BATCH_SIZE) {
        const batch = allMetadata.slice(i, i + BATCH_SIZE);
        const results = await Promise.allSettled(
          batch.map(async (item) => {
            const payload = await tmdb.findByImdbId(item.type, item.imdbId);
            if (!payload) return false;
            await upsertMetadata(payload);
            if (!omdbKey) return true;
            try {
              const omdb = await fetchOmdbRatings(item.imdbId, omdbKey);
              if (omdb) await upsertOmdbRatings(item.imdbId, item.type, omdb);
            } catch (err) {
              request.log.warn({ imdbId: item.imdbId, type: item.type, err }, "OMDb enrichment failed");
            }
            return true;
          })
        );

        for (const [j, item] of batch.entries()) {
          const result = results[j];
          if (!result) continue;
          if (result.status === "fulfilled" && result.value) {
            refreshed++;
            continue;
          }
          notRefreshed.push(item);
          if (result.status === "rejected") {
            request.log.warn(
              { imdbId: item.imdbId, type: item.type, error: result.reason },
              "Failed to refresh metadata"
            );
          }
        }

        if (i + BATCH_SIZE < allMetadata.length) {
          await new Promise((resolve) => setTimeout(resolve, BATCH_DELAY_MS));
        }
      }

      // Titles TMDB no longer knows (or that failed this time) would otherwise stay the
      // stalest rows forever and take every slot of the next run. Move them behind every row
      // that is already past the freshness window, but keep them just outside that window so
      // syncMetadata still treats them as stale and retries TMDB.
      if (notRefreshed.length > 0) {
        try {
          await prisma.metadata.updateMany({
            where: { OR: notRefreshed.map(({ imdbId, type }) => ({ imdbId, type })) },
            data: { updatedAt: new Date(Date.now() - METADATA_FRESHNESS_MS - 1000) },
          });
        } catch (error) {
          request.log.warn(error, "Failed to rotate unrefreshed metadata rows");
        }
      }

      return reply.send({ refreshed, processed: allMetadata.length, total, limit });
    }
  );

  app.get("/genres", async () => {
    const rows = await prisma.metadata.findMany({
      where: { genres: { isEmpty: false } },
      select: { genres: true },
    });
    const genreSet = new Set<string>();
    for (const row of rows) {
      for (const g of row.genres) genreSet.add(g);
    }
    const genres = [...genreSet].sort();
    return { genres };
  });
};

export default metadataRoutes;
