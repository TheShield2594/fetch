import { beforeEach, describe, expect, it, vi } from "vitest";
import { Prisma } from "@prisma/client";
import type { FastifyBaseLogger } from "fastify";

const txMock = {
  watchEvent: { findFirst: vi.fn(), findUnique: vi.fn(), update: vi.fn(), updateMany: vi.fn(), create: vi.fn() },
};

const prismaMock = {
  $transaction: vi.fn(async (callback: (tx: typeof txMock) => unknown) => callback(txMock)),
};

vi.mock("./prisma.js", () => ({ prisma: prismaMock }));

const playbackMock = { clearPlaybackProgress: vi.fn() };
vi.mock("./playback.js", () => playbackMock);

const seriesProgressMock = { upsertSeriesProgressIfNewer: vi.fn() };
vi.mock("./series-progress.js", () => seriesProgressMock);

const aiMock = { shouldRefreshAiRecs: vi.fn().mockResolvedValue(false), getAiRecommendations: vi.fn() };
vi.mock("./ai.js", () => aiMock);

const cacheMock = { aiRecsCacheDeleteForProfiles: vi.fn() };
vi.mock("./cache.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("./cache.js")>()),
  ...cacheMock,
}));

const traktClientMock = { syncWatchEventToTrakt: vi.fn(), queueBackdatedTraktAdd: vi.fn(async () => true) };
vi.mock("./trakt-client.js", () => traktClientMock);

const makeLog = (): FastifyBaseLogger =>
  ({
    info: vi.fn(),
    warn: vi.fn(),
    error: vi.fn(),
    debug: vi.fn(),
    trace: vi.fn(),
    fatal: vi.fn(),
  }) as unknown as FastifyBaseLogger;

describe("recordWatchEvent", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    prismaMock.$transaction.mockImplementation(async (callback: (tx: typeof txMock) => unknown) => callback(txMock));
    aiMock.shouldRefreshAiRecs.mockResolvedValue(false);
  });

  describe("episode dedup", () => {
    it("creates a new watch event when no matching episode exists for that day", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue(null);
      txMock.watchEvent.create.mockResolvedValue({ id: "we-1", plays: 1, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      const result = await recordWatchEvent({
        type: "episode",
        imdbId: "tt-series",
        seriesImdbId: "tt-series",
        season: 1,
        episode: 2,
        watchedAt: new Date("2024-01-01T12:00:00Z"),
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(result.wasCreated).toBe(true);
      expect(txMock.watchEvent.create).toHaveBeenCalledWith(
        expect.objectContaining({
          data: expect.objectContaining({ type: "episode", season: 1, episode: 2 }),
        })
      );
      expect(txMock.watchEvent.update).not.toHaveBeenCalled();
    });

    it("answers a write the client already made instead of counting it again", async () => {
      // The race the route's own lookup missed (#1532): a concurrent attempt
      // for the same clientWriteId won between the route's check and this one.
      txMock.watchEvent.findFirst.mockResolvedValueOnce({ id: "we-existing", plays: 1, traktHistoryId: null });
      txMock.watchEvent.create.mockResolvedValue({ id: "we-new", plays: 1, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      const result = await recordWatchEvent({
        type: "episode",
        imdbId: "tt-series",
        seriesImdbId: "tt-series",
        season: 1,
        episode: 2,
        watchedAt: new Date("2024-01-01T12:00:00Z"),
        clientWriteId: "abcdefgh1234",
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(result.status).toBe("recorded");
      expect(result.watchEvent.id).toBe("we-existing");
      expect(txMock.watchEvent.update).not.toHaveBeenCalled();
      expect(txMock.watchEvent.create).not.toHaveBeenCalled();
    });

    it("adds no play to a same-day row a racing attempt of the same write already claimed", async () => {
      // Both attempts missed each other's id and reached the same-day row; the
      // first committed its increment, so the claim finds the id there (#1532).
      txMock.watchEvent.findFirst
        .mockResolvedValueOnce(null)
        .mockResolvedValueOnce({ id: "we-existing", plays: 2, clientWriteId: "abcdefgh1234" });
      txMock.watchEvent.updateMany.mockResolvedValue({ count: 0 });
      txMock.watchEvent.findUnique.mockResolvedValue({ id: "we-existing", plays: 2, clientWriteId: "abcdefgh1234" });

      const { recordWatchEvent } = await import("./watch-event.js");
      const result = await recordWatchEvent({
        type: "episode",
        imdbId: "tt-series",
        seriesImdbId: "tt-series",
        season: 1,
        episode: 2,
        watchedAt: new Date("2024-01-01T12:00:00Z"),
        clientWriteId: "abcdefgh1234",
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(result.watchEvent.id).toBe("we-existing");
      expect(txMock.watchEvent.updateMany).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { id: "we-existing", OR: [{ clientWriteId: null }, { clientWriteId: { not: "abcdefgh1234" } }] },
        })
      );
      expect(txMock.watchEvent.update).not.toHaveBeenCalled();
      expect(playbackMock.clearPlaybackProgress).not.toHaveBeenCalled();
    });

    it("claims a same-day movie row for a new keyed write and adds its play", async () => {
      txMock.watchEvent.findFirst
        .mockResolvedValueOnce(null)
        .mockResolvedValueOnce({ id: "we-movie", plays: 1, clientWriteId: null });
      txMock.watchEvent.updateMany.mockResolvedValue({ count: 1 });
      txMock.watchEvent.update.mockResolvedValue({ id: "we-movie", plays: 2, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      const result = await recordWatchEvent({
        type: "movie",
        imdbId: "tt-movie",
        watchedAt: new Date("2024-01-01T12:00:00Z"),
        clientWriteId: "abcdefgh1234",
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(result.watchEvent.plays).toBe(2);
      expect(txMock.watchEvent.update).toHaveBeenCalledWith(
        expect.objectContaining({ data: expect.objectContaining({ plays: { increment: 1 } }) })
      );
    });

    it("keeps the client's key on the row it records", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue(null);
      txMock.watchEvent.create.mockResolvedValue({ id: "we-1", plays: 1, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      await recordWatchEvent({
        type: "episode",
        imdbId: "tt-series",
        seriesImdbId: "tt-series",
        season: 1,
        episode: 2,
        watchedAt: new Date("2024-01-01T12:00:00Z"),
        clientWriteId: "abcdefgh1234",
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(txMock.watchEvent.create).toHaveBeenCalledWith(
        expect.objectContaining({ data: expect.objectContaining({ clientWriteId: "abcdefgh1234" }) })
      );
    });

    it("increments plays instead of creating a duplicate when the same episode was already watched that day", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue({ id: "we-existing", plays: 1 });
      txMock.watchEvent.update.mockResolvedValue({ id: "we-existing", plays: 2, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      const result = await recordWatchEvent({
        type: "episode",
        imdbId: "tt-series",
        seriesImdbId: "tt-series",
        season: 1,
        episode: 2,
        watchedAt: new Date("2024-01-01T18:00:00Z"),
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(result.wasCreated).toBe(false);
      expect(txMock.watchEvent.create).not.toHaveBeenCalled();
      expect(txMock.watchEvent.update).toHaveBeenCalledWith({
        where: { id: "we-existing" },
        data: { plays: { increment: 1 }, watchedAt: expect.any(Date), dateUnknown: false },
      });
    });

    it("falls back to imdbId as the series id when seriesImdbId is not provided", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue(null);
      txMock.watchEvent.create.mockResolvedValue({ id: "we-2", plays: 1, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      await recordWatchEvent({
        type: "episode",
        imdbId: "tt-series-only",
        season: 3,
        episode: 4,
        watchedAt: new Date("2024-02-01T00:00:00Z"),
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(txMock.watchEvent.findFirst).toHaveBeenCalledWith(
        expect.objectContaining({
          where: expect.objectContaining({ seriesImdbId: "tt-series-only" }),
        })
      );
    });

    it("treats different season/episode combos on the same day as distinct events", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue(null);
      txMock.watchEvent.create.mockResolvedValue({ id: "we-3", plays: 1, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      await recordWatchEvent({
        type: "episode",
        imdbId: "tt-series",
        seriesImdbId: "tt-series",
        season: 1,
        episode: 5,
        watchedAt: new Date("2024-01-01T12:00:00Z"),
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(txMock.watchEvent.findFirst).toHaveBeenCalledWith(
        expect.objectContaining({ where: expect.objectContaining({ season: 1, episode: 5 }) })
      );
    });
  });

  describe("movie dedup", () => {
    it("creates a new watch event for a movie watched for the first time that day", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue(null);
      txMock.watchEvent.create.mockResolvedValue({ id: "we-movie-1", plays: 1, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      const result = await recordWatchEvent({
        type: "movie",
        imdbId: "tt-movie",
        watchedAt: new Date("2024-03-01T08:00:00Z"),
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(result.wasCreated).toBe(true);
      expect(txMock.watchEvent.create).toHaveBeenCalledWith(
        expect.objectContaining({ data: expect.objectContaining({ type: "movie", imdbId: "tt-movie" }) })
      );
    });

    it("increments plays for a movie re-watched the same day instead of duplicating", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue({ id: "we-movie-existing", plays: 3 });
      txMock.watchEvent.update.mockResolvedValue({ id: "we-movie-existing", plays: 4, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      const result = await recordWatchEvent({
        type: "movie",
        imdbId: "tt-movie",
        watchedAt: new Date("2024-03-01T20:00:00Z"),
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(result.wasCreated).toBe(false);
      expect(txMock.watchEvent.create).not.toHaveBeenCalled();
      expect(txMock.watchEvent.update).toHaveBeenCalledWith({
        where: { id: "we-movie-existing" },
        data: { plays: { increment: 1 }, watchedAt: expect.any(Date), dateUnknown: false },
      });
    });

    it("scopes the dedup lookup to the request's profileId", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue(null);
      txMock.watchEvent.create.mockResolvedValue({ id: "we-movie-2", plays: 1, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      await recordWatchEvent({
        type: "movie",
        imdbId: "tt-movie-2",
        watchedAt: new Date("2024-03-02T00:00:00Z"),
        source: "test",
        profileId: "profile-other",
        log: makeLog(),
      });

      expect(txMock.watchEvent.findFirst).toHaveBeenCalledWith(
        expect.objectContaining({ where: expect.objectContaining({ profileId: "profile-other" }) })
      );
    });
  });

  // `watchevent_dedup_key` turns the read-then-write below into a race one writer
  // loses out loud instead of both writers winning and leaving two rows behind.
  describe("losing the create race", () => {
    const uniqueViolation = () =>
      Object.assign(new Prisma.PrismaClientKnownRequestError("Unique constraint failed", {
        code: "P2002",
        clientVersion: "test",
      }));

    it("re-runs the transaction and increments the row the winner wrote", async () => {
      txMock.watchEvent.findFirst.mockResolvedValueOnce(null).mockResolvedValueOnce({ id: "we-winner", plays: 1 });
      txMock.watchEvent.create.mockRejectedValueOnce(uniqueViolation());
      txMock.watchEvent.update.mockResolvedValue({ id: "we-winner", plays: 2, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      const result = await recordWatchEvent({
        type: "movie",
        imdbId: "tt-raced",
        watchedAt: new Date("2024-05-01T09:00:00Z"),
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(result.wasCreated).toBe(false);
      expect(result.watchEvent).toMatchObject({ id: "we-winner", plays: 2 });
      expect(txMock.watchEvent.create).toHaveBeenCalledTimes(1);
      expect(txMock.watchEvent.update).toHaveBeenCalledWith({
        where: { id: "we-winner" },
        data: { plays: { increment: 1 }, watchedAt: expect.any(Date), dateUnknown: false },
      });
    });

    it("does the same for episodes", async () => {
      txMock.watchEvent.findFirst.mockResolvedValueOnce(null).mockResolvedValueOnce({ id: "we-ep-winner", plays: 1 });
      txMock.watchEvent.create.mockRejectedValueOnce(uniqueViolation());
      txMock.watchEvent.update.mockResolvedValue({ id: "we-ep-winner", plays: 2, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      const result = await recordWatchEvent({
        type: "episode",
        imdbId: "tt-series",
        seriesImdbId: "tt-series",
        season: 2,
        episode: 3,
        watchedAt: new Date("2024-05-01T09:00:00Z"),
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(result.wasCreated).toBe(false);
      expect(result.watchEvent).toMatchObject({ id: "we-ep-winner" });
    });

    it("re-runs when a duplicate merge removed the row before the increment landed", async () => {
      txMock.watchEvent.findFirst
        .mockResolvedValueOnce({ id: "we-merged-away", plays: 1 })
        .mockResolvedValueOnce({ id: "we-kept", plays: 1 });
      txMock.watchEvent.update
        .mockRejectedValueOnce(
          new Prisma.PrismaClientKnownRequestError("No record was found for an update.", {
            code: "P2025",
            clientVersion: "test",
          })
        )
        .mockResolvedValue({ id: "we-kept", plays: 2, traktHistoryId: null });

      const { recordWatchEvent } = await import("./watch-event.js");
      const result = await recordWatchEvent({
        type: "movie",
        imdbId: "tt-merged",
        watchedAt: new Date("2024-05-01T09:00:00Z"),
        source: "test",
        profileId: "profile-1",
        log: makeLog(),
      });

      expect(result.watchEvent).toMatchObject({ id: "we-kept", plays: 2 });
      expect(txMock.watchEvent.update).toHaveBeenLastCalledWith(expect.objectContaining({ where: { id: "we-kept" } }));
    });

    // Retrying once absorbs the race. A second P2002 is a different conflict, and
    // retrying forever would hide it.
    it("gives up if the retry hits the constraint too", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue(null);
      txMock.watchEvent.create.mockRejectedValue(uniqueViolation());

      const { recordWatchEvent } = await import("./watch-event.js");
      await expect(
        recordWatchEvent({
          type: "movie",
          imdbId: "tt-stuck",
          watchedAt: new Date("2024-05-02T09:00:00Z"),
          source: "test",
          profileId: "profile-1",
          log: makeLog(),
        })
      ).rejects.toMatchObject({ code: "P2002" });

      expect(txMock.watchEvent.create).toHaveBeenCalledTimes(2);
    });

    it("does not retry an error that isn't a constraint violation", async () => {
      txMock.watchEvent.findFirst.mockResolvedValue(null);
      txMock.watchEvent.create.mockRejectedValue(new Error("connection reset"));

      const { recordWatchEvent } = await import("./watch-event.js");
      await expect(
        recordWatchEvent({
          type: "movie",
          imdbId: "tt-broken",
          watchedAt: new Date("2024-05-03T09:00:00Z"),
          source: "test",
          profileId: "profile-1",
          log: makeLog(),
        })
      ).rejects.toThrow("connection reset");

      expect(txMock.watchEvent.create).toHaveBeenCalledTimes(1);
    });
  });

  it("triggers a best-effort Trakt sync push after recording", async () => {
    txMock.watchEvent.findFirst.mockResolvedValue(null);
    txMock.watchEvent.create.mockResolvedValue({ id: "we-trakt", plays: 1, traktHistoryId: null });

    const { recordWatchEvent } = await import("./watch-event.js");
    await recordWatchEvent({
      type: "movie",
      imdbId: "tt-trakt",
      watchedAt: new Date("2024-04-01T00:00:00Z"),
      source: "test",
      profileId: "profile-1",
      log: makeLog(),
    });

    // Queued in the watch's own transaction, then sent once it committed.
    expect(traktClientMock.queueBackdatedTraktAdd).toHaveBeenCalledWith(
      txMock,
      expect.objectContaining({ id: "we-trakt" }),
      expect.objectContaining({ type: "movie", imdbId: "tt-trakt" })
    );
    expect(traktClientMock.syncWatchEventToTrakt).toHaveBeenCalledWith(
      expect.objectContaining({ id: "we-trakt" }),
      expect.objectContaining({ type: "movie", imdbId: "tt-trakt" }),
      expect.anything(),
      true
    );
  });

  it("clears the resume point for the episode it recorded, bounded by the watch date", async () => {
    txMock.watchEvent.findFirst.mockResolvedValue(null);
    txMock.watchEvent.create.mockResolvedValue({ id: "we-ep", plays: 1, traktHistoryId: null });
    const watchedAt = new Date("2024-04-01T00:00:00Z");

    const { recordWatchEvent } = await import("./watch-event.js");
    await recordWatchEvent({
      type: "episode",
      imdbId: "tt-ep",
      seriesImdbId: "tt-show",
      season: 1,
      episode: 3,
      watchedAt,
      source: "test",
      profileId: "profile-1",
      log: makeLog(),
    });

    expect(playbackMock.clearPlaybackProgress).toHaveBeenCalledWith(
      "profile-1",
      { type: "episode", imdbId: "tt-show", season: 1, episode: 3 },
      watchedAt,
      expect.anything()
    );
  });
});
