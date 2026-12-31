import { ListItemType, ListKind } from "@prisma/client";
import type { FastifyPluginAsync, FastifyRequest } from "fastify";
import { prisma } from "../lib/prisma.js";
import { upsertMetadata } from "../lib/metadata.js";
import { rpdbKeyFor, withRpdbPoster } from "../lib/rpdb.js";
import { getMetadataType } from "../lib/types.js";
import { getTmdb } from "../lib/tmdb-client.js";
import { rethrowIfTmdbNotConfigured } from "../lib/tmdb-errors.js";
import { BROWSE_GENRES, STREAMING_PROVIDERS, type BrowseSort, type TmdbCertification } from "../tmdb.js";
import { certificationsCache } from "../lib/cache.js";
import { getRegionSetting } from "../lib/settings.js";
import { ownerForRequest } from "../lib/integration-owner.js";
import { resolveProfile } from "../lib/profile.js";
import { requireProfileId } from "../lib/request-profile.js";
import { stringQuery } from "../lib/request-schema.js";

/**
 * A new search is dozens of TMDB lookups in a queue every account shares. Room
 * for a few people typing at once, not for one of them to fill it.
 */
const SEARCH_RATE_LIMIT = { config: { rateLimit: { max: 120, timeWindow: "1 minute" } } };

type Decoratable = Awaited<ReturnType<Awaited<ReturnType<typeof getTmdb>>["search"]>>[number];

/**
 * Search results as the web client draws them: stored as metadata rows (so a
 * title added from Search has one), with the profile's list membership and the
 * RPDB poster when that is configured.
 */
async function decorate(request: FastifyRequest, results: Decoratable[]) {
  const profileId = requireProfileId(request);
  await Promise.allSettled(results.map((result) => upsertMetadata(result)));

  const imdbIds = results.map((r) => r.imdbId);
  const resultTypes = [...new Set(results.map((r) => r.type as ListItemType))];

  const [listItems, rpdbKey] = await Promise.all([
    results.length === 0
      ? Promise.resolve([])
      : prisma.listItem.findMany({
          where: {
            imdbId: { in: imdbIds },
            type: { in: resultTypes },
            list: { profileId },
          },
          include: { list: { select: { id: true, name: true, kind: true } } },
        }),
    rpdbKeyFor(request),
  ]);

  const listInfoKey = (imdbId: string, mediaType: string) => `${mediaType}:${imdbId}`;
  const listInfoByKey = new Map<string, { inWatchlist: boolean; inCollection: boolean; lists: string[] }>();
  for (const item of listItems) {
    const key = listInfoKey(item.imdbId, item.type);
    let info = listInfoByKey.get(key);
    if (!info) {
      info = { inWatchlist: false, inCollection: false, lists: [] };
      listInfoByKey.set(key, info);
    }
    if (item.list.kind === ListKind.watchlist) info.inWatchlist = true;
    if (item.list.kind === ListKind.collection) info.inCollection = true;
    info.lists.push(item.list.id);
  }

  return results.map((result) => {
    const info = listInfoByKey.get(listInfoKey(result.imdbId, result.type));
    return {
      imdbId: result.imdbId,
      type: result.type,
      name: result.name,
      year: result.year,
      poster: withRpdbPoster(result.imdbId, result.poster, rpdbKey),
      description: result.description,
      genres: result.genres,
      rating: result.rating,
      inWatchlist: info?.inWatchlist ?? false,
      inCollection: info?.inCollection ?? false,
      lists: info?.lists ?? [],
    };
  });
}

const BROWSE_SORTS: readonly BrowseSort[] = ["relevance", "rating", "year_desc", "year_asc", "title"];

/** A finite number from a query-string value, or null for absent, empty or junk. */
const numberParam = (raw: string | undefined): number | null => {
  if (raw === undefined || raw.trim() === "") return null;
  const n = Number(raw);
  return Number.isFinite(n) ? n : null;
};

type Tmdb = Awaited<ReturnType<typeof getTmdb>>;

const certificationLookups = new Map<string, Promise<TmdbCertification[]>>();

/**
 * A region's film age ratings (#1310), from TMDB at most once a day per region:
 * the answer is cached, and concurrent cold reads share one request.
 */
const regionCertifications = (tmdb: Tmdb, region: string): Promise<TmdbCertification[]> => {
  const cached = certificationsCache.get(region);
  if (cached) return Promise.resolve(cached);
  const inFlight = certificationLookups.get(region);
  if (inFlight) return inFlight;
  const lookup = tmdb
    .getMovieCertifications(region)
    .then((certifications) => {
      certificationsCache.set(region, certifications);
      return certifications;
    })
    .finally(() => certificationLookups.delete(region));
  certificationLookups.set(region, lookup);
  return lookup;
};

/** Each filter is one string the handler parses (#1434); the web app sets each once. */
const BROWSE_QUERY_SCHEMA = stringQuery(
  "type",
  "q",
  "genre",
  "yearMin",
  "yearMax",
  "ratingMin",
  "sort",
  "provider",
  "language",
  "runtimeMin",
  "runtimeMax",
  "certification",
  "page"
);

const searchRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  app.get<{ Querystring: { type?: string; query?: string; q?: string } }>(
    "/search",
    { schema: { querystring: stringQuery("type", "query", "q") }, ...SEARCH_RATE_LIMIT },
    async (request, reply) => {
      const rawType = request.query.type ?? "all";
      const isAll = rawType === "all";
      const type = isAll ? null : getMetadataType(rawType);
      if (!isAll && !type) {
        return reply.code(400).send({ error: "type must be one of: movie, series, all" });
      }

      const query = (request.query.q ?? request.query.query)?.trim();
      if (!query) {
        return reply.code(400).send({ error: "q or query is required" });
      }

      let tmdb: Awaited<ReturnType<typeof getTmdb>>;
      try {
        tmdb = await getTmdb();
      } catch (error) {
        rethrowIfTmdbNotConfigured(error);
        request.log.error(error, "TMDB client initialization failed");
        return reply.code(500).send({ error: "TMDB integration is not configured" });
      }

      let allResults;
      try {
        allResults = isAll
          ? await tmdb.searchMulti(query)
          : await tmdb.search(type!, query);
      } catch (error) {
        request.log.error(error, "TMDB search failed");
        return reply.code(502).send({ error: "TMDB search failed" });
      }

      const results = allResults.slice(0, 20);
      return decorate(request, results);
    }
  );
  /**
   * The film age ratings of the account's region (#1310), least restrictive
   * first, for Search's "Age rating" filter. Empty when TMDB has none for it.
   */
  app.get("/search/certifications", async (request, reply) => {
    const region = await getRegionSetting(await ownerForRequest(request));
    let tmdb: Tmdb;
    try {
      tmdb = await getTmdb();
    } catch (error) {
      rethrowIfTmdbNotConfigured(error);
      request.log.error(error, "TMDB client initialization failed");
      return reply.code(500).send({ error: "TMDB integration is not configured" });
    }
    try {
      return { region, certifications: await regionCertifications(tmdb, region) };
    } catch (error) {
      request.log.warn({ err: error, region }, "TMDB certification list failed");
      return reply.code(502).send({ error: "TMDB didn't answer. Try again in a moment." });
    }
  });

  /**
   * One page of Search, with its filters applied by TMDB rather than to what
   * one page happened to return. See `TmdbClient.browse` for how a query, a
   * filter set, or both are answered. One media type per call: the client
   * asks for films and shows side by side and merges them.
   */
  app.get<{
    Querystring: {
      type?: string;
      q?: string;
      genre?: string;
      yearMin?: string;
      yearMax?: string;
      ratingMin?: string;
      sort?: string;
      provider?: string;
      language?: string;
      runtimeMin?: string;
      runtimeMax?: string;
      certification?: string;
      page?: string;
    };
  }>("/search/browse", { schema: { querystring: BROWSE_QUERY_SCHEMA }, ...SEARCH_RATE_LIMIT }, async (request, reply) => {
    const type = getMetadataType(request.query.type ?? "");
    if (!type) return reply.code(400).send({ error: "type must be one of: movie, series" });

    const query = request.query.q?.trim() || null;
    const genre = request.query.genre?.trim() || null;
    if (genre && !(genre in BROWSE_GENRES)) return reply.code(400).send({ error: `Unknown genre: ${genre}` });
    const sort = (request.query.sort ?? "relevance") as BrowseSort;
    if (!BROWSE_SORTS.includes(sort)) return reply.code(400).send({ error: "Unknown sort" });

    const provider = request.query.provider?.trim() || null;
    if (provider && !Object.hasOwn(STREAMING_PROVIDERS, provider)) {
      return reply.code(400).send({ error: `Unknown provider: ${provider}` });
    }

    // ISO 639-1, the form TMDB keys original languages by.
    const language = request.query.language?.trim() || null;
    if (language && !/^[a-z]{2}$/.test(language)) {
      return reply.code(400).send({ error: "language must be a two-letter ISO 639-1 code (e.g., 'en', 'ja')" });
    }

    const yearMin = numberParam(request.query.yearMin);
    const yearMax = numberParam(request.query.yearMax);
    const ratingMin = numberParam(request.query.ratingMin);
    const runtimeMin = numberParam(request.query.runtimeMin);
    const runtimeMax = numberParam(request.query.runtimeMax);
    const page = numberParam(request.query.page) ?? 1;

    // An age rating in the account's region's system (#1310). Films only:
    // `TmdbClient.browse` ignores it for TV and with a query.
    const certification = request.query.certification?.trim() || null;

    // The account's region, read only when a provider or age rating needs it.
    const region = provider || certification ? await getRegionSetting(await ownerForRequest(request)) : null;

    let tmdb: Tmdb;
    try {
      tmdb = await getTmdb();
    } catch (error) {
      rethrowIfTmdbNotConfigured(error);
      request.log.error(error, "TMDB client initialization failed");
      return reply.code(500).send({ error: "TMDB integration is not configured" });
    }

    if (certification && region) {
      let known: TmdbCertification[];
      try {
        known = await regionCertifications(tmdb, region);
      } catch (error) {
        request.log.warn({ err: error, region }, "TMDB certification list failed");
        return reply.code(502).send({ error: "TMDB search failed" });
      }
      if (!known.some((c) => c.certification === certification)) {
        return reply.code(400).send({ error: `Unknown age rating for ${region}: ${certification}` });
      }
    }

    let found;
    try {
      found = await tmdb.browse(type, {
        query,
        genre,
        yearMin,
        yearMax,
        ratingMin,
        sort,
        page,
        ...(provider ? { provider, region } : {}),
        ...(language ? { language } : {}),
        ...(runtimeMin !== null ? { runtimeMin } : {}),
        ...(runtimeMax !== null ? { runtimeMax } : {}),
        ...(certification ? { certification, certificationCountry: region } : {}),
      });
    } catch (error) {
      request.log.error(error, "TMDB browse failed");
      return reply.code(502).send({ error: "TMDB search failed" });
    }

    return {
      results: await decorate(request, found.results),
      page: found.page,
      nextPage: found.nextPage,
      matchedPeople: found.matchedPeople,
    };
  });
};

export default searchRoutes;
