import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyBaseLogger } from "fastify";
import { first } from "./test-fixtures/present.js";

const makeLogger = (): FastifyBaseLogger =>
  ({
    info: vi.fn(),
    warn: vi.fn(),
    error: vi.fn(),
    debug: vi.fn(),
    trace: vi.fn(),
    fatal: vi.fn(),
    silent: vi.fn(),
    child: vi.fn(),
  }) as unknown as FastifyBaseLogger;

const prismaMock = {
  traktToken: { findUnique: vi.fn(), upsert: vi.fn(), updateMany: vi.fn(), update: vi.fn() },
  $executeRaw: vi.fn(),
  kV: { findUnique: vi.fn(), upsert: vi.fn(), deleteMany: vi.fn() },
  traktHistoryOutbox: { findMany: vi.fn(), create: vi.fn(), deleteMany: vi.fn(), updateMany: vi.fn() },
  item: { upsert: vi.fn() },
  listItem: { findMany: vi.fn(), create: vi.fn(), delete: vi.fn() },
  watchEvent: { update: vi.fn(), updateMany: vi.fn(), findUnique: vi.fn(), findFirst: vi.fn(), findMany: vi.fn(), create: vi.fn() },
  playbackProgress: { findMany: vi.fn(), upsert: vi.fn() },
  profile: { findUnique: vi.fn() },
  $transaction: vi.fn(async (operations: unknown): Promise<unknown> =>
    typeof operations === "function" ? (operations as (tx: unknown) => unknown)(prismaMock) : Promise.all(operations as unknown[])
  ),
};

vi.mock("./prisma.js", () => ({ prisma: prismaMock }));

const watchlistMock = { getDefaultWatchlist: vi.fn() };
vi.mock("./watchlist.js", () => watchlistMock);

const seriesProgressMock = { upsertSeriesProgressIfNewer: vi.fn() };
vi.mock("./series-progress.js", () => seriesProgressMock);

const watchlistWatchedMock = { removeWatchedFromWatchlist: vi.fn() };
vi.mock("./watchlist-watched.js", () => watchlistWatchedMock);


const resetMocks = () => {
  vi.resetModules();
  vi.clearAllMocks();
};

describe("trakt-client", () => {
  const originalEnv = { ...process.env };

  beforeEach(() => {
    resetMocks();
    prismaMock.watchEvent.updateMany.mockResolvedValue({ count: 1 });
    prismaMock.traktHistoryOutbox.findMany.mockResolvedValue([]);
    prismaMock.traktHistoryOutbox.updateMany.mockResolvedValue({ count: 1 });
    process.env.TRAKT_CLIENT_ID = "client-id";
  });

  afterEach(() => {
    process.env = { ...originalEnv };
    vi.unstubAllGlobals();
  });

  describe("isTraktConnected", () => {
    it("returns false when credentials are not configured", async () => {
      delete process.env.TRAKT_CLIENT_ID;
      vi.resetModules();
      const { isTraktConnected } = await import("./trakt-client.js");
      expect(await isTraktConnected("p1")).toBe(false);
      expect(prismaMock.traktToken.findUnique).not.toHaveBeenCalled();
    });

    it("returns false when no token row exists", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue(null);
      const { isTraktConnected } = await import("./trakt-client.js");
      expect(await isTraktConnected("p1")).toBe(false);
    });

    it("returns true when a token row exists", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ id: "default" });
      const { isTraktConnected } = await import("./trakt-client.js");
      expect(await isTraktConnected("p1")).toBe(true);
    });
  });

  describe("getTraktClient", () => {
    it("doesn't cache a client built from a sign-in replaced while it was being built", async () => {
      let release: (row: unknown) => void = () => undefined;
      prismaMock.traktToken.findUnique
        .mockImplementationOnce(() => new Promise((resolve) => (release = resolve)))
        .mockResolvedValue({ accessToken: "new-at", refreshToken: "new-rt" });
      const { getTraktClient, resetTraktClient } = await import("./trakt-client.js");
      resetTraktClient();

      const building = getTraktClient("p1");
      await vi.waitFor(() => expect(prismaMock.traktToken.findUnique).toHaveBeenCalled());
      resetTraktClient("p1"); // signed in again meanwhile
      release({ accessToken: "old-at", refreshToken: "old-rt" });
      const old = await building;

      const fresh = await getTraktClient("p1");
      expect(fresh).not.toBe(old);
      expect(await getTraktClient("p1")).toBe(fresh);
    });
  });

  describe("pushTraktScrobble", () => {
    it("returns null without calling Trakt for an episode missing season/episode", async () => {
      const { pushTraktScrobble } = await import("./trakt-client.js");
      const result = await pushTraktScrobble(
        "start",
        { type: "episode", imdbId: "tt1", progress: 50, profileId: "p1" },
        makeLogger()
      );
      expect(result).toBeNull();
      expect(prismaMock.traktToken.findUnique).not.toHaveBeenCalled();
    });

    it("leaves Trakt alone for a profile that hasn't connected its own", async () => {
      // Only p1 has a token row.
      prismaMock.traktToken.findUnique.mockImplementation(async ({ where }: { where: { id: string } }) =>
        where.id === "p1" ? { accessToken: "at", refreshToken: "rt" } : null
      );
      const fetchMock = vi.fn();
      vi.stubGlobal("fetch", fetchMock);
      const { pushTraktScrobble } = await import("./trakt-client.js");

      const result = await pushTraktScrobble(
        "stop",
        { type: "movie", imdbId: "tt1", progress: 100, profileId: "friend-profile" },
        makeLogger()
      );

      expect(result).toBeNull();
      expect(prismaMock.traktToken.findUnique).toHaveBeenCalledWith({ where: { id: "friend-profile" } });
      expect(fetchMock).not.toHaveBeenCalled();
    });

    it("returns null when Trakt is not connected", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue(null);
      const { pushTraktScrobble } = await import("./trakt-client.js");
      const result = await pushTraktScrobble("start", { type: "movie", imdbId: "tt1", progress: 50, profileId: "p1" }, makeLogger());
      expect(result).toBeNull();
    });

    it("returns null and logs a warning when the Trakt request throws", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({
        accessToken: "at",
        refreshToken: "rt",
      });
      const fetchMock = vi.fn().mockRejectedValue(new Error("network down"));
      vi.stubGlobal("fetch", fetchMock);

      const { pushTraktScrobble } = await import("./trakt-client.js");
      const logger = makeLogger();
      const result = await pushTraktScrobble("start", { type: "movie", imdbId: "tt1", progress: 50, profileId: "p1" }, logger);

      expect(result).toBeNull();
      expect(logger.warn).toHaveBeenCalled();
    });

    it("returns the Trakt history id on a successful stop", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({
        accessToken: "at",
        refreshToken: "rt",
      });
      const fetchMock = vi.fn().mockResolvedValue({
        ok: true,
        status: 200,
        headers: new Headers(),
        json: async () => ({ id: 12345 }),
      });
      vi.stubGlobal("fetch", fetchMock);

      const { pushTraktScrobble } = await import("./trakt-client.js");
      const result = await pushTraktScrobble("stop", { type: "movie", imdbId: "tt1", progress: 100, profileId: "p1" }, makeLogger());

      expect(result).toBe(12345n);
    });
  });

  describe("token refresh on 401", () => {
    it("refreshes the access token once and retries the original request", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({
        accessToken: "stale-token",
        refreshToken: "refresh-token",
      });
      prismaMock.traktToken.update.mockResolvedValue({});

      let callCount = 0;
      const fetchMock = vi.fn().mockImplementation(async (url: URL | string, init?: RequestInit) => {
        const href = url.toString();
        callCount += 1;
        if (href.includes("/oauth/token")) {
          // On Trakt's sign-in host, and without a client secret.
          expect(href).toBe("https://auth.trakt.tv/oauth/token");
          expect(JSON.parse(init!.body as string)).toEqual({
            refresh_token: "refresh-token",
            client_id: "client-id",
            grant_type: "refresh_token",
          });
          return {
            ok: true,
            status: 200,
            json: async () => ({ access_token: "fresh-token", refresh_token: "fresh-refresh", expires_in: 3600 }),
          };
        }
        if (callCount === 1) {
          // first attempt: unauthorized
          return { ok: false, status: 401, headers: new Headers(), text: async () => "unauthorized" };
        }
        return { ok: true, status: 200, headers: new Headers(), json: async () => ({ id: 1 }) };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { pushTraktScrobble } = await import("./trakt-client.js");
      const result = await pushTraktScrobble("stop", { type: "movie", imdbId: "tt1", progress: 100, profileId: "p1" }, makeLogger());

      expect(result).toBe(1n);
      // Into the profile's own row, and only if it still exists.
      expect(prismaMock.traktToken.update).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { id: "p1" },
          data: expect.objectContaining({ accessToken: "fresh-token", refreshToken: "fresh-refresh" }),
        })
      );
      expect(prismaMock.traktToken.upsert).not.toHaveBeenCalled();
      // oauth/token + original (401) + retried original = 3 fetch calls
      expect(fetchMock).toHaveBeenCalledTimes(3);
    });

    it("does not retry a second time if the retried request also 401s", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({
        accessToken: "stale-token",
        refreshToken: "refresh-token",
      });
      prismaMock.traktToken.update.mockResolvedValue({});

      const fetchMock = vi.fn().mockImplementation(async (url: URL | string) => {
        const href = url.toString();
        if (href.includes("/oauth/token")) {
          return {
            ok: true,
            status: 200,
            json: async () => ({ access_token: "fresh-token", refresh_token: "fresh-refresh" }),
          };
        }
        return { ok: false, status: 401, headers: new Headers(), text: async () => "still unauthorized" };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { pushTraktScrobble } = await import("./trakt-client.js");
      const logger = makeLogger();
      const result = await pushTraktScrobble("stop", { type: "movie", imdbId: "tt1", progress: 100, profileId: "p1" }, logger);

      // The underlying request throws (still 401, allowRefresh: false), pushTraktScrobble swallows it.
      expect(result).toBeNull();
      expect(logger.warn).toHaveBeenCalled();
    });
  });

  describe("encrypted tokens", () => {
    const encrypted = async () => {
      process.env.API_TOKEN = "trakt-client-token";
      const { SECRET_CONTEXT, encryptSecret, decryptSecret } = await import("./secret-box.js");
      return {
        SECRET_CONTEXT,
        decryptSecret,
        accessToken: encryptSecret(SECRET_CONTEXT.traktAccessToken, "at"),
        refreshToken: encryptSecret(SECRET_CONTEXT.traktRefreshToken, "rt"),
      };
    };

    it("sends Trakt the decrypted access token, and re-encrypts a refreshed pair", async () => {
      const { SECRET_CONTEXT, decryptSecret, accessToken, refreshToken } = await encrypted();
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken, refreshToken });
      prismaMock.traktToken.update.mockResolvedValue({});

      let seenAuth: string | undefined;
      let scrobbled = false;
      const fetchMock = vi.fn().mockImplementation(async (url: URL | string, init: RequestInit) => {
        if (url.toString().includes("/oauth/token")) {
          // The refresh is what proves the *refresh* token was decrypted too.
          expect(JSON.parse(init.body as string).refresh_token).toBe("rt");
          return {
            ok: true,
            status: 200,
            json: async () => ({ access_token: "fresh-at", refresh_token: "fresh-rt", expires_in: 3600 }),
          };
        }
        seenAuth = (init.headers as Record<string, string>).Authorization;
        if (!scrobbled) {
          scrobbled = true;
          return { ok: false, status: 401, headers: new Headers(), text: async () => "unauthorized" };
        }
        return { ok: true, status: 200, headers: new Headers(), json: async () => ({ id: 7 }) };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { pushTraktScrobble } = await import("./trakt-client.js");
      await pushTraktScrobble("stop", { type: "movie", imdbId: "tt1", progress: 100, profileId: "p1" }, makeLogger());

      expect(seenAuth).toBe("Bearer fresh-at");
      const stored = first(prismaMock.traktToken.update.mock.calls, "prismaMock.traktToken.update call")[0].data;
      expect(stored.accessToken).not.toBe("fresh-at");
      expect(decryptSecret(SECRET_CONTEXT.traktAccessToken, stored.accessToken)).toBe("fresh-at");
      expect(decryptSecret(SECRET_CONTEXT.traktRefreshToken, stored.refreshToken)).toBe("fresh-rt");
    });

    it("refuses to build a client from tokens a rotated API_TOKEN can't open", async () => {
      const { accessToken, refreshToken } = await encrypted();
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken, refreshToken });
      process.env.API_TOKEN = "rotated-token";
      const fetchMock = vi.fn();
      vi.stubGlobal("fetch", fetchMock);

      const { getTraktClient } = await import("./trakt-client.js");

      await expect(getTraktClient("p1")).rejects.toThrow(/could not be decrypted/);
      // Never sends the ciphertext to Trakt as if it were a bearer token.
      expect(fetchMock).not.toHaveBeenCalled();
    });
  });

  describe("calendar", () => {
    it("walks a window longer than Trakt answers at once in 31-day steps", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      const paths: string[] = [];
      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        paths.push(new URL(url).pathname);
        return {
          ok: true,
          status: 200,
          headers: new Headers(),
          json: async () => [{ first_aired: "2026-01-02T02:00:00.000Z", episode: { season: 1, number: 1 }, show: { ids: { imdb: "tt1" } } }],
        };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { getTraktClient } = await import("./trakt-client.js");
      const client = await getTraktClient("p1");
      const rows = await client.fetchMyShowsCalendar("2026-01-01", 70, makeLogger());

      expect(paths).toEqual([
        "/calendars/my/shows/2026-01-01/31",
        "/calendars/my/shows/2026-02-01/31",
        "/calendars/my/shows/2026-03-04/8",
      ]);
      expect(rows).toHaveLength(3);
    });
  });

  describe("pagination limits", () => {
    it("stops fetching once the page-count header is reached", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });

      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        const page = Number(new URL(url).searchParams.get("page"));
        return {
          ok: true,
          status: 200,
          headers: new Headers({ "x-pagination-page-count": "2" }),
          json: async () => [{ movie: { ids: { imdb: `tt${page}` } } }],
        };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { getTraktClient } = await import("./trakt-client.js");
      const client = await getTraktClient("p1");
      const result = await client.fetchWatchlistMovies(makeLogger());

      expect(result).toHaveLength(2);
      expect(fetchMock).toHaveBeenCalledTimes(2);
    });

    it("warns, stops at the configured max pages and says the walk was cut short", async () => {
      process.env.TRAKT_POLL_MAX_PAGES = "1";
      process.env.TRAKT_BACKFILL_MAX_PAGES = "3";
      vi.resetModules();
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });

      const fetchMock = vi.fn().mockResolvedValue({
        ok: true,
        status: 200,
        headers: new Headers({ "x-pagination-page-count": "5" }),
        json: async () => [{ movie: { ids: { imdb: "tt1" } } }],
      });
      vi.stubGlobal("fetch", fetchMock);

      const { getTraktClient } = await import("./trakt-client.js");
      const client = await getTraktClient("p1");
      const logger = makeLogger();
      const result = await client.fetchMovieHistory(logger, "2020-01-01T00:00:00Z");

      // Past the poll cap the walk carries on, as far as the backfill cap.
      expect(result.items).toHaveLength(3);
      expect(result.truncated).toBe(true);
      const pages = fetchMock.mock.calls.map(([url]) => new URL(String(url)).searchParams.get("page"));
      expect(pages).toEqual(["1", "2", "3"]);
      expect(logger.warn).toHaveBeenCalledWith(
        expect.objectContaining({ path: "/sync/history/movies" }),
        "Reached maximum Trakt pagination limit"
      );
    });

    it("reads a window longer than the poll cap in full rather than dropping its oldest plays", async () => {
      process.env.TRAKT_POLL_MAX_PAGES = "1";
      // Set here, not inherited from the test before: the 3 pages must fit under it.
      process.env.TRAKT_BACKFILL_MAX_PAGES = "3";
      vi.resetModules();
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });

      const fetchMock = vi.fn().mockResolvedValue({
        ok: true,
        status: 200,
        headers: new Headers({ "x-pagination-page-count": "3" }),
        json: async () => [{ movie: { ids: { imdb: "tt1" } } }],
      });
      vi.stubGlobal("fetch", fetchMock);

      const { getTraktClient } = await import("./trakt-client.js");
      const client = await getTraktClient("p1");
      const result = await client.fetchMovieHistory(makeLogger(), "2020-01-01T00:00:00Z");

      expect(result.items).toHaveLength(3);
      expect(result.truncated).toBe(false);
      for (const [url] of fetchMock.mock.calls) expect(String(url)).toContain("start_at=");
    });

    it("refuses to hand a linked list's sync only the first pages of a list", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      vi.stubGlobal(
        "fetch",
        vi.fn().mockResolvedValue({
          ok: true,
          status: 200,
          headers: new Headers({ "x-pagination-page-count": "101" }),
          json: async () => [{ movie: { ids: { imdb: "tt1" } } }],
        })
      );

      const { getTraktClient } = await import("./trakt-client.js");
      const client = await getTraktClient("p1");

      await expect(client.fetchPersonalListItems(7, makeLogger(), { requireComplete: true })).rejects.toThrow(
        /can't be read in full/
      );
      // Without it (the one-off import) the first pages still come back.
      expect(await client.fetchPersonalListItems(7, makeLogger())).toHaveLength(100);
    });

    it("falls back to length-based pagination when no page-count header is present", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });

      let call = 0;
      const fetchMock = vi.fn().mockImplementation(async () => {
        call += 1;
        const items = call === 1 ? new Array(100).fill({ movie: { ids: { imdb: "tt1" } } }) : [{ movie: { ids: { imdb: "tt2" } } }];
        return { ok: true, status: 200, headers: new Headers(), json: async () => items };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { getTraktClient } = await import("./trakt-client.js");
      const client = await getTraktClient("p1");
      const result = await client.fetchWatchlistMovies(makeLogger());

      expect(result).toHaveLength(101);
      expect(fetchMock).toHaveBeenCalledTimes(2);
    });
  });

  describe("syncTraktWatchlist — resurrection-bug regression", () => {
    const movieItem = (imdbId: string) => ({ movie: { ids: { imdb: imdbId } } });

    it("does not resurrect an item locally when its removal push to Trakt previously failed", async () => {
      // Previous snapshot included tt1 (it was on Trakt and local last sync).
      // Trakt still reports tt1 (the removal push failed last time), but the
      // user has since removed it locally. The sync must retry the removal
      // push, not silently re-add it to the local watchlist.
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue({
        value: JSON.stringify(["movie:tt1"]),
      });
      watchlistMock.getDefaultWatchlist.mockResolvedValue({ id: "watchlist-1" });
      prismaMock.listItem.findMany.mockResolvedValue([]); // nothing local now

      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        const href = url.toString();
        if (href.includes("/sync/watchlist/movies")) {
          return { ok: true, status: 200, headers: new Headers(), json: async () => [movieItem("tt1")] };
        }
        if (href.includes("/sync/watchlist/shows")) {
          return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
        }
        if (href.includes("/sync/watchlist/remove")) {
          return { ok: true, status: 200, headers: new Headers(), json: async () => ({}) };
        }
        return { ok: true, status: 200, headers: new Headers(), json: async () => ({}) };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { syncTraktWatchlist } = await import("./trakt-client.js");
      const result = await syncTraktWatchlist(makeLogger(), "profile-1");

      expect(result.addedLocally).toBe(0);
      expect(result.pushedToTrakt).toBe(1);
      expect(prismaMock.item.upsert).not.toHaveBeenCalled();
      expect(prismaMock.listItem.create).not.toHaveBeenCalled();
      expect(fetchMock).toHaveBeenCalledWith(
        expect.objectContaining({ href: expect.stringContaining("/sync/watchlist/remove") }),
        expect.anything()
      );
    });

    describe("titles kept under a TMDB id (#1525)", () => {
      const matrix = { movie: { ids: { imdb: "tt0133093", tmdb: 603 } } };
      const stubWatchlist = (movies: unknown[]) => {
        const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
          const href = url.toString();
          if (href.includes("/sync/watchlist/movies")) {
            return { ok: true, status: 200, headers: new Headers(), json: async () => movies };
          }
          return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
        });
        vi.stubGlobal("fetch", fetchMock);
        return fetchMock;
      };
      const pushes = (fetchMock: ReturnType<typeof vi.fn>) =>
        fetchMock.mock.calls.filter(([url]) => /\/sync\/watchlist(\/remove)?$/.test(String(url)));

      beforeEach(() => {
        delete process.env.TRAKT_WATCHLIST_MIRROR_DELETES;
        prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
        watchlistMock.getDefaultWatchlist.mockResolvedValue({ id: "watchlist-1" });
        prismaMock.item.upsert.mockResolvedValue({});
        prismaMock.listItem.create.mockResolvedValue({});
        prismaMock.listItem.delete.mockResolvedValue({});
      });

      it("matches a tmdb: row to Trakt's copy instead of adding a second row or pushing it again", async () => {
        prismaMock.kV.findUnique.mockResolvedValue({ value: JSON.stringify(["movie:tt0133093"]) });
        prismaMock.listItem.findMany.mockResolvedValue([{ listId: "watchlist-1", type: "movie", imdbId: "tmdb:603" }]);
        const fetchMock = stubWatchlist([matrix]);

        const { syncTraktWatchlist } = await import("./trakt-client.js");
        const result = await syncTraktWatchlist(makeLogger(), "profile-1");

        expect(result).toEqual({ addedLocally: 0, removedLocally: 0, keptLocally: 0, pushedToTrakt: 0 });
        expect(prismaMock.listItem.create).not.toHaveBeenCalled();
        expect(prismaMock.listItem.delete).not.toHaveBeenCalled();
        expect(pushes(fetchMock)).toHaveLength(0);
        const snapshotWrite = prismaMock.kV.upsert.mock.calls.at(-1)?.[0];
        expect(JSON.parse(snapshotWrite.update.value)).toEqual(["movie:tmdb:603"]);
      });

      it("removes the duplicate an earlier sync left, keeping the IMDb row", async () => {
        prismaMock.kV.findUnique.mockResolvedValue({ value: JSON.stringify(["movie:tt0133093"]) });
        prismaMock.listItem.findMany.mockResolvedValue([
          { listId: "watchlist-1", type: "movie", imdbId: "tmdb:603" },
          { listId: "watchlist-1", type: "movie", imdbId: "tt0133093" },
        ]);
        const fetchMock = stubWatchlist([matrix]);

        const { syncTraktWatchlist } = await import("./trakt-client.js");
        const result = await syncTraktWatchlist(makeLogger(), "profile-1");

        expect(result.removedLocally).toBe(1);
        expect(prismaMock.listItem.delete).toHaveBeenCalledTimes(1);
        expect(prismaMock.listItem.delete).toHaveBeenCalledWith({
          where: { listId_type_imdbId: { listId: "watchlist-1", type: "movie", imdbId: "tmdb:603" } },
        });
        expect(pushes(fetchMock)).toHaveLength(0);
      });

      it("adds a Trakt item that has no IMDb id under its tmdb: id", async () => {
        prismaMock.kV.findUnique.mockResolvedValue(null);
        prismaMock.listItem.findMany.mockResolvedValue([]);
        stubWatchlist([{ movie: { ids: { imdb: null, tmdb: 603 } } }]);

        const { syncTraktWatchlist } = await import("./trakt-client.js");
        const result = await syncTraktWatchlist(makeLogger(), "profile-1");

        expect(result.addedLocally).toBe(1);
        expect(prismaMock.listItem.create).toHaveBeenCalledWith({
          data: { listId: "watchlist-1", type: "movie", imdbId: "tmdb:603" },
        });
      });
    });

    it("adds a genuinely new Trakt item locally when there is no prior snapshot entry for it", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue(null); // no previous snapshot at all
      watchlistMock.getDefaultWatchlist.mockResolvedValue({ id: "watchlist-1" });
      prismaMock.listItem.findMany.mockResolvedValue([]);
      prismaMock.item.upsert.mockResolvedValue({});
      prismaMock.listItem.create.mockResolvedValue({});

      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        const href = url.toString();
        if (href.includes("/sync/watchlist/movies")) {
          return { ok: true, status: 200, headers: new Headers(), json: async () => [movieItem("tt9")] };
        }
        return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { syncTraktWatchlist } = await import("./trakt-client.js");
      const result = await syncTraktWatchlist(makeLogger(), "profile-1");

      expect(result.addedLocally).toBe(1);
      expect(prismaMock.listItem.create).toHaveBeenCalledWith(
        expect.objectContaining({ data: expect.objectContaining({ imdbId: "tt9" }) })
      );
    });

    it("keeps an item that disappeared from Trakt when mirroring is switched off", async () => {
      process.env.TRAKT_WATCHLIST_MIRROR_DELETES = "false";
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue({ value: JSON.stringify(["movie:tt5"]) });
      watchlistMock.getDefaultWatchlist.mockResolvedValue({ id: "watchlist-1" });
      prismaMock.listItem.findMany.mockResolvedValue([
        { listId: "watchlist-1", type: "movie", imdbId: "tt5" },
      ]);

      const fetchMock = vi.fn().mockResolvedValue({ ok: true, status: 200, headers: new Headers(), json: async () => [] });
      vi.stubGlobal("fetch", fetchMock);

      const { syncTraktWatchlist } = await import("./trakt-client.js");
      const result = await syncTraktWatchlist(makeLogger(), "profile-1");

      expect(result.keptLocally).toBe(1);
      expect(result.removedLocally).toBe(0);
      expect(prismaMock.listItem.delete).not.toHaveBeenCalled();
    });

    it("keeps a kept item in the snapshot so the next sync does not push it back to Trakt", async () => {
      process.env.TRAKT_WATCHLIST_MIRROR_DELETES = "false";
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue({ value: JSON.stringify(["movie:tt5"]) });
      watchlistMock.getDefaultWatchlist.mockResolvedValue({ id: "watchlist-1" });
      prismaMock.listItem.findMany.mockResolvedValue([
        { listId: "watchlist-1", type: "movie", imdbId: "tt5" },
      ]);

      const fetchMock = vi.fn().mockResolvedValue({ ok: true, status: 200, headers: new Headers(), json: async () => [] });
      vi.stubGlobal("fetch", fetchMock);

      const { syncTraktWatchlist } = await import("./trakt-client.js");
      await syncTraktWatchlist(makeLogger(), "profile-1");

      const snapshotWrite = prismaMock.kV.upsert.mock.calls.at(-1)?.[0];
      expect(JSON.parse(snapshotWrite.update.value)).toEqual(["movie:tt5"]);
    });

    it("removes an item locally once it has been removed on Trakt, by default", async () => {
      delete process.env.TRAKT_WATCHLIST_MIRROR_DELETES;
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue({
        value: JSON.stringify(["movie:tt5", "movie:tt6"]),
      });
      watchlistMock.getDefaultWatchlist.mockResolvedValue({ id: "watchlist-1" });
      prismaMock.listItem.findMany.mockResolvedValue([
        { listId: "watchlist-1", type: "movie", imdbId: "tt5" },
        { listId: "watchlist-1", type: "movie", imdbId: "tt6" },
      ]);

      // tt6 is still on Trakt, so the watchlist has not "gone empty" — only tt5
      // was genuinely removed there.
      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        const href = url.toString();
        if (href.includes("/sync/watchlist/movies")) {
          return { ok: true, status: 200, headers: new Headers(), json: async () => [movieItem("tt6")] };
        }
        return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { syncTraktWatchlist } = await import("./trakt-client.js");
      const result = await syncTraktWatchlist(makeLogger(), "profile-1");

      expect(result.removedLocally).toBe(1);
      expect(prismaMock.listItem.delete).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { listId_type_imdbId: { listId: "watchlist-1", type: "movie", imdbId: "tt5" } },
        })
      );
    });

    it("refuses to mirror deletions when Trakt reports an empty watchlist, even with mirroring on", async () => {
      process.env.TRAKT_WATCHLIST_MIRROR_DELETES = "true";
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue({ value: JSON.stringify(["movie:tt5"]) });
      watchlistMock.getDefaultWatchlist.mockResolvedValue({ id: "watchlist-1" });
      prismaMock.listItem.findMany.mockResolvedValue([
        { listId: "watchlist-1", type: "movie", imdbId: "tt5" },
      ]);

      const fetchMock = vi.fn().mockResolvedValue({ ok: true, status: 200, headers: new Headers(), json: async () => [] });
      vi.stubGlobal("fetch", fetchMock);

      const { syncTraktWatchlist } = await import("./trakt-client.js");
      const result = await syncTraktWatchlist(makeLogger(), "profile-1");

      expect(result.keptLocally).toBe(1);
      expect(result.removedLocally).toBe(0);
      expect(prismaMock.listItem.delete).not.toHaveBeenCalled();
    });

    it("pushes a locally-added item to Trakt when it wasn't in the previous snapshot at all", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue({ value: JSON.stringify([]) });
      watchlistMock.getDefaultWatchlist.mockResolvedValue({ id: "watchlist-1" });
      prismaMock.listItem.findMany.mockResolvedValue([
        { listId: "watchlist-1", type: "movie", imdbId: "tt7" },
      ]);

      const fetchMock = vi.fn().mockResolvedValue({ ok: true, status: 200, headers: new Headers(), json: async () => [] });
      vi.stubGlobal("fetch", fetchMock);

      const { syncTraktWatchlist } = await import("./trakt-client.js");
      const result = await syncTraktWatchlist(makeLogger(), "profile-1");

      expect(result.pushedToTrakt).toBe(1);
      expect(fetchMock).toHaveBeenCalledWith(
        expect.objectContaining({ href: expect.stringContaining("/sync/watchlist") }),
        expect.anything()
      );
    });

    it("returns zero counts and does not touch the database when Trakt is not connected", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue(null);
      const { syncTraktWatchlist } = await import("./trakt-client.js");

      const result = await syncTraktWatchlist(makeLogger(), "profile-1");

      expect(result).toEqual({ addedLocally: 0, removedLocally: 0, keptLocally: 0, pushedToTrakt: 0 });
      expect(watchlistMock.getDefaultWatchlist).not.toHaveBeenCalled();
    });
  });

  describe("syncTraktPlayback", () => {
    const stubPlayback = (movies: unknown[], episodes: unknown[]) => {
      const fetchMock = vi.fn().mockImplementation(async (url: URL, init?: RequestInit) => {
        const href = url.toString();
        const body = init?.method === "DELETE" ? [] : href.includes("/sync/playback/movies") ? movies : href.includes("/sync/playback/episodes") ? episodes : [];
        return { ok: true, status: init?.method === "DELETE" ? 204 : 200, headers: new Headers(), json: async () => body };
      });
      vi.stubGlobal("fetch", fetchMock);
      return fetchMock;
    };
    const deletedIds = (fetchMock: ReturnType<typeof vi.fn>) =>
      fetchMock.mock.calls
        .filter(([, init]) => (init as RequestInit | undefined)?.method === "DELETE")
        .map(([url]) => String(url).split("/").pop());

    beforeEach(() => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.playbackProgress.findMany.mockResolvedValue([]);
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
    });

    it("does nothing for a profile without Trakt", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue(null);
      const fetchMock = stubPlayback([], []);
      const { syncTraktPlayback } = await import("./trakt-client.js");

      expect(await syncTraktPlayback(makeLogger(), "p1")).toEqual({ fetched: 0, resumePoints: 0, removedFromTrakt: 0 });
      expect(fetchMock).not.toHaveBeenCalled();
    });

    it("writes paused movies and episodes as resume points, episodes against their series", async () => {
      stubPlayback(
        [{ id: 1, progress: 42.5, paused_at: "2026-10-01T20:00:00.000Z", type: "movie", movie: { ids: { imdb: "tt1" } } }],
        [
          {
            id: 2,
            progress: 10,
            paused_at: "2026-10-02T20:00:00.000Z",
            type: "episode",
            episode: { season: 2, number: 7, ids: { imdb: "tt-ep" } },
            show: { ids: { imdb: "tt-show" } },
          },
        ]
      );
      const { syncTraktPlayback } = await import("./trakt-client.js");

      const result = await syncTraktPlayback(makeLogger(), "p1");

      expect(result).toEqual({ fetched: 2, resumePoints: 2, removedFromTrakt: 0 });
      const writes = prismaMock.playbackProgress.upsert.mock.calls.map(([args]) => args.create);
      expect(writes).toEqual(
        expect.arrayContaining([
          expect.objectContaining({ key: "movie:tt1", progress: 42.5, positionSeconds: null }),
          expect.objectContaining({ key: "episode:tt-show:2:7", imdbId: "tt-show", season: 2, episode: 7, progress: 10 }),
        ])
      );
    });

    it("keeps the seconds a player already reported for the title", async () => {
      stubPlayback([{ id: 1, progress: 50, paused_at: "2026-10-01T20:00:00.000Z", movie: { ids: { imdb: "tt1" } } }], []);
      prismaMock.playbackProgress.findMany.mockImplementation(async ({ select }: { select: Record<string, boolean> }) =>
        select.durationSeconds
          ? [{ key: "movie:tt1", durationSeconds: 7200 }]
          : [{ key: "movie:tt1", pausedAt: new Date("2026-10-01T19:00:00.000Z") }]
      );
      const { syncTraktPlayback } = await import("./trakt-client.js");

      await syncTraktPlayback(makeLogger(), "p1");

      expect(first(prismaMock.playbackProgress.upsert.mock.calls, "resume point write")[0].update).toEqual(
        expect.objectContaining({ progress: 50, positionSeconds: 3600, durationSeconds: 7200 })
      );
    });

    it("skips a pause Fetch already holds a newer one of", async () => {
      stubPlayback([{ id: 1, progress: 50, paused_at: "2026-10-01T20:00:00.000Z", movie: { ids: { imdb: "tt1" } } }], []);
      prismaMock.playbackProgress.findMany.mockResolvedValue([
        { key: "movie:tt1", pausedAt: new Date("2026-10-03T00:00:00.000Z"), durationSeconds: null },
      ]);
      const { syncTraktPlayback } = await import("./trakt-client.js");

      expect((await syncTraktPlayback(makeLogger(), "p1")).resumePoints).toBe(0);
      expect(prismaMock.playbackProgress.upsert).not.toHaveBeenCalled();
    });

    it("deletes Trakt's entry for a title finished in Fetch since the pause, and leaves a rewatch alone", async () => {
      const fetchMock = stubPlayback(
        [
          { id: 11, progress: 60, paused_at: "2026-10-01T20:00:00.000Z", movie: { ids: { imdb: "tt-done" } } },
          { id: 12, progress: 30, paused_at: "2026-10-05T20:00:00.000Z", movie: { ids: { imdb: "tt-rewatch" } } },
        ],
        []
      );
      prismaMock.watchEvent.findMany.mockResolvedValue([
        { type: "movie", imdbId: "tt-done", seriesImdbId: null, season: null, episode: null, watchedAt: new Date("2026-10-02T00:00:00.000Z") },
        { type: "movie", imdbId: "tt-rewatch", seriesImdbId: null, season: null, episode: null, watchedAt: new Date("2026-09-01T00:00:00.000Z") },
      ]);
      const { syncTraktPlayback } = await import("./trakt-client.js");

      const result = await syncTraktPlayback(makeLogger(), "p1");

      expect(result).toEqual({ fetched: 2, resumePoints: 1, removedFromTrakt: 1 });
      expect(deletedIds(fetchMock)).toEqual(["11"]);
      expect(first(prismaMock.playbackProgress.upsert.mock.calls, "resume point write")[0].create.key).toBe("movie:tt-rewatch");
    });

    it("ignores entries it can't place", async () => {
      stubPlayback(
        [
          { id: 1, progress: 50, paused_at: "2026-10-01T20:00:00.000Z", movie: { ids: { tmdb: 5 } } },
          { id: 2, progress: 50, paused_at: "not a date", movie: { ids: { imdb: "tt2" } } },
        ],
        [{ id: 3, progress: 50, paused_at: "2026-10-01T20:00:00.000Z", episode: { season: 1 }, show: { ids: { imdb: "tt3" } } }]
      );
      const { syncTraktPlayback } = await import("./trakt-client.js");

      expect(await syncTraktPlayback(makeLogger(), "p1")).toEqual({ fetched: 0, resumePoints: 0, removedFromTrakt: 0 });
    });
  });

  describe("pollTraktHistory queue", () => {
    it("lets one poll wait, for everyone who asks meanwhile, reading everything if any did", async () => {
      // Not connected: each run is its one question about that, held open here.
      const answers: (() => void)[] = [];
      prismaMock.traktToken.findUnique.mockImplementation(() => new Promise((resolve) => answers.push(() => resolve(null))));
      const { pollTraktHistory } = await import("./trakt-client.js");
      const log = makeLogger();

      const running = pollTraktHistory(log, "queue-1");
      const waiting = pollTraktHistory(log, "queue-1");
      for (let i = 0; i < 50; i += 1) expect(pollTraktHistory(log, "queue-1", { full: true })).toBe(waiting);
      // Another profile's doesn't wait.
      const other = pollTraktHistory(log, "queue-2");
      await vi.waitFor(() => expect(answers).toHaveLength(2));

      answers[0]!();
      answers[1]!();
      await Promise.all([running, other]);
      await vi.waitFor(() => expect(answers).toHaveLength(3));
      answers[2]!();
      await waiting;
      expect(prismaMock.traktToken.findUnique).toHaveBeenCalledTimes(3);

      const next = pollTraktHistory(log, "queue-1");
      expect(next).not.toBe(waiting);
      await vi.waitFor(() => expect(answers).toHaveLength(4));
      answers[3]!();
      await next;
    });
  });

  describe("pollTraktHistory dedup", () => {
    it("does not duplicate an already-imported history entry on re-poll", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findUnique.mockResolvedValue({ id: "existing-1", traktHistoryId: 555n });

      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        const href = url.toString();
        if (href.includes("/sync/history/movies")) {
          return {
            ok: true,
            status: 200,
            headers: new Headers(),
            json: async () => [
              { id: 555, watched_at: "2024-01-01T00:00:00Z", movie: { title: "Foo", ids: { imdb: "tt1" } } },
            ],
          };
        }
        return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { pollTraktHistory } = await import("./trakt-client.js");
      const result = await pollTraktHistory(makeLogger(), "profile-1");

      expect(result.importedWatchEvents.movies).toBe(1);
      expect(prismaMock.watchEvent.create).not.toHaveBeenCalled();
    });

    it("takes what the poll found watched off the watchlist", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);
      const fetchMock = vi.fn().mockImplementation(async (url: URL) => ({
        ok: true,
        status: 200,
        headers: new Headers(),
        json: async () =>
          url.toString().includes("/sync/history/movies")
            ? [{ id: 7, watched_at: "2026-01-01T00:00:00.000Z", movie: { ids: { imdb: "tt9" } } }]
            : [],
      }));
      vi.stubGlobal("fetch", fetchMock);

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(watchlistWatchedMock.removeWatchedFromWatchlist).toHaveBeenCalledWith(
        "profile-1",
        [{ type: "movie", imdbId: "tt9" }],
        expect.anything()
      );
    });

    it("creates a new watch event for a history entry not seen before", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);

      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        const href = url.toString();
        if (href.includes("/sync/history/movies")) {
          return {
            ok: true,
            status: 200,
            headers: new Headers(),
            json: async () => [
              { id: 999, watched_at: "2024-01-01T00:00:00Z", movie: { title: "Bar", ids: { imdb: "tt2" } } },
            ],
          };
        }
        return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { pollTraktHistory } = await import("./trakt-client.js");
      const result = await pollTraktHistory(makeLogger(), "profile-1");

      expect(result.importedWatchEvents.movies).toBe(1);
      expect(prismaMock.watchEvent.create).toHaveBeenCalledWith(
        expect.objectContaining({ data: expect.objectContaining({ imdbId: "tt2", traktHistoryId: 999n }) })
      );
    });

    it("imports nothing from history read for a sign-in replaced during the poll", async () => {
      let historyRead = false;
      prismaMock.traktToken.findUnique.mockImplementation(async () => ({
        accessToken: "at",
        refreshToken: "rt",
        connectedAt: new Date(historyRead ? "2026-06-01T00:00:00Z" : "2026-01-01T00:00:00Z"),
      }));
      prismaMock.kV.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);
      vi.stubGlobal(
        "fetch",
        vi.fn().mockImplementation(async (url: URL) => {
          if (url.toString().includes("/sync/history/movies")) {
            historyRead = true;
            return {
              ok: true,
              status: 200,
              headers: new Headers(),
              json: async () => [
                { id: 999, watched_at: "2024-01-01T00:00:00Z", movie: { title: "Bar", ids: { imdb: "tt2" } } },
              ],
            };
          }
          return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
        })
      );

      const { pollTraktHistory } = await import("./trakt-client.js");
      const result = await pollTraktHistory(makeLogger(), "profile-1");

      expect(result.importedWatchEvents.movies).toBe(0);
      expect(prismaMock.watchEvent.create).not.toHaveBeenCalled();
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });

    it("rebuilds a client cached from an earlier sign-in before the reconnect reset it", async () => {
      let signIn = "2026-01-01T00:00:00Z";
      prismaMock.traktToken.findUnique.mockImplementation(async () => ({
        accessToken: `at-${signIn}`,
        refreshToken: "rt",
        connectedAt: new Date(signIn),
      }));
      prismaMock.kV.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);
      const auth: string[] = [];
      vi.stubGlobal(
        "fetch",
        vi.fn().mockImplementation(async (url: URL, init?: RequestInit) => {
          if (url.toString().includes("/sync/history/movies")) {
            auth.push(String((init?.headers as Record<string, string>)?.Authorization));
          }
          return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
        })
      );
      const { getTraktClient, pollTraktHistory, resetTraktClient } = await import("./trakt-client.js");
      resetTraktClient();
      await getTraktClient("profile-1");
      // Signed in again: the new tokens are stored, the cache not reset yet.
      signIn = "2026-06-01T00:00:00Z";

      await pollTraktHistory(makeLogger(), "profile-1");

      expect(auth.length).toBeGreaterThan(0);
      expect(auth.every((value) => value.includes("at-2026-06-01"))).toBe(true);
    });

    it("adopts another writer's same-day copy of the play instead of adding a second row", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      // Nothing at the exact timestamp; a Plex webhook's row from that evening.
      prismaMock.watchEvent.findFirst
        .mockResolvedValueOnce(null)
        .mockResolvedValueOnce({ id: "plex-1", traktHistoryId: null, plays: 1 });

      vi.stubGlobal(
        "fetch",
        vi.fn().mockImplementation(async (url: URL) => {
          if (url.toString().includes("/sync/history/movies")) {
            return {
              ok: true,
              status: 200,
              headers: new Headers(),
              json: async () => [
                { id: 555, watched_at: "2024-01-01T21:00:00Z", movie: { title: "Qux", ids: { imdb: "tt5" } } },
              ],
            };
          }
          return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
        })
      );

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(prismaMock.watchEvent.findFirst).toHaveBeenLastCalledWith({
        where: expect.objectContaining({ imdbId: "tt5", traktHistoryId: null }),
      });
      expect(prismaMock.watchEvent.create).not.toHaveBeenCalled();
      expect(prismaMock.watchEvent.updateMany).toHaveBeenCalledWith({
        where: { id: "plex-1", traktHistoryId: null },
        data: { traktHistoryId: 555n },
      });
    });

    it("stores the entry as its own row when a concurrent poll stamped the same-day row first", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst
        .mockResolvedValueOnce(null)
        .mockResolvedValueOnce({ id: "plex-1", traktHistoryId: null, plays: 1 });
      // Between the read and the write, another poll linked the row to its own entry.
      prismaMock.watchEvent.updateMany.mockResolvedValue({ count: 0 });

      vi.stubGlobal(
        "fetch",
        vi.fn().mockImplementation(async (url: URL) => {
          if (url.toString().includes("/sync/history/movies")) {
            return {
              ok: true,
              status: 200,
              headers: new Headers(),
              json: async () => [
                { id: 556, watched_at: "2024-01-01T18:00:00Z", movie: { title: "Qux", ids: { imdb: "tt5" } } },
              ],
            };
          }
          return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
        })
      );

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(prismaMock.watchEvent.create).toHaveBeenCalledWith(
        expect.objectContaining({ data: expect.objectContaining({ imdbId: "tt5", traktHistoryId: 556n }) })
      );
    });

    it("never matches an entry by timestamp to a row linked to a different entry", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);

      vi.stubGlobal(
        "fetch",
        vi.fn().mockImplementation(async (url: URL) => {
          if (url.toString().includes("/sync/history/movies")) {
            return {
              ok: true,
              status: 200,
              headers: new Headers(),
              json: async () => [
                { id: 557, watched_at: "2024-01-01T18:00:00Z", movie: { title: "Qux", ids: { imdb: "tt5" } } },
              ],
            };
          }
          return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
        })
      );

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(prismaMock.watchEvent.findFirst).toHaveBeenNthCalledWith(1, {
        where: expect.objectContaining({ watchedAt: new Date("2024-01-01T18:00:00Z"), traktHistoryId: null }),
      });
    });

    // One unlinked local row at 18:00; Trakt has two plays that day, 21:00 then
    // 18:00. The first adopts the row, which keeps its 18:00 timestamp. The
    // second must not then match it by timestamp: it is a play of its own.
    describe.each([
      {
        kind: "movies",
        path: "/sync/history/movies",
        entry: (id: number, at: string) => ({ id, watched_at: at, movie: { title: "Qux", ids: { imdb: "tt5" } } }),
      },
      {
        kind: "episodes",
        path: "/sync/history/episodes",
        entry: (id: number, at: string) => ({
          id,
          watched_at: at,
          show: { title: "Show", ids: { imdb: "tt6" } },
          episode: { season: 1, number: 2 },
        }),
      },
    ])("two same-day Trakt plays beside one local row ($kind)", ({ path, entry }) => {
      it("adopts the row for the first and records the second as its own row", async () => {
        prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
        prismaMock.kV.findUnique.mockResolvedValue(null);
        prismaMock.watchEvent.findUnique.mockResolvedValue(null);

        // The one stored row, filtered the way Postgres would filter it.
        const local = { id: "local-1", traktHistoryId: null as bigint | null, plays: 1, watchedAt: new Date("2024-01-01T18:00:00Z") };
        prismaMock.watchEvent.findFirst.mockImplementation(
          async ({ where }: { where: { traktHistoryId?: null; watchedAt: Date | { gte: Date; lte: Date } } }) => {
            if ("traktHistoryId" in where && local.traktHistoryId != null) return null;
            const at = local.watchedAt.getTime();
            const fits =
              where.watchedAt instanceof Date
                ? where.watchedAt.getTime() === at
                : where.watchedAt.gte.getTime() <= at && at <= where.watchedAt.lte.getTime();
            return fits ? { ...local } : null;
          }
        );
        prismaMock.watchEvent.updateMany.mockImplementation(async ({ data }: { data: { traktHistoryId?: bigint } }) => {
          if (data.traktHistoryId != null) local.traktHistoryId = data.traktHistoryId;
          return { count: 1 };
        });

        vi.stubGlobal(
          "fetch",
          vi.fn().mockImplementation(async (url: URL) => {
            if (url.toString().includes(path)) {
              return {
                ok: true,
                status: 200,
                headers: new Headers(),
                json: async () => [entry(901, "2024-01-01T21:00:00Z"), entry(902, "2024-01-01T18:00:00Z")],
              };
            }
            return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
          })
        );

        const { pollTraktHistory } = await import("./trakt-client.js");
        await pollTraktHistory(makeLogger(), "profile-1");

        expect(local.traktHistoryId).toBe(901n);
        expect(prismaMock.watchEvent.create).toHaveBeenCalledTimes(1);
        expect(prismaMock.watchEvent.create).toHaveBeenCalledWith(
          expect.objectContaining({ data: expect.objectContaining({ traktHistoryId: 902n }) })
        );
      });
    });

    it("backfills a legacy event (matched by date, no traktHistoryId) instead of duplicating it", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.kV.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst.mockResolvedValue({ id: "legacy-1", traktHistoryId: null });

      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        const href = url.toString();
        if (href.includes("/sync/history/movies")) {
          return {
            ok: true,
            status: 200,
            headers: new Headers(),
            json: async () => [
              { id: 777, watched_at: "2024-01-01T00:00:00Z", movie: { title: "Baz", ids: { imdb: "tt3" } } },
            ],
          };
        }
        return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(prismaMock.watchEvent.create).not.toHaveBeenCalled();
      expect(prismaMock.watchEvent.updateMany).toHaveBeenCalledWith({
        where: { id: "legacy-1", traktHistoryId: null },
        data: { traktHistoryId: 777n },
      });
    });
  });

  describe("pollTraktHistory backfill window", () => {
    const historyUrls = (fetchMock: ReturnType<typeof vi.fn>) =>
      fetchMock.mock.calls
        .map(([url]) => String(url))
        .filter((href) => href.includes("/sync/history/"));

    // The two KV rows the poll reads answer different questions, so a test that
    // returns one value for every key can't tell them apart.
    const stubKv = (rows: { lastPolledAt?: string; backfilledAt?: string }) => {
      prismaMock.kV.findUnique.mockImplementation(async ({ where }: { where: { key: string } }) => {
        if (where.key === "trakt:lastPolledAt:profile-1") {
          return rows.lastPolledAt ? { value: rows.lastPolledAt } : null;
        }
        if (where.key === "trakt:historyBackfilledAt:profile-1") {
          return rows.backfilledAt ? { value: rows.backfilledAt } : null;
        }
        return null;
      });
    };

    const stubEmptyHistory = () => {
      const fetchMock = vi
        .fn()
        .mockResolvedValue({ ok: true, status: 200, headers: new Headers(), json: async () => [] });
      vi.stubGlobal("fetch", fetchMock);
      return fetchMock;
    };

    it("does nothing, quietly, once the Trakt account has been disconnected", async () => {
      // Leaving Trakt is a supported ending. The scheduled poll must not keep
      // throwing at a deleted token and reporting it as a broken sync.
      prismaMock.traktToken.findUnique.mockResolvedValue(null);
      const fetchMock = stubEmptyHistory();

      const { pollTraktHistory } = await import("./trakt-client.js");
      const result = await pollTraktHistory(makeLogger(), "profile-1");

      expect(result.importedWatchEvents).toEqual({ movies: 0, episodes: 0 });
      expect(fetchMock).not.toHaveBeenCalled();
      expect(prismaMock.kV.upsert).not.toHaveBeenCalled();
    });

    it("imports the entire history — no start_at — when it has never been imported in full", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      stubKv({});
      const fetchMock = stubEmptyHistory();

      const { pollTraktHistory } = await import("./trakt-client.js");
      const result = await pollTraktHistory(makeLogger(), "profile-1");

      const urls = historyUrls(fetchMock);
      expect(urls).toHaveLength(2);
      for (const href of urls) expect(href).not.toContain("start_at");
      expect(result.since).toBeNull();
      expect(result.fullBackfill).toBe(true);
    });

    it("resumes from the watermark once the history has been imported in full", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      stubKv({ lastPolledAt: "2026-01-01T00:00:00.000Z", backfilledAt: "2026-01-01T00:00:00.000Z" });
      const fetchMock = stubEmptyHistory();

      const { pollTraktHistory } = await import("./trakt-client.js");
      const result = await pollTraktHistory(makeLogger(), "profile-1");

      for (const href of historyUrls(fetchMock)) {
        expect(href).toContain("start_at=2026-01-01T00%3A00%3A00.000Z");
      }
      expect(result.since).toBe("2026-01-01T00:00:00.000Z");
      expect(result.fullBackfill).toBe(false);
    });

    it("backfills an install that has been polling for a while but never imported the full history", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      stubKv({ lastPolledAt: "2026-01-01T00:00:00.000Z" });
      const fetchMock = stubEmptyHistory();

      const { pollTraktHistory } = await import("./trakt-client.js");
      const result = await pollTraktHistory(makeLogger(), "profile-1");

      for (const href of historyUrls(fetchMock)) expect(href).not.toContain("start_at");
      expect(result.fullBackfill).toBe(true);
      expect(prismaMock.kV.upsert).toHaveBeenCalledWith(
        expect.objectContaining({ where: { key: "trakt:historyBackfilledAt:profile-1" } })
      );
    });

    it("does not record a completed backfill after a merely incremental poll", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      stubKv({ lastPolledAt: "2026-01-01T00:00:00.000Z", backfilledAt: "2026-01-01T00:00:00.000Z" });
      stubEmptyHistory();

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(prismaMock.kV.upsert).toHaveBeenCalledTimes(1);
      expect(prismaMock.kV.upsert).toHaveBeenCalledWith(
        expect.objectContaining({ where: { key: "trakt:lastPolledAt:profile-1" } })
      );
    });

    it("ignores the watermark when a full backfill is explicitly requested", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      stubKv({ lastPolledAt: "2026-01-01T00:00:00.000Z", backfilledAt: "2026-01-01T00:00:00.000Z" });
      const fetchMock = stubEmptyHistory();

      const { pollTraktHistory } = await import("./trakt-client.js");
      const result = await pollTraktHistory(makeLogger(), "profile-1", { full: true });

      for (const href of historyUrls(fetchMock)) expect(href).not.toContain("start_at");
      expect(result.fullBackfill).toBe(true);
    });

    // Three plays on the row, three plays in the import: the aggregate can go.
    const threeMoviePlays = (ids: number[]) =>
      vi.fn().mockImplementation(async (url: URL) => {
        if (String(url).includes("/sync/history/movies")) {
          return {
            ok: true,
            status: 200,
            headers: new Headers(),
            json: async () =>
              ids.map((id, i) => ({
                id,
                watched_at: `2024-01-0${i + 1}T00:00:00Z`,
                movie: { title: "Qux", ids: { imdb: "tt4" } },
              })),
          };
        }
        return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
      });

    it("drops an aggregate play count once the backfill carries every play it stood for", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      stubKv({});
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      // Only the first entry matches the legacy row by date; the other two are
      // created as their own events.
      prismaMock.watchEvent.findFirst
        .mockResolvedValueOnce({ id: "legacy-1", traktHistoryId: null, plays: 3 })
        .mockResolvedValue(null);
      vi.stubGlobal("fetch", threeMoviePlays([42, 43, 44]));

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(prismaMock.watchEvent.updateMany).toHaveBeenCalledWith({
        where: { id: "legacy-1", traktHistoryId: null },
        data: { traktHistoryId: 42n, plays: 1 },
      });
    });

    it("keeps an aggregate play count the backfill cannot account for", async () => {
      // The row stands for three plays but Trakt only reports one — the rest
      // came from local scrobbles that never reached Trakt, or from a backfill
      // cut short by its page cap. Resetting to 1 would delete them.
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      stubKv({});
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst.mockResolvedValue({ id: "legacy-1", traktHistoryId: null, plays: 3 });
      vi.stubGlobal("fetch", threeMoviePlays([42]));

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(prismaMock.watchEvent.updateMany).toHaveBeenCalledWith({
        where: { id: "legacy-1", traktHistoryId: null },
        data: { traktHistoryId: 42n },
      });
    });

    it("leaves an aggregate play count alone on an incremental poll", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      stubKv({ lastPolledAt: "2026-01-01T00:00:00.000Z", backfilledAt: "2026-01-01T00:00:00.000Z" });
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst.mockResolvedValue({ id: "legacy-1", traktHistoryId: null, plays: 3 });

      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        if (String(url).includes("/sync/history/movies")) {
          return {
            ok: true,
            status: 200,
            headers: new Headers(),
            json: async () => [
              { id: 42, watched_at: "2026-02-01T00:00:00Z", movie: { title: "Qux", ids: { imdb: "tt4" } } },
            ],
          };
        }
        return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(prismaMock.watchEvent.updateMany).toHaveBeenCalledWith({
        where: { id: "legacy-1", traktHistoryId: null },
        data: { traktHistoryId: 42n },
      });
    });

    it("upserts a series title once, however many of its episodes the backfill carries", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      stubKv({});
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);

      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        if (String(url).includes("/sync/history/episodes")) {
          return {
            ok: true,
            status: 200,
            headers: new Headers(),
            json: async () =>
              [1, 2, 3].map((n) => ({
                id: 100 + n,
                watched_at: `2024-01-0${n}T00:00:00Z`,
                episode: { season: 1, number: n },
                show: { title: "Show", ids: { imdb: "tt9" } },
              })),
          };
        }
        return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { pollTraktHistory } = await import("./trakt-client.js");
      const result = await pollTraktHistory(makeLogger(), "profile-1");

      expect(result.importedWatchEvents.episodes).toBe(3);
      expect(prismaMock.item.upsert).toHaveBeenCalledTimes(1);
    });
  });

  describe("token refresh — one at a time", () => {
    const ok = (body: unknown) => ({ ok: true, status: 200, headers: new Headers(), json: async () => body });
    const unauthorized = () => ({ ok: false, status: 401, headers: new Headers(), text: async () => "unauthorized" });

    it("spends the refresh token once when parallel requests 401 together", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "stale", refreshToken: "rt-1" });
      prismaMock.traktToken.update.mockResolvedValue({});
      let releaseRefresh: () => void = () => {};
      const refreshGate = new Promise<void>((resolve) => (releaseRefresh = resolve));
      const fetchMock = vi.fn().mockImplementation(async (url: URL | string, init: RequestInit) => {
        if (String(url).includes("/oauth/token")) {
          await refreshGate;
          return { ok: true, status: 200, json: async () => ({ access_token: "fresh", refresh_token: "rt-2" }) };
        }
        const auth = (init.headers as Record<string, string>).Authorization;
        return auth === "Bearer fresh" ? ok([]) : unauthorized();
      });
      vi.stubGlobal("fetch", fetchMock);

      const { getTraktClient, traktNeedsReconnect } = await import("./trakt-client.js");
      const client = await getTraktClient("p1");
      const logger = makeLogger();
      const all = Promise.all([
        client.fetchWatchedMovies(logger),
        client.fetchWatchedShows(logger),
        client.fetchWatchlistMovies(logger),
        client.fetchWatchlistShows(logger),
      ]);
      // Let every request reach its 401 before the one refresh answers.
      await new Promise((resolve) => setTimeout(resolve, 10));
      releaseRefresh();
      await expect(all).resolves.toHaveLength(4);

      const refreshes = fetchMock.mock.calls.filter(([url]) => String(url).includes("/oauth/token"));
      expect(refreshes).toHaveLength(1);
      expect(prismaMock.traktToken.update).toHaveBeenCalledTimes(1);
      expect(traktNeedsReconnect("p1")).toBe(false);
    });

    it("retries with the current token, without refreshing, a request sent before a refresh landed", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "stale", refreshToken: "rt-1" });
      prismaMock.traktToken.update.mockResolvedValue({});
      let slowSent = false;
      let releaseSlow: () => void = () => {};
      const slowGate = new Promise<void>((resolve) => (releaseSlow = resolve));
      const fetchMock = vi.fn().mockImplementation(async (url: URL | string, init: RequestInit) => {
        const href = String(url);
        if (href.includes("/oauth/token")) {
          return { ok: true, status: 200, json: async () => ({ access_token: "fresh", refresh_token: "rt-2" }) };
        }
        const auth = (init.headers as Record<string, string>).Authorization;
        if (href.includes("/sync/watched/shows") && !slowSent) {
          // Sent with the stale token; its 401 comes back after the refresh.
          slowSent = true;
          await slowGate;
          return unauthorized();
        }
        return auth === "Bearer fresh" ? ok([]) : unauthorized();
      });
      vi.stubGlobal("fetch", fetchMock);

      const { getTraktClient } = await import("./trakt-client.js");
      const client = await getTraktClient("p1");
      const slow = client.fetchWatchedShows(makeLogger());
      await client.fetchWatchedMovies(makeLogger());
      releaseSlow();
      await expect(slow).resolves.toEqual([]);

      expect(fetchMock.mock.calls.filter(([url]) => String(url).includes("/oauth/token"))).toHaveLength(1);
    });

    it("fails the request without a sign-in alert, and without adopting the stored pair, when invalid_grant means the row was replaced", async () => {
      prismaMock.traktToken.findUnique
        // The client is built from the old pair…
        .mockResolvedValueOnce({ accessToken: "stale", refreshToken: "rt-1" })
        // …and by the time Trakt refuses it, another process has stored a new one.
        .mockResolvedValue({ accessToken: "fresh", refreshToken: "rt-2" });
      const fetchMock = vi.fn().mockImplementation(async (url: URL | string, init: RequestInit) => {
        if (String(url).includes("/oauth/token")) {
          return { ok: false, status: 400, text: async () => '{"error":"invalid_grant"}' };
        }
        const auth = (init.headers as Record<string, string>).Authorization;
        return auth === "Bearer fresh" ? ok([{ movie: { ids: { imdb: "tt1" } } }]) : unauthorized();
      });
      vi.stubGlobal("fetch", fetchMock);

      const { getTraktClient, traktNeedsReconnect } = await import("./trakt-client.js");
      const client = await getTraktClient("p1");
      await expect(client.fetchWatchedMovies(makeLogger())).rejects.toThrow(/replaced while this request/);

      expect(traktNeedsReconnect("p1")).toBe(false);
      expect(prismaMock.traktToken.update).not.toHaveBeenCalled();
      // Nothing was sent with the stored pair by this client.
      expect(
        fetchMock.mock.calls.some(([, init]) => (init?.headers as Record<string, string> | undefined)?.Authorization === "Bearer fresh")
      ).toBe(false);
    });

    it("doesn't store or use a refreshed pair once the row holds a different connection's token", async () => {
      prismaMock.traktToken.findUnique
        // The client is built from account A's pair…
        .mockResolvedValueOnce({ accessToken: "stale", refreshToken: "rt-a" })
        // …and by the time A's refresh lands, account B is connected on the row.
        .mockResolvedValue({ accessToken: "b-at", refreshToken: "rt-b" });
      const fetchMock = vi.fn().mockImplementation(async (url: URL | string) =>
        String(url).includes("/oauth/token")
          ? { ok: true, status: 200, json: async () => ({ access_token: "a-fresh", refresh_token: "rt-a2" }) }
          : unauthorized()
      );
      vi.stubGlobal("fetch", fetchMock);

      const { getTraktClient, traktNeedsReconnect } = await import("./trakt-client.js");
      const client = await getTraktClient("p1");
      await expect(client.fetchWatchedMovies(makeLogger())).rejects.toThrow(/connection changed/);

      // B's tokens stay, nobody is asked to sign in, and nothing was retried with A's new pair.
      expect(prismaMock.traktToken.update).not.toHaveBeenCalled();
      expect(traktNeedsReconnect("p1")).toBe(false);
      expect(
        fetchMock.mock.calls.some(([, init]) => (init?.headers as Record<string, string> | undefined)?.Authorization === "Bearer a-fresh")
      ).toBe(false);
    });

    it("doesn't let a request for the old account join a refresh of the new account's token", async () => {
      // Two clients on one row: A's built first, B's after a reconnect.
      prismaMock.traktToken.findUnique.mockResolvedValueOnce({ accessToken: "a-at", refreshToken: "rt-a" });
      const { TraktClient } = await import("../trakt.js");
      const clientA = await TraktClient.create(prismaMock as never, "p1");
      prismaMock.traktToken.findUnique.mockResolvedValueOnce({ accessToken: "b-at", refreshToken: "rt-b" });
      const clientB = await TraktClient.create(prismaMock as never, "p1");
      // B is what's stored now, so A's refresh can't be persisted.
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "b-at", refreshToken: "rt-b" });

      let releaseRefresh: () => void = () => {};
      const gate = new Promise<void>((resolve) => (releaseRefresh = resolve));
      const spent: string[] = [];
      const fetchMock = vi.fn().mockImplementation(async (url: URL | string, init: RequestInit) => {
        if (String(url).includes("/oauth/token")) {
          const token = (JSON.parse(init.body as string) as { refresh_token: string }).refresh_token;
          spent.push(token);
          await gate;
          return { ok: true, status: 200, json: async () => ({ access_token: `${token}-fresh`, refresh_token: `${token}-next` }) };
        }
        const auth = (init.headers as Record<string, string>).Authorization;
        return auth === "Bearer rt-b-fresh" ? ok([]) : unauthorized();
      });
      vi.stubGlobal("fetch", fetchMock);

      const b = clientB.fetchWatchedMovies(makeLogger());
      const a = clientA.fetchWatchedMovies(makeLogger());
      await new Promise((resolve) => setTimeout(resolve, 10));
      releaseRefresh();

      await expect(b).resolves.toEqual([]);
      // A spent its own token rather than joining B's, and wasn't served B's pair.
      await expect(a).rejects.toThrow(/connection changed/);
      expect(spent.sort()).toEqual(["rt-a", "rt-b"]);
    });

    it("still flags the profile for sign-in when the stored token is the one Trakt refused", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "stale", refreshToken: "rt-1" });
      vi.stubGlobal(
        "fetch",
        vi.fn().mockImplementation(async (url: URL | string) =>
          String(url).includes("/oauth/token")
            ? { ok: false, status: 400, text: async () => '{"error":"invalid_grant"}' }
            : unauthorized()
        )
      );

      const { getTraktClient, traktNeedsReconnect } = await import("./trakt-client.js");
      const client = await getTraktClient("p1");
      await expect(client.fetchWatchedMovies(makeLogger())).rejects.toThrow(/Reconnect Trakt/);
      expect(traktNeedsReconnect("p1")).toBe(true);
    });
  });

  describe("pollTraktHistory — cut short by the page cap", () => {
    const stubKv = (rows: { lastPolledAt?: string; backfilledAt?: string; activities?: string }) => {
      prismaMock.kV.findUnique.mockImplementation(async ({ where }: { where: { key: string } }) => {
        const value = {
          "trakt:lastPolledAt:profile-1": rows.lastPolledAt,
          "trakt:historyBackfilledAt:profile-1": rows.backfilledAt,
          "trakt:lastActivities:profile-1": rows.activities,
        }[where.key];
        return value ? { value } : null;
      });
    };
    const upsertedKeys = () =>
      prismaMock.kV.upsert.mock.calls.map(([args]) => (args as { where: { key: string } }).where.key);
    const upsertedValue = (key: string) =>
      (prismaMock.kV.upsert.mock.calls.find(([args]) => (args as { where: { key: string } }).where.key === key)?.[0] as
        | { create: { value: string } }
        | undefined)?.create.value;

    // Every history page claims more pages follow.
    const stubEndlessHistory = () => {
      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        const href = String(url);
        if (href.includes("/sync/history/movies")) {
          const page = Number(new URL(href).searchParams.get("page"));
          return {
            ok: true,
            status: 200,
            headers: new Headers({ "x-pagination-page-count": "9" }),
            json: async () => [{ id: 1000 + page, watched_at: "2026-01-02T00:00:00Z", movie: { ids: { imdb: `tt${page}` } } }],
          };
        }
        return { ok: true, status: 200, headers: new Headers(), json: async () => [] };
      });
      vi.stubGlobal("fetch", fetchMock);
      return fetchMock;
    };

    beforeEach(() => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);
    });

    it("moves the watermark on after an incremental poll the cap stopped, keeping what it didn't reach", async () => {
      process.env.TRAKT_POLL_MAX_PAGES = "1";
      process.env.TRAKT_BACKFILL_MAX_PAGES = "2";
      vi.resetModules();
      stubKv({ lastPolledAt: "2026-01-01T00:00:00.000Z", backfilledAt: "2026-01-01T00:00:00.000Z" });
      stubEndlessHistory();

      const { pollTraktHistory } = await import("./trakt-client.js");
      const logger = makeLogger();
      const result = await pollTraktHistory(logger, "profile-1");

      expect(result).toMatchObject({ truncated: true, backlog: true });
      expect(prismaMock.watchEvent.create).toHaveBeenCalledTimes(2);
      expect(upsertedKeys()).toContain("trakt:lastPolledAt:profile-1");
      // The stretch between the old watermark and the oldest play read.
      expect(JSON.parse(upsertedValue("trakt:historyBacklog:profile-1")!)).toEqual({
        movies: { startAt: "2026-01-01T00:00:00.000Z", endAt: "2026-01-02T00:00:01.000Z", page: 1 },
      });
      expect(logger.warn).toHaveBeenCalledWith(expect.anything(), expect.stringContaining("carry on through"));
    });

    it("records a cut-short backfill as partial, not complete, and says so", async () => {
      process.env.TRAKT_BACKFILL_MAX_PAGES = "2";
      vi.resetModules();
      stubKv({});
      stubEndlessHistory();

      const { pollTraktHistory } = await import("./trakt-client.js");
      const logger = makeLogger();
      const result = await pollTraktHistory(logger, "profile-1");

      expect(result).toMatchObject({ fullBackfill: true, truncated: true });
      expect(upsertedKeys()).toContain("trakt:lastPolledAt:profile-1");
      expect(JSON.parse(upsertedValue("trakt:historyBackfilledAt:profile-1")!)).toMatchObject({ partial: true, maxPages: 2 });
      expect(logger.warn).toHaveBeenCalledWith(expect.anything(), expect.stringContaining("oldest plays were not imported"));
    });

    it("doesn't re-walk a partial backfill under the same cap, but does once the cap is raised", async () => {
      const partial = JSON.stringify({ partial: true, at: "2026-01-01T00:00:00.000Z", maxPages: 2 });
      const startAts = async () => {
        const fetchMock = vi.fn().mockResolvedValue({ ok: true, status: 200, headers: new Headers(), json: async () => [] });
        vi.stubGlobal("fetch", fetchMock);
        const { pollTraktHistory } = await import("./trakt-client.js");
        return (await pollTraktHistory(makeLogger(), "profile-1")).fullBackfill;
      };

      process.env.TRAKT_BACKFILL_MAX_PAGES = "2";
      vi.resetModules();
      stubKv({ lastPolledAt: "2026-01-01T00:00:00.000Z", backfilledAt: partial });
      expect(await startAts()).toBe(false);

      process.env.TRAKT_BACKFILL_MAX_PAGES = "10";
      vi.resetModules();
      expect(await startAts()).toBe(true);
    });
  });

  describe("pollTraktHistory — carrying on through a backlog (#1411, #1412)", () => {
    type Play = { id: number; watched_at: string; movie: { ids: { imdb: string } } };
    const kv = new Map<string, string>();
    const stubStatefulKv = (initial: Record<string, string>) => {
      kv.clear();
      for (const [key, value] of Object.entries(initial)) kv.set(key, value);
      prismaMock.kV.findUnique.mockImplementation(async ({ where }: { where: { key: string } }) =>
        kv.has(where.key) ? { value: kv.get(where.key) } : null
      );
      prismaMock.kV.upsert.mockImplementation(async ({ where, create }: { where: { key: string }; create: { value: string } }) => {
        kv.set(where.key, create.value);
        return {};
      });
      prismaMock.kV.deleteMany.mockImplementation(async ({ where }: { where: { key: string } }) => {
        kv.delete(where.key);
        return { count: 1 };
      });
    };
    // Trakt's history, newest first, one play a page, filtered by start_at and
    // end_at as Trakt does.
    const stubTraktHistory = (plays: Play[], activities: () => { movies: string; episodes: string } | null) => {
      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        const href = new URL(String(url));
        const json = (body: unknown, pageCount?: number) => ({
          ok: true,
          status: 200,
          headers: new Headers(pageCount !== undefined ? { "x-pagination-page-count": String(pageCount) } : {}),
          json: async () => body,
        });
        if (href.pathname === "/sync/last_activities") {
          const at = activities();
          return json(at ? { movies: { watched_at: at.movies }, episodes: { watched_at: at.episodes } } : {});
        }
        if (href.pathname === "/users/me/stats") return json({});
        if (href.pathname === "/sync/history/movies") {
          const startAt = href.searchParams.get("start_at");
          const endAt = href.searchParams.get("end_at");
          const inRange = plays
            .filter((play) => !startAt || Date.parse(play.watched_at) >= Date.parse(startAt))
            .filter((play) => !endAt || Date.parse(play.watched_at) <= Date.parse(endAt))
            .sort((a, b) => Date.parse(b.watched_at) - Date.parse(a.watched_at));
          const page = Number(href.searchParams.get("page"));
          return json(inRange.slice(page - 1, page), inRange.length);
        }
        return json([]);
      });
      vi.stubGlobal("fetch", fetchMock);
      return fetchMock;
    };
    const play = (id: number, watchedAt: string): Play => ({ id, watched_at: watchedAt, movie: { ids: { imdb: `tt${id}` } } });
    const createdImdbIds = () =>
      prismaMock.watchEvent.create.mock.calls.map(([args]) => (args as { data: { imdbId: string } }).data.imdbId);

    beforeEach(() => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);
      process.env.TRAKT_POLL_MAX_PAGES = "1";
      process.env.TRAKT_BACKFILL_MAX_PAGES = "2";
      vi.resetModules();
    });

    it("imports a backlog of three pages under a cap of two over two polls, then has none", async () => {
      const watermark = "2026-01-01T00:00:00.000Z";
      stubStatefulKv({ "trakt:lastPolledAt:profile-1": watermark, "trakt:historyBackfilledAt:profile-1": watermark });
      stubTraktHistory(
        [play(1, "2026-01-04T00:00:00.000Z"), play(2, "2026-01-03T00:00:00.000Z"), play(3, "2026-01-02T00:00:00.000Z")],
        () => null
      );
      const { pollTraktHistory } = await import("./trakt-client.js");

      const first = await pollTraktHistory(makeLogger(), "profile-1");
      expect(first).toMatchObject({ truncated: true, backlog: true });
      expect(createdImdbIds()).toEqual(["tt1", "tt2"]);
      expect(kv.get("trakt:lastPolledAt:profile-1")).not.toBe(watermark);

      // The next poll's own window is empty; it carries on through the backlog.
      const second = await pollTraktHistory(makeLogger(), "profile-1");
      expect(second).toMatchObject({ truncated: false, backlog: false });
      expect(createdImdbIds()).toContain("tt3");
      expect(kv.has("trakt:historyBacklog:profile-1")).toBe(false);

      // Nothing left: a third poll reads only its window.
      prismaMock.watchEvent.create.mockClear();
      const third = await pollTraktHistory(makeLogger(), "profile-1");
      expect(third).toMatchObject({ truncated: false, backlog: false });
      expect(prismaMock.watchEvent.create).not.toHaveBeenCalled();
    });

    it("moves on by page when a whole stretch of plays shares one time", async () => {
      const watermark = "2026-01-01T00:00:00.000Z";
      stubStatefulKv({ "trakt:lastPolledAt:profile-1": watermark, "trakt:historyBackfilledAt:profile-1": watermark });
      // A season marked watched at once in another app: one time for all.
      const at = "2026-01-02T00:00:00.000Z";
      stubTraktHistory([play(1, at), play(2, at), play(3, at), play(4, at), play(5, at)], () => null);
      const { pollTraktHistory } = await import("./trakt-client.js");

      for (let poll = 0; poll < 6 && (poll === 0 || kv.has("trakt:historyBacklog:profile-1")); poll++) {
        await pollTraktHistory(makeLogger(), "profile-1");
      }
      expect(new Set(createdImdbIds())).toEqual(new Set(["tt1", "tt2", "tt3", "tt4", "tt5"]));
      expect(kv.has("trakt:historyBacklog:profile-1")).toBe(false);
    });

    it("carries on through a reconcile the cap cut short on the next, quiet poll, and imports the backdated play", async () => {
      const watermark = "2026-03-01T00:00:00.000Z";
      stubStatefulKv({
        "trakt:lastPolledAt:profile-1": watermark,
        "trakt:historyBackfilledAt:profile-1": watermark,
        "trakt:lastActivities:profile-1": JSON.stringify({ movies: watermark, episodes: watermark }),
      });
      // A play backdated to last year, under two newer ones, all before the
      // watermark: only a walk of the whole history reaches it.
      const activity = { movies: "2026-03-02T00:00:00.000Z", episodes: watermark };
      stubTraktHistory(
        [play(1, "2025-06-03T00:00:00.000Z"), play(2, "2025-06-02T00:00:00.000Z"), play(3, "2025-06-01T00:00:00.000Z")],
        () => activity
      );
      const { pollTraktHistory } = await import("./trakt-client.js");

      const logger = makeLogger();
      const first = await pollTraktHistory(logger, "profile-1");
      // Cut short, and said so, rather than saved as reconciled.
      expect(first).toMatchObject({ truncated: true, backlog: true });
      expect(createdImdbIds()).not.toContain("tt3");
      expect(JSON.parse(kv.get("trakt:historyBacklog:profile-1")!)).toEqual({
        movies: { startAt: null, endAt: "2025-06-02T00:00:01.000Z", page: 1 },
      });

      // Nothing changed on Trakt since: the activity reads the same.
      const second = await pollTraktHistory(makeLogger(), "profile-1");
      expect(second).toMatchObject({ truncated: false, backlog: false });
      expect(createdImdbIds()).toContain("tt3");
      expect(kv.has("trakt:historyBacklog:profile-1")).toBe(false);
    });

    it("runs one poll of a profile at a time, so one can't overwrite the backlog another left", async () => {
      const watermark = "2026-01-01T00:00:00.000Z";
      stubStatefulKv({ "trakt:lastPolledAt:profile-1": watermark, "trakt:historyBackfilledAt:profile-1": watermark });
      const fetchMock = stubTraktHistory(
        [play(1, "2026-01-04T00:00:00.000Z"), play(2, "2026-01-03T00:00:00.000Z"), play(3, "2026-01-02T00:00:00.000Z")],
        () => null
      );
      const events: string[] = [];
      fetchMock.mockImplementation(
        ((original) => async (url: URL) => {
          if (new URL(String(url)).pathname === "/sync/last_activities") events.push("read");
          return original(url);
        })(fetchMock.getMockImplementation()!)
      );
      prismaMock.$transaction.mockImplementation(async (operations: unknown) => {
        events.push("write");
        return typeof operations === "function"
          ? (operations as (tx: unknown) => unknown)(prismaMock)
          : Promise.all(operations as unknown[]);
      });
      const { pollTraktHistory } = await import("./trakt-client.js");

      // A scheduled poll and a "Sync now" together.
      const [first, second] = await Promise.all([
        pollTraktHistory(makeLogger(), "profile-1"),
        pollTraktHistory(makeLogger(), "profile-1"),
      ]);
      expect(events).toEqual(["read", "write", "read", "write"]);
      // The second carried on through what the first left, rather than racing it.
      expect(first).toMatchObject({ backlog: true });
      expect(second).toMatchObject({ backlog: false });
      expect(createdImdbIds()).toContain("tt3");
    });

    it("drops the backlog after a full backfill", async () => {
      stubStatefulKv({
        "trakt:historyBacklog:profile-1": JSON.stringify({ movies: { startAt: null, endAt: "2025-01-01T00:00:00.000Z", page: 1 } }),
      });
      stubTraktHistory([play(1, "2025-06-03T00:00:00.000Z")], () => null);
      const { pollTraktHistory } = await import("./trakt-client.js");

      const result = await pollTraktHistory(makeLogger(), "profile-1", { full: true });
      expect(result).toMatchObject({ fullBackfill: true, backlog: false });
      expect(kv.has("trakt:historyBacklog:profile-1")).toBe(false);
    });
  });

  describe("pollTraktHistory — backdated plays (last_activities)", () => {
    const WATERMARK = "2026-03-01T00:00:00.000Z";
    const stubKv = (activities?: {
      movies: string | null;
      episodes: string | null;
      moviePlays?: number;
      episodePlays?: number;
    }) => {
      prismaMock.kV.findUnique.mockImplementation(async ({ where }: { where: { key: string } }) => {
        if (where.key === "trakt:lastPolledAt:profile-1" || where.key === "trakt:historyBackfilledAt:profile-1") {
          return { value: WATERMARK };
        }
        if (where.key === "trakt:lastActivities:profile-1" && activities) return { value: JSON.stringify(activities) };
        return null;
      });
    };
    const stubTrakt = (options: {
      activities: { movies: string; episodes: string };
      windowMovies?: unknown[];
      allMovies?: unknown[];
      plays?: { movies: number; episodes: number };
    }) => {
      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        const href = String(url);
        const body = href.includes("/sync/last_activities")
          ? { movies: { watched_at: options.activities.movies }, episodes: { watched_at: options.activities.episodes } }
          : href.includes("/users/me/stats")
            ? options.plays
              ? { movies: { plays: options.plays.movies }, episodes: { plays: options.plays.episodes } }
              : {}
          : href.includes("/sync/history/movies")
            ? href.includes("start_at=")
              ? (options.windowMovies ?? [])
              : (options.allMovies ?? [])
            : [];
        return { ok: true, status: 200, headers: new Headers(), json: async () => body };
      });
      vi.stubGlobal("fetch", fetchMock);
      return fetchMock;
    };
    const wideHistoryCalls = (fetchMock: ReturnType<typeof vi.fn>) =>
      fetchMock.mock.calls.map(([url]) => String(url)).filter((href) => href.includes("/sync/history/") && !href.includes("start_at="));

    const backdated = { id: 77, watched_at: "2025-06-01T20:00:00.000Z", movie: { ids: { imdb: "tt77" } } };

    beforeEach(() => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      prismaMock.watchEvent.findUnique.mockResolvedValue(null);
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);
    });

    it("walks the movie history when its activity moved but the window shows nothing new, and imports the backdated play", async () => {
      stubKv({ movies: "2026-03-01T00:00:00.000Z", episodes: "2026-03-01T00:00:00.000Z" });
      const fetchMock = stubTrakt({
        activities: { movies: "2026-03-02T00:00:00.000Z", episodes: "2026-03-01T00:00:00.000Z" },
        allMovies: [backdated],
      });

      const { pollTraktHistory } = await import("./trakt-client.js");
      const result = await pollTraktHistory(makeLogger(), "profile-1");

      // Only the kind whose activity moved.
      expect(wideHistoryCalls(fetchMock)).toEqual([expect.stringContaining("/sync/history/movies")]);
      expect(result.importedWatchEvents.movies).toBe(1);
      expect(prismaMock.watchEvent.create).toHaveBeenCalledWith({
        data: expect.objectContaining({ imdbId: "tt77", traktHistoryId: 77n, watchedAt: new Date(backdated.watched_at) }),
      });
      expect(prismaMock.kV.upsert).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { key: "trakt:lastActivities:profile-1" },
          create: expect.objectContaining({
            value: JSON.stringify({
              movies: "2026-03-02T00:00:00.000Z",
              episodes: "2026-03-01T00:00:00.000Z",
              moviePlays: null,
              episodePlays: null,
            }),
          }),
        })
      );
    });

    it("stays in the window when a play watched since the last change explains the activity", async () => {
      stubKv({ movies: "2026-03-01T00:00:00.000Z", episodes: "2026-03-01T00:00:00.000Z" });
      const fetchMock = stubTrakt({
        activities: { movies: "2026-03-02T00:00:00.000Z", episodes: "2026-03-01T00:00:00.000Z" },
        windowMovies: [{ id: 80, watched_at: "2026-03-02T00:00:00.000Z", movie: { ids: { imdb: "tt80" } } }],
      });

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(wideHistoryCalls(fetchMock)).toEqual([]);
    });

    it("walks the history when a backdated play lands beside a live one (more plays than the window shows)", async () => {
      stubKv({ movies: "2026-03-01T00:00:00.000Z", episodes: "2026-03-01T00:00:00.000Z", moviePlays: 10, episodePlays: 50 });
      const live = { id: 80, watched_at: "2026-03-02T00:00:00.000Z", movie: { ids: { imdb: "tt80" } } };
      const fetchMock = stubTrakt({
        activities: { movies: "2026-03-02T00:00:00.000Z", episodes: "2026-03-01T00:00:00.000Z" },
        windowMovies: [live],
        allMovies: [live, backdated],
        // Two new plays; the window shows one.
        plays: { movies: 12, episodes: 50 },
      });

      const { pollTraktHistory } = await import("./trakt-client.js");
      const result = await pollTraktHistory(makeLogger(), "profile-1");

      expect(wideHistoryCalls(fetchMock)).toEqual([expect.stringContaining("/sync/history/movies")]);
      expect(result.importedWatchEvents.movies).toBe(2);
      expect(prismaMock.kV.upsert).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { key: "trakt:lastActivities:profile-1" },
          create: expect.objectContaining({ value: expect.stringContaining('"moviePlays":12') }),
        })
      );
    });

    it("keeps the last activity seen when stats can't be read, so the next poll judges the change again", async () => {
      stubKv({ movies: "2026-03-01T00:00:00.000Z", episodes: "2026-03-01T00:00:00.000Z", moviePlays: 10, episodePlays: 50 });
      const live = { id: 80, watched_at: "2026-03-02T00:00:00.000Z", movie: { ids: { imdb: "tt80" } } };
      const fetchMock = vi.fn().mockImplementation(async (url: URL) => {
        const href = String(url);
        if (href.includes("/users/me/stats")) return { ok: false, status: 503, headers: new Headers(), text: async () => "down" };
        const body = href.includes("/sync/last_activities")
          ? { movies: { watched_at: "2026-03-02T00:00:00.000Z" }, episodes: { watched_at: "2026-03-01T00:00:00.000Z" } }
          : href.includes("/sync/history/movies")
            ? [live]
            : [];
        return { ok: true, status: 200, headers: new Headers(), json: async () => body };
      });
      vi.stubGlobal("fetch", fetchMock);

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(wideHistoryCalls(fetchMock)).toEqual([]);
      expect(prismaMock.kV.upsert).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { key: "trakt:lastActivities:profile-1" },
          create: expect.objectContaining({
            value: JSON.stringify({
              movies: "2026-03-01T00:00:00.000Z",
              episodes: "2026-03-01T00:00:00.000Z",
              moviePlays: 10,
              episodePlays: 50,
            }),
          }),
        })
      );
    });

    it("takes off the watchlist only titles a reconcile brought a new play for", async () => {
      stubKv({ movies: "2026-03-01T00:00:00.000Z", episodes: "2026-03-01T00:00:00.000Z" });
      const old = { id: 5, watched_at: "2020-01-01T20:00:00.000Z", movie: { ids: { imdb: "tt5" } } };
      stubTrakt({
        activities: { movies: "2026-03-02T00:00:00.000Z", episodes: "2026-03-01T00:00:00.000Z" },
        allMovies: [old, backdated],
      });
      // The old play is already stored; the backdated one is new.
      prismaMock.watchEvent.findUnique.mockImplementation(async ({ where }: { where: { traktHistoryId: bigint } }) =>
        where.traktHistoryId === 5n ? { id: "w5", traktHistoryId: 5n, plays: 1 } : null
      );

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(watchlistWatchedMock.removeWatchedFromWatchlist).toHaveBeenCalledWith(
        "profile-1",
        [{ type: "movie", imdbId: "tt77" }],
        expect.anything()
      );
    });

    it("stays in the window when the play totals match the new plays it shows, or lag behind them", async () => {
      stubKv({ movies: "2026-03-01T00:00:00.000Z", episodes: "2026-03-01T00:00:00.000Z", moviePlays: 10, episodePlays: 50 });
      const fetchMock = stubTrakt({
        activities: { movies: "2026-03-02T00:00:00.000Z", episodes: "2026-03-01T00:00:00.000Z" },
        windowMovies: [{ id: 80, watched_at: "2026-03-02T00:00:00.000Z", movie: { ids: { imdb: "tt80" } } }],
        // Stats cached by Trakt: not yet counting the live play.
        plays: { movies: 10, episodes: 50 },
      });

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      expect(wideHistoryCalls(fetchMock)).toEqual([]);
    });

    it("costs one request when nothing changed, and only records the activity the first time", async () => {
      stubKv();
      const fetchMock = stubTrakt({ activities: { movies: "2026-03-02T00:00:00.000Z", episodes: "2026-03-02T00:00:00.000Z" } });

      const { pollTraktHistory } = await import("./trakt-client.js");
      await pollTraktHistory(makeLogger(), "profile-1");

      // No previous activity to compare against: nothing to widen for.
      expect(wideHistoryCalls(fetchMock)).toEqual([]);
      expect(prismaMock.kV.upsert).toHaveBeenCalledWith(
        expect.objectContaining({ where: { key: "trakt:lastActivities:profile-1" } })
      );

      vi.resetModules();
      vi.clearAllMocks();
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
      stubKv({ movies: "2026-03-02T00:00:00.000Z", episodes: "2026-03-02T00:00:00.000Z" });
      const again = stubTrakt({ activities: { movies: "2026-03-02T00:00:00.000Z", episodes: "2026-03-02T00:00:00.000Z" } });
      const { pollTraktHistory: pollAgain } = await import("./trakt-client.js");
      await pollAgain(makeLogger(), "profile-1");
      expect(wideHistoryCalls(again)).toEqual([]);
    });

    it("polls the window as before when last_activities can't be read", async () => {
      stubKv({ movies: "2026-03-01T00:00:00.000Z", episodes: "2026-03-01T00:00:00.000Z" });
      const fetchMock = vi.fn().mockImplementation(async (url: URL) =>
        String(url).includes("/sync/last_activities")
          ? { ok: false, status: 503, headers: new Headers(), text: async () => "down" }
          : { ok: true, status: 200, headers: new Headers(), json: async () => [] }
      );
      vi.stubGlobal("fetch", fetchMock);

      const { pollTraktHistory } = await import("./trakt-client.js");
      const result = await pollTraktHistory(makeLogger(), "profile-1");

      expect(result.since).toBe(WATERMARK);
      expect(wideHistoryCalls(fetchMock)).toEqual([]);
      expect(prismaMock.kV.upsert).not.toHaveBeenCalledWith(
        expect.objectContaining({ where: { key: "trakt:lastActivities:profile-1" } })
      );
    });
  });

  describe("syncWatchEventToTrakt — keeping the watch date", () => {
    const flush = () => new Promise((resolve) => setTimeout(resolve, 0));
    const okFetch = () => {
      const fetchMock = vi.fn().mockResolvedValue({ ok: true, status: 200, headers: new Headers(), json: async () => ({ id: 31 }) });
      vi.stubGlobal("fetch", fetchMock);
      return fetchMock;
    };

    beforeEach(() => {
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt" });
    });

    it("scrobbles a play that just ended and links the row to the history id", async () => {
      const fetchMock = okFetch();
      const { syncWatchEventToTrakt } = await import("./trakt-client.js");
      syncWatchEventToTrakt(
        { id: "we-1", traktHistoryId: null, watchedAt: new Date(Date.now() - 60_000) },
        { type: "movie", imdbId: "tt1", profileId: "p1" },
        makeLogger()
      );
      await vi.waitFor(() => expect(prismaMock.watchEvent.update).toHaveBeenCalled());

      expect(String(fetchMock.mock.calls[0]![0])).toContain("/scrobble/stop");
      expect(prismaMock.watchEvent.update).toHaveBeenCalledWith({ where: { id: "we-1" }, data: { traktHistoryId: 31n } });
    });

    it("queues an older play for history with its own date, leaving the row for the poll to link", async () => {
      const fetchMock = okFetch();
      const watchedAt = new Date("2025-11-20T21:30:00.000Z");
      const connectedAt = new Date("2025-01-01T00:00:00.000Z");
      prismaMock.traktToken.findUnique.mockResolvedValue({ accessToken: "at", refreshToken: "rt", connectedAt });
      const { queueBackdatedTraktAdd, syncWatchEventToTrakt } = await import("./trakt-client.js");
      // Queued in the transaction that records the watch, so an unmark right
      // after always finds it.
      const tx = prismaMock as never;
      const event = { id: "we-2", traktHistoryId: null, watchedAt };
      const params = { type: "episode" as const, imdbId: "tt5", seriesImdbId: "tt5", season: 2, episode: 3, profileId: "p1" };
      expect(await queueBackdatedTraktAdd(tx, event, params)).toBe(true);
      syncWatchEventToTrakt(event, params, makeLogger(), true);

      expect(prismaMock.traktHistoryOutbox.create).toHaveBeenCalledWith({
        data: {
          profileId: "p1",
          connectedAt,
          action: "add",
          watchEventId: "we-2",
          itemType: "episode",
          imdbId: "tt5",
          season: 2,
          episode: 3,
          watchedAt,
          historyIds: [],
        },
      });
      await flush();
      expect(fetchMock.mock.calls.some(([u]) => String(u).includes("/scrobble"))).toBe(false);
      expect(prismaMock.watchEvent.update).not.toHaveBeenCalled();
    });

    it("queues nothing without Trakt connected", async () => {
      prismaMock.traktToken.findUnique.mockResolvedValue(null);
      const { queueBackdatedTraktAdd } = await import("./trakt-client.js");
      const queued = await queueBackdatedTraktAdd(
        prismaMock as never,
        { id: "we-4", traktHistoryId: null, watchedAt: new Date("2025-01-01T00:00:00Z") },
        { type: "movie", imdbId: "tt1", profileId: "p1" }
      );
      expect(queued).toBe(false);
      expect(prismaMock.traktHistoryOutbox.create).not.toHaveBeenCalled();
    });

    it("queues nothing for a play that just ended: that one is scrobbled", async () => {
      const { queueBackdatedTraktAdd } = await import("./trakt-client.js");
      const queued = await queueBackdatedTraktAdd(
        prismaMock as never,
        { id: "we-5", traktHistoryId: null, watchedAt: new Date(Date.now() - 60_000) },
        { type: "movie", imdbId: "tt1", profileId: "p1" }
      );
      expect(queued).toBe(false);
      expect(prismaMock.traktToken.findUnique).not.toHaveBeenCalled();
    });

    it("sends nothing for a row already linked to a Trakt play", async () => {
      const fetchMock = okFetch();
      const { syncWatchEventToTrakt } = await import("./trakt-client.js");
      syncWatchEventToTrakt(
        { id: "we-3", traktHistoryId: 5n, watchedAt: new Date("2025-01-01T00:00:00Z") },
        { type: "movie", imdbId: "tt1", profileId: "p1" },
        makeLogger()
      );
      await flush();
      expect(fetchMock).not.toHaveBeenCalled();
    });
  });

});
