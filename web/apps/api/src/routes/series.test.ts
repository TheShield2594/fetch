import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

const prismaMock = {
  kV: { findUnique: vi.fn(), findMany: vi.fn(), upsert: vi.fn(), deleteMany: vi.fn() },
  seriesProgress: { findMany: vi.fn(), findUnique: vi.fn(), upsert: vi.fn(), deleteMany: vi.fn() },
  metadata: { findMany: vi.fn(), findUnique: vi.fn() },
  watchEvent: { groupBy: vi.fn(), findMany: vi.fn(), create: vi.fn(), deleteMany: vi.fn(), findFirst: vi.fn() },
  profileDocument: { findUnique: vi.fn() },
  $transaction: vi.fn(),
};

vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
}));

const nextEpisodeMock = { computeNextEpisode: vi.fn() };
vi.mock("../lib/next-episode.js", () => nextEpisodeMock);

const seasonsMock = { getSeasonsForImdbId: vi.fn() };
vi.mock("../lib/seasons.js", () => seasonsMock);

const tmdbClientMock = { getTmdb: vi.fn() };
vi.mock("../lib/tmdb-client.js", () => tmdbClientMock);

const metadataLibMock = {
  upsertMetadata: vi.fn(),
  backfillMissingMetadata: vi.fn(),
  hasNoMetadataMatch: vi.fn(() => false),
  rememberNoMetadataMatch: vi.fn(),
};
vi.mock("../lib/metadata.js", () => metadataLibMock);

const seriesProgressLibMock = { upsertSeriesProgressIfNewer: vi.fn() };
vi.mock("../lib/series-progress.js", () => seriesProgressLibMock);

const watchEventLibMock = { recordWatchEvent: vi.fn() };
vi.mock("../lib/watch-event.js", () => watchEventLibMock);

const traktClientMock = {
  queueTraktHistoryRemovals: vi.fn<(...args: unknown[]) => Promise<boolean>>(async () => true),
  sendTraktRemovals: vi.fn(),
};
vi.mock("../lib/trakt-client.js", () => traktClientMock);

const upcomingMock = { getCachedShowDetails: vi.fn() };
vi.mock("../lib/upcoming-episodes.js", () => upcomingMock);

const resetMocks = () => {
  vi.clearAllMocks();
  prismaMock.kV.findMany.mockResolvedValue([]);
  prismaMock.profileDocument.findUnique.mockResolvedValue(null);
  seasonsMock.getSeasonsForImdbId.mockReset().mockResolvedValue([]);
  metadataLibMock.hasNoMetadataMatch.mockImplementation(() => false);
};

const buildApp = (): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./series.js"));

describe("series routes — completion drops from Continue Watching", () => {
  beforeEach(() => {
    resetMocks();
  });

  describe("GET /series/progress", () => {
    it("drops a show once watched episodes reach the total, even if next-episode math disagrees", async () => {
      prismaMock.seriesProgress.findMany.mockResolvedValue([
        {
          seriesImdbId: "tt-office",
          lastSeason: 8,
          lastEpisode: 21,
          lastWatchedAt: new Date(),
          updatedAt: new Date(),
        },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([
        {
          imdbId: "tt-office",
          name: "The Office",
          poster: null,
          background: null,
          totalSeasons: 9,
          totalEpisodes: 186,
          tmdbId: 2316,
        },
      ]);
      // Simulate 186 distinct watched (season, episode) pairs.
      prismaMock.watchEvent.groupBy.mockResolvedValue(
        Array.from({ length: 186 }, (_, i) => ({
          seriesImdbId: "tt-office",
          season: 1,
          episode: i + 1,
          _count: { _all: 1 },
        }))
      );
      // Even though the season-based fallback thinks there's a next episode...
      nextEpisodeMock.computeNextEpisode.mockResolvedValue({ season: 8, episode: 22 });

      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/series/progress" });

      expect(response.statusCode).toBe(200);
      expect(response.json().progress).toEqual([]);
    });

    it("keeps a show with unwatched episodes remaining", async () => {
      prismaMock.seriesProgress.findMany.mockResolvedValue([
        {
          seriesImdbId: "tt-office",
          lastSeason: 8,
          lastEpisode: 10,
          lastWatchedAt: new Date(),
          updatedAt: new Date(),
        },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([
        {
          imdbId: "tt-office",
          name: "The Office",
          poster: null,
          background: null,
          totalSeasons: 9,
          totalEpisodes: 186,
          tmdbId: 2316,
        },
      ]);
      prismaMock.watchEvent.groupBy.mockResolvedValue(
        Array.from({ length: 100 }, (_, i) => ({
          seriesImdbId: "tt-office",
          season: 1,
          episode: i + 1,
          _count: { _all: 1 },
        }))
      );
      nextEpisodeMock.computeNextEpisode.mockResolvedValue({ season: 8, episode: 11 });

      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/series/progress" });

      expect(response.statusCode).toBe(200);
      const progress = response.json().progress;
      expect(progress).toHaveLength(1);
      expect(progress[0].nextSeason).toBe(8);
      expect(progress[0].nextEpisode).toBe(11);
    });

    it("asks TMDB about a large library a few shows at a time, keeping every show and its order", async () => {
      const ids = Array.from({ length: 60 }, (_, i) => `tt${i}`);
      prismaMock.seriesProgress.findMany.mockResolvedValue(
        ids.map((seriesImdbId) => ({ seriesImdbId, lastSeason: 1, lastEpisode: 1, lastWatchedAt: new Date(), updatedAt: new Date() }))
      );
      prismaMock.metadata.findMany.mockResolvedValue([]);
      prismaMock.watchEvent.groupBy.mockResolvedValue([]);
      const findByImdbId = vi.fn(async () => null);
      tmdbClientMock.getTmdb.mockResolvedValue({ findByImdbId });
      // One TMDB was asked about not long ago, and had nothing for.
      metadataLibMock.hasNoMetadataMatch.mockImplementation(((id: string) => id === "tt0") as never);
      nextEpisodeMock.computeNextEpisode.mockResolvedValue({ season: 1, episode: 2 });
      let running = 0;
      let most = 0;
      seasonsMock.getSeasonsForImdbId.mockImplementation(async () => {
        most = Math.max(most, ++running);
        await new Promise((resolve) => setImmediate(resolve));
        running -= 1;
        return [];
      });

      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/series/progress" });

      expect(response.json<{ progress: { imdbId: string }[] }>().progress.map((p) => p.imdbId)).toEqual(ids);
      expect(most).toBe(8);
      expect(findByImdbId).toHaveBeenCalledTimes(10);
      expect(findByImdbId).not.toHaveBeenCalledWith(expect.anything(), "tt0");
      expect(metadataLibMock.rememberNoMetadataMatch).toHaveBeenCalledTimes(10);
      const [rest] = metadataLibMock.backfillMissingMetadata.mock.calls[0] as unknown as [{ imdbId: string }[]];
      expect(rest).toHaveLength(49);
    });
  });

  describe("POST /series/:imdbId/watch-next", () => {
    it("returns 409 once watched episodes reach the total instead of marking a phantom episode", async () => {
      prismaMock.seriesProgress.findUnique.mockResolvedValue({
        seriesImdbId: "tt-office",
        lastSeason: 8,
        lastEpisode: 21,
      });
      prismaMock.metadata.findUnique.mockResolvedValue({ tmdbId: 2316, totalEpisodes: 186 });
      prismaMock.watchEvent.findMany.mockResolvedValue(
        Array.from({ length: 186 }, (_, i) => ({ season: 1, episode: i + 1 }))
      );

      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/series/tt-office/watch-next" });

      expect(response.statusCode).toBe(409);
      expect(prismaMock.watchEvent.create).not.toHaveBeenCalled();
    });

    it("answers with the episode it marked", async () => {
      prismaMock.seriesProgress.findUnique.mockResolvedValue({
        seriesImdbId: "tt-office",
        lastSeason: 2,
        lastEpisode: 4,
      });
      prismaMock.metadata.findUnique.mockResolvedValue({ tmdbId: 2316, totalEpisodes: null });
      nextEpisodeMock.computeNextEpisode.mockResolvedValue({ season: 2, episode: 5 });
      prismaMock.watchEvent.create.mockResolvedValue({});

      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/series/tt-office/watch-next" });

      expect(response.statusCode).toBe(200);
      expect(response.json()).toEqual({ season: 2, episode: 5 });
    });
  });
});

describe("GET /series/progress — season-level counts", () => {
  beforeEach(() => {
    resetMocks();
    prismaMock.seriesProgress.findMany.mockResolvedValue([
      {
        seriesImdbId: "tt-buffy",
        lastSeason: 2,
        lastEpisode: 3,
        lastWatchedAt: new Date(),
        updatedAt: new Date(),
      },
    ]);
    prismaMock.metadata.findMany.mockResolvedValue([
      {
        imdbId: "tt-buffy",
        name: "Buffy",
        poster: null,
        background: null,
        totalSeasons: 7,
        totalEpisodes: 144,
        tmdbId: 95,
      },
    ]);
    nextEpisodeMock.computeNextEpisode.mockResolvedValue({ season: 2, episode: 4 });
  });

  const watched = (episodes: { season: number; episode: number }[]) =>
    prismaMock.watchEvent.groupBy.mockResolvedValue(
      episodes.map((e) => ({ seriesImdbId: "tt-buffy", ...e, _count: { _all: 1 } }))
    );

  it("reports how much of the season in progress is watched, alongside the series total", async () => {
    watched([
      { season: 1, episode: 1 },
      { season: 1, episode: 2 },
      { season: 2, episode: 1 },
      { season: 2, episode: 2 },
      { season: 2, episode: 3 },
    ]);
    seasonsMock.getSeasonsForImdbId.mockResolvedValue([
      { seasonNumber: 1, name: "Season 1", episodeCount: 12, airYear: 1997, poster: null },
      { seasonNumber: 2, name: "Season 2", episodeCount: 22, airYear: 1998, poster: null },
    ]);

    const app = await buildApp();
    const response = await app.inject({ method: "GET", url: "/series/progress" });

    const [progress] = response.json().progress;
    expect(progress.seasonWatchedEpisodes).toBe(3);
    expect(progress.seasonTotalEpisodes).toBe(22);
    // Series-wide numbers are untouched — the carousel card still shows them.
    expect(progress.watchedEpisodes).toBe(5);
    expect(progress.totalEpisodes).toBe(144);
  });

  it("looks the seasons up once per series and hands them to the next-episode math", async () => {
    // A failed TMDB lookup isn't cached, so a second call would be a second
    // failing request rather than a cache hit.
    watched([{ season: 2, episode: 3 }]);
    const seasons = [{ seasonNumber: 2, name: "Season 2", episodeCount: 22, airYear: 1998, poster: null }];
    seasonsMock.getSeasonsForImdbId.mockResolvedValue(seasons);

    const app = await buildApp();
    await app.inject({ method: "GET", url: "/series/progress" });

    expect(seasonsMock.getSeasonsForImdbId).toHaveBeenCalledTimes(1);
    expect(nextEpisodeMock.computeNextEpisode).toHaveBeenCalledWith("tt-buffy", 95, 2, 3, seasons);
  });

  it("ignores a row carrying no episode number, which is not one watched episode", async () => {
    watched([
      { season: 2, episode: 1 },
      { season: 2, episode: null as unknown as number },
    ]);
    seasonsMock.getSeasonsForImdbId.mockResolvedValue([
      { seasonNumber: 2, name: "Season 2", episodeCount: 22, airYear: 1998, poster: null },
    ]);

    const app = await buildApp();
    const response = await app.inject({ method: "GET", url: "/series/progress" });

    expect(response.json().progress[0].seasonWatchedEpisodes).toBe(1);
  });

  // #1308
  it("leaves specials (season 0) out of every count", async () => {
    watched([
      { season: 0, episode: 1 },
      { season: 0, episode: 2 },
      { season: 2, episode: 1 },
    ]);
    seasonsMock.getSeasonsForImdbId.mockResolvedValue([
      { seasonNumber: 2, name: "Season 2", episodeCount: 22, airYear: 1998, poster: null },
    ]);

    const app = await buildApp();
    const response = await app.inject({ method: "GET", url: "/series/progress" });

    const [progress] = response.json().progress;
    expect(progress.watchedEpisodes).toBe(1);
    expect(progress.seasonWatchedEpisodes).toBe(1);
  });

  it("leaves the season total null when TMDB has no season data", async () => {
    watched([{ season: 2, episode: 3 }]);
    seasonsMock.getSeasonsForImdbId.mockResolvedValue([]);

    const app = await buildApp();
    const response = await app.inject({ method: "GET", url: "/series/progress" });

    const [progress] = response.json().progress;
    expect(progress.seasonTotalEpisodes).toBeNull();
  });

  it("counts an untouched season as zero rather than borrowing another season's count", async () => {
    // Every watched episode is in season 1; the viewer's marker sits in season 2.
    watched([
      { season: 1, episode: 1 },
      { season: 1, episode: 2 },
    ]);
    seasonsMock.getSeasonsForImdbId.mockResolvedValue([
      { seasonNumber: 2, name: "Season 2", episodeCount: 22, airYear: 1998, poster: null },
    ]);

    const app = await buildApp();
    const response = await app.inject({ method: "GET", url: "/series/progress" });

    const [progress] = response.json().progress;
    expect(progress.seasonWatchedEpisodes).toBe(0);
  });
});

describe("manual marks carry when the watch happened", () => {
  beforeEach(() => {
    resetMocks();
    watchEventLibMock.recordWatchEvent.mockResolvedValue({ watchEvent: {}, wasCreated: true });
  });

  it("logs an episode at the time it was given", async () => {
    const app = await buildApp();
    const response = await app.inject({
      method: "POST",
      url: "/series/tt-office/season/2/episode/5/watch",
      payload: { watchedAt: "2024-03-09T20:30:00.000Z" },
    });

    expect(response.statusCode).toBe(204);
    expect(watchEventLibMock.recordWatchEvent).toHaveBeenCalledWith(
      expect.objectContaining({ season: 2, episode: 5, watchedAt: new Date("2024-03-09T20:30:00.000Z"), dateUnknown: false })
    );
  });

  it("logs an episode with no body at now", async () => {
    const before = Date.now();
    const app = await buildApp();
    const response = await app.inject({ method: "POST", url: "/series/tt-office/season/2/episode/5/watch" });

    expect(response.statusCode).toBe(204);
    const call = watchEventLibMock.recordWatchEvent.mock.calls[0]![0] as { watchedAt: Date; dateUnknown: boolean };
    expect(call.watchedAt.getTime()).toBeGreaterThanOrEqual(before);
    expect(call.dateUnknown).toBe(false);
  });

  it("refuses a date it cannot read", async () => {
    const app = await buildApp();
    const response = await app.inject({
      method: "POST",
      url: "/series/tt-office/season/2/episode/5/watch",
      payload: { watchedAt: "last tuesday" },
    });

    expect(response.statusCode).toBe(400);
    expect(watchEventLibMock.recordWatchEvent).not.toHaveBeenCalled();
  });

  it("marks the next episode at the time it was given", async () => {
    prismaMock.seriesProgress.findUnique.mockResolvedValue({ seriesImdbId: "tt-office", lastSeason: 2, lastEpisode: 4 });
    prismaMock.metadata.findUnique.mockResolvedValue({ tmdbId: 2316, totalEpisodes: null });
    nextEpisodeMock.computeNextEpisode.mockResolvedValue({ season: 2, episode: 5 });
    prismaMock.watchEvent.create.mockResolvedValue({});

    const app = await buildApp();
    const response = await app.inject({
      method: "POST",
      url: "/series/tt-office/watch-next",
      payload: { watchedAt: "2022-08-01T19:00:00.000Z", dateUnknown: false },
    });

    expect(response.statusCode).toBe(200);
    expect(prismaMock.watchEvent.create).toHaveBeenCalledWith({
      data: expect.objectContaining({ season: 2, episode: 5, watchedAt: new Date("2022-08-01T19:00:00.000Z"), dateUnknown: false }),
    });
  });

  it("marks a season with each episode on its own day where given", async () => {
    prismaMock.watchEvent.findMany.mockResolvedValue([]);
    const app = await buildApp();
    const response = await app.inject({
      method: "POST",
      url: "/series/tt-office/season/1/watch-all",
      payload: {
        episodeNumbers: [1, 2],
        watchedAt: "2026-01-01T00:00:00.000Z",
        watchedAtByEpisode: { 1: "2005-03-24T12:00:00.000Z" },
      },
    });

    expect(response.statusCode).toBe(200);
    expect(watchEventLibMock.recordWatchEvent).toHaveBeenCalledWith(
      expect.objectContaining({ episode: 1, watchedAt: new Date("2005-03-24T12:00:00.000Z") })
    );
    expect(watchEventLibMock.recordWatchEvent).toHaveBeenCalledWith(
      expect.objectContaining({ episode: 2, watchedAt: new Date("2026-01-01T00:00:00.000Z") })
    );
  });

  it("refuses per-episode times it cannot read", async () => {
    const app = await buildApp();
    const response = await app.inject({
      method: "POST",
      url: "/series/tt-office/season/1/watch-all",
      payload: { episodeNumbers: [1], watchedAtByEpisode: { 1: "soon" } },
    });
    expect(response.statusCode).toBe(400);
  });

  it("names the episodes it marked, skipping ones already watched (#1307)", async () => {
    prismaMock.watchEvent.findMany.mockResolvedValue([{ episode: 2 }]);
    const app = await buildApp();
    const response = await app.inject({
      method: "POST",
      url: "/series/tt-office/season/1/watch-all",
      payload: { episodeNumbers: [1, 2, 3] },
    });

    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual({ marked: 2, total: 3, markedEpisodes: [1, 3] });
    expect(watchEventLibMock.recordWatchEvent).toHaveBeenCalledTimes(2);
  });

  it("writes a long season a few episodes at a time, and refuses one no season has", async () => {
    prismaMock.watchEvent.findMany.mockResolvedValue([]);
    let running = 0;
    let most = 0;
    watchEventLibMock.recordWatchEvent.mockImplementation(async () => {
      running += 1;
      most = Math.max(most, running);
      await new Promise((resolve) => setImmediate(resolve));
      running -= 1;
    });
    const app = await buildApp();
    const mark = (season: number, episodeNumbers: number[]) =>
      app.inject({ method: "POST", url: `/series/tt-office/season/${season}/watch-all`, payload: { episodeNumbers } });
    const upTo = (count: number) => Array.from({ length: count }, (_, i) => i + 1);

    const long = await mark(1, upTo(1_200));
    expect(long.json()).toMatchObject({ marked: 1_200, total: 1_200 });
    expect(watchEventLibMock.recordWatchEvent).toHaveBeenCalledTimes(1_200);
    expect(most).toBe(4);

    watchEventLibMock.recordWatchEvent.mockClear();
    expect((await mark(1, upTo(5_001))).statusCode).toBe(400);
    expect((await mark(1, [100_001])).statusCode).toBe(400);
    expect((await mark(10_001, [1])).statusCode).toBe(400);
    expect(watchEventLibMock.recordWatchEvent).not.toHaveBeenCalled();
    watchEventLibMock.recordWatchEvent.mockReset();
  });

  it("marks a season with an unknown date", async () => {
    prismaMock.watchEvent.findMany.mockResolvedValue([]);
    const app = await buildApp();
    const response = await app.inject({
      method: "POST",
      url: "/series/tt-office/season/1/watch-all",
      payload: { episodeNumbers: [1, 2], watchedAt: "2020-01-01T12:00:00.000Z", dateUnknown: true },
    });

    expect(response.statusCode).toBe(200);
    expect(watchEventLibMock.recordWatchEvent).toHaveBeenCalledTimes(2);
    expect(watchEventLibMock.recordWatchEvent).toHaveBeenCalledWith(
      expect.objectContaining({ episode: 2, watchedAt: new Date("2020-01-01T12:00:00.000Z"), dateUnknown: true })
    );
  });
});

// The transaction client: the same table mocks under another object, so the
// tests can tell what ran inside the transaction from what ran outside it.
const txClient = { ...prismaMock };
// Set once the transaction's callback has finished, for checking that nothing
// is sent to Trakt before it commits.
let committed = false;
const runInTransaction = () =>
  prismaMock.$transaction.mockImplementation(async (run: (tx: typeof prismaMock) => unknown) => {
    committed = false;
    const result = await run(txClient);
    committed = true;
    return result;
  });

describe("unticking an episode", () => {
  beforeEach(() => {
    resetMocks();
    runInTransaction();
    traktClientMock.sendTraktRemovals.mockImplementation(() => expect(committed).toBe(true));
  });

  it("says how many times each watched episode was played", async () => {
    prismaMock.watchEvent.groupBy.mockResolvedValue([
      { season: 1, episode: 1, _sum: { plays: 1 } },
      { season: 1, episode: 2, _sum: { plays: 3 } },
    ]);
    const app = await buildApp();
    const response = await app.inject({ method: "GET", url: "/series/tt-office/watched-episodes" });

    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual({
      episodes: [
        { season: 1, episode: 1, plays: 1 },
        { season: 1, episode: 2, plays: 3 },
      ],
    });
  });

  it("answers with every play it removed — date, count and note — so they can be put back", async () => {
    prismaMock.watchEvent.findMany.mockResolvedValue([
      { id: "a", watchedAt: new Date("2020-05-01T20:00:00.000Z"), dateUnknown: false, plays: 1, note: "first time", traktHistoryId: 42n },
      { id: "b", watchedAt: new Date("2024-02-10T21:00:00.000Z"), dateUnknown: true, plays: 2, note: null, traktHistoryId: null },
    ]);
    prismaMock.watchEvent.findFirst.mockResolvedValue(null);

    const app = await buildApp();
    const response = await app.inject({ method: "DELETE", url: "/series/tt-office/season/2/episode/5/watch" });

    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual({
      removed: [
        { watchedAt: "2020-05-01T20:00:00.000Z", dateUnknown: false, plays: 1, note: "first time" },
        { watchedAt: "2024-02-10T21:00:00.000Z", dateUnknown: true, plays: 2, note: null },
      ],
    });
    // Deleted by id: exactly the rows it read, and so exactly the rows it reports.
    expect(prismaMock.watchEvent.deleteMany).toHaveBeenCalledWith({ where: { id: { in: ["a", "b"] } } });
    expect(prismaMock.watchEvent.findMany).toHaveBeenCalledWith(
      expect.objectContaining({
        where: { profileId: PROFILE_ID, type: "episode", seriesImdbId: "tt-office", season: 2, episode: 5 },
      })
    );
    // Nothing of the show is left watched, so it leaves Continue Watching.
    expect(prismaMock.seriesProgress.deleteMany).toHaveBeenCalled();
    // The play that came from Trakt leaves Trakt's history too: queued with the delete, sent after.
    expect(traktClientMock.queueTraktHistoryRemovals).toHaveBeenCalledWith(txClient, PROFILE_ID, [
      expect.objectContaining({ id: "a", traktHistoryId: 42n }),
      expect.objectContaining({ id: "b", traktHistoryId: null }),
    ]);
    // The transaction's own client, not the root one it copies.
    expect(traktClientMock.queueTraktHistoryRemovals.mock.calls[0]![0]).toBe(txClient);
    expect(traktClientMock.sendTraktRemovals).toHaveBeenCalledWith(PROFILE_ID, true, expect.anything());
  });
});

describe("specials (#1308)", () => {
  beforeEach(() => {
    resetMocks();
    watchEventLibMock.recordWatchEvent.mockResolvedValue({ watchEvent: {}, wasCreated: true });
    runInTransaction();
    traktClientMock.sendTraktRemovals.mockImplementation(() => expect(committed).toBe(true));
  });

  it("marks a special watched as season 0", async () => {
    const app = await buildApp();
    const response = await app.inject({ method: "POST", url: "/series/tt-office/season/0/episode/1/watch" });

    expect(response.statusCode).toBe(204);
    expect(watchEventLibMock.recordWatchEvent).toHaveBeenCalledWith(expect.objectContaining({ season: 0, episode: 1 }));
  });

  it("unmarks a special and leaves the show's progress as it is", async () => {
    prismaMock.watchEvent.findMany.mockResolvedValue([
      { id: "a", watchedAt: new Date("2020-05-01T20:00:00.000Z"), dateUnknown: false, plays: 1, note: null, traktHistoryId: null },
    ]);
    // No regular play backs the progress marker (an import made it): it stays.
    prismaMock.watchEvent.findFirst.mockResolvedValue(null);
    const app = await buildApp();
    const response = await app.inject({ method: "DELETE", url: "/series/tt-office/season/0/episode/1/watch" });

    expect(response.statusCode).toBe(200);
    expect(prismaMock.watchEvent.deleteMany).toHaveBeenCalledWith({ where: { id: { in: ["a"] } } });
    expect(prismaMock.seriesProgress.deleteMany).not.toHaveBeenCalled();
    expect(prismaMock.seriesProgress.upsert).not.toHaveBeenCalled();
  });

  it("doesn't count specials toward a show being fully watched", async () => {
    prismaMock.seriesProgress.findUnique.mockResolvedValue({ seriesImdbId: "tt-office", lastSeason: 1, lastEpisode: 9 });
    prismaMock.metadata.findUnique.mockResolvedValue({ tmdbId: 2316, totalEpisodes: 10 });
    prismaMock.watchEvent.findMany.mockResolvedValue([]);
    const app = await buildApp();
    await app.inject({ method: "POST", url: "/series/tt-office/watch-next" });

    expect(prismaMock.watchEvent.findMany).toHaveBeenCalledWith(
      expect.objectContaining({ where: expect.objectContaining({ season: { gt: 0 } }) })
    );
  });

  it("still refuses a negative season, and season 0 for watch-all", async () => {
    const app = await buildApp();
    const negative = await app.inject({ method: "POST", url: "/series/tt-office/season/-1/episode/1/watch" });
    const all = await app.inject({ method: "POST", url: "/series/tt-office/season/0/watch-all" });

    expect(negative.statusCode).toBe(400);
    expect(all.statusCode).toBe(400);
    expect(watchEventLibMock.recordWatchEvent).not.toHaveBeenCalled();
  });
});

describe("unmarking a season (#1309)", () => {
  beforeEach(() => {
    resetMocks();
    runInTransaction();
    traktClientMock.sendTraktRemovals.mockImplementation(() => expect(committed).toBe(true));
  });

  it("deletes every play of the season for this profile and answers with each, by episode", async () => {
    prismaMock.watchEvent.findMany.mockResolvedValue([
      { id: "a", episode: 1, watchedAt: new Date("2020-05-01T20:00:00.000Z"), dateUnknown: false, plays: 1, note: "pilot", traktHistoryId: 7n },
      { id: "b", episode: 1, watchedAt: new Date("2023-01-01T20:00:00.000Z"), dateUnknown: false, plays: 1, note: null, traktHistoryId: null },
      { id: "c", episode: 2, watchedAt: new Date("2020-05-02T20:00:00.000Z"), dateUnknown: true, plays: 2, note: null, traktHistoryId: null },
    ]);
    // Season 1 is what is left watched.
    prismaMock.watchEvent.findFirst.mockResolvedValue({
      season: 1,
      episode: 9,
      watchedAt: new Date("2019-12-01T20:00:00.000Z"),
    });

    const app = await buildApp();
    const response = await app.inject({ method: "DELETE", url: "/series/tt-office/season/2/watched" });

    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual({
      removed: [
        { episode: 1, watchedAt: "2020-05-01T20:00:00.000Z", dateUnknown: false, plays: 1, note: "pilot" },
        { episode: 1, watchedAt: "2023-01-01T20:00:00.000Z", dateUnknown: false, plays: 1, note: null },
        { episode: 2, watchedAt: "2020-05-02T20:00:00.000Z", dateUnknown: true, plays: 2, note: null },
      ],
    });
    // Only this profile's plays of this show's season 2.
    expect(prismaMock.watchEvent.findMany).toHaveBeenCalledWith(
      expect.objectContaining({
        where: { profileId: PROFILE_ID, type: "episode", seriesImdbId: "tt-office", season: 2, episode: { not: null } },
      })
    );
    expect(prismaMock.watchEvent.deleteMany).toHaveBeenCalledWith({ where: { id: { in: ["a", "b", "c"] } } });
    // Progress falls back to the latest play left.
    expect(prismaMock.seriesProgress.upsert).toHaveBeenCalledWith(
      expect.objectContaining({
        where: { profileId_seriesImdbId: { profileId: PROFILE_ID, seriesImdbId: "tt-office" } },
        update: expect.objectContaining({ lastSeason: 1, lastEpisode: 9 }),
      })
    );
    expect(prismaMock.seriesProgress.deleteMany).not.toHaveBeenCalled();
    // Every row it deleted, by its local id too: an unlinked one may have an
    // add queued to cancel.
    const [tx, , queuedRows] = traktClientMock.queueTraktHistoryRemovals.mock.calls[0]!;
    expect(tx).toBe(txClient);
    expect((queuedRows as { id: string; traktHistoryId: bigint | null }[]).map((row) => [row.id, row.traktHistoryId])).toEqual([
      ["a", 7n],
      ["b", null],
      ["c", null],
    ]);
    expect(traktClientMock.sendTraktRemovals).toHaveBeenCalledWith(PROFILE_ID, true, expect.anything());
  });

  it("clears progress when nothing of the show is left watched", async () => {
    prismaMock.watchEvent.findMany.mockResolvedValue([
      { id: "a", episode: 1, watchedAt: new Date("2020-05-01T20:00:00.000Z"), dateUnknown: false, plays: 1, note: null, traktHistoryId: null },
    ]);
    prismaMock.watchEvent.findFirst.mockResolvedValue(null);

    const app = await buildApp();
    const response = await app.inject({ method: "DELETE", url: "/series/tt-office/season/1/watched" });

    expect(response.statusCode).toBe(200);
    expect(prismaMock.seriesProgress.deleteMany).toHaveBeenCalledWith({
      where: { profileId: PROFILE_ID, seriesImdbId: "tt-office" },
    });
  });

  it("answers an empty list when nothing of the season was watched", async () => {
    prismaMock.watchEvent.findMany.mockResolvedValue([]);
    prismaMock.watchEvent.findFirst.mockResolvedValue(null);

    const app = await buildApp();
    const response = await app.inject({ method: "DELETE", url: "/series/tt-office/season/3/watched" });

    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual({ removed: [] });
  });

  it.each(["0", "-1", "1.5", "x"])("refuses season %s", async (season) => {
    const app = await buildApp();
    const response = await app.inject({ method: "DELETE", url: `/series/tt-office/season/${season}/watched` });

    expect(response.statusCode).toBe(400);
    expect(prismaMock.$transaction).not.toHaveBeenCalled();
  });
});

describe("GET /series/progress — next up from the furthest episode", () => {
  beforeEach(() => {
    resetMocks();
    // The most recent watch is an early episode: a rewatch, or an import that
    // logged it after the finale.
    prismaMock.seriesProgress.findMany.mockResolvedValue([
      { seriesImdbId: "tt-buffy", lastSeason: 1, lastEpisode: 2, lastWatchedAt: new Date(), updatedAt: new Date() },
    ]);
    prismaMock.metadata.findMany.mockResolvedValue([
      { imdbId: "tt-buffy", name: "Buffy", poster: null, background: null, totalSeasons: 7, totalEpisodes: 144, tmdbId: 95 },
    ]);
    prismaMock.watchEvent.groupBy.mockResolvedValue(
      [
        { season: 1, episode: 2 },
        { season: 3, episode: 5 },
        { season: 0, episode: 9 },
      ].map((e) => ({ seriesImdbId: "tt-buffy", ...e, _count: { _all: 1 } }))
    );
    nextEpisodeMock.computeNextEpisode.mockResolvedValue({ season: 3, episode: 6 });
  });

  const tvSettings = (value: boolean) =>
    prismaMock.profileDocument.findUnique.mockResolvedValue({
      document: { features: { layout_settings: { next_up_from_furthest_episode: { type: "boolean", value } } } },
      version: 1,
      updatedAt: new Date(),
    });

  it("fails rather than guessing when the profile's settings can't be read", async () => {
    prismaMock.profileDocument.findUnique.mockRejectedValue(new Error("connection lost"));

    const app = await buildApp();
    const response = await app.inject({ method: "GET", url: "/series/progress" });

    expect(response.statusCode).toBe(500);
  });

  it("continues after the furthest regular episode by default, ignoring specials", async () => {
    const app = await buildApp();
    const response = await app.inject({ method: "GET", url: "/series/progress" });

    expect(nextEpisodeMock.computeNextEpisode).toHaveBeenCalledWith("tt-buffy", 95, 3, 5, []);
    expect(response.json().progress[0]).toMatchObject({ lastSeason: 3, lastEpisode: 5 });
  });

  it("drops a finished show whose most recent watch was an early episode", async () => {
    nextEpisodeMock.computeNextEpisode.mockResolvedValue(null);

    const app = await buildApp();
    const response = await app.inject({ method: "GET", url: "/series/progress" });

    expect(response.json().progress).toEqual([]);
  });

  it("follows the most recent episode when the profile turned the setting off", async () => {
    tvSettings(false);

    const app = await buildApp();
    await app.inject({ method: "GET", url: "/series/progress" });

    expect(nextEpisodeMock.computeNextEpisode).toHaveBeenCalledWith("tt-buffy", 95, 1, 2, []);
  });
  it("leaves out a show removed from Up Next on the TV until history moves on", async () => {
    prismaMock.profileDocument.findUnique.mockResolvedValue({
      document: {
        features: {
          trakt_settings: {
            dismissed_next_up_keys: {
              type: "string_set",
              value: [["tt-buffy", 3, 5, 3, 6, "1", 1, "Buffy"].join("\u001f")],
            },
          },
        },
      },
      version: 1,
      updatedAt: new Date(),
    });

    const app = await buildApp();
    const hidden = await app.inject({ method: "GET", url: "/series/progress" });
    expect(hidden.json().progress).toEqual([]);

    nextEpisodeMock.computeNextEpisode.mockResolvedValue({ season: 3, episode: 7 });
    prismaMock.watchEvent.groupBy.mockResolvedValue(
      [{ season: 3, episode: 6 }].map((e) => ({ seriesImdbId: "tt-buffy", ...e, _count: { _all: 1 } }))
    );
    const back = await app.inject({ method: "GET", url: "/series/progress" });
    expect(back.json().progress).toHaveLength(1);
  });

  it("brings back a dismissed unaired episode once TMDB says it has aired", async () => {
    prismaMock.profileDocument.findUnique.mockResolvedValue({
      document: {
        features: {
          trakt_settings: {
            dismissed_next_up_keys: {
              type: "string_set",
              value: [["tt-buffy", 3, 5, 3, 6, "0", 1, "Buffy"].join("\u001f")],
            },
          },
        },
      },
      version: 1,
      updatedAt: new Date(),
    });
    let lastAired = { season_number: 3, episode_number: 5 };
    tmdbClientMock.getTmdb.mockResolvedValue({});
    upcomingMock.getCachedShowDetails.mockImplementation(async () => ({
      nextEpisodeToAir: null,
      lastEpisodeToAir: { ...lastAired, name: "", air_date: "2026-01-01" },
    }));

    const app = await buildApp();
    const hidden = await app.inject({ method: "GET", url: "/series/progress" });
    expect(hidden.json().progress).toEqual([]);

    lastAired = { season_number: 3, episode_number: 6 };
    const back = await app.inject({ method: "GET", url: "/series/progress" });
    expect(back.json().progress).toHaveLength(1);
  });
});

describe("POST /series/:imdbId/watch-next — the episode the card offered", () => {
  beforeEach(() => {
    resetMocks();
    prismaMock.seriesProgress.findUnique.mockResolvedValue({ seriesImdbId: "tt-buffy", lastSeason: 1, lastEpisode: 2 });
    prismaMock.metadata.findUnique.mockResolvedValue({ tmdbId: 95, totalEpisodes: null });
    prismaMock.watchEvent.findFirst.mockResolvedValue({ season: 3, episode: 5 });
    prismaMock.watchEvent.create.mockResolvedValue({});
    nextEpisodeMock.computeNextEpisode.mockResolvedValue({ season: 3, episode: 6 });
  });

  it("marks the episode after the furthest one watched, as GET /series/progress offers", async () => {
    const app = await buildApp();
    const response = await app.inject({ method: "POST", url: "/series/tt-buffy/watch-next" });

    expect(response.statusCode).toBe(200);
    expect(nextEpisodeMock.computeNextEpisode).toHaveBeenCalledWith("tt-buffy", 95, 3, 5);
    expect(prismaMock.watchEvent.findFirst).toHaveBeenCalledWith(
      expect.objectContaining({
        where: expect.objectContaining({ seriesImdbId: "tt-buffy", season: { gt: 0 } }),
        orderBy: [{ season: "desc" }, { episode: "desc" }],
      })
    );
  });

  it("marks nothing when the profile's settings can't be read", async () => {
    prismaMock.profileDocument.findUnique.mockRejectedValue(new Error("connection lost"));

    const app = await buildApp();
    const response = await app.inject({ method: "POST", url: "/series/tt-buffy/watch-next" });

    expect(response.statusCode).toBe(500);
    expect(prismaMock.watchEvent.create).not.toHaveBeenCalled();
    expect(seriesProgressLibMock.upsertSeriesProgressIfNewer).not.toHaveBeenCalled();
  });

  it("follows the most recent episode when the profile turned the setting off", async () => {
    prismaMock.profileDocument.findUnique.mockResolvedValue({
      document: { features: { layout_settings: { next_up_from_furthest_episode: { type: "boolean", value: false } } } },
      version: 1,
      updatedAt: new Date(),
    });

    const app = await buildApp();
    await app.inject({ method: "POST", url: "/series/tt-buffy/watch-next" });

    expect(nextEpisodeMock.computeNextEpisode).toHaveBeenCalledWith("tt-buffy", 95, 1, 2);
  });
});
