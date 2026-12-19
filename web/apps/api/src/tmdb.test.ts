import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { MetadataType } from "@prisma/client";
import { first } from "./lib/test-fixtures/present.js";

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });

const searchPage = (count: number) => ({
  results: Array.from({ length: count }, (_, i) => ({
    id: i + 1,
    name: `Show ${i + 1}`,
    title: `Show ${i + 1}`,
    first_air_date: "2020-01-01",
  })),
});

describe("TmdbClient", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  describe("searchArtwork", () => {
    it("keeps artwork for titles without an IMDb id, in one request, best name match first", async () => {
      const fetchMock = vi.fn<(input: URL) => Promise<Response>>(async () =>
        json({
          results: [
            { id: 1, title: "Heat Wave", release_date: "2009-05-01", poster_path: "/wave.jpg", backdrop_path: null },
            { id: 2, title: "Heat", release_date: "1995-12-15", poster_path: "/heat.jpg", backdrop_path: "/heat-bg.jpg" },
            { id: 3, title: "Heat", release_date: "1986-01-01", poster_path: null, backdrop_path: null },
          ],
        })
      );
      vi.stubGlobal("fetch", fetchMock);
      const { TmdbClient } = await import("./tmdb.js");

      const art = await TmdbClient.fromKey("key").searchArtwork(MetadataType.movie, "Heat");
      expect(art).toEqual([
        { name: "Heat", year: 1995, poster: "https://image.tmdb.org/t/p/w500/heat.jpg", background: "https://image.tmdb.org/t/p/w500/heat-bg.jpg" },
        { name: "Heat Wave", year: 2009, poster: "https://image.tmdb.org/t/p/w500/wave.jpg", background: null },
      ]);
      expect(fetchMock).toHaveBeenCalledTimes(1);
      expect(first(fetchMock.mock.calls, "fetch call")[0].pathname).toMatch(/\/search\/movie$/);
    });

    it("fails when TMDB does, rather than saying there is no artwork", async () => {
      vi.stubGlobal("fetch", vi.fn(async () => json({}, 401)));
      const { TmdbClient } = await import("./tmdb.js");

      await expect(TmdbClient.fromKey("key").searchArtwork(MetadataType.series, "Lost")).rejects.toThrow();
    });
  });

  // #1308
  describe("getSeasonList", () => {
    it("keeps season 0 out of the seasons and returns it as the specials", async () => {
      vi.stubGlobal(
        "fetch",
        vi.fn(async () =>
          json({
            seasons: [
              { season_number: 0, name: "Specials", episode_count: 4, air_date: "2010-12-25", poster_path: null },
              { season_number: 1, name: "Season 1", episode_count: 8, air_date: "2010-01-01", poster_path: null },
            ],
          })
        )
      );
      const { TmdbClient } = await import("./tmdb.js");
      const client = TmdbClient.fromKey("key");

      const list = await client.getSeasonList(1);
      expect(list.specials).toEqual({ episodeCount: 4 });
      expect(list.seasons.map((s) => s.seasonNumber)).toEqual([1]);
      expect((await client.getSeasons(1)).map((s) => s.seasonNumber)).toEqual([1]);
    });

    it("has no specials for a show without a season 0", async () => {
      vi.stubGlobal(
        "fetch",
        vi.fn(async () => json({ seasons: [{ season_number: 1, name: "Season 1", episode_count: 8, air_date: null, poster_path: null }] }))
      );
      const { TmdbClient } = await import("./tmdb.js");

      expect((await TmdbClient.fromKey("key").getSeasonList(1)).specials).toBeNull();
    });

    it("says it failed when TMDB doesn't answer, rather than that there are none", async () => {
      vi.stubGlobal("fetch", vi.fn(async () => new Response("down", { status: 500 })));
      const { TmdbClient } = await import("./tmdb.js");

      expect(await TmdbClient.fromKey("key").getSeasonList(1)).toEqual({ seasons: [], specials: null, failed: true });
    });
  });

  describe("catalog fan-out", () => {
    it("resolves an IMDb id per result without firing them all at once", async () => {
      let inFlight = 0;
      let peakExternalIds = 0;

      vi.stubGlobal(
        "fetch",
        vi.fn(async (input: URL) => {
          if (!input.pathname.endsWith("/external_ids")) return json(searchPage(20));

          inFlight += 1;
          peakExternalIds = Math.max(peakExternalIds, inFlight);
          // Yield, so every lookup the client was willing to start is in
          // flight together before the first one answers.
          await new Promise((resolve) => setTimeout(resolve, 0));
          inFlight -= 1;
          const id = input.pathname.split("/")[3];
          return json({ imdb_id: `tt000${id}` });
        })
      );

      const { TmdbClient } = await import("./tmdb.js");
      const results = await TmdbClient.fromKey("key").trending(MetadataType.series);

      expect(results).toHaveLength(20);
      expect(first(results, "trending result").imdbId).toBe("tt0001");
      expect(peakExternalIds).toBeGreaterThan(1);
      expect(peakExternalIds).toBeLessThanOrEqual(5);
    });

    it("drops results TMDB knows no IMDb id for", async () => {
      vi.stubGlobal(
        "fetch",
        vi.fn(async (input: URL) => {
          if (!input.pathname.endsWith("/external_ids")) return json(searchPage(3));
          const id = Number(input.pathname.split("/")[3]);
          return json({ imdb_id: id === 2 ? null : `tt000${id}` });
        })
      );

      const { TmdbClient } = await import("./tmdb.js");
      const results = await TmdbClient.fromKey("key").popular(MetadataType.movie);

      expect(results.map((r) => r.imdbId)).toEqual(["tt0001", "tt0003"]);
    });

    it("re-asks about a missing IMDb id sooner than about a known one", async () => {
      vi.stubGlobal(
        "fetch",
        vi.fn(async (input: URL) => {
          if (!input.pathname.endsWith("/external_ids")) return json(searchPage(2));
          const id = Number(input.pathname.split("/")[3]);
          return json({ imdb_id: id === 2 ? null : `tt000${id}` });
        })
      );

      const { TmdbClient } = await import("./tmdb.js");
      const { externalIdsCache, EXTERNAL_IDS_MISS_CACHE_TTL_MS } = await import("./lib/cache.js");
      await TmdbClient.fromKey("key").popular(MetadataType.movie);

      // The answer that decides whether a title is findable at all is also the
      // one most likely to be corrected on TMDB, so it is held far more briefly.
      expect(externalIdsCache.getRemainingTTL("movie:2")).toBeLessThanOrEqual(EXTERNAL_IDS_MISS_CACHE_TTL_MS);
      expect(externalIdsCache.getRemainingTTL("movie:1")).toBeGreaterThan(EXTERNAL_IDS_MISS_CACHE_TTL_MS);
    });

    it("drops a result whose lookup failed rather than emptying the catalog", async () => {
      vi.stubGlobal(
        "fetch",
        vi.fn(async (input: URL) => {
          if (!input.pathname.endsWith("/external_ids")) return json(searchPage(3));
          const id = Number(input.pathname.split("/")[3]);
          // 404 is not retried, so this is one lookup that is not coming back.
          return id === 2 ? json({ status_message: "Not found" }, 404) : json({ imdb_id: `tt000${id}` });
        })
      );

      const { TmdbClient } = await import("./tmdb.js");
      const results = await TmdbClient.fromKey("key").popular(MetadataType.movie);

      expect(results.map((r) => r.imdbId)).toEqual(["tt0001", "tt0003"]);
    });
  });

  describe("throttling", () => {
    it("retries a 429 instead of surfacing an empty catalog", async () => {
      let throttled = 0;
      vi.stubGlobal(
        "fetch",
        vi.fn(async (input: URL) => {
          if (input.pathname.endsWith("/external_ids")) return json({ imdb_id: "tt0001" });
          if (throttled < 2) {
            throttled += 1;
            return json({ status_message: "Your request count is over the allowed limit" }, 429);
          }
          return json(searchPage(1));
        })
      );

      vi.useFakeTimers();
      try {
        const { TmdbClient } = await import("./tmdb.js");
        const pending = TmdbClient.fromKey("key").popular(MetadataType.movie);
        await vi.runAllTimersAsync();

        expect(await pending).toHaveLength(1);
        expect(throttled).toBe(2);
      } finally {
        vi.useRealTimers();
      }
    });

    it("reports the status when the throttling outlasts the retries", async () => {
      vi.stubGlobal("fetch", vi.fn(async () => json({}, 429)));

      vi.useFakeTimers();
      try {
        const { TmdbClient } = await import("./tmdb.js");
        const pending = TmdbClient.fromKey("key").popular(MetadataType.movie);
        const assertion = expect(pending).rejects.toThrow("TMDB request failed (429)");
        await vi.runAllTimersAsync();
        await assertion;
      } finally {
        vi.useRealTimers();
      }
    });
  });

  describe("search", () => {
    /** A page of titles, each keyed to its own id so the mocks can pick them apart. */
    const titles = (entries: { id: number; title: string }[], totalPages = 1) => ({
      page: 1,
      total_pages: totalPages,
      results: entries.map((entry) => ({ ...entry, name: entry.title, release_date: "2020-01-01" })),
    });

    const listRequests = (fetchMock: { mock: { calls: unknown[][] } }) =>
      fetchMock.mock.calls
        .map(([input]) => input as URL)
        .filter((url) => url.pathname.startsWith("/3/search/") || url.pathname.startsWith("/3/find/"));

    it("pages past the first when results are lost to missing IMDb ids", async () => {
      // Only five of page one's twenty are titles TMDB knows an IMDb id for,
      // which is the case a single page cannot answer: the other fifteen are
      // dropped and the search comes back a quarter full.
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.endsWith("/external_ids")) {
          const id = Number(input.pathname.split("/")[3]);
          return json({ imdb_id: id <= 5 || id > 20 ? `tt${String(id).padStart(4, "0")}` : null });
        }
        const page = Number(input.searchParams.get("page"));
        const offset = (page - 1) * 20;
        return json(
          titles(
            Array.from({ length: 20 }, (_, i) => ({ id: offset + i + 1, title: `Show ${offset + i + 1}` })),
            3
          )
        );
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const results = await TmdbClient.fromKey("key").search(MetadataType.series, "show");

      expect(results).toHaveLength(20);
      expect(listRequests(fetchMock).map((url) => url.searchParams.get("page"))).toEqual(["1", "2"]);
    });

    it("keeps working through the last page's candidates instead of stopping short", async () => {
      // Two pages exist, so there is no third to fall through to. Page two's
      // batch is sized to the fifteen still missing and loses six of itself to
      // titles with no IMDb id — the candidates behind them are the only ones
      // left, and nothing else is coming to prompt a look at them.
      const noImdbId = new Set([1, 2, 3, 4, 5, 21, 22, 23, 24, 25, 26]);
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.endsWith("/external_ids")) {
          const id = Number(input.pathname.split("/")[3]);
          return json({ imdb_id: noImdbId.has(id) ? null : `tt${String(id).padStart(4, "0")}` });
        }
        const page = Number(input.searchParams.get("page"));
        const offset = (page - 1) * 20;
        return json(
          titles(
            Array.from({ length: 20 }, (_, i) => ({ id: offset + i + 1, title: `Show ${offset + i + 1}` })),
            2
          )
        );
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const results = await TmdbClient.fromKey("key").search(MetadataType.series, "show");

      // Twenty-nine of the forty candidates are usable, so a full twenty is
      // there to be had without a third page ever being requested.
      expect(results).toHaveLength(20);
      expect(listRequests(fetchMock).map((url) => url.searchParams.get("page"))).toEqual(["1", "2"]);
    });

    it("stops at one page when the first one already fills the search", async () => {
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.endsWith("/external_ids")) {
          const id = Number(input.pathname.split("/")[3]);
          return json({ imdb_id: `tt${String(id).padStart(4, "0")}` });
        }
        return json(
          titles(Array.from({ length: 20 }, (_, i) => ({ id: i + 1, title: `Show ${i + 1}` })), 9)
        );
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const results = await TmdbClient.fromKey("key").search(MetadataType.movie, "show");

      expect(results).toHaveLength(20);
      expect(listRequests(fetchMock)).toHaveLength(1);
    });

    it("puts an exact title match first, even when TMDB ranked it onto page two", async () => {
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.endsWith("/external_ids")) {
          const id = Number(input.pathname.split("/")[3]);
          return json({ imdb_id: `tt000${id}` });
        }
        return json(
          Number(input.searchParams.get("page")) === 1
            ? titles([{ id: 1, title: "The Thing About Pam" }, { id: 2, title: "The Thing Called Love" }], 2)
            : titles([{ id: 3, title: "The Thing" }], 2)
        );
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const results = await TmdbClient.fromKey("key").search(MetadataType.movie, "the thing");

      expect(results.map((r) => r.name)).toEqual([
        "The Thing",
        "The Thing About Pam",
        "The Thing Called Love",
      ]);
    });

    it("answers a person's name with what they are known for", async () => {
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.endsWith("/external_ids")) {
          const id = Number(input.pathname.split("/")[3]);
          return json({ imdb_id: `tt000${id}` });
        }
        if (input.pathname.endsWith("/search/person")) {
          return json({
            results: [
              {
                id: 1,
                name: "Denis Villeneuve",
                known_for: [
                  { id: 11, title: "Dune", media_type: "movie", release_date: "2021-01-01" },
                  { id: 12, name: "Some Series", media_type: "tv", first_air_date: "2019-01-01" },
                  { id: 13, title: "Arrival", media_type: "movie", release_date: "2016-01-01" },
                ],
              },
            ],
          });
        }
        return json(titles([]));
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const results = await TmdbClient.fromKey("key").search(MetadataType.movie, "villeneuve");

      // The series credit is not a movie, so it is not one of this search's answers.
      expect(results.map((r) => r.name)).toEqual(["Dune", "Arrival"]);
    });

    // #1302: Search says whose titles these are.
    it("reports the people a person search borrowed titles from, on a browse", async () => {
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.endsWith("/external_ids")) {
          const id = Number(input.pathname.split("/")[3]);
          // Nobody's credit 21 has an IMDb id, so its person showed nothing.
          return json({ imdb_id: id === 21 ? null : `tt000${id}` });
        }
        if (input.pathname.endsWith("/search/person")) {
          return json({
            results: [
              {
                id: 1,
                name: "Denis Villeneuve",
                profile_path: "/dv.jpg",
                known_for: [{ id: 11, title: "Dune", media_type: "movie", release_date: "2021-01-01" }],
              },
              { id: 2, name: "Someone Else", known_for: [{ id: 21, title: "Lost", media_type: "movie" }] },
              { id: 3, name: "A Showrunner", known_for: [{ id: 31, name: "A Show", media_type: "tv" }] },
            ],
          });
        }
        return json(titles([]));
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const page = await TmdbClient.fromKey("key").browse(MetadataType.movie, { query: "villeneuve" });

      expect(page.results.map((r) => r.name)).toEqual(["Dune"]);
      expect(page.matchedPeople).toEqual([
        { id: 1, name: "Denis Villeneuve", photo: "https://image.tmdb.org/t/p/w185/dv.jpg" },
      ]);
    });

    it("reports no people when the query matched titles", async () => {
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.endsWith("/external_ids")) return json({ imdb_id: "tt0001" });
        return json(titles([{ id: 1, title: "Dune" }]));
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const page = await TmdbClient.fromKey("key").browse(MetadataType.movie, { query: "dune" });

      expect(page.results.map((r) => r.name)).toEqual(["Dune"]);
      expect(page.matchedPeople).toEqual([]);
    });

    it("does not go looking for people when the query matched titles", async () => {
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.endsWith("/external_ids")) return json({ imdb_id: "tt0001" });
        return json(titles([{ id: 1, title: "Dune" }]));
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      await TmdbClient.fromKey("key").search(MetadataType.movie, "dune");

      expect(fetchMock.mock.calls.some(([url]) => url.pathname.endsWith("/search/person"))).toBe(false);
    });

    it("resolves a pasted IMDb id rather than searching for the literal string", async () => {
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.startsWith("/3/find/")) {
          return json({ movie_results: [{ id: 680, title: "Pulp Fiction", release_date: "1994-10-14" }] });
        }
        return json(titles([]));
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const results = await TmdbClient.fromKey("key").search(MetadataType.movie, "tt0110912");

      expect(results).toEqual([expect.objectContaining({ imdbId: "tt0110912", name: "Pulp Fiction" })]);
      expect(listRequests(fetchMock).map((url) => url.pathname)).toEqual(["/3/find/tt0110912"]);
    });

    it("resolves a pasted themoviedb.org link", async () => {
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.endsWith("/external_ids")) return json({ imdb_id: "tt0110912" });
        return json({ id: 680, title: "Pulp Fiction", release_date: "1994-10-14", runtime: 154 });
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const results = await TmdbClient.fromKey("key").search(
        MetadataType.movie,
        "https://www.themoviedb.org/movie/680-pulp-fiction"
      );

      expect(results).toEqual([
        expect.objectContaining({ imdbId: "tt0110912", name: "Pulp Fiction", runtime: 154 }),
      ]);
    });

    it("serves a repeated search from cache instead of fanning out again", async () => {
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.endsWith("/external_ids")) return json({ imdb_id: "tt0001" });
        return json(titles([{ id: 1, title: "Dune" }]));
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const client = TmdbClient.fromKey("key");

      const first = await client.search(MetadataType.movie, "dune");
      const second = await client.search(MetadataType.movie, "Dune");

      expect(second).toEqual(first);
      expect(listRequests(fetchMock)).toHaveLength(1);
    });

    it("collapses searches that are already in flight into one", async () => {
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.endsWith("/external_ids")) return json({ imdb_id: "tt0001" });
        await new Promise((resolve) => setTimeout(resolve, 0));
        return json(titles([{ id: 1, title: "Dune" }]));
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const client = TmdbClient.fromKey("key");

      const [first, second] = await Promise.all([
        client.search(MetadataType.movie, "dune"),
        client.search(MetadataType.movie, "dune"),
      ]);

      expect(second).toEqual(first);
      expect(listRequests(fetchMock)).toHaveLength(1);
    });
  });

  describe("resolveReference (#1271)", () => {
    it("resolves a bare IMDb id to both the film and the show TMDB knows it as", async () => {
      const fetchMock = vi.fn(async (input: URL) => {
        expect(input.pathname).toBe("/3/find/tt0110912");
        return json({
          movie_results: [{ id: 680, title: "Pulp Fiction", release_date: "1994-10-14" }],
          tv_results: [{ id: 9, name: "Pulp Fiction: The Series", first_air_date: "2001-01-01" }],
        });
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const found = await TmdbClient.fromKey("key").resolveReference(" tt0110912 ");

      expect(found).toEqual([
        expect.objectContaining({ type: MetadataType.movie, imdbId: "tt0110912", name: "Pulp Fiction" }),
        expect.objectContaining({ type: MetadataType.series, imdbId: "tt0110912" }),
      ]);
    });

    it("takes the id out of an IMDb title link", async () => {
      const fetchMock = vi.fn<(input: URL) => Promise<Response>>(async () =>
        json({ movie_results: [{ id: 603, title: "The Matrix", release_date: "1999-03-31" }], tv_results: [] })
      );
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const client = TmdbClient.fromKey("key");

      for (const link of [
        "https://www.imdb.com/title/tt0133093/",
        "https://m.imdb.com/title/tt0133093/?ref_=nv_sr_1",
        "imdb.com/de/title/tt0133093",
      ]) {
        expect(await client.resolveReference(link)).toEqual([
          expect.objectContaining({ type: MetadataType.movie, imdbId: "tt0133093", name: "The Matrix" }),
        ]);
      }
      expect(fetchMock.mock.calls.map(([url]) => url.pathname)).toEqual(Array(3).fill("/3/find/tt0133093"));
    });

    it("resolves a themoviedb.org show link", async () => {
      const fetchMock = vi.fn(async (input: URL) => {
        if (input.pathname.endsWith("/external_ids")) return json({ imdb_id: "tt0944947" });
        return json({ id: 1399, name: "Game of Thrones", first_air_date: "2011-04-17" });
      });
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const found = await TmdbClient.fromKey("key").resolveReference("https://www.themoviedb.org/tv/1399-game-of-thrones");

      expect(found).toEqual([
        expect.objectContaining({ type: MetadataType.series, imdbId: "tt0944947", name: "Game of Thrones" }),
      ]);
    });

    it("answers null for free text, without asking TMDB anything", async () => {
      const fetchMock = vi.fn();
      vi.stubGlobal("fetch", fetchMock);

      const { TmdbClient } = await import("./tmdb.js");
      const client = TmdbClient.fromKey("key");

      expect(await client.resolveReference("Pulp Fiction")).toBeNull();
      expect(await client.resolveReference("https://www.imdb.com/name/nm0000233/")).toBeNull();
      expect(fetchMock).not.toHaveBeenCalled();
    });
  });
});

describe("discoverParams", () => {
  it("names release dates per media type and drops empty filters", async () => {
    const { discoverParams } = await import("./tmdb.js");
    expect(discoverParams("movie", { withGenres: "28", releaseDateGte: "1980-01-01", year: 1985, withKeywords: "" })).toEqual({
      with_genres: "28",
      "primary_release_date.gte": "1980-01-01",
      primary_release_year: "1985",
    });
    expect(discoverParams("tv", { releaseDateLte: "1999-12-31", year: 1995, voteAverageGte: 7 })).toEqual({
      "first_air_date.lte": "1999-12-31",
      first_air_date_year: "1995",
      "vote_average.gte": "7",
    });
  });
});

describe("TmdbClient.browse", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  /** Every list request the client made, as URLs, skipping the IMDb-id lookups. */
  const listCalls = (fetchMock: ReturnType<typeof vi.fn>): URL[] =>
    fetchMock.mock.calls.map(([input]) => input as URL).filter((url) => !url.pathname.endsWith("/external_ids"));

  const imdbFor = (input: URL) => json({ imdb_id: `tt${input.pathname.split("/")[3]!.padStart(7, "0")}` });

  it("asks TMDB's discover for a filter set with no query, sorted and paged there", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json({ page: 2, total_pages: 7, results: [{ id: 5, title: "Halloween", release_date: "1978-10-25" }] });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const page = await TmdbClient.fromKey("key").browse(MetadataType.movie, {
      genre: "Horror",
      yearMin: 1980,
      yearMax: 1989,
      sort: "rating",
      page: 2,
    });

    const [call] = listCalls(fetchMock);
    expect(call?.pathname).toBe("/3/discover/movie");
    expect(Object.fromEntries(call!.searchParams)).toMatchObject({
      with_genres: "27",
      "primary_release_date.gte": "1980-01-01",
      "primary_release_date.lte": "1989-12-31",
      sort_by: "vote_average.desc",
      "vote_count.gte": "100",
      page: "2",
    });
    expect(page.results.map((r) => r.imdbId)).toEqual(["tt0000005"]);
    expect(page.nextPage).toBe(3);
  });

  it("filters discover by streaming provider in the given region", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json({ page: 1, total_pages: 1, results: [] });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    await TmdbClient.fromKey("key").browse(MetadataType.movie, { provider: "netflix", region: "GB" });

    const [call] = listCalls(fetchMock);
    expect(call?.pathname).toBe("/3/discover/movie");
    expect(Object.fromEntries(call!.searchParams)).toMatchObject({ with_watch_providers: "8", watch_region: "GB" });
  });

  it("filters discover by original language and runtime", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json({ page: 1, total_pages: 1, results: [] });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    await TmdbClient.fromKey("key").browse(MetadataType.series, { language: "ko", runtimeMax: 60 });

    const [call] = listCalls(fetchMock);
    expect(call?.pathname).toBe("/3/discover/tv");
    const params = Object.fromEntries(call!.searchParams);
    expect(params).toMatchObject({ with_original_language: "ko", "with_runtime.lte": "60" });
    expect(params).not.toHaveProperty("with_runtime.gte");
  });

  it("drops search results in another original language, and ignores runtime, with a query", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json({
        page: 1,
        total_pages: 1,
        results: [
          { id: 1, title: "Akira", release_date: "1988-07-16", original_language: "ja" },
          { id: 2, title: "Akira (remake)", release_date: "2030-01-01", original_language: "en" },
        ],
      });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const page = await TmdbClient.fromKey("key").browse(MetadataType.movie, {
      query: "akira",
      language: "ja",
      runtimeMin: 120,
    });

    const calls = listCalls(fetchMock);
    expect(calls.length).toBeGreaterThan(0);
    for (const call of calls) {
      expect(call.pathname).toBe("/3/search/movie");
      expect(call.searchParams.has("with_runtime.gte")).toBe(false);
    }
    expect(page.results.map((r) => r.imdbId)).toEqual(["tt0000001"]);
  });

  it("filters film discover by age rating, up to the one given (#1310)", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json({ page: 1, total_pages: 1, results: [] });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    await TmdbClient.fromKey("key").browse(MetadataType.movie, { certification: "PG-13", certificationCountry: "US" });

    const [call] = listCalls(fetchMock);
    expect(call?.pathname).toBe("/3/discover/movie");
    expect(Object.fromEntries(call!.searchParams)).toMatchObject({
      certification_country: "US",
      "certification.lte": "PG-13",
    });
  });

  it("sends no age rating for TV or with a text query", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json({ page: 1, total_pages: 1, results: [{ id: 1, title: "Dune", release_date: "2021-09-15" }] });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const client = TmdbClient.fromKey("key");
    await client.browse(MetadataType.series, { certification: "PG-13", certificationCountry: "US" });
    await client.browse(MetadataType.movie, { query: "dune", certification: "PG-13", certificationCountry: "US" });

    const calls = listCalls(fetchMock);
    expect(calls.map((c) => c.pathname)).toContain("/3/discover/tv");
    expect(calls.map((c) => c.pathname)).toContain("/3/search/movie");
    for (const call of calls) {
      expect(call.searchParams.has("certification_country")).toBe(false);
      expect(call.searchParams.has("certification.lte")).toBe(false);
    }
  });

  it("ignores the provider when there is a text query", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json({ page: 1, total_pages: 1, results: [{ id: 1, title: "Dune", release_date: "2021-09-15" }] });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    await TmdbClient.fromKey("key").browse(MetadataType.movie, { query: "dune", provider: "netflix", region: "GB" });

    for (const call of listCalls(fetchMock)) {
      expect(call.pathname).toBe("/3/search/movie");
      expect(call.searchParams.has("with_watch_providers")).toBe(false);
      expect(call.searchParams.has("watch_region")).toBe(false);
    }
  });

  it("matches nothing for a genre the media type doesn't have, without asking TMDB", async () => {
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const page = await TmdbClient.fromKey("key").browse(MetadataType.series, { genre: "Horror" });

    expect(page).toEqual({ results: [], page: 1, nextPage: null, matchedPeople: [] });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("scans search pages for filter matches instead of filtering one page", async () => {
    // Page 1 has no eighties horror at all; page 2 has one. Filtering page one
    // in the browser answered "nothing".
    const pages: Record<string, unknown> = {
      "1": { total_pages: 3, results: [{ id: 1, title: "Night Shift", release_date: "2019-01-01", genre_ids: [27] }] },
      "2": { total_pages: 3, results: [{ id: 2, title: "Night of the Creeps", release_date: "1986-08-22", genre_ids: [27, 35] }] },
      "3": { total_pages: 3, results: [{ id: 3, title: "Night Moves", release_date: "1985-01-01", genre_ids: [18] }] },
    };
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json(pages[input.searchParams.get("page") ?? "1"]);
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const page = await TmdbClient.fromKey("key").browse(MetadataType.movie, {
      query: "night",
      genre: "Horror",
      yearMin: 1980,
      yearMax: 1989,
    });

    expect(page.results.map((r) => r.name)).toEqual(["Night of the Creeps"]);
    expect(listCalls(fetchMock).map((url) => url.searchParams.get("page"))).toEqual(["1", "2", "3"]);
    expect(page.nextPage).toBeNull();
  });

  it("starts an unfiltered query on the ranked search, and offers nothing more when that search read TMDB's only page", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json({ total_pages: 1, results: [{ id: 9, title: "Dune", release_date: "2021-09-15" }] });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const page = await TmdbClient.fromKey("key").browse(MetadataType.movie, { query: "dune" });

    expect(page.results.map((r) => r.name)).toEqual(["Dune"]);
    expect(page.nextPage).toBeNull();
  });

  it("offers the page after the ones the ranked search read (#1123)", async () => {
    // The ranked search reads TMDB's pages itself, up to SEARCH_MAX_PAGES: page
    // two of the answer would be one it has already been through.
    const titles = ["Night", "Nightfall", "Nightlife"];
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      const asked = Number(input.searchParams.get("page") ?? "1");
      return json({ total_pages: 5, results: [{ id: asked, title: titles[asked - 1], release_date: "2021-01-01" }] });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const page = await TmdbClient.fromKey("key").browse(MetadataType.movie, { query: "night" });

    expect(
      listCalls(fetchMock)
        .filter((url) => url.pathname === "/3/search/movie")
        .map((url) => url.searchParams.get("page"))
    ).toEqual(["1", "2", "3"]);
    expect(page.results.map((r) => r.name)).toEqual(["Night", "Nightfall", "Nightlife"]);
    expect(page.nextPage).toBe(4);
  });
});

describe("discoverSort", () => {
  it("names the date and title fields per media type", async () => {
    const { discoverSort } = await import("./tmdb.js");
    expect(discoverSort("movie", "year_desc")).toBe("primary_release_date.desc");
    expect(discoverSort("tv", "year_asc")).toBe("first_air_date.asc");
    expect(discoverSort("tv", "title")).toBe("name.asc");
    expect(discoverSort("movie", "relevance")).toBe("popularity.desc");
  });
});

describe("TmdbClient.findByImdbId with ids other than IMDb's", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("fetches a tmdb: id's details directly and keeps the id it was asked for", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname === "/3/movie/603") return json({ id: 603, title: "The Matrix", release_date: "1999-03-31" });
      return json({}, 404);
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const payload = await TmdbClient.fromKey("key").findByImdbId(MetadataType.movie, "tmdb:603");

    expect(payload).toMatchObject({ imdbId: "tmdb:603", tmdbId: 603, name: "The Matrix", year: 1999 });
    expect(fetchMock.mock.calls.map(([url]) => url.pathname)).toEqual(["/3/movie/603"]);
  });

  it("answers null for a tmdb: id TMDB doesn't have", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => json({ status_message: "not found" }, 404)));

    const { TmdbClient } = await import("./tmdb.js");
    await expect(TmdbClient.fromKey("key").findByImdbId(MetadataType.series, "tmdb:999999999")).resolves.toBeNull();
  });

  it("doesn't ask TMDB about an anime catalog's id", async () => {
    const fetchMock = vi.fn(async () => json({}));
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    await expect(TmdbClient.fromKey("key").findByImdbId(MetadataType.series, "kitsu:1376")).resolves.toBeNull();
    expect(fetchMock).not.toHaveBeenCalled();
  });
});

describe("TmdbClient.getWatchProviders (#1114)", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  const entry = (id: number, name: string) => ({ provider_id: id, provider_name: name, logo_path: `/${id}.png` });

  it("maps every tier, the link and the region asked for", async () => {
    const fetchMock = vi.fn(async () =>
      json({
        results: {
          GB: {
            link: "https://www.themoviedb.org/movie/1/watch?locale=GB",
            flatrate: [entry(8, "Netflix")],
            free: [entry(9, "BBC iPlayer")],
            ads: [entry(10, "Pluto TV")],
            rent: [entry(2, "Apple TV")],
            buy: [entry(3, "Google Play Movies")],
          },
          US: { flatrate: [entry(15, "Hulu")] },
        },
      })
    );
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const providers = await TmdbClient.fromKey("key").getWatchProviders(MetadataType.movie, 1, "GB");

    expect(providers.region).toBe("GB");
    expect(providers.link).toBe("https://www.themoviedb.org/movie/1/watch?locale=GB");
    expect(providers.flatrate.map((p) => p.name)).toEqual(["Netflix"]);
    expect(providers.free.map((p) => p.name)).toEqual(["BBC iPlayer"]);
    expect(providers.ads.map((p) => p.name)).toEqual(["Pluto TV"]);
    expect(providers.rent.map((p) => p.name)).toEqual(["Apple TV"]);
    expect(providers.buy.map((p) => p.name)).toEqual(["Google Play Movies"]);
  });

  it("answers empty tiers, still naming the region, when TMDB has nothing for it", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => json({ results: {} })));

    const { TmdbClient } = await import("./tmdb.js");
    const providers = await TmdbClient.fromKey("key").getWatchProviders(MetadataType.series, 1, "DE");

    expect(providers).toEqual({ link: null, flatrate: [], free: [], ads: [], rent: [], buy: [], region: "DE" });
  });
});

describe("TmdbClient.getLogo (#1115)", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  const logos = [
    { file_path: "/none.png", iso_639_1: null, vote_average: 9 },
    { file_path: "/en-low.png", iso_639_1: "en", vote_average: 3 },
    { file_path: "/en-high.png", iso_639_1: "en", vote_average: 5 },
    { file_path: "/fr.png", iso_639_1: "fr", vote_average: 1 },
    { file_path: "/de.png", iso_639_1: "de", vote_average: 10 },
  ];

  it("prefers the client's language, asking TMDB for it, English and language-less logos", async () => {
    const fetchMock = vi.fn<(input: URL) => Promise<Response>>(async () => json({ logos }));
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const logo = await TmdbClient.fromKey("key", "fr-FR").getLogo(MetadataType.movie, 7);

    expect(logo).toBe("https://image.tmdb.org/t/p/w500/fr.png");
    const url = first(fetchMock.mock.calls, "images request")[0];
    expect(url.pathname).toBe("/3/movie/7/images");
    expect(url.searchParams.get("include_image_language")).toBe("fr,en,null");
  });

  it("falls back to the best-voted English logo, then to one with no language", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => json({ logos })));
    const { TmdbClient } = await import("./tmdb.js");
    expect(await TmdbClient.fromKey("key", "ja-JP").getLogo(MetadataType.series, 7)).toBe(
      "https://image.tmdb.org/t/p/w500/en-high.png"
    );

    vi.stubGlobal("fetch", vi.fn(async () => json({ logos: [logos[0], logos[4]] })));
    expect(await TmdbClient.fromKey("key", "ja-JP").getLogo(MetadataType.series, 7)).toBe(
      "https://image.tmdb.org/t/p/w500/none.png"
    );
  });

  it("answers null when TMDB has no logo", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => json({ logos: [] })));
    const { TmdbClient } = await import("./tmdb.js");
    expect(await TmdbClient.fromKey("key").getLogo(MetadataType.movie, 7)).toBeNull();
  });
});

describe("TmdbClient.getVideos (#1093)", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("keeps YouTube trailers, official first and then newest", async () => {
    const fetchMock = vi.fn<(input: URL) => Promise<Response>>(async () =>
      json({
        results: [
          { key: "teaser11111", name: "Teaser", site: "YouTube", type: "Teaser", official: true, published_at: "2026-01-01" },
          { key: "vimeo111111", name: "Vimeo", site: "Vimeo", type: "Trailer", official: true, published_at: "2026-01-01" },
          { key: "fanmade1111", name: "Fan cut", site: "YouTube", type: "Trailer", official: false, published_at: "2026-06-01" },
          { key: "official001", name: "Trailer 1", site: "YouTube", type: "Trailer", official: true, published_at: "2025-01-01" },
          { key: "official002", name: "Trailer 2", site: "YouTube", type: "Trailer", official: true, published_at: "2025-06-01" },
        ],
      })
    );
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const videos = await TmdbClient.fromKey("key").getVideos(MetadataType.movie, 9);

    expect(videos.map((v) => v.key)).toEqual(["official002", "official001", "fanmade1111"]);
    const url = first(fetchMock.mock.calls, "videos request")[0];
    expect(url.pathname).toBe("/3/movie/9/videos");
  });

  it("answers none when TMDB lists none", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => json({ results: [] })));
    const { TmdbClient } = await import("./tmdb.js");
    expect(await TmdbClient.fromKey("key").getVideos(MetadataType.series, 9)).toEqual([]);
  });
});

describe("TmdbClient franchises (#1015)", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("stores a film's belongs_to_collection with its details", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: URL) => {
        if (input.pathname === "/3/movie/862") {
          return json({ id: 862, title: "Toy Story", release_date: "1995-11-22", belongs_to_collection: { id: 10194, name: "Toy Story Collection" } });
        }
        return json({}, 404);
      })
    );
    const { TmdbClient } = await import("./tmdb.js");
    const payload = await TmdbClient.fromKey("key").findByImdbId(MetadataType.movie, "tmdb:862");
    expect(payload).toMatchObject({ collectionId: 10194, collectionName: "Toy Story Collection" });
  });

  it("lists a franchise's parts in release order, undated ones last", async () => {
    const ids: Record<number, string> = { 1: "tt0000001", 2: "tt0000002", 3: "tt0000003", 4: "tt0000004" };
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: URL) => {
        if (input.pathname === "/3/collection/10") {
          return json({
            id: 10,
            name: "A Collection",
            parts: [
              { id: 3, title: "Third", release_date: "2010-06-16" },
              { id: 4, title: "Announced" },
              { id: 1, title: "First", release_date: "1995-11-22" },
              { id: 2, title: "Second", release_date: "1999-10-30" },
            ],
          });
        }
        const match = /^\/3\/movie\/(\d+)\/external_ids$/.exec(input.pathname);
        if (match) return json({ imdb_id: ids[Number(match[1])] ?? null });
        return json({}, 404);
      })
    );
    const { TmdbClient } = await import("./tmdb.js");
    const collection = await TmdbClient.fromKey("key").getCollection(10);
    expect(collection?.name).toBe("A Collection");
    expect(collection?.parts.map((p) => p.name)).toEqual(["First", "Second", "Third", "Announced"]);
    expect(collection?.parts[0]).toMatchObject({ imdbId: "tt0000001", year: 1995 });
  });

  it("reads the franchise ref from a film's details, null when in none", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: URL) =>
        input.pathname === "/3/movie/862"
          ? json({ id: 862, belongs_to_collection: { id: 10194, name: "Toy Story Collection" } })
          : json({ id: 603, belongs_to_collection: null })
      )
    );
    const { TmdbClient } = await import("./tmdb.js");
    const client = TmdbClient.fromKey("key");
    expect(await client.getMovieCollectionRef(862)).toEqual({ id: 10194, name: "Toy Story Collection" });
    expect(await client.getMovieCollectionRef(603)).toBeNull();
  });
});

describe("TmdbClient people (#1300)", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("gives every cast member their TMDB person id", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: URL) =>
        input.pathname === "/3/movie/603/credits"
          ? json({
              cast: [
                { id: 6384, name: "Keanu Reeves", character: "Neo", profile_path: "/k.jpg", order: 0 },
                { id: 2975, name: "Laurence Fishburne", character: "Morpheus", profile_path: null, order: 1 },
              ],
              crew: [],
            })
          : json({}, 404)
      )
    );
    const { TmdbClient } = await import("./tmdb.js");
    const credits = await TmdbClient.fromKey("key").getCast(MetadataType.movie, 603);
    expect(credits.cast.map((c) => c.id)).toEqual([6384, 2975]);
    expect(credits.cast[0]).toMatchObject({ name: "Keanu Reeves", photo: "https://image.tmdb.org/t/p/w185/k.jpg" });
  });

  it("splits a person's credits into films and shows, newest first, keeping only those with an IMDb id", async () => {
    const imdb: Record<string, string | null> = {
      "movie:1": "tt0000001",
      "movie:2": "tt0000002",
      "movie:3": null,
      "tv:10": "tt0000010",
      "tv:11": "tt0000011",
    };
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: URL) => {
        if (input.pathname === "/3/person/287") {
          return json({ id: 287, name: "Brad Pitt", profile_path: "/b.jpg", biography: "An actor.", birthday: "1963-12-18", deathday: null, known_for_department: "Acting" });
        }
        if (input.pathname === "/3/person/287/combined_credits") {
          return json({
            cast: [
              { id: 1, media_type: "movie", title: "Old Film", release_date: "1999-10-15", character: " " },
              { id: 2, media_type: "movie", title: "New Film", release_date: "2019-07-26", character: "Cliff" },
              { id: 3, media_type: "movie", title: "No IMDb", release_date: "2020-01-01", character: "Someone" },
              { id: 10, media_type: "tv", name: "A Show", first_air_date: "2005-01-01", character: "Guest" },
            ],
            crew: [
              { id: 2, media_type: "movie", title: "New Film", release_date: "2019-07-26", job: "Producer" },
              { id: 11, media_type: "tv", name: "Made It", first_air_date: "2015-01-01", job: "Creator" },
              { id: 1, media_type: "movie", title: "Old Film", release_date: "1999-10-15", job: "Director" },
            ],
          });
        }
        const match = /^\/3\/(movie|tv)\/(\d+)\/external_ids$/.exec(input.pathname);
        if (match) return json({ imdb_id: imdb[`${match[1]}:${match[2]}`] ?? null });
        return json({}, 404);
      })
    );
    const { TmdbClient } = await import("./tmdb.js");
    const person = await TmdbClient.fromKey("key").getPerson(287);
    expect(person).toMatchObject({
      id: 287,
      name: "Brad Pitt",
      photo: "https://image.tmdb.org/t/p/w185/b.jpg",
      biography: "An actor.",
      birthday: "1963-12-18",
      deathday: null,
      knownForDepartment: "Acting",
    });
    expect(person.films).toEqual([
      { imdbId: "tt0000002", type: "movie", name: "New Film", year: 2019, poster: null, character: "Cliff", job: null, acted: true },
      // In the cast with no character name, and its director: still a cast credit.
      { imdbId: "tt0000001", type: "movie", name: "Old Film", year: 1999, poster: null, character: null, job: "Director", acted: true },
    ]);
    expect(person.shows.map((s) => [s.imdbId, s.type, s.character, s.job, s.acted])).toEqual([
      ["tt0000011", "series", null, "Creator", false],
      ["tt0000010", "series", "Guest", null, true],
    ]);
  });

  it("throws a 404 for a person TMDB doesn't know", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => json({ status_message: "not found" }, 404)));
    const { TmdbClient } = await import("./tmdb.js");
    await expect(TmdbClient.fromKey("key").getPerson(999999999)).rejects.toMatchObject({ status: 404 });
  });
});

describe("TmdbClient Home folders pickers (#1283)", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("searches keywords at /search/keyword, which have no image", async () => {
    const fetchMock = vi.fn(async (input: URL) =>
      input.pathname === "/3/search/keyword" ? json({ results: [{ id: 9715, name: "superhero" }, { id: 0, name: "dropped" }] }) : json({}, 404)
    );
    vi.stubGlobal("fetch", fetchMock);
    const { TmdbClient } = await import("./tmdb.js");

    const results = await TmdbClient.fromKey("key").searchEntities("keyword", "super");

    expect(results).toEqual([{ id: 9715, name: "superhero", image: null, detail: null }]);
    expect(first(fetchMock.mock.calls, "TMDB request")[0].searchParams.get("query")).toBe("super");
  });

  it("lists a region's services in TMDB's display order for that region", async () => {
    const fetchMock = vi.fn(async (input: URL) =>
      input.pathname === "/3/watch/providers/tv"
        ? json({
            results: [
              { provider_id: 337, provider_name: "Disney Plus", logo_path: "/d.jpg", display_priority: 1, display_priorities: { GB: 3 } },
              { provider_id: 8, provider_name: "Netflix", logo_path: "/n.jpg", display_priority: 5, display_priorities: { GB: 1 } },
              { provider_id: 9, provider_name: "Amazon Prime Video", logo_path: null, display_priority: 2 },
              { provider_name: "No id" },
            ],
          })
        : json({}, 404)
    );
    vi.stubGlobal("fetch", fetchMock);
    const { TmdbClient } = await import("./tmdb.js");

    const providers = await TmdbClient.fromKey("key").regionWatchProviders("tv", "GB");

    expect(providers).toEqual([
      { id: 8, name: "Netflix", logo: "https://image.tmdb.org/t/p/w92/n.jpg" },
      { id: 9, name: "Amazon Prime Video", logo: null },
      { id: 337, name: "Disney Plus", logo: "https://image.tmdb.org/t/p/w92/d.jpg" },
    ]);
    expect(first(fetchMock.mock.calls, "TMDB request")[0].searchParams.get("watch_region")).toBe("GB");
  });

  it("throws when TMDB refuses the provider list", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => json({ status_message: "nope" }, 401)));
    const { TmdbClient } = await import("./tmdb.js");
    await expect(TmdbClient.fromKey("key").regionWatchProviders("movie", "US")).rejects.toMatchObject({ status: 401 });
  });
});

describe("TmdbClient.getMovieCertifications (#1310)", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("returns the region's film ratings in TMDB's order, and none for a region without any", async () => {
    const fetchMock = vi.fn<(input: URL) => Promise<Response>>(async () =>
      json({
        certifications: {
          GB: [
            { certification: "15", meaning: "Fifteen and over", order: 5 },
            { certification: "U", meaning: "Universal", order: 1 },
            { certification: "PG", meaning: "Parental guidance", order: 2 },
          ],
        },
      })
    );
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const client = TmdbClient.fromKey("key");
    expect((await client.getMovieCertifications("GB")).map((c) => c.certification)).toEqual(["U", "PG", "15"]);
    expect(await client.getMovieCertifications("ZZ")).toEqual([]);
    expect(fetchMock.mock.calls[0]![0].pathname).toBe("/3/certification/movie/list");
  });
});

describe("TmdbClient smart lists and linked lists (#1274, #1279)", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  const listCalls = (fetchMock: ReturnType<typeof vi.fn>): URL[] =>
    fetchMock.mock.calls.map(([input]) => input as URL).filter((url) => !url.pathname.endsWith("/external_ids"));
  const imdbFor = (input: URL) => json({ imdb_id: `tt${input.pathname.split("/")[3]!.padStart(7, "0")}` });
  // Page n holds ids (n-1)*20+1 … n*20.
  const pageOf = (page: number, mediaType?: string) =>
    Array.from({ length: 20 }, (_, i) => ({
      id: (page - 1) * 20 + i + 1,
      title: `Title ${(page - 1) * 20 + i + 1}`,
      ...(mediaType ? { media_type: mediaType } : {}),
    }));

  it("reads Discover page after page until it has a hundred titles", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      const page = Number(input.searchParams.get("page"));
      return json({ page, total_pages: 50, results: pageOf(page) });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const results = await TmdbClient.fromKey("key").discoverUpTo(
      { mediaType: "MOVIE", sortBy: "vote_average.desc", filters: { withGenres: "27" } },
      100
    );

    expect(results).toHaveLength(100);
    expect(results[0]!.imdbId).toBe("tt0000001");
    expect(results[99]!.imdbId).toBe("tt0000100");
    const calls = listCalls(fetchMock);
    expect(calls.map((url) => url.searchParams.get("page"))).toEqual(["1", "2", "3", "4", "5"]);
    expect(calls[0]!.pathname).toBe("/3/discover/movie");
    expect(Object.fromEntries(calls[0]!.searchParams)).toMatchObject({ with_genres: "27", sort_by: "vote_average.desc" });
  });

  // As the Android TV's Recent rows: newest first stops at today, worked out on
  // each read, so a list made today still takes in tomorrow's releases.
  it("stops newest-first at today's date unless the rules give an upper date", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json({ page: 1, total_pages: 1, results: pageOf(1) });
    });
    vi.stubGlobal("fetch", fetchMock);
    const today = new Date().toISOString().slice(0, 10);

    const { TmdbClient } = await import("./tmdb.js");
    const client = TmdbClient.fromKey("key");
    await client.discoverUpTo({ mediaType: "MOVIE", sortBy: "primary_release_date.desc" }, 20);
    await client.discoverUpTo({ mediaType: "TV", sortBy: "first_air_date.desc" }, 20);
    await client.discoverUpTo({ mediaType: "MOVIE", sortBy: "primary_release_date.desc", filters: { releaseDateLte: "1999-12-31" } }, 20);
    await client.discoverUpTo({ mediaType: "MOVIE", sortBy: "popularity.desc" }, 20);

    const calls = listCalls(fetchMock);
    expect(calls[0]!.searchParams.get("primary_release_date.lte")).toBe(today);
    expect(calls[1]!.searchParams.get("first_air_date.lte")).toBe(today);
    expect(calls[2]!.searchParams.get("primary_release_date.lte")).toBe("1999-12-31");
    expect(calls[3]!.searchParams.has("primary_release_date.lte")).toBe(false);
  });

  it("stops at TMDB's last page", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      const page = Number(input.searchParams.get("page"));
      return json({ page, total_pages: 2, results: pageOf(page) });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const results = await TmdbClient.fromKey("key").discoverUpTo({ mediaType: "TV" }, 100);

    expect(results).toHaveLength(40);
    expect(listCalls(fetchMock)).toHaveLength(2);
    expect(listCalls(fetchMock)[0]!.pathname).toBe("/3/discover/tv");
  });

  it("reads every page of a public list", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      const page = Number(input.searchParams.get("page"));
      return json({ name: "Best of", page, total_pages: 2, items: pageOf(page, page === 1 ? "movie" : "tv") });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const list = await TmdbClient.fromKey("key").getPublicList(42);

    expect(list?.name).toBe("Best of");
    expect(list?.items).toHaveLength(40);
    expect(list?.items[0]).toEqual({ type: "movie", imdbId: "tt0000001" });
    expect(list?.items[39]).toEqual({ type: "series", imdbId: "tt0000040" });
    expect(listCalls(fetchMock).every((url) => url.pathname === "/3/list/42")).toBe(true);
  });

  // #1398 review: a title left out of either answer reads as a title removed,
  // so an IMDb lookup that fails (not one that finds no id) fails the call.
  it("fails a smart list's Discover read when an IMDb lookup fails", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname === "/3/movie/3/external_ids") return json({ status_code: 7 }, 401);
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json({ page: 1, total_pages: 1, results: pageOf(1) });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient, TmdbHttpError } = await import("./tmdb.js");
    await expect(TmdbClient.fromKey("key").discoverUpTo({ mediaType: "MOVIE" }, 100)).rejects.toBeInstanceOf(TmdbHttpError);
  });

  it("still skips a title TMDB no longer has, or has no IMDb id for", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname === "/3/tv/3/external_ids") return json({ status_code: 34 }, 404);
      if (input.pathname === "/3/tv/4/external_ids") return json({ imdb_id: null });
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json({ name: "Mixed", page: 1, total_pages: 1, items: pageOf(1, "tv") });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    const list = await TmdbClient.fromKey("key").getPublicList(9);
    expect(list?.items).toHaveLength(18);
  });

  it("fails a public list read when an IMDb lookup fails", async () => {
    const fetchMock = vi.fn(async (input: URL) => {
      if (input.pathname === "/3/movie/2/external_ids") return json({ status_code: 7 }, 401);
      if (input.pathname.endsWith("/external_ids")) return imdbFor(input);
      return json({ name: "Best of", page: 1, total_pages: 1, items: pageOf(1, "movie") });
    });
    vi.stubGlobal("fetch", fetchMock);

    const { TmdbClient } = await import("./tmdb.js");
    await expect(TmdbClient.fromKey("key").getPublicList(42)).rejects.toThrow();
  });

  it("answers null for a list TMDB doesn't show (missing or private)", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => json({ status_code: 34 }, 404)));

    const { TmdbClient } = await import("./tmdb.js");
    await expect(TmdbClient.fromKey("key").getPublicList(7)).resolves.toBeNull();
  });
});
