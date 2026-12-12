import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

const prismaMock = { listItem: { findMany: vi.fn() } };

const search = vi.fn();
const searchMulti = vi.fn();
const browse = vi.fn();
const getTmdb = vi.fn();
const upsertMetadata = vi.fn();
const getRpdbApiKey = vi.fn();
const getRegionSetting = vi.fn();
const getMovieCertifications = vi.fn();
const GB_CERTIFICATIONS = [
  { certification: "U", meaning: "Universal", order: 1 },
  { certification: "PG", meaning: "Parental guidance", order: 2 },
  { certification: "12A", meaning: "Twelve and over, or accompanied", order: 3 },
];

vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));
vi.mock("../lib/tmdb-client.js", () => ({ getTmdb: () => getTmdb() }));
vi.mock("../lib/metadata.js", () => ({ upsertMetadata: (...a: unknown[]) => upsertMetadata(...a) }));
vi.mock("../lib/rpdb.js", () => ({
  getRpdbApiKey: () => getRpdbApiKey(),
  withRpdbPoster: (imdbId: string, poster: string | null, key: string | null) =>
    key ? `https://api.ratingposterdb.com/${key}/imdb/poster-default/${imdbId}.jpg` : poster,
}));
vi.mock("../lib/settings.js", () => ({ getRegionSetting: (...a: unknown[]) => getRegionSetting(...a) }));
vi.mock("../lib/integration-owner.js", () => ({ ownerForRequest: async () => "owner-1" }));
vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
}));

const buildApp = (): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./search.js"));

const result = (over: Record<string, unknown> = {}) => ({
  imdbId: "tt0111161",
  type: "movie",
  name: "The Shawshank Redemption",
  year: 1994,
  poster: "https://image.tmdb.org/poster.jpg",
  description: "Two imprisoned men bond.",
  genres: ["Drama"],
  rating: 8.7,
  ...over,
});

describe("search routes", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getTmdb.mockResolvedValue({ search, searchMulti, browse, getMovieCertifications });
    getMovieCertifications.mockResolvedValue(GB_CERTIFICATIONS);
    browse.mockResolvedValue({ results: [result()], page: 1, nextPage: 2, matchedPeople: [] });
    search.mockResolvedValue([result()]);
    searchMulti.mockResolvedValue([result()]);
    upsertMetadata.mockResolvedValue(undefined);
    getRpdbApiKey.mockResolvedValue(null);
    prismaMock.listItem.findMany.mockResolvedValue([]);
    getRegionSetting.mockResolvedValue("GB");
  });

  it("searches a single type when one is given", async () => {
    const app = await buildApp();

    const res = await app.inject({ method: "GET", url: "/search?type=movie&q=shawshank" });

    expect(res.statusCode).toBe(200);
    expect(search).toHaveBeenCalledWith("movie", "shawshank");
    expect(searchMulti).not.toHaveBeenCalled();
  });

  it("defaults to a multi-search across movies and series", async () => {
    const app = await buildApp();

    const res = await app.inject({ method: "GET", url: "/search?q=shawshank" });

    expect(res.statusCode).toBe(200);
    expect(searchMulti).toHaveBeenCalledWith("shawshank");
  });

  it("accepts `query` as an alias for `q`", async () => {
    const app = await buildApp();

    const res = await app.inject({ method: "GET", url: "/search?query=shawshank" });

    expect(res.statusCode).toBe(200);
    expect(searchMulti).toHaveBeenCalledWith("shawshank");
  });

  it("rejects a blank query", async () => {
    const app = await buildApp();

    const res = await app.inject({ method: "GET", url: "/search?q=%20%20" });

    expect(res.statusCode).toBe(400);
    expect(getTmdb).not.toHaveBeenCalled();
  });

  it("rejects a type that is neither movie, series nor all", async () => {
    const app = await buildApp();

    const res = await app.inject({ method: "GET", url: "/search?type=book&q=x" });

    expect(res.statusCode).toBe(400);
  });

  it("returns 500 when TMDB is not configured", async () => {
    getTmdb.mockRejectedValue(new Error("no api key"));
    const app = await buildApp();

    const res = await app.inject({ method: "GET", url: "/search?q=x" });

    expect(res.statusCode).toBe(500);
    expect(res.json().error).toMatch(/not configured/i);
  });

  it("returns 502 when the TMDB search itself fails", async () => {
    // Distinct from the 500 above: the integration is configured, the upstream
    // is the thing that broke.
    searchMulti.mockRejectedValue(new Error("upstream 503"));
    const app = await buildApp();

    const res = await app.inject({ method: "GET", url: "/search?q=x" });

    expect(res.statusCode).toBe(502);
  });

  it("caps the result set at 20", async () => {
    searchMulti.mockResolvedValue(
      Array.from({ length: 50 }, (_, i) => result({ imdbId: `tt${i}` }))
    );
    const app = await buildApp();

    const res = await app.inject({ method: "GET", url: "/search?q=x" });

    expect(res.json()).toHaveLength(20);
  });

  it("flags results already on the watchlist or in the collection", async () => {
    prismaMock.listItem.findMany.mockResolvedValue([
      { imdbId: "tt0111161", type: "movie", list: { id: "l1", name: "Watchlist", kind: "watchlist" } },
      { imdbId: "tt0111161", type: "movie", list: { id: "l2", name: "Collection", kind: "collection" } },
    ]);
    const app = await buildApp();

    const res = await app.inject({ method: "GET", url: "/search?q=x" });

    expect(res.json()[0]).toMatchObject({ inWatchlist: true, inCollection: true, lists: ["l1", "l2"] });
  });

  it("does not flag a movie because the series with that imdbId is listed", async () => {
    // The list lookup keys on imdbId *and* type.
    prismaMock.listItem.findMany.mockResolvedValue([
      { imdbId: "tt0111161", type: "series", list: { id: "l1", name: "Watchlist", kind: "watchlist" } },
    ]);
    const app = await buildApp();

    const res = await app.inject({ method: "GET", url: "/search?q=x" });

    expect(res.json()[0]).toMatchObject({ inWatchlist: false, lists: [] });
  });

  it("only considers lists belonging to the calling profile", async () => {
    const app = await buildApp();

    await app.inject({ method: "GET", url: "/search?q=x" });

    expect(prismaMock.listItem.findMany).toHaveBeenCalledWith(
      expect.objectContaining({
        where: expect.objectContaining({ list: { profileId: PROFILE_ID } }),
      })
    );
  });

  it("swaps in an RPDB poster when a key is configured", async () => {
    getRpdbApiKey.mockResolvedValue("rpdb-key");
    const app = await buildApp();

    const res = await app.inject({ method: "GET", url: "/search?q=x" });

    expect(res.json()[0].poster).toContain("ratingposterdb.com");
  });

  it("still returns results when caching a result's metadata fails", async () => {
    // upsertMetadata runs under allSettled — a write failure is not the
    // user's search failing.
    upsertMetadata.mockRejectedValue(new Error("db write failed"));
    const app = await buildApp();

    const res = await app.inject({ method: "GET", url: "/search?q=x" });

    expect(res.statusCode).toBe(200);
    expect(res.json()).toHaveLength(1);
  });

  describe("/search/certifications (#1310)", () => {
    it("returns the account's region's film ratings, asking TMDB once", async () => {
      const app = await buildApp();

      const first = await app.inject({ method: "GET", url: "/search/certifications" });
      const second = await app.inject({ method: "GET", url: "/search/certifications" });

      expect(first.statusCode).toBe(200);
      expect(first.json()).toEqual({ region: "GB", certifications: GB_CERTIFICATIONS });
      expect(second.json()).toEqual(first.json());
      expect(getMovieCertifications).toHaveBeenCalledTimes(1);
    });

    it("answers 502 when TMDB doesn't", async () => {
      getMovieCertifications.mockRejectedValue(new Error("down"));
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/search/certifications" });

      expect(res.statusCode).toBe(502);
    });
  });

  describe("/search/browse", () => {
    it("passes the filters through to TMDB as numbers, and the page with them", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "GET",
        url: "/search/browse?type=movie&q=night&genre=Horror&yearMin=1980&yearMax=1989&ratingMin=6&sort=rating&page=3",
      });

      expect(res.statusCode).toBe(200);
      expect(browse).toHaveBeenCalledWith("movie", {
        query: "night",
        genre: "Horror",
        yearMin: 1980,
        yearMax: 1989,
        ratingMin: 6,
        sort: "rating",
        page: 3,
      });
      expect(res.json()).toMatchObject({ page: 1, nextPage: 2, results: [{ imdbId: "tt0111161", lists: [] }] });
    });

    it("reports the people a person search borrowed its titles from (#1302)", async () => {
      const villeneuve = { id: 137427, name: "Denis Villeneuve", photo: null };
      browse.mockResolvedValue({ results: [result()], page: 1, nextPage: null, matchedPeople: [villeneuve] });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/search/browse?type=movie&q=villeneuve" });

      expect(res.statusCode).toBe(200);
      expect(res.json().matchedPeople).toEqual([villeneuve]);
    });

    it("reports no people when the titles matched directly", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/search/browse?type=movie&q=shawshank" });

      expect(res.json().matchedPeople).toEqual([]);
    });

    it("browses with no query at all — the filters are the query", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/search/browse?type=series&genre=Drama" });

      expect(res.statusCode).toBe(200);
      expect(browse).toHaveBeenCalledWith("series", expect.objectContaining({ query: null, genre: "Drama", page: 1 }));
    });

    it("refuses a genre it has no TMDB id for, rather than ignoring it", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/search/browse?type=movie&genre=Polka" });

      expect(res.statusCode).toBe(400);
      expect(browse).not.toHaveBeenCalled();
    });

    it("passes a streaming provider through with the account's region", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/search/browse?type=movie&provider=netflix" });

      expect(res.statusCode).toBe(200);
      expect(getRegionSetting).toHaveBeenCalledWith("owner-1");
      expect(browse).toHaveBeenCalledWith("movie", expect.objectContaining({ provider: "netflix", region: "GB" }));
    });

    it("doesn't read the region without a provider", async () => {
      const app = await buildApp();

      await app.inject({ method: "GET", url: "/search/browse?type=movie&genre=Drama" });

      expect(getRegionSetting).not.toHaveBeenCalled();
    });

    it("passes the original language and runtime bounds through", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "GET",
        url: "/search/browse?type=movie&language=ko&runtimeMin=60&runtimeMax=120",
      });

      expect(res.statusCode).toBe(200);
      expect(browse).toHaveBeenCalledWith(
        "movie",
        expect.objectContaining({ language: "ko", runtimeMin: 60, runtimeMax: 120 })
      );
    });

    it("refuses a malformed language", async () => {
      const app = await buildApp();

      for (const language of ["korean", "KO", "k1"]) {
        const res = await app.inject({ method: "GET", url: `/search/browse?type=movie&language=${language}` });
        expect(res.statusCode).toBe(400);
      }
      expect(browse).not.toHaveBeenCalled();
    });

    it("refuses a provider it doesn't know", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/search/browse?type=movie&provider=nope" });

      expect(res.statusCode).toBe(400);
      expect(browse).not.toHaveBeenCalled();
    });

    it("passes an age rating through with the account's region as its country (#1310)", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/search/browse?type=movie&certification=12A" });

      expect(res.statusCode).toBe(200);
      expect(getMovieCertifications).toHaveBeenCalledWith("GB");
      expect(browse).toHaveBeenCalledWith(
        "movie",
        expect.objectContaining({ certification: "12A", certificationCountry: "GB" })
      );
    });

    it("refuses an age rating the region doesn't have", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/search/browse?type=movie&certification=XYZ" });

      expect(res.statusCode).toBe(400);
      expect(browse).not.toHaveBeenCalled();
    });

    it("needs one media type", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/search/browse?type=all&q=dune" });

      expect(res.statusCode).toBe(400);
    });

    it("marks the titles already in the profile's lists", async () => {
      prismaMock.listItem.findMany.mockResolvedValue([
        { imdbId: "tt0111161", type: "movie", list: { id: "list-1", name: "Watchlist", kind: "watchlist" } },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/search/browse?type=movie&q=shawshank" });

      expect(res.json().results[0]).toMatchObject({ inWatchlist: true, lists: ["list-1"] });
    });
  });
});

// #1434: each browse filter is declared as one string.
describe("search browse query", () => {
  it("refuses a filter given twice", async () => {
    const app = await buildApp();
    const res = await app.inject({ method: "GET", url: "/search/browse?type=movie&genre=18&genre=35" });

    expect(res.statusCode).toBe(400);
    expect(res.json()).toEqual({ error: "genre must be given at most once" });
  });
});
