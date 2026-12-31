import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

const prismaMock = {
  kV: { findUnique: vi.fn() },
  metadata: { findMany: vi.fn(), count: vi.fn(), updateMany: vi.fn() },
};

const loadMeta = vi.fn();
const loadCast = vi.fn();
const loadSeasons = vi.fn();
const loadSpecials = vi.fn();
const loadEpisodes = vi.fn();
const loadProviders = vi.fn();
const loadLogo = vi.fn();
const loadNextEpisode = vi.fn();
const loadVideos = vi.fn();
const loadCollection = vi.fn();
const loadRecommendations = vi.fn();
const syncMetadata = vi.fn();
const upsertMetadata = vi.fn();
const getTmdb = vi.fn();
const findByImdbId = vi.fn();
const getOmdbApiKey = vi.fn();

const EMPTY_PROVIDERS = { flatrate: [], rent: [], buy: [] };

// Every caller is the account "owner-1" (lib/test-fixtures/integration-owner-mock.ts).
vi.mock("../lib/integration-owner.js", async () =>
  (await import("../lib/test-fixtures/integration-owner-mock.js")).integrationOwnerMock
);
vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));
vi.mock("../lib/detail.js", () => ({
  EMPTY_PROVIDERS,
  loadMeta: (...a: unknown[]) => loadMeta(...a),
  loadCast: (...a: unknown[]) => loadCast(...a),
  loadSeasons: (...a: unknown[]) => loadSeasons(...a),
  loadSpecials: (...a: unknown[]) => loadSpecials(...a),
  loadEpisodes: (...a: unknown[]) => loadEpisodes(...a),
  loadProviders: (...a: unknown[]) => loadProviders(...a),
  loadLogo: (...a: unknown[]) => loadLogo(...a),
  loadNextEpisode: (...a: unknown[]) => loadNextEpisode(...a),
  loadVideos: (...a: unknown[]) => loadVideos(...a),
  loadCollection: (...a: unknown[]) => loadCollection(...a),
}));
vi.mock("../lib/recommendations.js", () => ({
  loadRecommendations: (...a: unknown[]) => loadRecommendations(...a),
}));
vi.mock("../lib/metadata.js", () => ({
  METADATA_FRESHNESS_MS: 7 * 24 * 60 * 60 * 1000,
  syncMetadata: (...a: unknown[]) => syncMetadata(...a),
  upsertMetadata: (...a: unknown[]) => upsertMetadata(...a),
}));
vi.mock("../lib/rpdb.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/rpdb.js")>()),
  rpdbKeyFor: async () => null,
}));
vi.mock("../lib/tmdb-client.js", () => ({ getTmdb: () => getTmdb() }));
vi.mock("../lib/omdb.js", () => ({
  getOmdbApiKey: () => getOmdbApiKey(),
  fetchOmdbRatings: vi.fn().mockResolvedValue(null),
  upsertOmdbRatings: vi.fn().mockResolvedValue(undefined),
}));
vi.mock("../lib/dropped-shows.js", () => ({
  droppedSeriesKey: (profileId: string, imdbId: string) => `dropped:${profileId}:${imdbId}`,
}));
vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
}));

const buildApp = (): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./metadata.js"));

describe("metadata routes", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    loadMeta.mockResolvedValue({ id: "tt1", name: "A Title" });
    loadCast.mockResolvedValue({ cast: [{ name: "An Actor" }], director: "A Director" });
    loadSeasons.mockResolvedValue([{ season: 1 }]);
    loadSpecials.mockResolvedValue(null);
    loadEpisodes.mockResolvedValue([{ episode: 1 }]);
    loadProviders.mockResolvedValue({ flatrate: [{ name: "Netflix" }], rent: [], buy: [] });
    loadRecommendations.mockResolvedValue({ metas: [{ id: "tt2" }] });
    loadLogo.mockResolvedValue(null);
    loadNextEpisode.mockResolvedValue(null);
    loadVideos.mockResolvedValue([]);
    loadCollection.mockResolvedValue(null);
    prismaMock.kV.findUnique.mockResolvedValue(null);
    prismaMock.metadata.findMany.mockResolvedValue([]);
    prismaMock.metadata.count.mockResolvedValue(0);
    prismaMock.metadata.updateMany.mockResolvedValue({ count: 0 });
    getTmdb.mockResolvedValue({ findByImdbId });
    getOmdbApiKey.mockResolvedValue(null);
  });

  describe("GET /meta/:type/:imdbId", () => {
    it("returns the metadata for a known title", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1" });

      expect(res.statusCode).toBe(200);
      expect(loadMeta).toHaveBeenCalledWith("movie", "tt1", null, expect.anything());
    });

    it("rejects a type that is not movie or series", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/episode/tt1" });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "type must be one of: movie, series" });
      expect(loadMeta).not.toHaveBeenCalled();
    });

    it("404s when nothing is found", async () => {
      loadMeta.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1" });

      expect(res.statusCode).toBe(404);
    });

    it("returns 500 when the lookup throws", async () => {
      loadMeta.mockRejectedValue(new Error("upstream"));
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1" });

      expect(res.statusCode).toBe(500);
    });
  });

  describe("GET /meta/:type/:imdbId/cast", () => {
    it("returns the cast and marks the route deprecated with a link to the docs", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1/cast" });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ cast: [{ name: "An Actor" }], director: "A Director" });
      expect(loadCast).toHaveBeenCalledWith("movie", "tt1", expect.anything());
      expect(res.headers.deprecation).toBe("true");
      expect(res.headers.link).toBe(
        '<https://github.com/TheShield2594/fetch/blob/main/web/docs/api.md#deprecated-routes>; rel="deprecation"'
      );
    });

    it("answers the deprecation headers on its invalid-type error too", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/episode/tt1/cast" });

      expect(res.statusCode).toBe(400);
      expect(loadCast).not.toHaveBeenCalled();
      expect(res.headers.deprecation).toBe("true");
    });

    it("does not mark the non-deprecated meta route", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1" });

      expect(res.statusCode).toBe(200);
      expect(res.headers.deprecation).toBeUndefined();
    });
  });

  describe("GET /meta/series/:imdbId/season/:seasonNumber/episodes", () => {
    it("loads a season's episodes", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/series/tt1/season/2/episodes" });

      expect(res.statusCode).toBe(200);
      expect(loadEpisodes).toHaveBeenCalledWith("tt1", 2, expect.anything());
    });

    // #1308: season 0 is the specials.
    it("loads the specials as season 0", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/series/tt1/season/0/episodes" });

      expect(res.statusCode).toBe(200);
      expect(loadEpisodes).toHaveBeenCalledWith("tt1", 0, expect.anything());
    });

    it("rejects a negative season number", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/series/tt1/season/-1/episodes" });

      expect(res.statusCode).toBe(400);
      expect(loadEpisodes).not.toHaveBeenCalled();
    });

    it("rejects a non-numeric season", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/series/tt1/season/two/episodes" });

      expect(res.statusCode).toBe(400);
    });
  });

  describe("GET /meta/:type/:imdbId/providers", () => {
    it("degrades to an empty provider set for an unknown type", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/book/tt1/providers" });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ providers: EMPTY_PROVIDERS });
    });
  });

  // #1093
  describe("GET /meta/:type/:imdbId/videos", () => {
    it("returns the title's trailers", async () => {
      loadVideos.mockResolvedValue([{ key: "abc123XYZ", name: "Official Trailer", site: "YouTube" }]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1/videos" });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ videos: [{ key: "abc123XYZ", name: "Official Trailer", site: "YouTube" }] });
      expect(loadVideos).toHaveBeenCalledWith("movie", "tt1", expect.anything());
    });

    it("answers none when the lookup fails", async () => {
      loadVideos.mockRejectedValue(new Error("tmdb down"));
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/series/tt1/videos" });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ videos: [] });
    });

    it("rejects an unknown type", async () => {
      const app = await buildApp();
      const res = await app.inject({ method: "GET", url: "/meta/episode/tt1/videos" });
      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "type must be one of: movie, series" });
    });
  });

  describe("GET /meta/movie/:imdbId/collection", () => {
    it("returns the film's franchise, or null when the lookup fails", async () => {
      loadCollection.mockResolvedValue({ id: 10, name: "Toy Story Collection", parts: [] });
      const app = await buildApp();
      expect((await app.inject({ method: "GET", url: "/meta/movie/tt0114709/collection" })).json()).toEqual({
        collection: { id: 10, name: "Toy Story Collection", parts: [] },
      });

      loadCollection.mockRejectedValue(new Error("tmdb down"));
      expect((await app.inject({ method: "GET", url: "/meta/movie/tt0114709/collection" })).json()).toEqual({
        collection: null,
      });
    });
  });

  describe("GET /meta/:type/:imdbId/bundle", () => {
    it("returns every section of the detail panel in one response", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/series/tt1/bundle" });

      expect(res.statusCode).toBe(200);
      const body = res.json();
      expect(body.meta).toMatchObject({ name: "A Title" });
      expect(body.cast).toHaveLength(1);
      expect(body.director).toBe("A Director");
      expect(body.recommendations).toHaveLength(1);
      expect(body.seasons).toHaveLength(1);
    });

    // #1308
    it("returns a series' specials beside its seasons, never among them", async () => {
      loadSeasons.mockResolvedValue([{ seasonNumber: 1, name: "Season 1", episodeCount: 8 }]);
      loadSpecials.mockResolvedValue({ episodeCount: 3 });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/series/tt1/bundle" });

      expect(res.json().specials).toEqual({ episodeCount: 3 });
      expect(res.json().seasons).toEqual([{ seasonNumber: 1, name: "Season 1", episodeCount: 8 }]);
    });

    it("skips the seasons and dropped lookups for a movie", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1/bundle" });

      expect(res.json()).toMatchObject({ seasons: [], specials: null, dropped: false });
      expect(loadSeasons).not.toHaveBeenCalled();
      expect(loadSpecials).not.toHaveBeenCalled();
      expect(prismaMock.kV.findUnique).not.toHaveBeenCalled();
    });

    it("reports a series the profile has dropped", async () => {
      prismaMock.kV.findUnique.mockResolvedValue({ key: `dropped:${PROFILE_ID}:tt1`, value: "1" });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/series/tt1/bundle" });

      expect(res.json().dropped).toBe(true);
    });

    it("still renders the panel when an optional section fails", async () => {
      // Each section degrades on its own; one failing upstream must not take
      // the whole panel down.
      loadCast.mockRejectedValue(new Error("tmdb down"));
      loadProviders.mockRejectedValue(new Error("tmdb down"));
      loadRecommendations.mockRejectedValue(new Error("tmdb down"));
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1/bundle" });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toMatchObject({ cast: [], director: null, providers: EMPTY_PROVIDERS, recommendations: [] });
    });

    it("answers without a slow recommendations rail, flagging it as pending", async () => {
      loadRecommendations.mockReturnValue(new Promise(() => {}));
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1/bundle" });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toMatchObject({ recommendations: [], recommendationsPending: true });
      expect(res.json().cast).toHaveLength(1);
    });

    it("does not flag a rail that arrived in time", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1/bundle" });

      expect(res.json().recommendationsPending).toBe(false);
    });

    // #1115
    it("adds the logo and, for a series, the next episode to the meta", async () => {
      loadLogo.mockResolvedValue("https://image.tmdb.org/t/p/w500/logo.png");
      loadNextEpisode.mockResolvedValue({ season: 2, episode: 5, name: "Next", airDate: "2026-12-20" });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/series/tt1/bundle" });

      expect(res.json().meta).toMatchObject({
        name: "A Title",
        logo: "https://image.tmdb.org/t/p/w500/logo.png",
        nextEpisode: { season: 2, episode: 5, name: "Next", airDate: "2026-12-20" },
      });
    });

    it("asks no next episode for a film, and leaves both null when they fail", async () => {
      loadLogo.mockRejectedValue(new Error("tmdb down"));
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1/bundle" });

      expect(res.statusCode).toBe(200);
      expect(res.json().meta).toMatchObject({ logo: null, nextEpisode: null });
      expect(loadNextEpisode).not.toHaveBeenCalled();
    });

    // #1015
    it("carries a film's franchise", async () => {
      const collection = {
        id: 10,
        name: "Toy Story Collection",
        parts: [{ imdbId: "tt0114709", name: "Toy Story", year: 1995, poster: null, releaseDate: "1995-11-22" }],
      };
      loadCollection.mockResolvedValue(collection);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt0114709/bundle" });

      expect(res.json()).toMatchObject({ collection, collectionPending: false });
      expect(loadCollection).toHaveBeenCalledWith("tt0114709", expect.anything());
    });

    it("has no franchise for a film in none, a failed lookup, or a series", async () => {
      const app = await buildApp();
      expect((await app.inject({ method: "GET", url: "/meta/movie/tt1/bundle" })).json()).toMatchObject({
        collection: null,
        collectionPending: false,
      });

      loadCollection.mockRejectedValue(new Error("no TMDB key"));
      expect((await app.inject({ method: "GET", url: "/meta/movie/tt1/bundle" })).json()).toMatchObject({
        collection: null,
        collectionPending: false,
      });

      loadCollection.mockClear();
      expect((await app.inject({ method: "GET", url: "/meta/series/tt1/bundle" })).json().collection).toBeNull();
      expect(loadCollection).not.toHaveBeenCalled();
    });

    it("answers without a slow franchise, flagging it as pending", async () => {
      loadCollection.mockReturnValue(new Promise(() => {}));
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1/bundle" });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toMatchObject({ collection: null, collectionPending: true });
    });

    it("404s when the title itself is missing", async () => {
      loadMeta.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/meta/movie/tt1/bundle" });

      expect(res.statusCode).toBe(404);
    });
  });

  describe("POST /metadata/sync", () => {
    it("syncs a title from TMDB", async () => {
      syncMetadata.mockResolvedValue({ imdbId: "tt1", name: "A Title" });
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/metadata/sync",
        payload: { imdbId: " tt1 ", type: "movie" },
      });

      expect(res.statusCode).toBe(200);
      expect(syncMetadata).toHaveBeenCalledWith("tt1", "movie", expect.anything());
    });

    it("404s when TMDB has no record of the title", async () => {
      syncMetadata.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/metadata/sync",
        payload: { imdbId: "tt1", type: "movie" },
      });

      expect(res.statusCode).toBe(404);
    });

    it("requires a type", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/metadata/sync", payload: { imdbId: "tt1" } });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "type must be one of: movie, series" });
    });

    it("requires an imdbId", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/metadata/sync", payload: { type: "movie" } });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "imdbId is required" });
    });

    it.each([
      [{ imdbId: 1, type: "movie" }, "imdbId must be a string"],
      [{ imdbId: "tt1", type: ["movie"] }, "type must be a string"],
    ])("refuses a wrongly typed field: %j", async (payload, error) => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/metadata/sync", payload });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error });
      expect(syncMetadata).not.toHaveBeenCalled();
    });
  });

  describe("POST /metadata/refresh-all", () => {
    it("short-circuits when there is nothing stored", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/metadata/refresh-all" });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ refreshed: 0, processed: 0, total: 0, limit: 50 });
      expect(getTmdb).not.toHaveBeenCalled();
    });

    it("caps the limit at 500", async () => {
      const app = await buildApp();

      await app.inject({ method: "POST", url: "/metadata/refresh-all?limit=100000" });

      expect(prismaMock.metadata.findMany).toHaveBeenCalledWith(expect.objectContaining({ take: 500 }));
    });

    it("refuses a repeated limit", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/metadata/refresh-all?limit=5&limit=6" });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "limit must be given at most once" });
      expect(prismaMock.metadata.findMany).not.toHaveBeenCalled();
    });

    it("falls back to 50 for a non-numeric limit", async () => {
      const app = await buildApp();

      await app.inject({ method: "POST", url: "/metadata/refresh-all?limit=lots" });

      expect(prismaMock.metadata.findMany).toHaveBeenCalledWith(expect.objectContaining({ take: 50 }));
    });

    it("counts only the rows TMDB actually returned", async () => {
      prismaMock.metadata.findMany.mockResolvedValue([
        { imdbId: "tt1", type: "movie" },
        { imdbId: "tt2", type: "movie" },
      ]);
      findByImdbId.mockResolvedValueOnce({ imdbId: "tt1" }).mockResolvedValueOnce(null);
      upsertMetadata.mockResolvedValue(undefined);
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/metadata/refresh-all" });

      expect(res.json()).toMatchObject({ refreshed: 1, processed: 2 });
    });

    it("takes the stalest rows first and reports the library size", async () => {
      prismaMock.metadata.findMany.mockResolvedValue([{ imdbId: "tt1", type: "movie" }]);
      prismaMock.metadata.count.mockResolvedValue(1234);
      findByImdbId.mockResolvedValue({ imdbId: "tt1" });
      upsertMetadata.mockResolvedValue(undefined);
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/metadata/refresh-all" });

      expect(prismaMock.metadata.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ orderBy: [{ updatedAt: "asc" }, { imdbId: "asc" }, { type: "asc" }] })
      );
      expect(res.json()).toMatchObject({ refreshed: 1, processed: 1, total: 1234 });
      expect(prismaMock.metadata.updateMany).not.toHaveBeenCalled();
    });

    it("moves titles TMDB didn't return back in the queue but keeps them stale for sync", async () => {
      prismaMock.metadata.findMany.mockResolvedValue([
        { imdbId: "tt1", type: "movie" },
        { imdbId: "tt2", type: "series" },
        { imdbId: "tt3", type: "movie" },
      ]);
      findByImdbId
        .mockResolvedValueOnce({ imdbId: "tt1" })
        .mockResolvedValueOnce(null)
        .mockRejectedValueOnce(new Error("429"));
      upsertMetadata.mockResolvedValue(undefined);
      const app = await buildApp();

      await app.inject({ method: "POST", url: "/metadata/refresh-all" });

      expect(prismaMock.metadata.updateMany).toHaveBeenCalledWith({
        where: { OR: [{ imdbId: "tt2", type: "series" }, { imdbId: "tt3", type: "movie" }] },
        data: { updatedAt: expect.any(Date) },
      });
      const rotatedTo = prismaMock.metadata.updateMany.mock.calls[0]?.[0].data.updatedAt as Date;
      // Still outside syncMetadata's 7-day freshness window, so a sync retries TMDB.
      expect(Date.now() - rotatedTo.getTime()).toBeGreaterThan(7 * 24 * 60 * 60 * 1000);
    });

    it("keeps going when one title's refresh throws", async () => {
      prismaMock.metadata.findMany.mockResolvedValue([
        { imdbId: "tt1", type: "movie" },
        { imdbId: "tt2", type: "movie" },
      ]);
      findByImdbId.mockRejectedValueOnce(new Error("429")).mockResolvedValueOnce({ imdbId: "tt2" });
      upsertMetadata.mockResolvedValue(undefined);
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/metadata/refresh-all" });

      expect(res.statusCode).toBe(200);
      expect(res.json().refreshed).toBe(1);
    });

    it("returns 500 when TMDB cannot be initialised", async () => {
      prismaMock.metadata.findMany.mockResolvedValue([{ imdbId: "tt1", type: "movie" }]);
      getTmdb.mockRejectedValue(new Error("no key"));
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/metadata/refresh-all" });

      expect(res.statusCode).toBe(500);
    });
  });

  describe("GET /genres", () => {
    it("returns a sorted, de-duplicated genre list", async () => {
      prismaMock.metadata.findMany.mockResolvedValue([
        { genres: ["Drama", "Crime"] },
        { genres: ["Crime", "Action"] },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/genres" });

      expect(res.json().genres).toEqual(["Action", "Crime", "Drama"]);
    });
  });
});
