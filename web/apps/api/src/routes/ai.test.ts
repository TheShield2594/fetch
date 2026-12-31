import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import { first } from "../lib/test-fixtures/present.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

// Read from the real module rather than restated here, so the assertions track
// the floor the route actually applies. Deferred to call time: importing at the
// top of the file would run the mock factories before the mocks they close over
// have been initialised.
const minAiConfigMaxTokens = async () =>
  (await import("../lib/ai.js")).MIN_AI_CONFIG_MAX_TOKENS;

const prismaMock = {
  kV: { findUnique: vi.fn(), upsert: vi.fn(), deleteMany: vi.fn() },
  watchEvent: { findMany: vi.fn() },
  seriesProgress: { findMany: vi.fn() },
  metadata: { findMany: vi.fn() },
  profile: { findMany: vi.fn() },
};

const trending = vi.fn();
const popular = vi.fn();
const recommendations = vi.fn();
const getTmdb = vi.fn();
const upsertMetadata = vi.fn();
const getRpdbApiKey = vi.fn();
const trendingCacheGet = vi.fn();
const trendingCacheSet = vi.fn();
const aiRecsCacheDeleteForProfiles = vi.fn();
const getAiConfig = vi.fn();
const isAiConfigured = vi.fn();
const getAiRecommendations = vi.fn();
const loadRecommendations = vi.fn();
const validateAiProviderUrl = vi.fn();
const resolveAiProviderUrl = vi.fn();
const getImageConfig = vi.fn();

// Every caller is the account "owner-1" (lib/test-fixtures/integration-owner-mock.ts).
vi.mock("../lib/integration-owner.js", async () =>
  (await import("../lib/test-fixtures/integration-owner-mock.js")).integrationOwnerMock
);
vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));
vi.mock("../lib/tmdb-client.js", () => ({ getTmdb: () => getTmdb() }));
vi.mock("../lib/metadata.js", () => ({ upsertMetadata: (...a: unknown[]) => upsertMetadata(...a) }));
vi.mock("../lib/rpdb.js", () => ({
  rpdbKeyFor: () => getRpdbApiKey(),
  applyRpdbToMetaList: (metas: unknown[]) => metas,
}));
vi.mock("../lib/cache.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/cache.js")>()),
  trendingCacheGet: (...a: unknown[]) => trendingCacheGet(...a),
  trendingCacheSet: (...a: unknown[]) => trendingCacheSet(...a),
  aiRecsCacheDeleteForProfiles: (ids: Iterable<string>) => aiRecsCacheDeleteForProfiles([...ids]),
}));
// Only the three functions that reach the database or an AI provider are
// stubbed. The KV keys, the max-tokens floor and `redactAiConfig` come from the
// real module: a hand-written redaction stub would only ever prove that the
// stub redacts, which is not the property worth testing.
vi.mock("../lib/ai.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/ai.js")>()),
  getAiConfig: (owner: string) => getAiConfig(owner),
  isAiConfiguredForProfile: (profileId: string) => isAiConfigured(profileId),
  getAiRecommendations: (...a: unknown[]) => getAiRecommendations(...a),
}));
vi.mock("../lib/image-generation.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/image-generation.js")>()),
  getImageConfig: (owner: string) => getImageConfig(owner),
}));
vi.mock("../lib/recommendations.js", () => ({
  loadRecommendations: (...a: unknown[]) => loadRecommendations(...a),
}));
vi.mock("../lib/ssrf.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/ssrf.js")>()),
  validateAiProviderUrl: (...a: unknown[]) => validateAiProviderUrl(...a),
  resolveAiProviderUrl: (...a: unknown[]) => resolveAiProviderUrl(...a),
  // The global fetch with redirects refused: what these tests can see of it.
  guardedFetch: (url: string, _scope: unknown, init: RequestInit) => fetch(url, { ...init, redirect: "error" }),
}));
vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
  // Its own rule is in account-access.int.test.ts.
  isPastAccountPins: async () => true,
}));

const buildApp = (): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./ai.js"));

const tmdbResult = (over: Record<string, unknown> = {}) => ({
  imdbId: "tt1",
  tmdbId: 100,
  name: "A Title",
  poster: "p.jpg",
  year: 2020,
  description: "desc",
  genres: ["Drama"],
  rating: 7,
  ...over,
});

const validConfig = {
  url: "https://api.example.com/v1/chat/completions",
  headers: { Authorization: "Bearer sk-test" },
  payload: { model: "gpt-4o-mini" },
};

describe("ai routes", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getTmdb.mockResolvedValue({ trending, popular, recommendations });
    trending.mockResolvedValue([tmdbResult()]);
    popular.mockResolvedValue([tmdbResult()]);
    recommendations.mockResolvedValue([tmdbResult({ imdbId: "tt2", tmdbId: 200 })]);
    upsertMetadata.mockResolvedValue(undefined);
    getRpdbApiKey.mockResolvedValue(null);
    trendingCacheGet.mockReturnValue(undefined);
    prismaMock.profile.findMany.mockResolvedValue([{ id: PROFILE_ID }, { id: "22222222-2222-4222-8222-222222222222" }]);
    isAiConfigured.mockResolvedValue(false);
    getAiConfig.mockResolvedValue(null);
    getImageConfig.mockResolvedValue(null);
    loadRecommendations.mockResolvedValue({ metas: [] });
    validateAiProviderUrl.mockReturnValue(true);
    resolveAiProviderUrl.mockResolvedValue(true);
    prismaMock.kV.findUnique.mockResolvedValue(null);
    prismaMock.kV.upsert.mockResolvedValue({});
    prismaMock.kV.deleteMany.mockResolvedValue({ count: 1 });
    prismaMock.watchEvent.findMany.mockResolvedValue([]);
    prismaMock.seriesProgress.findMany.mockResolvedValue([]);
    prismaMock.metadata.findMany.mockResolvedValue([]);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  describe("GET /recommendations", () => {
    it("loads similar titles for an imdbId", async () => {
      loadRecommendations.mockResolvedValue({ metas: [{ id: "tt2" }] });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations?imdbId=tt1&type=series" });

      expect(res.statusCode).toBe(200);
      expect(loadRecommendations).toHaveBeenCalledWith("series", "series", "tt1", expect.anything());
    });

    it("requires an imdbId", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations" });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "imdbId is required" });
    });

    it("rejects an unsupported type", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations?imdbId=tt1&type=episode" });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "type must be one of: movie, series" });
      expect(loadRecommendations).not.toHaveBeenCalled();
    });
  });

  describe("GET /recommendations/personal", () => {
    it("returns nothing when there is no watch history to seed from", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations/personal" });

      expect(res.json()).toEqual({ metas: [] });
      expect(getTmdb).not.toHaveBeenCalled();
    });

    it("seeds movie recommendations from recent watches", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([{ imdbId: "tt1" }]);
      prismaMock.metadata.findMany.mockResolvedValue([{ imdbId: "tt1", tmdbId: 100 }]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations/personal" });

      expect(res.statusCode).toBe(200);
      expect(recommendations).toHaveBeenCalledWith("movie", 100);
      expect(res.json().metas).toEqual([expect.objectContaining({ id: "tt2" })]);
    });

    it("seeds series recommendations from series progress", async () => {
      prismaMock.seriesProgress.findMany.mockResolvedValue([{ seriesImdbId: "tt9" }]);
      prismaMock.metadata.findMany.mockResolvedValue([{ imdbId: "tt9", tmdbId: 900 }]);
      const app = await buildApp();

      await app.inject({ method: "GET", url: "/recommendations/personal?type=series" });

      expect(prismaMock.watchEvent.findMany).not.toHaveBeenCalled();
      expect(recommendations).toHaveBeenCalledWith("series", 900);
    });

    it("never recommends a seed back to the user", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([{ imdbId: "tt1" }]);
      prismaMock.metadata.findMany.mockResolvedValue([{ imdbId: "tt1", tmdbId: 100 }]);
      recommendations.mockResolvedValue([tmdbResult({ imdbId: "tt1" })]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations/personal" });

      expect(res.json().metas).toEqual([]);
    });

    it("clamps the limit to 40", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([{ imdbId: "tt1" }]);
      prismaMock.metadata.findMany.mockResolvedValue([{ imdbId: "tt1", tmdbId: 100 }]);
      recommendations.mockResolvedValue(
        Array.from({ length: 100 }, (_, i) => tmdbResult({ imdbId: `tt${i + 10}` }))
      );
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations/personal?limit=1000" });

      expect(res.json().metas).toHaveLength(40);
    });

    it("prefers AI recommendations when the provider is configured", async () => {
      isAiConfigured.mockResolvedValue(true);
      getAiRecommendations.mockResolvedValue({ metas: [{ id: "ai1" }], reasons: {} });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations/personal" });

      expect(res.json().metas).toEqual([{ id: "ai1" }]);
      expect(prismaMock.watchEvent.findMany).not.toHaveBeenCalled();
    });

    it("falls back to TMDB seeds when the AI call yields nothing", async () => {
      isAiConfigured.mockResolvedValue(true);
      getAiRecommendations.mockResolvedValue(null);
      prismaMock.watchEvent.findMany.mockResolvedValue([{ imdbId: "tt1" }]);
      prismaMock.metadata.findMany.mockResolvedValue([{ imdbId: "tt1", tmdbId: 100 }]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations/personal" });

      expect(res.json().metas).toEqual([expect.objectContaining({ id: "tt2" })]);
    });

    it("degrades to an empty list when TMDB is unavailable", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([{ imdbId: "tt1" }]);
      prismaMock.metadata.findMany.mockResolvedValue([{ imdbId: "tt1", tmdbId: 100 }]);
      getTmdb.mockRejectedValue(new Error("no key"));
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations/personal" });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ metas: [] });
    });

    it("returns an empty list rather than an error for an unsupported type", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations/personal?type=episode" });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ metas: [] });
    });
  });

  describe("GET /recommendations/ai", () => {
    it("returns AI results with their reasons when configured", async () => {
      isAiConfigured.mockResolvedValue(true);
      getAiRecommendations.mockResolvedValue({ metas: [{ id: "tt5" }], reasons: { tt5: "because" } });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations/ai" });

      expect(res.json()).toEqual({ metas: [{ id: "tt5" }], reasons: { tt5: "because" } });
    });

    it("falls back to TMDB seeds with no reasons when AI is not configured", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([{ imdbId: "tt1" }]);
      prismaMock.metadata.findMany.mockResolvedValue([{ imdbId: "tt1", tmdbId: 100 }]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations/ai" });

      expect(res.json()).toMatchObject({ reasons: {} });
      expect(res.json().metas).toHaveLength(1);
    });

    it("returns an empty result for an unsupported type", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/recommendations/ai?type=episode" });

      expect(res.json()).toEqual({ metas: [], reasons: {} });
    });
  });

  describe("GET /trending and /popular", () => {
    it("fetches and caches trending titles", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/trending?type=series&window=day" });

      expect(res.statusCode).toBe(200);
      expect(trending).toHaveBeenCalledWith("series", "day");
      expect(trendingCacheSet).toHaveBeenCalledWith("trending:series:day", expect.anything());
    });

    it("carries each title's backdrop, for Discover's lead", async () => {
      trending.mockResolvedValue([tmdbResult({ background: "https://image.tmdb.org/t/p/w1280/b.jpg" })]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/trending?type=movie" });

      expect(res.json().metas[0].background).toBe("https://image.tmdb.org/t/p/w1280/b.jpg");
    });

    it("treats any window other than `day` as a week", async () => {
      const app = await buildApp();

      await app.inject({ method: "GET", url: "/trending?window=month" });

      expect(trending).toHaveBeenCalledWith("movie", "week");
    });

    it("serves trending from cache without calling TMDB", async () => {
      trendingCacheGet.mockReturnValue({ data: [{ id: "tt9", name: "Cached" }] });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/trending" });

      expect(res.json().metas[0].name).toBe("Cached");
      expect(getTmdb).not.toHaveBeenCalled();
    });

    it("rejects an unsupported trending type", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/trending?type=episode" });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "type must be one of: movie, series" });
    });

    it("rejects an unsupported popular type with the same sentence", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/popular?type=episode" });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "type must be one of: movie, series" });
    });

    it("refuses a repeated window", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/trending?window=day&window=week" });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "window must be given at most once" });
    });

    it("returns 500 when TMDB is unconfigured", async () => {
      getTmdb.mockRejectedValue(new Error("no key"));
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/popular" });

      expect(res.statusCode).toBe(500);
    });

    it("returns 500 and caches nothing when the popular fetch fails", async () => {
      popular.mockRejectedValue(new Error("upstream"));
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/popular" });

      expect(res.statusCode).toBe(500);
      expect(trendingCacheSet).not.toHaveBeenCalled();
    });
  });

  describe("AI config", () => {
    it("redacts the stored headers when reporting the config", async () => {
      getAiConfig.mockResolvedValue(validConfig);
      prismaMock.kV.findUnique.mockResolvedValue({ value: "2026-01-01T00:00:00.000Z" });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/ai/config" });

      expect(res.statusCode).toBe(200);
      const body = res.json();
      expect(body.configured).toBe(true);
      expect(body.config.headers.Authorization).toBe("Bearer ****");
      // The point of the route, stated directly: the stored key never reaches
      // the client, in that header or anywhere else in the payload.
      expect(res.body).not.toContain("sk-test");
      expect(body.lastGeneratedAt).toBe("2026-01-01T00:00:00.000Z");
    });

    it("reports the clamped max_tokens rather than a stale stored value", async () => {
      // A config saved before the floor existed can still hold a
      // truncation-prone number; the settings UI should show what will
      // actually be sent.
      getAiConfig.mockResolvedValue({
        ...validConfig,
        payload: { model: "gpt-4o-mini", max_tokens: 1024 },
      });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/ai/config" });

      expect(res.json().config.payload.max_tokens).toBe(await minAiConfigMaxTokens());
    });

    it("reports unconfigured when no config is stored", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/ai/config" });

      expect(res.json()).toMatchObject({ configured: false, config: null });
    });

    it("saves a valid config and drops the cached recommendations", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/ai/config", payload: { config: validConfig } });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.kV.upsert).toHaveBeenCalled();
      // The caller's account's profiles, and no one else's.
      expect(prismaMock.profile.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: { accountId: "owner-1" } })
      );
      expect(aiRecsCacheDeleteForProfiles).toHaveBeenCalledWith([PROFILE_ID, "22222222-2222-4222-8222-222222222222"]);
    });

    it("keeps the stored key when the config comes back redacted (#977)", async () => {
      // The page loads the config redacted and saves it back after changing
      // only the model: the stored key must survive, not become "****".
      getAiConfig.mockResolvedValue(validConfig);
      const app = await buildApp();

      const loaded = (await app.inject({ method: "GET", url: "/ai/config" })).json().config;
      const res = await app.inject({
        method: "POST",
        url: "/ai/config",
        payload: { config: { ...loaded, payload: { ...loaded.payload, model: "gpt-4.1-mini" } } },
      });

      expect(res.statusCode).toBe(200);
      const saved = JSON.parse(first(prismaMock.kV.upsert.mock.calls, "prismaMock.kV.upsert call")[0].create.value);
      expect(saved.headers).toEqual({ Authorization: "Bearer sk-test" });
      expect(saved.payload.model).toBe("gpt-4.1-mini");
    });

    it("refuses a masked key when no key is stored to keep", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ai/config",
        payload: { config: { ...validConfig, headers: { Authorization: "Bearer ****" } } },
      });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toMatch(/API key/);
      expect(prismaMock.kV.upsert).not.toHaveBeenCalled();
    });

    it("won't send a saved key to an endpoint it was not saved for", async () => {
      // Switching the provider keeps the masked key in the form; reusing it
      // would hand the saved key to the new host.
      getAiConfig.mockResolvedValue(validConfig);
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ai/config",
        payload: {
          config: { ...validConfig, url: "https://other.example.net/v1/chat/completions", headers: { Authorization: "Bearer ****" } },
        },
      });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.kV.upsert).not.toHaveBeenCalled();
    });

    it("stores a newly pasted key over the saved one", async () => {
      getAiConfig.mockResolvedValue(validConfig);
      const app = await buildApp();

      await app.inject({
        method: "POST",
        url: "/ai/config",
        payload: { config: { ...validConfig, headers: { Authorization: "Bearer sk-new" } } },
      });

      const saved = JSON.parse(first(prismaMock.kV.upsert.mock.calls, "prismaMock.kV.upsert call")[0].create.value);
      expect(saved.headers).toEqual({ Authorization: "Bearer sk-new" });
    });

    it("rejects a URL the SSRF guard refuses", async () => {
      validateAiProviderUrl.mockReturnValue(false);
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ai/config",
        payload: { config: { ...validConfig, url: "http://169.254.169.254/" } },
      });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.kV.upsert).not.toHaveBeenCalled();
    });

    it("refuses a config that isn't an object, and keeps the url sentence for a missing one", async () => {
      const app = await buildApp();

      const notObject = await app.inject({ method: "POST", url: "/ai/config", payload: { config: "x" } });
      const missing = await app.inject({ method: "POST", url: "/ai/config" });

      expect(notObject.statusCode).toBe(400);
      expect(notObject.json()).toEqual({ error: "config must be an object" });
      expect(missing.statusCode).toBe(400);
      expect(missing.json().error).toMatch(/^config\.url must be an http\(s\) URL/);
    });

    it("rejects a config with no model", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ai/config",
        payload: { config: { ...validConfig, payload: {} } },
      });

      expect(res.statusCode).toBe(400);
    });

    it("rejects headers sent as an array", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ai/config",
        payload: { config: { ...validConfig, headers: ["Authorization: x"] } },
      });

      expect(res.statusCode).toBe(400);
    });

    it("clamps a too-small max_tokens up to the floor", async () => {
      // Below the floor the model truncates its JSON mid-response, which reads
      // as "AI recommendations are broken" rather than as a config problem.
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ai/config",
        payload: { config: { ...validConfig, payload: { model: "m", max_tokens: 16 } } },
      });

      expect(res.statusCode).toBe(200);
      const saved = JSON.parse(first(prismaMock.kV.upsert.mock.calls, "prismaMock.kV.upsert call")[0].create.value);
      expect(saved.payload.max_tokens).toBe(await minAiConfigMaxTokens());
    });

    it("keeps a max_tokens already above the floor", async () => {
      const app = await buildApp();

      await app.inject({
        method: "POST",
        url: "/ai/config",
        payload: { config: { ...validConfig, payload: { model: "m", max_tokens: 8000 } } },
      });

      const saved = JSON.parse(first(prismaMock.kV.upsert.mock.calls, "prismaMock.kV.upsert call")[0].create.value);
      expect(saved.payload.max_tokens).toBe(8000);
    });

    it("rejects a negative max_tokens", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ai/config",
        payload: { config: { ...validConfig, payload: { model: "m", max_tokens: -1 } } },
      });

      expect(res.statusCode).toBe(400);
    });

    it("clears both the config and the last-generated marker on delete", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: "/ai/config" });

      expect(res.json()).toEqual({ configured: false });
      expect(prismaMock.kV.deleteMany).toHaveBeenCalledWith({
        // The caller's own config.
        where: { key: { in: ["ai:config:owner-1", "ai:lastRecsGeneratedAt:owner-1"] } },
      });
    });
  });

  describe("POST /ai/test", () => {
    it("reports success when the provider replies", async () => {
      vi.stubGlobal(
        "fetch",
        vi.fn().mockResolvedValue({
          ok: true,
          body: new Response(JSON.stringify({ choices: [{ message: { content: " OK " } }] })).body,
        })
      );
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/ai/test", payload: { config: validConfig } });

      expect(res.json()).toEqual({ success: true });
    });

    it("tests a redacted config with the stored key, not with ****", async () => {
      getAiConfig.mockResolvedValue(validConfig);
      const fetchMock = vi.fn().mockResolvedValue({
        ok: true,
        body: new Response(JSON.stringify({ choices: [{ message: { content: "OK" } }] })).body,
      });
      vi.stubGlobal("fetch", fetchMock);
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ai/test",
        payload: { config: { ...validConfig, headers: { Authorization: "Bearer ****" } } },
      });

      expect(res.json()).toEqual({ success: true });
      const init = first(fetchMock.mock.calls, "fetch call")[1] as RequestInit;
      expect((init.headers as Record<string, string>).Authorization).toBe("Bearer sk-test");
    });

    it("won't test a saved key against another endpoint", async () => {
      getAiConfig.mockResolvedValue(validConfig);
      const fetchMock = vi.fn();
      vi.stubGlobal("fetch", fetchMock);
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ai/test",
        payload: { config: { ...validConfig, url: "https://other.example.net/v1", headers: { Authorization: "Bearer ****" } } },
      });

      expect(res.json()).toMatchObject({ success: false, outcome: "misconfigured" });
      expect(fetchMock).not.toHaveBeenCalled();
    });

    it("never reflects what the endpoint answered", async () => {
      // A LAN service that answers 200 with JSON would otherwise have its first
      // bytes read back through this endpoint.
      vi.stubGlobal(
        "fetch",
        vi.fn().mockResolvedValue({
          ok: true,
          body: new Response(JSON.stringify({ choices: [{ message: { content: "db password is hunter2" } }] })).body,
        })
      );
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/ai/test", payload: { config: validConfig } });

      expect(res.json()).toEqual({ success: true });
      expect(res.body).not.toContain("hunter2");
    });

    it("does not follow redirects, so an allowed host cannot bounce the request inward", async () => {
      const fetchMock = vi.fn().mockResolvedValue({
        ok: true,
        body: new Response(JSON.stringify({ choices: [{ message: { content: "OK" } }] })).body,
      });
      vi.stubGlobal("fetch", fetchMock);
      const app = await buildApp();

      await app.inject({ method: "POST", url: "/ai/test", payload: { config: validConfig } });

      expect(first(fetchMock.mock.calls, "fetchMock call")[1]).toMatchObject({ redirect: "error" });
    });

    it("sends the saved model and nothing else that could make the test cost more", async () => {
      const fetchMock = vi.fn().mockResolvedValue({ ok: true, body: new Response("{}").body });
      vi.stubGlobal("fetch", fetchMock);
      const app = await buildApp();
      const config = { ...validConfig, payload: { ...validConfig.payload, n: 100, tools: [{}] } };
      await app.inject({ method: "POST", url: "/ai/test", payload: { config } });

      const sent = JSON.parse((first(fetchMock.mock.calls, "fetchMock call")[1] as { body: string }).body) as object;
      expect(Object.keys(sent).sort()).toEqual(["max_tokens", "messages", "model", "stream"]);
    });

    it("reports neither the upstream body nor its status code", async () => {
      // Either would turn this endpoint into an SSRF probe with a readable
      // answer: the body leaks the response, and 401 against 404 is enough to
      // fingerprint what is listening on a LAN port.
      const secret = "internal service says: db password is hunter2";
      vi.stubGlobal(
        "fetch",
        vi.fn().mockResolvedValue({ ok: false, status: 401, json: async () => ({ error: secret }) })
      );
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/ai/test", payload: { config: validConfig } });

      expect(res.json()).toMatchObject({ success: false, outcome: "rejected" });
      expect(res.body).not.toContain("hunter2");
      expect(res.body).not.toContain("401");
    });

    it("gives an unusable 200 the same verdict as a refusal", async () => {
      // Something is listening and speaks HTTP but is not an OpenAI-compatible
      // provider. Saying so separately would be another bit of the port scan.
      vi.stubGlobal(
        "fetch",
        vi.fn().mockResolvedValue({
          ok: true,
          body: new Response("<html>").body,
        })
      );
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/ai/test", payload: { config: validConfig } });

      expect(res.json()).toMatchObject({ success: false, outcome: "rejected" });
    });

    it("stops reading an answer past the size limit", async () => {
      const cancelled = vi.fn();
      const chunk = new Uint8Array(256 * 1024);
      vi.stubGlobal(
        "fetch",
        // Never ends: only the reader giving up finishes this test.
        vi.fn().mockResolvedValue({
          ok: true,
          body: new ReadableStream({ pull: (controller) => controller.enqueue(chunk), cancel: cancelled }),
        })
      );
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/ai/test", payload: { config: validConfig } });

      expect(res.json()).toMatchObject({ success: false, outcome: "rejected" });
      expect(cancelled).toHaveBeenCalledOnce();
    });

    it("refuses a URL whose hostname resolves to a blocked address", async () => {
      resolveAiProviderUrl.mockResolvedValue(false);
      const fetchMock = vi.fn();
      vi.stubGlobal("fetch", fetchMock);
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/ai/test", payload: { config: validConfig } });

      expect(res.json().success).toBe(false);
      expect(fetchMock).not.toHaveBeenCalled();
    });

    it("reports a transport failure as one verdict, not as the socket error", async () => {
      // `ECONNREFUSED` against a timeout is the difference between a closed
      // port and a filtered one — the whole answer a port scan is after.
      vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new Error("connect ECONNREFUSED 10.0.0.5:22")));
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/ai/test", payload: { config: validConfig } });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toMatchObject({ success: false, outcome: "unreachable" });
      expect(res.body).not.toContain("ECONNREFUSED");
      expect(res.body).not.toContain("10.0.0.5");
    });

    it("rejects an invalid config without making a request", async () => {
      const fetchMock = vi.fn();
      vi.stubGlobal("fetch", fetchMock);
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/ai/test", payload: { config: { url: "x" } } });

      expect(res.json().success).toBe(false);
      expect(fetchMock).not.toHaveBeenCalled();
    });
  });

  describe("POST /recommendations/ai/refresh", () => {
    it("drops the cached AI recommendations", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/recommendations/ai/refresh" });

      expect(res.json()).toEqual({ refreshed: true });
      // Only the requesting profile's: any account could call this.
      expect(aiRecsCacheDeleteForProfiles).toHaveBeenCalledWith([PROFILE_ID]);
    });
  });

  describe("image-generation provider (#1647)", () => {
    const imageConfig = {
      url: "https://api.example.com/v1/images/generations",
      headers: { Authorization: "Bearer sk-img" },
      payload: { model: "gpt-image-1" },
    };

    it("shows the account's provider with its key hidden, and what each request costs", async () => {
      getImageConfig.mockResolvedValue(imageConfig);
      const app = await buildApp();
      const body = (await app.inject({ method: "GET", url: "/ai/image-config" })).json();
      expect(getImageConfig).toHaveBeenCalledWith("owner-1");
      expect(body).toMatchObject({ configured: true, imagesPerRequest: 2, dailyLimit: 20 });
      expect(body.config.headers.Authorization).toBe("Bearer ****");
      expect(JSON.stringify(body)).not.toContain("sk-img");
    });

    it("saves it for the account, without a prompt or count of its own", async () => {
      const app = await buildApp();
      const res = await app.inject({
        method: "POST",
        url: "/ai/image-config",
        payload: { config: { ...imageConfig, payload: { model: " gpt-image-1 ", quality: "low", prompt: "x", n: 9 } } },
      });
      expect(res.statusCode).toBe(200);
      const call = first(prismaMock.kV.upsert.mock.calls, "prismaMock.kV.upsert call")[0];
      expect(call.where.key).toBe("ai:imageConfig:owner-1");
      const saved = JSON.parse(call.create.value);
      expect(saved).toEqual({ ...imageConfig, payload: { model: "gpt-image-1", quality: "low" } });
    });

    it("keeps the stored key when saved back redacted, and only for the same address", async () => {
      getImageConfig.mockResolvedValue(imageConfig);
      const app = await buildApp();
      const loaded = (await app.inject({ method: "GET", url: "/ai/image-config" })).json().config;
      expect((await app.inject({ method: "POST", url: "/ai/image-config", payload: { config: loaded } })).statusCode).toBe(200);
      const saved = JSON.parse(first(prismaMock.kV.upsert.mock.calls, "prismaMock.kV.upsert call")[0].create.value);
      expect(saved.headers).toEqual({ Authorization: "Bearer sk-img" });

      const moved = await app.inject({
        method: "POST",
        url: "/ai/image-config",
        payload: { config: { ...loaded, url: "https://elsewhere.example.net/v1/images/generations" } },
      });
      expect(moved.statusCode).toBe(400);
    });

    it("refuses an address it may not reach and a config with no model", async () => {
      const app = await buildApp();
      validateAiProviderUrl.mockReturnValueOnce(false);
      expect((await app.inject({ method: "POST", url: "/ai/image-config", payload: { config: { ...imageConfig, url: "http://169.254.169.254/" } } })).statusCode).toBe(400);
      expect((await app.inject({ method: "POST", url: "/ai/image-config", payload: { config: { ...imageConfig, payload: {} } } })).statusCode).toBe(400);
      expect(prismaMock.kV.upsert).not.toHaveBeenCalled();
    });

    it("removes it", async () => {
      const app = await buildApp();
      const res = await app.inject({ method: "DELETE", url: "/ai/image-config" });
      expect(res.json()).toEqual({ configured: false });
      expect(prismaMock.kV.deleteMany).toHaveBeenCalledWith({ where: { key: "ai:imageConfig:owner-1" } });
    });
  });
});
