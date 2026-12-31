import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

const discoverByProvider = vi.fn();
const discoverAnime = vi.fn();
const getTmdb = vi.fn();
const getRegionSetting = vi.fn();
const upsertMetadata = vi.fn();
const getRpdbApiKey = vi.fn();
const trendingCacheGet = vi.fn();
const trendingCacheSet = vi.fn();
const streamingCacheGet = vi.fn();
const streamingCacheSet = vi.fn();

// Every caller is the account "owner-1" (lib/test-fixtures/integration-owner-mock.ts).
vi.mock("../lib/integration-owner.js", async () =>
  (await import("../lib/test-fixtures/integration-owner-mock.js")).integrationOwnerMock
);
vi.mock("../lib/tmdb-client.js", () => ({ getTmdb: () => getTmdb() }));
vi.mock("../lib/settings.js", () => ({ getRegionSetting: () => getRegionSetting() }));
vi.mock("../lib/metadata.js", () => ({ upsertMetadata: (...a: unknown[]) => upsertMetadata(...a) }));
vi.mock("../lib/rpdb.js", () => ({
  rpdbKeyFor: () => getRpdbApiKey(),
  applyRpdbToMetaList: (metas: unknown[], key: string | null) =>
    key ? metas.map((m) => ({ ...(m as object), poster: "rpdb" })) : metas,
}));
vi.mock("../lib/cache.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/cache.js")>()),
  trendingCacheGet: (...a: unknown[]) => trendingCacheGet(...a),
  trendingCacheSet: (...a: unknown[]) => trendingCacheSet(...a),
  streamingCache: {
    get: (...a: unknown[]) => streamingCacheGet(...a),
    set: (...a: unknown[]) => streamingCacheSet(...a),
  },
}));

const buildApp = (): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./streaming.js"));

const payload = (over: Record<string, unknown> = {}) => ({
  imdbId: "tt1",
  name: "A Title",
  poster: "https://image.tmdb.org/p.jpg",
  year: 2020,
  description: "desc",
  genres: ["Drama"],
  rating: 7,
  ...over,
});

describe("streaming routes", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getTmdb.mockResolvedValue({ discoverByProvider, discoverAnime });
    discoverByProvider.mockResolvedValue([payload()]);
    discoverAnime.mockResolvedValue([payload()]);
    getRegionSetting.mockResolvedValue("US");
    upsertMetadata.mockResolvedValue(undefined);
    getRpdbApiKey.mockResolvedValue(null);
    trendingCacheGet.mockReturnValue(undefined);
    streamingCacheGet.mockReturnValue(undefined);
  });

  describe("GET /streaming", () => {
    it("discovers titles for a known provider", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/streaming?provider=netflix&type=movie" });

      expect(res.statusCode).toBe(200);
      expect(discoverByProvider).toHaveBeenCalledWith("movie", 8, "US");
      expect(res.json()).toMatchObject({ provider: "Netflix" });
    });

    it("matches a provider key case-insensitively", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/streaming?provider=NETFLIX" });

      expect(res.statusCode).toBe(200);
    });

    it("lists the available providers when none is given", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/streaming?type=movie" });

      expect(res.statusCode).toBe(400);
      expect(res.json().available).toEqual(
        expect.arrayContaining([expect.objectContaining({ key: "netflix" })])
      );
    });

    it("rejects an unknown provider", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/streaming?provider=nowtv" });

      expect(res.statusCode).toBe(400);
      expect(discoverByProvider).not.toHaveBeenCalled();
    });

    it("rejects a type that is not movie or series", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/streaming?provider=netflix&type=episode" });

      expect(res.statusCode).toBe(400);
    });

    it("prefers an explicit region over the stored setting", async () => {
      const app = await buildApp();

      await app.inject({ method: "GET", url: "/streaming?provider=netflix&region=GB" });

      expect(discoverByProvider).toHaveBeenCalledWith("movie", 8, "GB");
      expect(getRegionSetting).not.toHaveBeenCalled();
    });

    it("keys the cache by provider, type and region", async () => {
      const app = await buildApp();

      await app.inject({ method: "GET", url: "/streaming?provider=netflix&type=series&region=GB" });

      expect(streamingCacheSet).toHaveBeenCalledWith("streaming:netflix:series:GB", expect.anything());
    });

    it("normalizes a lowercase region before using it as a key", async () => {
      const app = await buildApp();

      await app.inject({ method: "GET", url: "/streaming?provider=netflix&region=gb" });

      expect(streamingCacheSet).toHaveBeenCalledWith("streaming:netflix:movie:GB", expect.anything());
    });

    // Every distinct region is a cache entry in the shared catalog cache, so
    // free text would let one caller evict everyone else's.
    it.each(["", "USA", "1A", "U", "us-east", "%00"])("rejects the region %j without touching the cache", async (region) => {
      const app = await buildApp();

      const res = await app.inject({
        method: "GET",
        url: `/streaming?provider=netflix&region=${encodeURIComponent(region)}`,
      });

      expect(res.statusCode).toBe(400);
      expect(streamingCacheGet).not.toHaveBeenCalled();
      expect(streamingCacheSet).not.toHaveBeenCalled();
      expect(discoverByProvider).not.toHaveBeenCalled();
    });

    it("serves a cache hit without calling TMDB", async () => {
      streamingCacheGet.mockReturnValue({ data: [{ id: "tt9", type: "movie", name: "Cached" }] });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/streaming?provider=netflix" });

      expect(res.statusCode).toBe(200);
      expect(res.json().metas[0].name).toBe("Cached");
      expect(getTmdb).not.toHaveBeenCalled();
    });

    it("applies RPDB posters to a cached response too", async () => {
      streamingCacheGet.mockReturnValue({ data: [{ id: "tt9", type: "movie", name: "Cached" }] });
      getRpdbApiKey.mockResolvedValue("rpdb-key");
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/streaming?provider=netflix" });

      expect(res.json().metas[0].poster).toBe("rpdb");
    });

    it("returns 500 when the discover call fails", async () => {
      discoverByProvider.mockRejectedValue(new Error("upstream"));
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/streaming?provider=netflix" });

      expect(res.statusCode).toBe(500);
      expect(streamingCacheSet).not.toHaveBeenCalled();
    });

    it("answers 503 tmdb_not_configured, not a 500, when there is no TMDB key", async () => {
      const { TmdbNotConfiguredError } = await import("../lib/tmdb-errors.js");
      getTmdb.mockRejectedValue(new TmdbNotConfiguredError());
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/streaming?provider=netflix" });

      expect(res.statusCode).toBe(503);
      expect(res.json()).toMatchObject({ code: "tmdb_not_configured" });
    });
  });

  describe("GET /streaming/providers", () => {
    it("returns the provider catalogue", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/streaming/providers" });

      expect(res.statusCode).toBe(200);
      expect(res.json().providers).toEqual(
        expect.arrayContaining([expect.objectContaining({ key: "crunchyroll", name: "Crunchyroll" })])
      );
    });

    it("marks the route deprecated with a link to the docs", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/streaming/providers" });

      expect(res.statusCode).toBe(200);
      expect(res.headers.deprecation).toBe("true");
      expect(res.headers.link).toBe(
        '<https://github.com/TheShield2594/fetch/blob/main/web/docs/api.md#deprecated-routes>; rel="deprecation"'
      );
    });

    it("does not mark /streaming itself deprecated", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/streaming?provider=netflix&type=movie" });

      expect(res.statusCode).toBe(200);
      expect(res.headers.deprecation).toBeUndefined();
      expect(res.headers.link).toBeUndefined();
    });
  });

  describe("GET /anime", () => {
    it("defaults to series", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/anime" });

      expect(res.statusCode).toBe(200);
      expect(discoverAnime).toHaveBeenCalledWith("series");
      expect(trendingCacheSet).toHaveBeenCalledWith("anime:series", expect.anything());
    });

    it("supports anime films", async () => {
      const app = await buildApp();

      await app.inject({ method: "GET", url: "/anime?type=movie" });

      expect(discoverAnime).toHaveBeenCalledWith("movie");
    });

    it("rejects an unsupported type", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/anime?type=episode" });

      expect(res.statusCode).toBe(400);
    });

    it("returns 500 when the anime discover call fails", async () => {
      discoverAnime.mockRejectedValue(new Error("upstream"));
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/anime" });

      expect(res.statusCode).toBe(500);
    });
  });
});
