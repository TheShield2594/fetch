import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
// `WatchEvent.id` is a uuid column, so the id used here has to be one — a
// placeholder like "we-1" is a shape the database could never return.
const EVENT_ID = "44444444-4444-4444-8444-444444444444";

const txMock = {
  watchEvent: { findFirst: vi.fn(), delete: vi.fn(), findMany: vi.fn(), deleteMany: vi.fn(), update: vi.fn() },
  seriesProgress: { upsert: vi.fn(), deleteMany: vi.fn() },
  // The same raw query as outside a transaction, so a statement run in one
  // reads the same stubs.
  $queryRaw: (...args: unknown[]) => prismaMock.$queryRaw(...args),
};

const prismaMock = {
  watchEvent: {
    findFirst: vi.fn(),
    findMany: vi.fn(),
    update: vi.fn(),
    aggregate: vi.fn(),
    count: vi.fn(),
    groupBy: vi.fn(),
    deleteMany: vi.fn(),
  },
  seriesProgress: { findMany: vi.fn() },
  metadata: { findMany: vi.fn(), upsert: vi.fn() },
  rating: { findMany: vi.fn() },
  $transaction: vi.fn(async (callback: (tx: typeof txMock) => unknown) => callback(txMock)),
  $queryRaw: vi.fn(),
};

vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
}));

const watchEventMock = { recordWatchEvent: vi.fn() };
vi.mock("../lib/watch-event.js", () => watchEventMock);

const droppedMock = { getDroppedSeriesIds: vi.fn(async () => new Set<string>()) };
vi.mock("../lib/dropped-shows.js", () => droppedMock);

const traktClientMock = {
  queueTraktHistoryRemovals: vi.fn<(...args: unknown[]) => Promise<boolean>>(async () => true),
  sendTraktRemovals: vi.fn(),
};
vi.mock("../lib/trakt-client.js", () => traktClientMock);

const unwatched = [{ type: "movie" as const, imdbId: "tt0111161" }];
const trackerRemovalsMock = { recordHistoryRemovals: vi.fn(async () => unwatched) };
vi.mock("../lib/tracker-removals.js", () => trackerRemovalsMock);
const trackersMock = { pushHistoryRemovalsToTrackers: vi.fn(async () => undefined) };
vi.mock("../lib/trackers.js", () => trackersMock);

const buildApp = (): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./watch.js"));

// /watch/stats and /watch/stats/detailed run several raw aggregate queries
// against the same mock, so the fixtures are dispatched on the SQL text
// rather than on call order.
const rawQueryText = (query: unknown): string => {
  const strings = (query as { strings?: string[] } | undefined)?.strings;
  return Array.isArray(strings) ? strings.join(" ") : String(query);
};

type EventStatsRow = {
  longest_streak: bigint;
  current_streak: bigint;
  monthly: { month: string; movies: number; episodes: number }[];
};
type MetadataStatsRow = {
  genres: { genre: string; count: number }[];
  top_rated: { imdbId: string; name: string; type: string; rating: number | null; poster: string | null }[];
  top_networks?: { network: string; shows: number; episodes: number }[];
  network_coverage?: { known: number; total: number };
};
type RuntimeStatsRow = {
  total_runtime_minutes: bigint;
};

let eventStatsRows: EventStatsRow[] = [];
let metadataStatsRows: MetadataStatsRow[] = [];
let runtimeStatsRows: RuntimeStatsRow[] = [];

const resetMocks = () => {
  vi.clearAllMocks();
  prismaMock.$transaction.mockImplementation(async (callback: (tx: typeof txMock) => unknown) => callback(txMock));
  eventStatsRows = [{ longest_streak: 0n, current_streak: 0n, monthly: [] }];
  metadataStatsRows = [{ genres: [], top_rated: [] }];
  runtimeStatsRows = [{ total_runtime_minutes: 0n }];
  prismaMock.$queryRaw.mockImplementation(async (query: unknown) => {
    const text = rawQueryText(query);
    if (text.includes("watched_metadata")) return metadataStatsRows;
    if (text.includes("run_lengths")) return eventStatsRows;
    if (text.includes("total_runtime_minutes")) return runtimeStatsRows;
    return [];
  });
  prismaMock.metadata.findMany.mockResolvedValue([]);
  prismaMock.rating.findMany.mockResolvedValue([]);
};

describe("watch routes", () => {
  beforeEach(() => {
    resetMocks();
  });

  describe("POST /watch — validation", () => {
    it("rejects an invalid type", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/watch", payload: { type: "bogus", imdbId: "tt1" } });
      expect(response.statusCode).toBe(400);
    });

    it("rejects a missing imdbId", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/watch", payload: { type: "movie" } });
      expect(response.statusCode).toBe(400);
    });

    it("rejects a negative season", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "episode", imdbId: "tt1", season: -1 },
      });
      expect(response.statusCode).toBe(400);
    });

    it("rejects an invalid watchedAt string", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1", watchedAt: "not-a-date" },
      });
      expect(response.statusCode).toBe(400);
    });

    it("rejects a non-string note", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1", note: 42 },
      });
      expect(response.statusCode).toBe(400);
    });

    it("rejects a note longer than the column is meant to hold", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1", note: "x".repeat(2_001) },
      });
      expect(response.statusCode).toBe(400);
      expect(response.json().error).toMatch(/at most 2,000 characters/);
    });

    it.each([0, 1.5, "2", 2_147_483_648])("rejects a play count of %s", async (plays) => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1", plays },
      });
      expect(response.statusCode).toBe(400);
      expect(watchEventMock.recordWatchEvent).not.toHaveBeenCalled();
    });
  });

  describe("POST /watch — success", () => {
    it("records a movie watch event and returns 201 when newly created", async () => {
      watchEventMock.recordWatchEvent.mockResolvedValue({
        watchEvent: { id: EVENT_ID, traktHistoryId: null },
        wasCreated: true,
      });

      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1" },
      });

      expect(response.statusCode).toBe(201);
      expect(watchEventMock.recordWatchEvent).toHaveBeenCalledWith(
        expect.objectContaining({ type: "movie", imdbId: "tt1", source: "manual" })
      );
    });

    it("returns 200 (not 201) when the event already existed (a replay)", async () => {
      watchEventMock.recordWatchEvent.mockResolvedValue({
        watchEvent: { id: EVENT_ID, traktHistoryId: null },
        wasCreated: false,
      });

      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1" },
      });

      expect(response.statusCode).toBe(200);
    });

    it("answers a replayed play that was recorded after all without counting it again", async () => {
      prismaMock.watchEvent.findFirst.mockResolvedValue({ id: EVENT_ID, traktHistoryId: null });

      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: {
          type: "episode",
          imdbId: "tt0903747",
          seriesImdbId: "tt0903747",
          season: 2,
          episode: 7,
          watchedAt: "2026-10-20T20:15:00.000Z",
          replay: true,
        },
      });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.watchEvent.findFirst).toHaveBeenCalledWith(
        expect.objectContaining({
          where: expect.objectContaining({
            type: "episode",
            imdbId: "tt0903747",
            season: 2,
            episode: 7,
            watchedAt: { gte: new Date("2026-10-20T20:00:00.000Z"), lte: new Date("2026-10-20T20:30:00.000Z") },
          }),
        })
      );
      expect(watchEventMock.recordWatchEvent).not.toHaveBeenCalled();
    });

    it("records a replayed play that never arrived", async () => {
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);
      watchEventMock.recordWatchEvent.mockResolvedValue({
        watchEvent: { id: EVENT_ID, traktHistoryId: null },
        wasCreated: true,
      });

      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1", watchedAt: "2026-10-20T20:15:00.000Z", replay: true },
      });

      expect(response.statusCode).toBe(201);
      expect(watchEventMock.recordWatchEvent).toHaveBeenCalledTimes(1);
    });

    it("answers a retry of a manual write with the row it already took, without counting again", async () => {
      prismaMock.watchEvent.findFirst.mockResolvedValue({ id: EVENT_ID, traktHistoryId: null });

      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1", clientWriteId: "abcdefgh1234" },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json().watchEvent.id).toBe(EVENT_ID);
      expect(prismaMock.watchEvent.findFirst).toHaveBeenCalledWith(
        expect.objectContaining({
          where: expect.objectContaining({ profileId: PROFILE_ID, clientWriteId: "abcdefgh1234" }),
        })
      );
      expect(watchEventMock.recordWatchEvent).not.toHaveBeenCalled();
    });

    it("answers a retry the same way when the date is unknown", async () => {
      prismaMock.watchEvent.findFirst.mockResolvedValue({ id: EVENT_ID, traktHistoryId: null });

      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1", dateUnknown: true, clientWriteId: "abcdefgh1234" },
      });

      expect(response.statusCode).toBe(200);
      expect(watchEventMock.recordWatchEvent).not.toHaveBeenCalled();
    });

    it("counts a second, different write of the same title (a deliberate rewatch)", async () => {
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);
      watchEventMock.recordWatchEvent.mockResolvedValue({
        watchEvent: { id: EVENT_ID, traktHistoryId: null },
        wasCreated: true,
      });

      const app = await buildApp();
      const first = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1", clientWriteId: "abcdefgh1234" },
      });
      const second = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1", clientWriteId: "zzzzzzzz9999" },
      });

      expect(first.statusCode).toBe(201);
      expect(second.statusCode).toBe(201);
      expect(watchEventMock.recordWatchEvent).toHaveBeenCalledTimes(2);
    });

    it("records a keyed write that never arrived, keeping its key", async () => {
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);
      watchEventMock.recordWatchEvent.mockResolvedValue({
        watchEvent: { id: EVENT_ID, traktHistoryId: null },
        wasCreated: true,
      });

      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1", clientWriteId: "abcdefgh1234" },
      });

      expect(response.statusCode).toBe(201);
      expect(watchEventMock.recordWatchEvent).toHaveBeenCalledWith(
        expect.objectContaining({ clientWriteId: "abcdefgh1234" })
      );
    });

    it("leaves a request without a clientWriteId exactly as before", async () => {
      watchEventMock.recordWatchEvent.mockResolvedValue({
        watchEvent: { id: EVENT_ID, traktHistoryId: null },
        wasCreated: true,
      });

      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/watch", payload: { type: "movie", imdbId: "tt1" } });

      expect(response.statusCode).toBe(201);
      expect(prismaMock.watchEvent.findFirst).not.toHaveBeenCalled();
      expect(watchEventMock.recordWatchEvent).toHaveBeenCalledTimes(1);
    });

    it.each(["short", "x".repeat(65), "has space!", "ünïcôde1"])("rejects a clientWriteId of %s", async (clientWriteId) => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/watch", payload: { type: "movie", imdbId: "tt1", clientWriteId } });
      expect(response.statusCode).toBe(400);
      expect(watchEventMock.recordWatchEvent).not.toHaveBeenCalled();
    });

    it("counts a second play of the same day when it isn't a replay", async () => {
      watchEventMock.recordWatchEvent.mockResolvedValue({
        watchEvent: { id: EVENT_ID, traktHistoryId: null },
        wasCreated: false,
      });

      const app = await buildApp();
      await app.inject({ method: "POST", url: "/watch", payload: { type: "movie", imdbId: "tt1" } });

      expect(prismaMock.watchEvent.findFirst).not.toHaveBeenCalled();
      expect(watchEventMock.recordWatchEvent).toHaveBeenCalledTimes(1);
    });

    it("serializes a bigint traktHistoryId to a string in the response", async () => {
      watchEventMock.recordWatchEvent.mockResolvedValue({
        watchEvent: { id: EVENT_ID, traktHistoryId: 123456789012345n },
        wasCreated: true,
      });

      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/watch", payload: { type: "movie", imdbId: "tt1" } });

      expect(response.json().watchEvent.traktHistoryId).toBe("123456789012345");
    });

    it("passes a play count through, for an Undo putting back a row played more than once", async () => {
      watchEventMock.recordWatchEvent.mockResolvedValue({
        watchEvent: { id: EVENT_ID, traktHistoryId: null },
        wasCreated: true,
      });

      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "episode", imdbId: "tt1", season: 1, episode: 2, watchedAt: "2024-01-01T20:00:00.000Z", plays: 3 },
      });

      expect(response.statusCode).toBe(201);
      expect(watchEventMock.recordWatchEvent).toHaveBeenCalledWith(expect.objectContaining({ plays: 3 }));
    });

    // Same-day writes add up, so a row can hold more than any one write sends;
    // its Undo has to be able to put the whole count back.
    it("takes back a count past a thousand, as a row can reach one", async () => {
      watchEventMock.recordWatchEvent.mockResolvedValue({
        watchEvent: { id: EVENT_ID, traktHistoryId: null },
        wasCreated: true,
      });

      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: "tt1", plays: 1_001 },
      });

      expect(response.statusCode).toBe(201);
      expect(watchEventMock.recordWatchEvent).toHaveBeenCalledWith(expect.objectContaining({ plays: 1_001 }));
    });
  });

  describe("titles without an IMDb id", () => {
    it.each([["foo:1"], ["kitsu:abc"], ["kitsu:1376:5"], ["1376"]])("rejects %s as an id", async (imdbId) => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/watch", payload: { type: "movie", imdbId } });

      expect(response.statusCode).toBe(400);
      expect(response.json().error).toMatch(/prefixed id/);
      expect(watchEventMock.recordWatchEvent).not.toHaveBeenCalled();
    });

    it("records a tmdb: film under its canonical id, leaving its metadata to TMDB", async () => {
      watchEventMock.recordWatchEvent.mockResolvedValue({ watchEvent: { id: EVENT_ID, traktHistoryId: null }, wasCreated: true });
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: { type: "movie", imdbId: " TMDB:0603 ", name: "The Matrix" },
      });

      expect(response.statusCode).toBe(201);
      expect(watchEventMock.recordWatchEvent).toHaveBeenCalledWith(
        expect.objectContaining({ type: "movie", imdbId: "tmdb:603" })
      );
      expect(prismaMock.metadata.upsert).not.toHaveBeenCalled();
    });

    it("round-trips a kitsu: episode, named as the TV sent it", async () => {
      watchEventMock.recordWatchEvent.mockResolvedValue({ watchEvent: { id: EVENT_ID, traktHistoryId: null }, wasCreated: true });
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/watch",
        payload: {
          type: "episode",
          imdbId: "kitsu:1376",
          seriesImdbId: "kitsu:1376",
          season: 1,
          episode: 5,
          name: "Cowboy Bebop",
          poster: "https://media.kitsu.app/anime/1376/poster.jpg",
        },
      });

      expect(response.statusCode).toBe(201);
      expect(watchEventMock.recordWatchEvent).toHaveBeenCalledWith(
        expect.objectContaining({ type: "episode", imdbId: "kitsu:1376", seriesImdbId: "kitsu:1376", season: 1, episode: 5 })
      );
      expect(prismaMock.metadata.upsert).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { imdbId_type: { imdbId: "kitsu:1376", type: "series" } },
          create: expect.objectContaining({ name: "Cowboy Bebop" }),
        })
      );

      prismaMock.watchEvent.groupBy.mockResolvedValue([
        { type: "episode", imdbId: "kitsu:1376", seriesImdbId: "kitsu:1376", season: 1, episode: 5, _max: { watchedAt: new Date("2026-01-03T00:00:00Z") } },
        { type: "movie", imdbId: "tmdb:603", seriesImdbId: null, season: null, episode: null, _max: { watchedAt: new Date("2026-01-01T00:00:00Z") } },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([
        { imdbId: "kitsu:1376", type: "series", name: "Cowboy Bebop", poster: "https://media.kitsu.app/anime/1376/poster.jpg" },
        { imdbId: "tmdb:603", type: "movie", name: "The Matrix", poster: null },
      ]);
      const state = await app.inject({ method: "GET", url: "/watch/state" });

      expect(state.json()).toMatchObject({
        movies: [{ imdbId: "tmdb:603", name: "The Matrix" }],
        episodes: [{ imdbId: "kitsu:1376", season: 1, episode: 5, name: "Cowboy Bebop" }],
      });

      prismaMock.$queryRaw.mockResolvedValue([{ traktHistoryId: null }]);
      const removed = await app.inject({ method: "DELETE", url: `/watch/movie/${encodeURIComponent("tmdb:603")}` });
      expect(removed.statusCode).toBe(204);
      const [, ...values] = prismaMock.$queryRaw.mock.calls.at(-1)!;
      expect(values).toEqual([PROFILE_ID, "tmdb:603"]);
      await app.close();
    });
  });

  describe("GET /watch/titles", () => {
    it("lists each watched title once: films by id, episodes and progress rows by series", async () => {
      prismaMock.watchEvent.groupBy.mockResolvedValue([
        { type: "movie", imdbId: "tt-film", seriesImdbId: null },
        { type: "episode", imdbId: "tt-ep1", seriesImdbId: "tt-show" },
        { type: "episode", imdbId: "tt-ep2", seriesImdbId: "tt-show" },
        // An episode logged without its series falls back to its own id, as /watch/state does.
        { type: "episode", imdbId: "tt-orphan", seriesImdbId: null },
      ]);
      prismaMock.seriesProgress.findMany.mockResolvedValue([{ seriesImdbId: "tt-show" }, { seriesImdbId: "tt-imported" }]);
      const app = await buildApp();

      const response = await app.inject({ method: "GET", url: "/watch/titles" });

      expect(response.statusCode).toBe(200);
      expect(response.json()).toEqual({
        movies: ["tt-film"],
        series: ["tt-show", "tt-orphan", "tt-imported"],
      });
      expect(prismaMock.watchEvent.groupBy).toHaveBeenCalledWith({
        by: ["type", "imdbId", "seriesImdbId"],
        where: { profileId: PROFILE_ID },
      });
      expect(prismaMock.seriesProgress.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: { profileId: PROFILE_ID } })
      );
      await app.close();
    });
  });

  describe("PATCH /watch/:eventId", () => {
    it("keeps its sentence for a bodyless edit", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: "/watch/33333333-3333-4333-8333-333333333333" });
      expect(response.statusCode).toBe(400);
      expect(response.json()).toEqual({ error: "Send at least one of note, watchedAt or dateUnknown" });
    });

    it("404s when the event doesn't belong to this profile", async () => {
      prismaMock.watchEvent.findFirst.mockResolvedValue(null);
      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: `/watch/${EVENT_ID}`, payload: { note: "hi" } });
      expect(response.statusCode).toBe(404);
    });

    it("updates the note", async () => {
      prismaMock.watchEvent.findFirst.mockResolvedValue({ id: EVENT_ID, traktHistoryId: null });
      prismaMock.watchEvent.update.mockResolvedValue({ id: EVENT_ID, note: "great episode", traktHistoryId: null });

      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: `/watch/${EVENT_ID}`, payload: { note: "great episode" } });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.watchEvent.update).toHaveBeenCalledWith({
        where: { id: EVENT_ID },
        data: { note: "great episode" },
      });
    });

    it("rejects a non-string, non-null note", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: `/watch/${EVENT_ID}`, payload: { note: 5 } });
      expect(response.statusCode).toBe(400);
    });

    it("rejects a note longer than the column is meant to hold", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "PATCH",
        url: `/watch/${EVENT_ID}`,
        payload: { note: "x".repeat(2_001) },
      });

      expect(response.statusCode).toBe(400);
      expect(response.json().error).toMatch(/at most 2,000 characters/);
      expect(prismaMock.watchEvent.update).not.toHaveBeenCalled();
    });

    it("rejects an eventId that is not a UUID before it reaches the database", async () => {
      // Postgres errors on a malformed value for a uuid column rather than
      // matching nothing, so without the guard this would be a 500.
      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: "/watch/we-1", payload: { note: "hi" } });

      expect(response.statusCode).toBe(400);
      expect(response.json().error).toBe("eventId must be a valid UUID");
      expect(prismaMock.watchEvent.findFirst).not.toHaveBeenCalled();
    });
  });

  describe("PATCH /watch/:eventId — the date (#1303)", () => {
    const OLD_DATE = new Date("2026-01-10T20:00:00.000Z");
    const episodeEvent = {
      id: EVENT_ID,
      type: "episode",
      imdbId: "tt-ep",
      seriesImdbId: "tt-show",
      season: 1,
      episode: 3,
      watchedAt: OLD_DATE,
      dateUnknown: false,
      note: null,
      traktHistoryId: null,
    };

    it.each([
      ["an empty body", {}],
      ["a malformed date", { watchedAt: "not a date" }],
      ["a non-string date", { watchedAt: 1736539200000 }],
      ["a date in the future", { watchedAt: new Date(Date.now() + 2 * 60 * 60 * 1000).toISOString() }],
      ["a non-boolean dateUnknown", { dateUnknown: "yes" }],
    ])("rejects %s", async (_label, payload) => {
      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: `/watch/${EVENT_ID}`, payload });
      expect(response.statusCode).toBe(400);
      expect(prismaMock.watchEvent.findFirst).not.toHaveBeenCalled();
      expect(txMock.watchEvent.update).not.toHaveBeenCalled();
    });

    it("moves an episode's watch and redoes the show's progress", async () => {
      const newDate = "2026-02-01T18:30:00.000Z";
      prismaMock.watchEvent.findFirst.mockResolvedValue(episodeEvent);
      txMock.watchEvent.update.mockResolvedValue({ ...episodeEvent, watchedAt: new Date(newDate) });
      txMock.watchEvent.findFirst.mockResolvedValue({ ...episodeEvent, watchedAt: new Date(newDate) });

      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: `/watch/${EVENT_ID}`, payload: { watchedAt: newDate, dateUnknown: false } });

      expect(response.statusCode).toBe(200);
      expect(response.json().watchEvent.watchedAt).toBe(newDate);
      expect(txMock.watchEvent.update).toHaveBeenCalledWith({
        where: { id: EVENT_ID },
        data: { watchedAt: new Date(newDate), dateUnknown: false },
      });
      expect(txMock.seriesProgress.upsert).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { profileId_seriesImdbId: { profileId: PROFILE_ID, seriesImdbId: "tt-show" } },
          update: expect.objectContaining({ lastSeason: 1, lastEpisode: 3, lastWatchedAt: new Date(newDate) }),
        })
      );
      // Local only: the play stays where Trakt has it.
      expect(traktClientMock.queueTraktHistoryRemovals).not.toHaveBeenCalled();
    });

    it("marks the date unknown without moving it", async () => {
      prismaMock.watchEvent.findFirst.mockResolvedValue({ ...episodeEvent, type: "movie", seriesImdbId: null });
      txMock.watchEvent.update.mockResolvedValue({ ...episodeEvent, type: "movie", seriesImdbId: null, dateUnknown: true });

      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: `/watch/${EVENT_ID}`, payload: { dateUnknown: true } });

      expect(response.statusCode).toBe(200);
      expect(txMock.watchEvent.update).toHaveBeenCalledWith({ where: { id: EVENT_ID }, data: { dateUnknown: true } });
      expect(txMock.seriesProgress.upsert).not.toHaveBeenCalled();
      expect(response.json().watchEvent.dateUnknown).toBe(true);
    });

    it("saves a note alongside an unchanged date without a transaction", async () => {
      prismaMock.watchEvent.findFirst.mockResolvedValue(episodeEvent);
      prismaMock.watchEvent.update.mockResolvedValue({ ...episodeEvent, note: "hi" });

      const app = await buildApp();
      const response = await app.inject({
        method: "PATCH",
        url: `/watch/${EVENT_ID}`,
        payload: { note: "hi", watchedAt: OLD_DATE.toISOString() },
      });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
      expect(prismaMock.watchEvent.update).toHaveBeenCalledWith({ where: { id: EVENT_ID }, data: { note: "hi", watchedAt: OLD_DATE } });
    });

    it("answers 409 when the title already has a watch on the new day", async () => {
      const { Prisma } = await import("@prisma/client");
      prismaMock.watchEvent.findFirst.mockResolvedValue(episodeEvent);
      txMock.watchEvent.update.mockRejectedValue(
        new Prisma.PrismaClientKnownRequestError("Unique constraint failed", { code: "P2002", clientVersion: "test" })
      );

      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: `/watch/${EVENT_ID}`, payload: { watchedAt: "2026-02-01T18:30:00.000Z" } });

      expect(response.statusCode).toBe(409);
    });
  });

  describe("DELETE /watch/:eventId", () => {
    it("404s when the event doesn't belong to this profile", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue(null);
      const app = await buildApp();
      const response = await app.inject({ method: "DELETE", url: `/watch/${EVENT_ID}` });
      expect(response.statusCode).toBe(404);
    });

    it("deletes a movie watch event without touching series progress", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue({ id: EVENT_ID, type: "movie", seriesImdbId: null, traktHistoryId: null });
      const app = await buildApp();
      const response = await app.inject({ method: "DELETE", url: `/watch/${EVENT_ID}` });

      expect(response.statusCode).toBe(204);
      expect(txMock.watchEvent.delete).toHaveBeenCalledWith({ where: { id: EVENT_ID } });
      expect(txMock.seriesProgress.upsert).not.toHaveBeenCalled();
      expect(txMock.seriesProgress.deleteMany).not.toHaveBeenCalled();
    });

    it("queues the play off Trakt's history in the delete's transaction, and sends it after", async () => {
      const event = { id: EVENT_ID, type: "movie", seriesImdbId: null, traktHistoryId: 987n };
      txMock.watchEvent.findFirst.mockResolvedValue(event);
      const app = await buildApp();
      const response = await app.inject({ method: "DELETE", url: `/watch/${EVENT_ID}` });

      expect(response.statusCode).toBe(204);
      expect(traktClientMock.queueTraktHistoryRemovals).toHaveBeenCalledWith(txMock, PROFILE_ID, [event]);
      expect(traktClientMock.sendTraktRemovals).toHaveBeenCalledWith(PROFILE_ID, true, expect.anything());
    });

    it("sends nothing to Trakt when the watch event isn't there", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue(null);
      const app = await buildApp();
      const response = await app.inject({ method: "DELETE", url: `/watch/${EVENT_ID}` });

      expect(response.statusCode).toBe(404);
      expect(traktClientMock.queueTraktHistoryRemovals).not.toHaveBeenCalled();
      expect(traktClientMock.sendTraktRemovals).not.toHaveBeenCalled();
    });

    it("rewinds series progress to the next-latest episode after deleting an episode event", async () => {
      txMock.watchEvent.findFirst
        .mockResolvedValueOnce({ id: EVENT_ID, type: "episode", seriesImdbId: "tt-series" })
        .mockResolvedValueOnce({ season: 1, episode: 4, watchedAt: new Date("2026-01-01T00:00:00Z") });

      const app = await buildApp();
      const response = await app.inject({ method: "DELETE", url: `/watch/${EVENT_ID}` });

      expect(response.statusCode).toBe(204);
      expect(txMock.seriesProgress.upsert).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { profileId_seriesImdbId: { profileId: PROFILE_ID, seriesImdbId: "tt-series" } },
          update: expect.objectContaining({ lastSeason: 1, lastEpisode: 4 }),
        })
      );
      expect(txMock.seriesProgress.deleteMany).not.toHaveBeenCalled();
    });

    it("clears series progress entirely when no earlier episode is left", async () => {
      txMock.watchEvent.findFirst
        .mockResolvedValueOnce({ id: EVENT_ID, type: "episode", seriesImdbId: "tt-series" })
        .mockResolvedValueOnce(null);

      const app = await buildApp();
      const response = await app.inject({ method: "DELETE", url: `/watch/${EVENT_ID}` });

      expect(response.statusCode).toBe(204);
      expect(txMock.seriesProgress.deleteMany).toHaveBeenCalledWith({
        where: { profileId: PROFILE_ID, seriesImdbId: "tt-series" },
      });
      expect(txMock.seriesProgress.upsert).not.toHaveBeenCalled();
    });

    it("rejects an eventId that is not a UUID before opening a transaction", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "DELETE", url: "/watch/we-1" });

      expect(response.statusCode).toBe(400);
      expect(response.json().error).toBe("eventId must be a valid UUID");
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });
  });

  describe("POST /watch/delete", () => {
    const OTHER_ID = "55555555-5555-4555-8555-555555555555";

    it("rejects ids that are not 1 to 200 UUIDs, before opening a transaction", async () => {
      const app = await buildApp();
      const cases: Array<[string, Record<string, unknown>]> = [
        ["missing", {}],
        ["empty", { ids: [] }],
        ["not an array", { ids: EVENT_ID }],
        ["one bad id", { ids: [EVENT_ID, "we-1"] }],
        ["too many", { ids: Array.from({ length: 201 }, () => EVENT_ID) }],
      ];
      for (const [label, payload] of cases) {
        const response = await app.inject({ method: "POST", url: "/watch/delete", payload });
        expect(response.statusCode, label).toBe(400);
        expect(response.json().error).toBe("ids must be 1 to 200 watch event ids");
      }
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });

    it("deletes this profile's rows in one transaction and says how many went", async () => {
      txMock.watchEvent.findMany.mockResolvedValue([{ type: "movie", seriesImdbId: null }]);
      txMock.watchEvent.deleteMany.mockResolvedValue({ count: 1 });
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/watch/delete",
        payload: { ids: [EVENT_ID, OTHER_ID] },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json()).toEqual({ deleted: 1 });
      expect(txMock.watchEvent.findMany).toHaveBeenCalledWith({
        where: { id: { in: [EVENT_ID, OTHER_ID] }, profileId: PROFILE_ID },
        select: { id: true, type: true, imdbId: true, seriesImdbId: true, season: true, episode: true, traktHistoryId: true },
      });
      expect(txMock.watchEvent.deleteMany).toHaveBeenCalledWith({
        where: { id: { in: [EVENT_ID, OTHER_ID] }, profileId: PROFILE_ID },
      });
      // Only a film among the rows: no series progress to recompute.
      expect(txMock.seriesProgress.upsert).not.toHaveBeenCalled();
      expect(txMock.seriesProgress.deleteMany).not.toHaveBeenCalled();
    });

    it("removes the picked plays that came from Trakt from Trakt's history", async () => {
      const rows = [
        { id: EVENT_ID, type: "movie", seriesImdbId: null, traktHistoryId: 11n },
        { id: OTHER_ID, type: "movie", seriesImdbId: null, traktHistoryId: null },
      ];
      txMock.watchEvent.findMany.mockResolvedValue(rows);
      txMock.watchEvent.deleteMany.mockResolvedValue({ count: 2 });
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/watch/delete", payload: { ids: [EVENT_ID, OTHER_ID] } });

      expect(response.json()).toEqual({ deleted: 2 });
      // Every deleted row: an unlinked one may have an add of it queued to cancel.
      expect(traktClientMock.queueTraktHistoryRemovals).toHaveBeenCalledWith(txMock, PROFILE_ID, rows);
      expect(traktClientMock.sendTraktRemovals).toHaveBeenCalledWith(PROFILE_ID, true, expect.anything());
    });

    it("winds series progress back once per series, not once per row", async () => {
      txMock.watchEvent.findMany.mockResolvedValue([
        { type: "episode", seriesImdbId: "tt-series" },
        { type: "episode", seriesImdbId: "tt-series" },
        { type: "episode", seriesImdbId: "tt-other" },
        { type: "movie", seriesImdbId: null },
      ]);
      // No episode of either series is left, so both rewinds clear progress
      // entirely rather than upserting a next-latest episode.
      txMock.watchEvent.findFirst.mockResolvedValue(null);
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/watch/delete", payload: { ids: [EVENT_ID] } });

      expect(response.statusCode).toBe(200);
      // Two rows of the same series share one rewind; the other series has
      // its own.
      expect(txMock.seriesProgress.deleteMany).toHaveBeenCalledTimes(2);
      expect(txMock.seriesProgress.deleteMany).toHaveBeenNthCalledWith(1, {
        where: { profileId: PROFILE_ID, seriesImdbId: "tt-series" },
      });
      expect(txMock.seriesProgress.deleteMany).toHaveBeenNthCalledWith(2, {
        where: { profileId: PROFILE_ID, seriesImdbId: "tt-other" },
      });
    });
  });

  describe("GET /watch/state", () => {
    it("answers once per title with its latest watch, episodes under their series", async () => {
      prismaMock.watchEvent.groupBy.mockResolvedValue([
        { type: "movie", imdbId: "tt1", seriesImdbId: null, season: null, episode: null, _max: { watchedAt: new Date("2026-01-01T00:00:00Z") } },
        { type: "episode", imdbId: "tt-ep", seriesImdbId: "tt-show", season: 1, episode: 2, _max: { watchedAt: new Date("2026-01-02T00:00:00Z") } },
        { type: "episode", imdbId: "tt-show", seriesImdbId: "tt-show", season: 1, episode: 2, _max: { watchedAt: new Date("2026-01-03T00:00:00Z") } },
        { type: "episode", imdbId: "tt-show", seriesImdbId: "tt-show", season: null, episode: null, _max: { watchedAt: new Date("2026-01-03T00:00:00Z") } },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([
        { imdbId: "tt1", type: "movie", name: "A Film", poster: "https://img/1.jpg" },
        { imdbId: "tt-show", type: "series", name: "A Show", poster: null },
      ]);
      droppedMock.getDroppedSeriesIds.mockResolvedValue(new Set(["tt-show"]));
      const app = await buildApp();

      const response = await app.inject({ method: "GET", url: "/watch/state" });

      expect(response.statusCode).toBe(200);
      expect(response.json()).toEqual({
        movies: [{ imdbId: "tt1", watchedAt: "2026-01-01T00:00:00.000Z", name: "A Film", poster: "https://img/1.jpg" }],
        episodes: [
          { imdbId: "tt-show", season: 1, episode: 2, watchedAt: "2026-01-03T00:00:00.000Z", name: "A Show", poster: null },
        ],
        dropped: ["tt-show"],
      });
      expect(droppedMock.getDroppedSeriesIds).toHaveBeenCalledWith(PROFILE_ID, ["tt-show"]);
      expect(prismaMock.watchEvent.groupBy).toHaveBeenCalledWith(
        expect.objectContaining({ where: { profileId: PROFILE_ID } })
      );
      await app.close();
    });
  });

  describe("DELETE /watch/movie/:imdbId", () => {
    it("removes every play of the film in this profile, on Trakt as well", async () => {
      const deleted = [
        { id: EVENT_ID, traktHistoryId: 5n },
        { id: "55555555-5555-4555-8555-555555555556", traktHistoryId: null },
      ];
      prismaMock.$queryRaw.mockResolvedValue(deleted);
      const app = await buildApp();

      const response = await app.inject({ method: "DELETE", url: "/watch/movie/tt1" });

      expect(response.statusCode).toBe(204);
      // One DELETE … RETURNING, bound to this profile and film.
      const [sql, ...values] = prismaMock.$queryRaw.mock.calls[0]!;
      expect((sql as string[]).join("?")).toMatch(/DELETE FROM "WatchEvent"[\s\S]*RETURNING "id", "traktHistoryId"/);
      expect(values).toEqual([PROFILE_ID, "tt1"]);
      // The Trakt removals are exactly the rows removed, queued in the same transaction.
      expect(prismaMock.$transaction).toHaveBeenCalledTimes(1);
      expect(traktClientMock.queueTraktHistoryRemovals).toHaveBeenCalledWith(txMock, PROFILE_ID, deleted);
      // Noted in the same transaction for Simkl's and MDBList's imports, then unmarked there (#1524).
      expect(trackerRemovalsMock.recordHistoryRemovals).toHaveBeenCalledWith(txMock, PROFILE_ID, [
        { type: "movie", imdbId: "tt1", seriesImdbId: null, season: null, episode: null },
      ]);
      expect(trackersMock.pushHistoryRemovalsToTrackers).toHaveBeenCalledWith(PROFILE_ID, unwatched, expect.anything());
      await app.close();
    });
  });

  describe("GET /watch/history", () => {
    it("returns an empty list when there is no history", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/history" });
      expect(response.json()).toEqual({ history: [] });
    });

    it("attaches metadata name/poster and serializes traktHistoryId", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([
        { id: EVENT_ID, type: "movie", imdbId: "tt1", seriesImdbId: null, traktHistoryId: 42n },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([{ imdbId: "tt1", type: "movie", name: "Movie A", poster: "p.jpg" }]);

      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/history" });

      expect(response.json().history[0]).toEqual(
        expect.objectContaining({ name: "Movie A", poster: "p.jpg", traktHistoryId: "42" })
      );
    });

    it("flags rewatches from one query for the whole page (#1306)", async () => {
      const ids = ["a", "b", "c", "d", "e"].map((c) => `${c.repeat(8)}-0000-4000-8000-000000000000`);
      prismaMock.watchEvent.findMany.mockResolvedValue([
        { id: ids[0], type: "movie", imdbId: "tt-film", seriesImdbId: null, season: null, episode: null, traktHistoryId: null },
        { id: ids[1], type: "episode", imdbId: "tt-ep", seriesImdbId: "tt-show", season: 1, episode: 2, traktHistoryId: null },
        { id: ids[2], type: "movie", imdbId: "tt-film", seriesImdbId: null, season: null, episode: null, traktHistoryId: null },
        { id: ids[3], type: "episode", imdbId: "tt-ep3", seriesImdbId: "tt-show", season: 1, episode: 3, traktHistoryId: null },
        { id: ids[4], type: "movie", imdbId: "tt-new", seriesImdbId: null, season: null, episode: null, traktHistoryId: null },
      ]);
      const firstPlays = vi.fn(async () => [
        // The film's first play is on this page; the episode's is further back.
        { id: ids[2], type: "movie", title: "tt-film", season: -1, episode: -1 },
        { id: "ffffffff-0000-4000-8000-000000000000", type: "episode", title: "tt-show", season: 1, episode: 2 },
        { id: ids[3], type: "episode", title: "tt-show", season: 1, episode: 3 },
        { id: ids[4], type: "movie", title: "tt-new", season: -1, episode: -1 },
      ]);
      prismaMock.$queryRaw.mockImplementation(async (query: unknown) =>
        rawQueryText(query).includes("DISTINCT ON") ? firstPlays() : []
      );

      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/history" });

      expect(response.json().history.map((e: { id: string; rewatch: boolean }) => [e.id, e.rewatch])).toEqual([
        [ids[0], true],
        [ids[1], true],
        [ids[2], false],
        [ids[3], false],
        [ids[4], false],
      ]);
      // One query for the page, asked about its four distinct titles.
      expect(firstPlays).toHaveBeenCalledTimes(1);
      const call = prismaMock.$queryRaw.mock.calls.find(([q]) => rawQueryText(q).includes("DISTINCT ON"));
      expect((call?.[0] as { values: unknown[] }).values).toEqual(
        expect.arrayContaining([
          ["movie", "episode", "episode", "movie"],
          ["tt-film", "tt-show", "tt-show", "tt-new"],
          [-1, 1, 1, -1],
          [-1, 2, 3, -1],
        ])
      );
    });

    it("clamps an out-of-range limit query param to the 1-200 window", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();
      await app.inject({ method: "GET", url: "/watch/history?limit=9999" });

      expect(prismaMock.watchEvent.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ take: 200 })
      );
    });

    it("filters by type in the query, so paging doesn't hide older matches", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();
      await app.inject({ method: "GET", url: "/watch/history?type=movie" });

      expect(prismaMock.watchEvent.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: expect.objectContaining({ type: "movie" }) })
      );
    });

    it("rejects an unrecognised type rather than answering an unfiltered page", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/history?type=banana" });

      expect(response.statusCode).toBe(400);
      expect(response.json().error).toMatch(/movie, episode/);
      expect(prismaMock.watchEvent.findMany).not.toHaveBeenCalled();
    });

    it.each(["type", "imdbId", "q", "before", "genre", "limit", "offset"])("rejects a repeated %s rather than 500ing on the array", async (field) => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();
      const response = await app.inject({
        method: "GET",
        url: `/watch/history?${field}=movie&${field}=episode`,
      });

      expect(response.statusCode).toBe(400);
      expect(response.json().error).toBe(`${field} must be given at most once`);
      expect(prismaMock.watchEvent.findMany).not.toHaveBeenCalled();
    });

    it("treats an empty type as no filter, which is what a cleared UI filter sends", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/history?type=" });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.watchEvent.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: expect.not.objectContaining({ type: expect.anything() }) })
      );
    });

    it("starts the page before a given instant, so a month can be reached without paging to it", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();
      await app.inject({ method: "GET", url: "/watch/history?before=2026-04-01T00:00:00.000Z" });

      expect(prismaMock.watchEvent.findMany).toHaveBeenCalledWith(
        expect.objectContaining({
          where: expect.objectContaining({ watchedAt: { lt: new Date("2026-04-01T00:00:00.000Z") } }),
        })
      );
    });

    it("rejects a before that is not a date", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/history?before=last-tuesday" });

      expect(response.statusCode).toBe(400);
      expect(prismaMock.watchEvent.findMany).not.toHaveBeenCalled();
    });

    it("searches by title among the titles the profile has watched", async () => {
      prismaMock.$queryRaw.mockResolvedValueOnce([{ imdbId: "tt-svu" }]);
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();
      await app.inject({ method: "GET", url: "/watch/history?q=law%20%26%20order" });

      const query = prismaMock.$queryRaw.mock.calls[0]![0] as { values: unknown[] };
      expect(query.values).toContain("%law & order%");
      // Scoped to this profile's watches before the cap is applied, so a
      // watched title can't be crowded out by unwatched ones sharing the word.
      expect(query.values).toContain(PROFILE_ID);
      expect(rawQueryText(query)).toContain('FROM "WatchEvent"');
      expect(prismaMock.watchEvent.findMany).toHaveBeenCalledWith(
        expect.objectContaining({
          where: expect.objectContaining({
            AND: [{ OR: [{ imdbId: { in: ["tt-svu"] } }, { seriesImdbId: { in: ["tt-svu"] } }] }],
          }),
        })
      );
    });

    it("searches for a percent sign or an underscore as typed, not as a wildcard", async () => {
      prismaMock.$queryRaw.mockResolvedValueOnce([]);
      const app = await buildApp();
      await app.inject({ method: "GET", url: `/watch/history?q=${encodeURIComponent("100%_a\\b")}` });

      const query = prismaMock.$queryRaw.mock.calls[0]![0] as { values: unknown[] };
      expect(query.values).toContain("%100\\%\\_a\\\\b%");
    });

    it("answers a search that matches no title without reading any events", async () => {
      prismaMock.$queryRaw.mockResolvedValueOnce([]);
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/history?q=zzzz" });

      expect(response.json()).toEqual({ history: [] });
      expect(prismaMock.watchEvent.findMany).not.toHaveBeenCalled();
    });

    it("filters by a genre, in every spelling Stats counted under it (#1102)", async () => {
      prismaMock.$queryRaw.mockResolvedValueOnce([{ imdbId: "tt-film" }, { imdbId: "tt-show" }]);
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();
      await app.inject({ method: "GET", url: "/watch/history?genre=Science%20Fiction" });

      const query = prismaMock.$queryRaw.mock.calls[0]![0] as { values: unknown[] };
      // A show's "Sci-Fi & Fantasy" counts as Science Fiction in Stats, so the
      // link from that count has to find it.
      const spellings = query.values.find(Array.isArray) as string[];
      expect(spellings).toEqual(expect.arrayContaining(["science fiction", "sci-fi", "sci-fi & fantasy"]));
      expect(query.values).toContain(PROFILE_ID);
      expect(prismaMock.watchEvent.findMany).toHaveBeenCalledWith(
        expect.objectContaining({
          where: expect.objectContaining({
            AND: [{ OR: [{ imdbId: { in: ["tt-film", "tt-show"] } }, { seriesImdbId: { in: ["tt-film", "tt-show"] } }] }],
          }),
        })
      );
    });

    it("answers a genre with no watched titles without reading any events", async () => {
      prismaMock.$queryRaw.mockResolvedValueOnce([]);
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/history?genre=Western" });

      expect(response.json()).toEqual({ history: [] });
      expect(prismaMock.watchEvent.findMany).not.toHaveBeenCalled();
    });

    it("rejects a genre given twice", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/history?genre=Drama&genre=War" });
      expect(response.statusCode).toBe(400);
    });

    it("rejects a search longer than a title could be", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: `/watch/history?q=${"a".repeat(101)}` });
      expect(response.statusCode).toBe(400);
    });

    it("carries the runtime and the profile's own ratings on each row", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([
        { id: EVENT_ID, type: "movie", imdbId: "tt1", seriesImdbId: null, season: null, episode: null, traktHistoryId: null },
        { id: EVENT_ID, type: "episode", imdbId: "tt-ep", seriesImdbId: "tt2", season: 2, episode: 13, traktHistoryId: null },
        { id: EVENT_ID, type: "episode", imdbId: "tt-ep2", seriesImdbId: "tt2", season: 2, episode: 14, traktHistoryId: null },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([
        { imdbId: "tt1", type: "movie", name: "Movie A", poster: null, runtime: 117 },
        { imdbId: "tt2", type: "series", name: "Show B", poster: null, runtime: 42 },
      ]);
      prismaMock.rating.findMany.mockResolvedValue([
        { imdbId: "tt1", type: "movie", season: 0, episode: 0, rating: 9 },
        { imdbId: "tt2", type: "series", season: 0, episode: 0, rating: 8 },
        { imdbId: "tt2", type: "episode", season: 2, episode: 13, rating: 10 },
      ]);

      const app = await buildApp();
      const { history } = (await app.inject({ method: "GET", url: "/watch/history" })).json();

      expect(history[0]).toEqual(expect.objectContaining({ runtime: 117, rating: 9, seriesRating: null }));
      // An episode's own rating, and the show's beside it.
      expect(history[1]).toEqual(expect.objectContaining({ runtime: 42, rating: 10, seriesRating: 8 }));
      // An unrated episode of a rated show is unrated, not the show's score.
      expect(history[2]).toEqual(expect.objectContaining({ rating: null, seriesRating: 8 }));
      expect(prismaMock.rating.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: expect.objectContaining({ profileId: PROFILE_ID }) })
      );
    });
  });

  describe("GET /watch/history/months", () => {
    it.each(["tz", "type"])("rejects a repeated %s", async (field) => {
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: `/watch/history/months?${field}=a&${field}=b` });

      expect(response.statusCode).toBe(400);
      expect(response.json()).toEqual({ error: `${field} must be given at most once` });
    });

    it("lists the months that have history, newest first, cut in the caller's time zone", async () => {
      prismaMock.$queryRaw.mockResolvedValueOnce([
        { month: "2026-11", events: 12 },
        { month: "2026-03", events: 142 },
      ]);
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/history/months?tz=America/Chicago" });

      expect(response.json()).toEqual({
        months: [
          { month: "2026-11", events: 12 },
          { month: "2026-03", events: 142 },
        ],
      });
      const query = prismaMock.$queryRaw.mock.calls[0]![0] as { values: unknown[] };
      expect(query.values).toContain("America/Chicago");
      expect(query.values).toContain(PROFILE_ID);
    });

    it("rejects a time zone it cannot hand to the database", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/history/months?tz=Mars/Olympus" });

      expect(response.statusCode).toBe(400);
      expect(prismaMock.$queryRaw).not.toHaveBeenCalled();
    });

    it("rejects an unknown type the way the history route does", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/history/months?type=banana" });
      expect(response.statusCode).toBe(400);
    });
  });

  describe("GET /watch/stats", () => {
    it("aggregates movie/episode counts and plays-this-week", async () => {
      prismaMock.watchEvent.aggregate
        .mockResolvedValueOnce({ _count: 10, _sum: { plays: 15 } })
        .mockResolvedValueOnce({ _count: 20, _sum: { plays: 30 } });
      prismaMock.watchEvent.count.mockResolvedValue(3);

      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats" });

      expect(response.json()).toEqual({
        totalMovies: 10,
        totalEpisodes: 20,
        totalPlays: 45,
        playsThisWeek: 3,
        totalRuntimeMinutes: 0,
      });
    });

    // #1308
    it("leaves specials (season 0) out of the episode count, the week and the runtime", async () => {
      prismaMock.watchEvent.aggregate
        .mockResolvedValueOnce({ _count: 0, _sum: { plays: 0 } })
        .mockResolvedValueOnce({ _count: 0, _sum: { plays: 0 } });
      prismaMock.watchEvent.count.mockResolvedValue(0);

      const app = await buildApp();
      await app.inject({ method: "GET", url: "/watch/stats" });

      const notSpecial = { OR: [{ season: null }, { season: { not: 0 } }] };
      expect(prismaMock.watchEvent.aggregate).toHaveBeenCalledWith(
        expect.objectContaining({ where: expect.objectContaining({ type: "episode", ...notSpecial }) })
      );
      expect(prismaMock.watchEvent.count).toHaveBeenCalledWith({ where: expect.objectContaining(notSpecial) });
      const runtimeQuery = prismaMock.$queryRaw.mock.calls
        .map((call) => rawQueryText(call[0]))
        .find((text) => text.includes("total_runtime_minutes"));
      expect(runtimeQuery).toContain('"season" IS DISTINCT FROM 0');
    });

    it("totals runtime × plays for all history in Postgres (#1316)", async () => {
      // What the database would total for a movie watched twice (120 minutes
      // each) and two single-play episodes of a 30-minute show: 240 + 30 + 30.
      runtimeStatsRows = [{ total_runtime_minutes: 300n }];
      prismaMock.watchEvent.aggregate
        .mockResolvedValueOnce({ _count: 1, _sum: { plays: 2 } })
        .mockResolvedValueOnce({ _count: 2, _sum: { plays: 2 } });
      prismaMock.watchEvent.count.mockResolvedValue(0);

      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats" });

      expect(response.json()).toEqual({
        totalMovies: 1,
        totalEpisodes: 2,
        totalPlays: 4,
        playsThisWeek: 0,
        totalRuntimeMinutes: 300,
      });

      // The route asks the database for the sum rather than loading every
      // event, and each event joins the one metadata row for the thing
      // watched — a movie to its movie row, an episode to its series row —
      // so a title with both rows is not counted twice and an event whose
      // row has no runtime adds nothing.
      const runtimeQuery = prismaMock.$queryRaw.mock.calls
        .map((call) => rawQueryText(call[0]))
        .find((text) => text.includes("total_runtime_minutes"));
      expect(runtimeQuery).toContain("SUM(m.runtime * e.plays)");
      expect(runtimeQuery).toContain('m."imdbId" = CASE WHEN e.type = \'episode\' THEN e."seriesImdbId" ELSE e."imdbId" END');
      expect(runtimeQuery).toContain(
        'm.type = CASE WHEN e.type = \'episode\' THEN \'series\'::"MetadataType" ELSE \'movie\'::"MetadataType" END',
      );
      expect(runtimeQuery).toContain('WHERE e."profileId" = ');
    });
  });

  describe("GET /watch/stats/year/:year", () => {
    it("rejects a malformed year", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats/year/abcd" });
      expect(response.statusCode).toBe(400);
    });

    it("rejects a year before 1900", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats/year/1899" });
      expect(response.statusCode).toBe(400);
    });

    it("returns zeroed totals for a year with no events", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats/year/2026" });

      expect(response.statusCode).toBe(200);
      expect(response.json()).toEqual(
        expect.objectContaining({ year: 2026, totalMovies: 0, totalEpisodes: 0, totalRuntimeMinutes: 0 })
      );
    });

    it("lists what the year was spent on, episodes counted under their show", async () => {
      const watchedAt = new Date("2026-03-10T20:00:00Z");
      prismaMock.watchEvent.findMany.mockResolvedValue([
        { type: "episode", imdbId: "tt-e1", seriesImdbId: "tt-show", watchedAt, plays: 1 },
        { type: "episode", imdbId: "tt-e2", seriesImdbId: "tt-show", watchedAt, plays: 2 },
        { type: "movie", imdbId: "tt-film", seriesImdbId: null, watchedAt, plays: 1 },
        // Watched, but nothing is known about it yet: no name or poster to show.
        { type: "movie", imdbId: "tt-unknown", seriesImdbId: null, watchedAt, plays: 5 },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([
        { imdbId: "tt-show", name: "A Show", type: "series", poster: "show.jpg", genres: [], runtime: 40 },
        { imdbId: "tt-film", name: "A Film", type: "movie", poster: null, genres: [], runtime: 100 },
      ]);

      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats/year/2026" });

      expect(response.json().mostWatched).toEqual([
        { imdbId: "tt-show", type: "series", name: "A Show", poster: "show.jpg", plays: 3 },
        { imdbId: "tt-film", type: "movie", name: "A Film", poster: null, plays: 1 },
      ]);
    });
  });

  describe("GET /watch/stats/pattern (#1318)", () => {
    const patternQuery = () => prismaMock.$queryRaw.mock.calls[0]![0] as { values: unknown[] };

    it("folds the (weekday, hour) cells into Monday-first weekdays and 24 hours, zero-filled", async () => {
      prismaMock.$queryRaw.mockResolvedValueOnce([
        // Tuesday 00h, Tuesday 21h, Sunday 21h — SUM(plays) arrives as a bigint.
        { weekday: 2, hour: 0, plays: 1n },
        { weekday: 2, hour: 21, plays: 3n },
        { weekday: 7, hour: 21, plays: 2n },
      ]);
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats/pattern?tz=Europe/Berlin" });

      expect(response.statusCode).toBe(200);
      const expectedHours = Array.from({ length: 24 }, () => 0);
      expectedHours[0] = 1;
      expectedHours[21] = 5;
      expect(response.json()).toEqual({
        weekdays: [0, 4, 0, 0, 0, 0, 2],
        hours: expectedHours,
        timeZone: "Europe/Berlin",
      });
      // The zone and the profile are bound values, never part of the SQL text.
      expect(patternQuery().values).toEqual(expect.arrayContaining(["Europe/Berlin", PROFILE_ID]));
      expect(rawQueryText(patternQuery())).toContain('NOT "dateUnknown"');
      expect(rawQueryText(patternQuery())).not.toContain("Europe/Berlin");
    });

    it.each([
      ["missing", ""],
      ["unknown", "?tz=Mars/Olympus"],
      ["an offset Postgres would read backwards", "?tz=%2B01:00"],
      ["given twice", "?tz=Europe/Berlin&tz=Asia/Tokyo"],
    ])("falls back to UTC when the zone is %s, and says so", async (_case, search) => {
      prismaMock.$queryRaw.mockResolvedValueOnce([]);
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: `/watch/stats/pattern${search}` });

      expect(response.statusCode).toBe(200);
      expect(response.json()).toEqual({
        weekdays: Array.from({ length: 7 }, () => 0),
        hours: Array.from({ length: 24 }, () => 0),
        timeZone: "UTC",
      });
      expect(patternQuery().values).toContain("UTC");
    });

    it("names a zone by its canonical spelling", async () => {
      prismaMock.$queryRaw.mockResolvedValueOnce([]);
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats/pattern?tz=europe/berlin" });

      expect(response.json().timeZone).toBe("Europe/Berlin");
    });
  });

  describe("GET /watch/stats/detailed", () => {
    it("returns the top networks and how many watched shows they are based on (#1317)", async () => {
      metadataStatsRows = [
        {
          genres: [],
          top_rated: [],
          top_networks: [
            { network: "HBO", shows: 2, episodes: 30 },
            { network: "BBC One", shows: 1, episodes: 6 },
          ],
          network_coverage: { known: 3, total: 4 },
        },
      ];

      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats/detailed" });
      const body = response.json();

      expect(body.topNetworks).toEqual([
        { network: "HBO", shows: 2, episodes: 30 },
        { network: "BBC One", shows: 1, episodes: 6 },
      ]);
      expect(body.networkCoverage).toEqual({ known: 3, total: 4 });

      // Still in Postgres, in the metadata round trip: a network is the
      // series row's, and the list is capped there.
      const metadataQuery = prismaMock.$queryRaw.mock.calls
        .map((call) => rawQueryText(call[0]))
        .find((text) => text.includes("watched_metadata"));
      expect(metadataQuery).toContain(`m.type = 'series'`);
      expect(metadataQuery).toContain("ORDER BY episodes DESC, network ASC");
      expect(metadataQuery).toContain("LIMIT 10");
    });

    // #1308: a show seen only through its specials isn't one of the shows watched.
    it("leaves specials out of the watched shows behind genres and top rated", async () => {
      const app = await buildApp();
      await app.inject({ method: "GET", url: "/watch/stats/detailed" });

      const metadataQuery = prismaMock.$queryRaw.mock.calls
        .map((call) => rawQueryText(call[0]))
        .find((text) => text.includes("watched_metadata"))!;
      const watched = metadataQuery.slice(0, metadataQuery.indexOf("watched_metadata AS"));
      expect(watched).toContain(`"seriesImdbId" IS NOT NULL AND "season" IS DISTINCT FROM 0`);
    });

    it("answers no networks, and no coverage, for a profile with nothing known", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats/detailed" });

      expect(response.json()).toEqual(
        expect.objectContaining({ topNetworks: [], networkCoverage: { known: 0, total: 0 } })
      );
    });

    it("surfaces the current/longest streak from the raw SQL query", async () => {
      eventStatsRows = [{ longest_streak: 12n, current_streak: 3n, monthly: [] }];

      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats/detailed" });

      expect(response.statusCode).toBe(200);
      expect(response.json()).toEqual(
        expect.objectContaining({ longestStreak: 12, currentStreak: 3 })
      );
    });

    it("aggregates in SQL — no per-event or per-metadata rows are pulled into Node", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats/detailed" });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.$queryRaw).toHaveBeenCalledTimes(2);
      expect(prismaMock.watchEvent.findMany).not.toHaveBeenCalled();
      expect(prismaMock.metadata.findMany).not.toHaveBeenCalled();
    });

    it("pads the monthly series to 12 buckets and passes SQL rollups through", async () => {
      const now = new Date();
      const thisMonth = `${now.getUTCFullYear()}-${String(now.getUTCMonth() + 1).padStart(2, "0")}`;
      eventStatsRows = [
        {
          longest_streak: 1n,
          current_streak: 1n,
          monthly: [{ month: thisMonth, movies: 4, episodes: 9 }],
        },
      ];

      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats/detailed" });
      const body = response.json();

      expect(body.monthly).toHaveLength(12);
      expect(body.monthly.at(-1)).toEqual({ month: thisMonth, movies: 4, episodes: 9 });
      expect(body.monthly[0]).toEqual(expect.objectContaining({ movies: 0, episodes: 0 }));
    });

    it("returns the genre histogram and top-rated list built by Postgres", async () => {
      metadataStatsRows = [
        {
          genres: [{ genre: "Drama", count: 7 }, { genre: "Comedy", count: 2 }],
          top_rated: [
            { imdbId: "tt1", name: "A Film", type: "movie", rating: 8.4, poster: null },
          ],
        },
      ];

      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/watch/stats/detailed" });
      const body = response.json();

      expect(body.genreDistribution).toEqual([
        { genre: "Drama", count: 7 },
        { genre: "Comedy", count: 2 },
      ]);
      expect(body.topRated).toEqual([
        { imdbId: "tt1", name: "A Film", type: "movie", rating: 8.4, poster: null },
      ]);
    });
  });
});
