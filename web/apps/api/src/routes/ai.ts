import { MetadataType } from "@prisma/client";
import type { FastifyPluginAsync, FastifyReply, FastifyRequest } from "fastify";
import { prisma } from "../lib/prisma.js";
import { invalidateKv } from "../lib/kv.js";
import { getTmdb } from "../lib/tmdb-client.js";
import { rethrowIfTmdbNotConfigured } from "../lib/tmdb-errors.js";
import { upsertMetadata } from "../lib/metadata.js";
import { rpdbKeyFor, applyRpdbToMetaList } from "../lib/rpdb.js";
import { aiRecsCacheDeleteForProfiles, trendingCacheGet, trendingCacheSet } from "../lib/cache.js";
import {
  AI_CONFIG_KEY,
  AI_LAST_RECS_GENERATED_AT_KEY,
  MAX_AI_RESPONSE_BYTES,
  MIN_AI_CONFIG_MAX_TOKENS,
  getAiConfig,
  isAiConfiguredForProfile,
  redactAiConfig,
  redactProviderConfig,
  restoreMaskedHeaders,
  restoreMaskedUrl,
  getAiRecommendations,
  invalidateAiRecsForOwner,
} from "../lib/ai.js";
import { isPastAccountPins, resolveProfile } from "../lib/profile.js";
import { outboundScopeForOwner, ownerForRequest, ownerKvKey } from "../lib/integration-owner.js";
import { writeSecretKv } from "../lib/secret-store.js";
import { loadRecommendations } from "../lib/recommendations.js";
import { guardedFetch, readBodyText, resolveAiProviderUrl, validateAiProviderUrl } from "../lib/ssrf.js";
import { outboundFailure } from "../lib/outbound-test.js";
import { getMetadataType } from "../lib/types.js";
import type { StremioMetaPreview, StremioMetaType } from "../lib/types.js";
import { requireProfileId } from "../lib/request-profile.js";
import { DAILY_IMAGE_LIMIT, IMAGES_PER_REQUEST, getImageConfig } from "../lib/image-generation.js";
import { AI_IMAGE_CONFIG_KEY } from "../lib/owner-keys.js";
import { optionalBody, stringQuery } from "../lib/request-schema.js";

// `type` defaults to movie; a wrong one is refused with the sentence the
// handlers used to send ("type must be one of: movie, series").
const typeQuery = (...others: string[]) => ({
  type: "object",
  properties: {
    type: { type: "string", enum: ["movie", "series"] },
    ...Object.fromEntries(others.map((name) => [name, { type: "string" }])),
  },
});

// The fields of `config` keep their own checks, each naming what it needs.
const configBodySchema = { type: "object", properties: { config: { type: "object" } } } as const;

/** The provider is sent every profile's watch history, those behind a PIN included. */
const requirePastAccountPins = async (request: FastifyRequest, reply: FastifyReply) => {
  if (await isPastAccountPins(request)) return;
  return reply.code(403).send({
    error: "Open a grown-up's profile that has a PIN to change the AI provider: it is sent that profile's watch history",
    code: "pin_profile_required",
  });
};

/** What leads to a request the account pays its AI provider for, as in ai-assistant.ts. */
const PAID_RATE_LIMIT = { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } };

const aiRoutes: FastifyPluginAsync = async (app) => {
  // Recommendations are for a profile; the provider config (/ai/config,
  // /ai/test) is the account's, and needs none.
  app.addHook("preHandler", async (request, reply) => {
    if (request.routeOptions.url?.startsWith("/ai/")) return;
    return resolveProfile(request, reply);
  });

  app.get<{ Querystring: { imdbId?: string; type?: "movie" | "series" } }>(
    "/recommendations",
    { schema: { querystring: typeQuery("imdbId") }, config: { rateLimit: { max: 60, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const imdbId = request.query.imdbId?.trim();
      const rawType = request.query.type ?? "movie";
      const type = getMetadataType(rawType)!;
      if (!imdbId) return reply.code(400).send({ error: "imdbId is required" });

      return loadRecommendations(rawType, type, imdbId, request.log);
    }
  );

  app.get<{ Querystring: { type?: string; limit?: string } }>(
    "/recommendations/personal",
    // An unknown type answers an empty list rather than a 400.
    { schema: { querystring: stringQuery("type", "limit") } },
    async (request) => {
      const rawType = request.query.type ?? "movie";
      const type = getMetadataType(rawType);
      if (!type) return { metas: [] };
      const limit = Math.min(Math.max(Number(request.query.limit) || 20, 1), 40);
      const profileId = requireProfileId(request);

      if (await isAiConfiguredForProfile(profileId)) {
        const aiResult = await getAiRecommendations(rawType as "movie" | "series", limit, profileId, request.log);
        if (aiResult) return { metas: applyRpdbToMetaList(aiResult.metas, await rpdbKeyFor(request)) };
      }

      const seedImdbIds =
        rawType === "movie"
          ? (
              await prisma.watchEvent.findMany({
                where: { type: "movie", profileId },
                orderBy: { watchedAt: "desc" },
                take: 5,
                distinct: ["imdbId"],
                select: { imdbId: true },
              })
            ).map((r) => r.imdbId)
          : (
              await prisma.seriesProgress.findMany({
                where: { profileId },
                orderBy: { lastWatchedAt: "desc" },
                take: 5,
                select: { seriesImdbId: true },
              })
            ).map((r) => r.seriesImdbId);

      if (seedImdbIds.length === 0) return { metas: [] };

      const metas = await prisma.metadata.findMany({
        where: { imdbId: { in: seedImdbIds }, type },
        select: { tmdbId: true, imdbId: true },
      });

      const tmdbIds = metas.filter((m) => m.tmdbId !== null).map((m) => m.tmdbId as number);
      if (tmdbIds.length === 0) return { metas: [] };

      let tmdb: Awaited<ReturnType<typeof getTmdb>>;
      try {
        tmdb = await getTmdb();
      } catch {
        return { metas: [] };
      }

      const seen = new Set<string>(seedImdbIds);
      const allRecs: StremioMetaPreview[] = [];

      for (const tmdbId of tmdbIds.slice(0, 3)) {
        if (allRecs.length >= limit) break;
        try {
          const seedCacheKey = `recs:seed:${rawType}:${tmdbId}`;
          const cachedSeed = trendingCacheGet(seedCacheKey);
          let recs: Awaited<ReturnType<typeof tmdb.recommendations>>;

          if (cachedSeed) {
            recs = (cachedSeed.data as StremioMetaPreview[]).map((m) => ({
              imdbId: m.id,
              type,
              tmdbId: null,
              name: m.name,
              year: m.year ?? null,
              poster: m.poster ?? null,
              background: null,
              description: m.description ?? null,
              genres: m.genres ?? [],
              rating: m.rating ?? null,
              voteCount: null,
              totalSeasons: null,
              totalEpisodes: null,
              runtime: null,
              certification: null,
              status: null,
              network: null,
              releaseDate: null,
            }));
          } else {
            recs = await tmdb.recommendations(type, tmdbId);
            const seedMetas: StremioMetaPreview[] = recs.map((r) => ({
              id: r.imdbId,
              type: rawType as StremioMetaType,
              name: r.name,
              poster: r.poster ?? undefined,
              year: r.year ?? undefined,
              description: r.description ?? undefined,
              genres: r.genres,
              rating: r.rating ?? undefined,
            }));
            trendingCacheSet(seedCacheKey, { data: seedMetas });
          }

          for (const r of recs) {
            if (allRecs.length >= limit) break;
            if (seen.has(r.imdbId)) continue;
            seen.add(r.imdbId);
            allRecs.push({
              id: r.imdbId,
              type: rawType as StremioMetaType,
              name: r.name,
              poster: r.poster ?? undefined,
              year: r.year ?? undefined,
              description: r.description ?? undefined,
              genres: r.genres,
              rating: r.rating ?? undefined,
            });
            if (r.tmdbId !== null) void upsertMetadata(r);
          }
        } catch (err) {
          // One failed seed shouldn't sink the row; the other seeds still fill it.
          request.log.warn({ tmdbId, type: rawType, err }, "Seed recommendations failed");
        }
      }

      const rpdbKey = await rpdbKeyFor(request);
      return { metas: applyRpdbToMetaList(allRecs.slice(0, limit), rpdbKey) };
    }
  );

  app.get<{ Querystring: { type?: string; limit?: string } }>(
    "/recommendations/ai",
    // An unknown type answers an empty list rather than a 400.
    { schema: { querystring: stringQuery("type", "limit") } },
    async (request) => {
      const rawType = request.query.type ?? "movie";
      if (rawType !== "movie" && rawType !== "series") return { metas: [], reasons: {} };
      const type = rawType as "movie" | "series";
      const limit = Math.min(Math.max(Number(request.query.limit) || 10, 1), 20);
      const profileId = requireProfileId(request);

      if (!(await isAiConfiguredForProfile(profileId))) {
        const seedIds =
          type === "movie"
            ? (
                await prisma.watchEvent.findMany({
                  where: { type: "movie", profileId },
                  orderBy: { watchedAt: "desc" },
                  take: 3,
                  distinct: ["imdbId"],
                  select: { imdbId: true },
                })
              ).map((r) => r.imdbId)
            : (
                await prisma.seriesProgress.findMany({
                  where: { profileId },
                  orderBy: { lastWatchedAt: "desc" },
                  take: 3,
                  select: { seriesImdbId: true },
                })
              ).map((r) => r.seriesImdbId);

        if (seedIds.length === 0) return { metas: [], reasons: {} };

        const metaType = type === "movie" ? MetadataType.movie : MetadataType.series;
        const seedMetas = await prisma.metadata.findMany({
          where: { imdbId: { in: seedIds }, type: metaType },
          select: { tmdbId: true },
        });
        const tmdbIds = seedMetas.filter((m) => m.tmdbId).map((m) => m.tmdbId as number);
        if (tmdbIds.length === 0) return { metas: [], reasons: {} };

        try {
          const tmdb = await getTmdb();
          const seen = new Set<string>(seedIds);
          const allRecs: StremioMetaPreview[] = [];
          for (const tmdbId of tmdbIds.slice(0, 3)) {
            if (allRecs.length >= limit) break;
            const recs = await tmdb.recommendations(metaType, tmdbId);
            for (const r of recs) {
              if (allRecs.length >= limit) break;
              if (seen.has(r.imdbId)) continue;
              seen.add(r.imdbId);
              allRecs.push({
                id: r.imdbId,
                type,
                name: r.name,
                poster: r.poster ?? undefined,
                year: r.year ?? undefined,
                description: r.description ?? undefined,
                genres: r.genres,
                rating: r.rating ?? undefined,
              });
            }
          }
          const rpdbKey = await rpdbKeyFor(request);
          return { metas: applyRpdbToMetaList(allRecs.slice(0, limit), rpdbKey), reasons: {} };
        } catch {
          return { metas: [], reasons: {} };
        }
      }

      const result = await getAiRecommendations(type, limit, profileId, request.log);
      if (!result) return { metas: [], reasons: {} };
      return { metas: applyRpdbToMetaList(result.metas, await rpdbKeyFor(request)), reasons: result.reasons };
    }
  );

  // The requesting profile's own, not every account's.
  app.post("/recommendations/ai/refresh", PAID_RATE_LIMIT, async (request) => {
    aiRecsCacheDeleteForProfiles([requireProfileId(request)]);
    return { refreshed: true };
  });

  // ─── Trending / Popular ───

  app.get<{ Querystring: { type?: "movie" | "series"; window?: string } }>(
    "/trending",
    { schema: { querystring: typeQuery("window") } },
    async (request, reply) => {
      const rawType = request.query.type ?? "movie";
      const type = getMetadataType(rawType)!;

      const timeWindow = request.query.window === "day" ? ("day" as const) : ("week" as const);
      const cacheKey = `trending:${rawType}:${timeWindow}`;

      const [cached, rpdbKey] = await Promise.all([
        Promise.resolve(trendingCacheGet(cacheKey)),
        rpdbKeyFor(request),
      ]);
      if (cached) return { metas: applyRpdbToMetaList(cached.data, rpdbKey) };

      let tmdb: Awaited<ReturnType<typeof getTmdb>>;
      try {
        tmdb = await getTmdb();
      } catch (error) {
        rethrowIfTmdbNotConfigured(error);
        request.log.error(error, "TMDB client initialization failed");
        return reply.code(500).send({ error: "TMDB integration is not configured" });
      }

      try {
        const results = await tmdb.trending(type, timeWindow);
        await Promise.all(results.map((r) => upsertMetadata(r)));
        const metas: StremioMetaPreview[] = results.map((r) => ({
          id: r.imdbId,
          type: rawType,
          name: r.name,
          poster: r.poster ?? undefined,
          year: r.year ?? undefined,
          description: r.description ?? undefined,
          genres: r.genres,
          rating: r.rating ?? undefined,
          // Discover leads with a trending title drawn large, and a poster
          // stretched to a wide frame is a crop of its middle.
          background: r.background ?? undefined,
        }));
        trendingCacheSet(cacheKey, { data: metas });
        return { metas: applyRpdbToMetaList(metas, rpdbKey) };
      } catch (error) {
        rethrowIfTmdbNotConfigured(error);
        request.log.error(error, "Trending fetch failed");
        return reply.code(500).send({ error: "Failed to fetch trending content" });
      }
    }
  );

  app.get<{ Querystring: { type?: "movie" | "series" } }>("/popular", { schema: { querystring: typeQuery() } }, async (request, reply) => {
    const rawType = request.query.type ?? "movie";
    const type = getMetadataType(rawType)!;

    const cacheKey = `popular:${rawType}`;
    const [cached, rpdbKey] = await Promise.all([
      Promise.resolve(trendingCacheGet(cacheKey)),
      rpdbKeyFor(request),
    ]);
    if (cached) return { metas: applyRpdbToMetaList(cached.data, rpdbKey) };

    let tmdb: Awaited<ReturnType<typeof getTmdb>>;
    try {
      tmdb = await getTmdb();
    } catch (error) {
      rethrowIfTmdbNotConfigured(error);
      request.log.error(error, "TMDB client initialization failed");
      return reply.code(500).send({ error: "TMDB integration is not configured" });
    }

    try {
      const results = await tmdb.popular(type);
      await Promise.all(results.map((r) => upsertMetadata(r)));
      const metas: StremioMetaPreview[] = results.map((r) => ({
        id: r.imdbId,
        type: rawType,
        name: r.name,
        poster: r.poster ?? undefined,
        year: r.year ?? undefined,
        description: r.description ?? undefined,
        genres: r.genres,
        rating: r.rating ?? undefined,
      }));
      trendingCacheSet(cacheKey, { data: metas });
      return { metas: applyRpdbToMetaList(metas, rpdbKey) };
    } catch (error) {
      rethrowIfTmdbNotConfigured(error);
      request.log.error(error, "Popular fetch failed");
      return reply.code(500).send({ error: "Failed to fetch popular content" });
    }
  });

  // ─── AI Config ───
  //
  // Each account sets up its own provider, used for its own profiles. Only the
  // admin's may point at a LAN or localhost address (lib/ssrf.ts): anyone
  // else's has to be a public endpoint.

  const MISSING_KEY_ERROR =
    "Paste your API key into the API key field: none is saved for this endpoint, and a saved key is only sent to the endpoint it was saved for";

  const PUBLIC_URL_ERROR =
    "config.url must be a public http(s) address: only the admin account can use an AI server on this network";

  app.get("/ai/config", async (request) => {
    const owner = await ownerForRequest(request);
    const config = await getAiConfig(owner);
    const configured = !!(config?.url && config?.headers && config?.payload?.model);
    const lastGenRow = await prisma.kV.findUnique({
      where: { key: ownerKvKey(AI_LAST_RECS_GENERATED_AT_KEY, owner) },
    });
    return {
      configured,
      config: configured ? redactAiConfig(config!) : null,
      lastGeneratedAt: lastGenRow?.value ?? null,
    };
  });

  const configOptions = optionalBody(configBodySchema);
  app.post<{ Body: { config?: Record<string, unknown> } }>("/ai/config", { ...configOptions, preHandler: requirePastAccountPins }, async (request, reply) => {
    const cfg = request.body.config;
    const owner = await ownerForRequest(request);
    const scope = await outboundScopeForOwner(owner);

    // Syntactic check only. The DNS-aware one runs immediately before each
    // outbound request instead: records can change after a config is saved, and
    // a resolver blip here would reject a perfectly good LAN LLM endpoint.
    const stored = await getAiConfig(owner);
    if (typeof cfg?.url === "string") {
      const url = restoreMaskedUrl(cfg.url, stored);
      if (url === null) return reply.code(400).send({ error: MISSING_KEY_ERROR });
      cfg.url = url;
    }
    if (!cfg || typeof cfg.url !== "string" || !validateAiProviderUrl(cfg.url)) {
      return reply.code(400).send({
        error:
          "config.url must be an http(s) URL and must not target the cloud-metadata/link-local range",
      });
    }
    if (!validateAiProviderUrl(cfg.url, scope)) {
      return reply.code(400).send({ error: PUBLIC_URL_ERROR });
    }
    if (!cfg.headers || typeof cfg.headers !== "object" || Array.isArray(cfg.headers)) {
      return reply.code(400).send({ error: "config.headers must be an object" });
    }
    if (!cfg.payload || typeof cfg.payload !== "object" || Array.isArray(cfg.payload)) {
      return reply.code(400).send({ error: "config.payload must be an object" });
    }

    const payload = cfg.payload as Record<string, unknown>;
    if (typeof payload.model !== "string" || !payload.model) {
      return reply.code(400).send({
        error: "config.payload.model must be a non-empty string",
      });
    }

    if (payload.max_tokens !== undefined) {
      const maxTokens = Number(payload.max_tokens);
      if (!Number.isFinite(maxTokens) || maxTokens <= 0) {
        return reply.code(400).send({
          error: "config.payload.max_tokens must be a positive number",
        });
      }
      // Clamp low values up rather than rejecting them — a value under this
      // floor reliably truncates recommendation responses mid-JSON.
      payload.max_tokens = Math.max(maxTokens, MIN_AI_CONFIG_MAX_TOKENS);
    }

    // Saving the config as the page loaded it sends the redacted key back.
    const headers = restoreMaskedHeaders(cfg.headers as Record<string, unknown>, stored, cfg.url);
    if (!headers) {
      return reply.code(400).send({ error: MISSING_KEY_ERROR });
    }

    const validConfig = {
      url: cfg.url,
      headers,
      payload,
    };

    await writeSecretKv(ownerKvKey(AI_CONFIG_KEY, owner), JSON.stringify(validConfig));

    await invalidateAiRecsForOwner(owner);

    return { configured: true };
  });

  app.delete("/ai/config", { preHandler: requirePastAccountPins }, async (request) => {
    const owner = await ownerForRequest(request);
    const configKey = ownerKvKey(AI_CONFIG_KEY, owner);
    await prisma.kV.deleteMany({
      where: { key: { in: [configKey, ownerKvKey(AI_LAST_RECS_GENERATED_AT_KEY, owner)] } },
    });
    // The config is read through the KV cache; the watermark beside it is not.
    invalidateKv(configKey);
    await invalidateAiRecsForOwner(owner);
    return { configured: false };
  });

  // ─── Image-generation provider (#1647) ───
  //
  // A second provider, for original Home folder covers: the AI provider above
  // speaks chat completions and returns text only. Saved, checked and kept
  // secret as that one is; never tested from here, since every image is billed.

  app.get("/ai/image-config", async (request) => {
    const config = await getImageConfig(await ownerForRequest(request));
    return {
      configured: config !== null,
      config: config ? redactProviderConfig(config) : null,
      imagesPerRequest: IMAGES_PER_REQUEST,
      dailyLimit: DAILY_IMAGE_LIMIT,
    };
  });

  app.post<{ Body: { config?: Record<string, unknown> } }>("/ai/image-config", configOptions, async (request, reply) => {
    const cfg = request.body.config;
    const owner = await ownerForRequest(request);
    const scope = await outboundScopeForOwner(owner);
    const stored = await getImageConfig(owner);
    if (typeof cfg?.url === "string") {
      const url = restoreMaskedUrl(cfg.url, stored);
      if (url === null) return reply.code(400).send({ error: MISSING_KEY_ERROR });
      cfg.url = url;
    }
    if (!cfg || typeof cfg.url !== "string" || !validateAiProviderUrl(cfg.url)) {
      return reply.code(400).send({
        error: "config.url must be an http(s) URL and must not target the cloud-metadata/link-local range",
      });
    }
    if (!validateAiProviderUrl(cfg.url, scope)) {
      return reply.code(400).send({ error: PUBLIC_URL_ERROR.replace("an AI server", "an image server") });
    }
    if (!cfg.headers || typeof cfg.headers !== "object" || Array.isArray(cfg.headers)) {
      return reply.code(400).send({ error: "config.headers must be an object" });
    }
    if (!cfg.payload || typeof cfg.payload !== "object" || Array.isArray(cfg.payload)) {
      return reply.code(400).send({ error: "config.payload must be an object" });
    }
    const payload = cfg.payload as Record<string, unknown>;
    if (typeof payload.model !== "string" || !payload.model.trim()) {
      return reply.code(400).send({ error: "config.payload.model must be a non-empty string" });
    }
    // What each request sets itself, so a saved value couldn't change it.
    for (const reserved of ["prompt", "n"]) delete payload[reserved];
    const headers = restoreMaskedHeaders(cfg.headers as Record<string, unknown>, stored, cfg.url);
    if (!headers) return reply.code(400).send({ error: MISSING_KEY_ERROR });
    const key = ownerKvKey(AI_IMAGE_CONFIG_KEY, owner);
    await writeSecretKv(key, JSON.stringify({ url: cfg.url, headers, payload: { ...payload, model: payload.model.trim() } }));
    return { configured: true };
  });

  app.delete("/ai/image-config", async (request) => {
    const key = ownerKvKey(AI_IMAGE_CONFIG_KEY, await ownerForRequest(request));
    await prisma.kV.deleteMany({ where: { key } });
    invalidateKv(key);
    return { configured: false };
  });

  // What comes back is a verdict, not a transcript: the status code and the
  // socket error are as much of an internal port scan as the response body
  // would be, since the endpoint is allowed to point at the LAN. See
  // lib/outbound-test.ts. No body schema for the same reason: a config that
  // can't be tested is a `misconfigured` verdict for the page to show, not a 400.
  app.post<{ Body: { config?: unknown } | null }>("/ai/test", PAID_RATE_LIMIT, async (request) => {
    const body = request.body;
    const cfg = body?.config as Record<string, unknown> | undefined;
    const owner = await ownerForRequest(request);
    const scope = await outboundScopeForOwner(owner);

    const stored = await getAiConfig(owner);
    if (typeof cfg?.url === "string") {
      const url = restoreMaskedUrl(cfg.url, stored);
      if (url === null) return outboundFailure("misconfigured", MISSING_KEY_ERROR);
      cfg.url = url;
    }
    if (
      !cfg ||
      typeof cfg.url !== "string" ||
      !validateAiProviderUrl(cfg.url) ||
      !cfg.headers ||
      typeof cfg.headers !== "object" ||
      Array.isArray(cfg.headers) ||
      !cfg.payload ||
      typeof cfg.payload !== "object" ||
      Array.isArray(cfg.payload) ||
      typeof (cfg.payload as Record<string, unknown>).model !== "string"
    ) {
      return outboundFailure(
        "misconfigured",
        "Invalid config: url (an http(s) URL not targeting the cloud-metadata/link-local range), headers, and payload.model are required"
      );
    }

    // The syntactic check above only sees the literal hostname; resolve it too,
    // so a public name pointing at the metadata service can't be tested through.
    if (!validateAiProviderUrl(cfg.url, scope)) {
      return outboundFailure("blocked", PUBLIC_URL_ERROR);
    }
    if (!(await resolveAiProviderUrl(cfg.url, undefined, scope))) {
      return outboundFailure(
        "blocked",
        "Invalid config: url resolves to an address that is not an allowed outbound target"
      );
    }

    // Testing a saved config unchanged sends the redacted key: test the real one.
    const headers = restoreMaskedHeaders(cfg.headers as Record<string, unknown>, stored, cfg.url);
    if (!headers) return outboundFailure("misconfigured", MISSING_KEY_ERROR);

    const testConfig = {
      url: cfg.url,
      headers,
      payload: {
        // The model alone: the rest of a caller's payload could make one test cost a lot.
        model: (cfg.payload as { model: string }).model,
        messages: [{ role: "user", content: "Reply with the single word OK and nothing else. No punctuation." }],
        stream: false,
        max_tokens: 20,
      },
    };

    let response: Response | null;
    let answer = "";
    try {
      const controller = new AbortController();
      const timeoutId = setTimeout(() => controller.abort(), 15_000);
      try {
        // Pinned to checked addresses (no DNS rebinding past the check above)
        // and refusing redirects, so an allowed host cannot bounce this request
        // to an internal address the validator would reject.
        response = await guardedFetch(testConfig.url, scope, {
          method: "POST",
          headers: { "Content-Type": "application/json", ...testConfig.headers },
          body: JSON.stringify(testConfig.payload),
          signal: controller.signal,
        });
        // Inside the deadline: a provider can send its headers and then stall.
        // Too long an answer is an unusable one, reported below.
        if (response?.ok) {
          answer = await readBodyText(response, MAX_AI_RESPONSE_BYTES).catch((err: unknown) => {
            if (controller.signal.aborted) throw err;
            return "";
          });
        }
      } finally {
        clearTimeout(timeoutId);
      }
    } catch (err) {
      // `connect ECONNREFUSED 10.0.0.5:22` names the address and separates a
      // closed port from a filtered one. It belongs in the log, not in the
      // response.
      request.log.warn(err, "AI provider test could not reach the endpoint");
      return outboundFailure("unreachable");
    }
    if (!response) {
      return outboundFailure(
        "blocked",
        "Invalid config: url resolves to an address that is not an allowed outbound target"
      );
    }

    if (!response.ok) {
      // Neither the body nor the status: reflecting either would leak internal
      // responses and fingerprint what is listening.
      request.log.warn({ status: response.status }, "AI provider test was rejected by the endpoint");
      return outboundFailure("rejected");
    }

    try {
      const data = JSON.parse(answer) as {
        choices?: Array<{ message?: { content?: string } }>;
      };
      // Checked for shape, never repeated: whatever the endpoint said is not
      // the caller's to read back, or a LAN service answering 200 with JSON
      // would have its first bytes reflected.
      if (!Array.isArray(data.choices)) throw new Error("Response has no choices array");
      return { success: true };
    } catch (err) {
      // A 200 that isn't the JSON an OpenAI-compatible endpoint returns: the
      // request got somewhere, but not to a usable provider. Same verdict as a
      // refusal, so a non-provider service on an open port is not distinguishable
      // from one that said no.
      request.log.warn(err, "AI provider test returned an unusable response");
      return outboundFailure("rejected");
    }
  });
};

export default aiRoutes;
