import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyBaseLogger } from "fastify";

const prismaMock = {
  list: { findUnique: vi.fn(), update: vi.fn() },
  listItem: { findMany: vi.fn(), deleteMany: vi.fn(), createMany: vi.fn() },
  item: { createMany: vi.fn() },
  $transaction: vi.fn(),
  $executeRaw: vi.fn(),
  $queryRaw: vi.fn(),
};
vi.mock("./prisma.js", () => ({ prisma: prismaMock }));

const upsertMetadata = vi.fn();
vi.mock("./metadata.js", () => ({ upsertMetadata: (...args: unknown[]) => upsertMetadata(...args) }));

const tmdb = { discoverUpTo: vi.fn() };
const getTmdb = vi.fn();
vi.mock("./tmdb-client.js", () => ({ getTmdb: () => getTmdb() }));

const {
  ensureFresh,
  isSmartListStale,
  parseSmartRules,
  resetSmartListBackoff,
  SMART_LIST_FIRST_FILL_BACKOFF_MS,
  resolveSmartList,
  SMART_LIST_MAX_ITEMS,
  SMART_LIST_RETRY_BACKOFF_MS,
} = await import("./smart-lists.js");

const logger = { warn: vi.fn(), info: vi.fn(), error: vi.fn(), debug: vi.fn() } as unknown as FastifyBaseLogger;
const LIST = "22222222-2222-4222-8222-222222222222";
const RULES = { mediaType: "MOVIE", sortBy: "vote_average.desc", filters: { withGenres: "27" } };

const title = (n: number) => ({ imdbId: `tt${String(n).padStart(7, "0")}`, type: "movie", name: `Film ${n}` });

describe("parseSmartRules", () => {
  it("keeps the known filters and drops the rest", () => {
    expect(
      parseSmartRules({
        mediaType: "tv",
        sortBy: "first_air_date.desc",
        filters: { withGenres: " 18 ", year: 2020, voteAverageGte: null, withKeywords: "", nonsense: "x" },
      })
    ).toEqual({ mediaType: "TV", sortBy: "first_air_date.desc", filters: { withGenres: "18", year: 2020 } });
  });

  it("answers a message for rules it can't use", () => {
    expect(parseSmartRules(null)).toMatch(/must be an object/);
    expect(parseSmartRules({ mediaType: "MOVIE", filters: [] })).toMatch(/filters must be an object/);
    expect(parseSmartRules({ mediaType: "MOVIE", filters: { voteCountGte: Number.NaN } })).toMatch(/must be a number/);
  });
});

describe("isSmartListStale", () => {
  const now = Date.parse("2026-12-08T12:00:00Z");
  it("is stale when never resolved or a day old, fresh before that", () => {
    expect(isSmartListStale(null, now)).toBe(true);
    expect(isSmartListStale(new Date(now - 24 * 60 * 60 * 1000), now)).toBe(true);
    expect(isSmartListStale(new Date(now - 23 * 60 * 60 * 1000), now)).toBe(false);
  });
});

describe("resolveSmartList", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getTmdb.mockResolvedValue(tmdb);
    upsertMetadata.mockResolvedValue(undefined);
    prismaMock.$transaction.mockImplementation((fn: (tx: unknown) => unknown) => fn(prismaMock));
    prismaMock.list.findUnique.mockResolvedValue({ kind: "smart", rules: RULES });
    prismaMock.$queryRaw.mockResolvedValue([{ kind: "smart", rules: RULES }]);
    prismaMock.listItem.findMany.mockResolvedValue([]);
    resetSmartListBackoff();
    prismaMock.$executeRaw.mockResolvedValue(0);
  });

  it("replaces the items with TMDB's results in its order, keeping the titles that stay", async () => {
    tmdb.discoverUpTo.mockResolvedValue([title(1), title(2), title(3)]);
    prismaMock.listItem.findMany.mockResolvedValue([
      { type: "movie", imdbId: "tt0000002" },
      { type: "movie", imdbId: "tt0000009" },
    ]);

    await resolveSmartList(LIST, logger);

    expect(tmdb.discoverUpTo).toHaveBeenCalledWith(RULES, SMART_LIST_MAX_ITEMS);
    expect(prismaMock.listItem.deleteMany).toHaveBeenCalledTimes(1);
    expect(prismaMock.listItem.deleteMany).toHaveBeenCalledWith({
      where: { listId: LIST, type: "movie", imdbId: { in: ["tt0000009"] } },
    });
    expect(prismaMock.listItem.createMany).toHaveBeenCalledWith({
      data: [1, 2, 3].map((n) => ({ listId: LIST, type: "movie", imdbId: title(n).imdbId })),
      skipDuplicates: true,
    });
    // Positions 0..n-1 in TMDB's order.
    const values = prismaMock.$executeRaw.mock.calls[0]![0].values as unknown[];
    expect(values).toContainEqual(["tt0000001", "tt0000002", "tt0000003"]);
    expect(values).toContainEqual([0, 1, 2]);
    expect(prismaMock.list.update).toHaveBeenCalledWith({
      where: { id: LIST },
      data: { rulesResolvedAt: expect.any(Date) },
    });
  });

  it("asks TMDB once when two reads resolve the same list together", async () => {
    let finish: (value: unknown[]) => void = () => undefined;
    tmdb.discoverUpTo.mockReturnValue(new Promise((resolve) => (finish = resolve)));

    const a = resolveSmartList(LIST, logger);
    const b = resolveSmartList(LIST, logger);
    await vi.waitFor(() => expect(tmdb.discoverUpTo).toHaveBeenCalled());
    finish([title(1)]);
    await Promise.all([a, b]);

    expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(1);
  });

  // #1398 review: an edit of the rules is never answered by a run of the old ones.
  it("starts a run of its own for new rules, and the older run writes nothing", async () => {
    const NEW_RULES = { mediaType: "TV", sortBy: "popularity.desc" };
    let finishOld: (value: unknown[]) => void = () => undefined;
    tmdb.discoverUpTo.mockImplementation((rules: { mediaType: string }) =>
      rules.mediaType === "MOVIE" ? new Promise((resolve) => (finishOld = resolve)) : Promise.resolve([title(7)])
    );

    const old = resolveSmartList(LIST, logger);
    await vi.waitFor(() => expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(1));
    // The edit saves the new rules, then resolves.
    prismaMock.list.findUnique.mockResolvedValue({ kind: "smart", rules: NEW_RULES });
    prismaMock.$queryRaw.mockResolvedValue([{ kind: "smart", rules: NEW_RULES }]);
    await resolveSmartList(LIST, logger);

    expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(2);
    expect(tmdb.discoverUpTo).toHaveBeenLastCalledWith(NEW_RULES, SMART_LIST_MAX_ITEMS);
    expect(prismaMock.list.update).toHaveBeenCalledTimes(1);
    expect(prismaMock.listItem.createMany).toHaveBeenCalledWith({
      data: [{ listId: LIST, type: "movie", imdbId: title(7).imdbId }],
      skipDuplicates: true,
    });

    // The old run lands after: the rules it read are gone, so it writes nothing.
    finishOld([title(1)]);
    await old;
    expect(prismaMock.list.update).toHaveBeenCalledTimes(1);
    expect(prismaMock.listItem.createMany).toHaveBeenCalledTimes(1);
  });

  it("treats the same rules saved differently as the same rules", async () => {
    let finish: (value: unknown[]) => void = () => undefined;
    tmdb.discoverUpTo.mockReturnValue(new Promise((resolve) => (finish = resolve)));

    const a = resolveSmartList(LIST, logger);
    await vi.waitFor(() => expect(tmdb.discoverUpTo).toHaveBeenCalled());
    prismaMock.list.findUnique.mockResolvedValue({ kind: "smart", rules: { filters: { withGenres: "27" }, sortBy: "vote_average.desc", mediaType: "movie" } });
    const b = resolveSmartList(LIST, logger);
    finish([title(1)]);
    await Promise.all([a, b]);

    expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(1);
  });

  it("leaves a list that isn't smart alone", async () => {
    prismaMock.list.findUnique.mockResolvedValue({ kind: "custom", rules: null });

    await resolveSmartList(LIST, logger);

    expect(getTmdb).not.toHaveBeenCalled();
    expect(prismaMock.$transaction).not.toHaveBeenCalled();
  });
});

describe("ensureFresh", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getTmdb.mockResolvedValue(tmdb);
    upsertMetadata.mockResolvedValue(undefined);
    prismaMock.$transaction.mockImplementation((fn: (tx: unknown) => unknown) => fn(prismaMock));
    prismaMock.list.findUnique.mockResolvedValue({ kind: "smart", rules: RULES });
    prismaMock.$queryRaw.mockResolvedValue([{ kind: "smart", rules: RULES }]);
    prismaMock.listItem.findMany.mockResolvedValue([]);
    resetSmartListBackoff();
    tmdb.discoverUpTo.mockResolvedValue([title(1)]);
  });

  it("resolves a list a day old", async () => {
    await ensureFresh({ id: LIST, kind: "smart", rulesResolvedAt: new Date(Date.now() - 25 * 60 * 60 * 1000) }, logger);
    expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(1);
  });

  it("serves a list resolved within the day as it is", async () => {
    await ensureFresh({ id: LIST, kind: "smart", rulesResolvedAt: new Date(Date.now() - 60 * 60 * 1000) }, logger);
    expect(tmdb.discoverUpTo).not.toHaveBeenCalled();
  });

  it("never touches other kinds", async () => {
    await ensureFresh({ id: LIST, kind: "custom", rulesResolvedAt: null }, logger);
    expect(prismaMock.list.findUnique).not.toHaveBeenCalled();
  });

  it("keeps the old items when TMDB fails, without throwing", async () => {
    tmdb.discoverUpTo.mockRejectedValue(new Error("TMDB request failed (503)"));

    await expect(ensureFresh({ id: LIST, kind: "smart", rulesResolvedAt: null }, logger)).resolves.toBeUndefined();

    expect(prismaMock.$transaction).not.toHaveBeenCalled();
    expect(prismaMock.listItem.deleteMany).not.toHaveBeenCalled();
    expect(logger.warn).toHaveBeenCalled();
  });

  // As the Android TV retries a Home row that never loaded: a list with no
  // titles yet is tried again after 15 s, 1 min and 4 min, then every 15 min.
  it("tries a list that never filled again sooner, on the Android TV's schedule", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    try {
      tmdb.discoverUpTo.mockRejectedValue(new Error("TMDB request failed (503)"));
      const read = () => ensureFresh({ id: LIST, kind: "smart", rulesResolvedAt: null }, logger);
      await read();
      expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(1);
      let calls = 1;
      for (const wait of [...SMART_LIST_FIRST_FILL_BACKOFF_MS, SMART_LIST_RETRY_BACKOFF_MS]) {
        vi.setSystemTime(Date.now() + wait - 1);
        await read();
        expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(calls);
        vi.setSystemTime(Date.now() + 1);
        await read();
        expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(++calls);
      }
      // A list that has titles keeps serving them for the full wait.
      resetSmartListBackoff();
      const stale = () => ensureFresh({ id: LIST, kind: "smart", rulesResolvedAt: new Date(0) }, logger);
      await stale();
      vi.setSystemTime(Date.now() + SMART_LIST_FIRST_FILL_BACKOFF_MS[0]);
      await stale();
      expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(calls + 1);
    } finally {
      vi.useRealTimers();
    }
  });

  // #1398 review: a failing TMDB isn't asked again by every read.
  it("holds off reads for a while after a failure, while an explicit resolve still runs", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    try {
      tmdb.discoverUpTo.mockRejectedValue(new Error("TMDB request failed (503)"));
      await ensureFresh({ id: LIST, kind: "smart", rulesResolvedAt: null }, logger);
      await ensureFresh({ id: LIST, kind: "smart", rulesResolvedAt: null }, logger);
      expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(1);

      tmdb.discoverUpTo.mockResolvedValue([title(1)]);
      await resolveSmartList(LIST, logger);
      expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(2);

      // Succeeded, so reads resolve again as soon as the list is stale.
      await ensureFresh({ id: LIST, kind: "smart", rulesResolvedAt: null }, logger);
      expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(3);

      tmdb.discoverUpTo.mockRejectedValue(new Error("TMDB request failed (503)"));
      await ensureFresh({ id: LIST, kind: "smart", rulesResolvedAt: null }, logger);
      vi.setSystemTime(Date.now() + SMART_LIST_RETRY_BACKOFF_MS);
      await ensureFresh({ id: LIST, kind: "smart", rulesResolvedAt: null }, logger);
      expect(tmdb.discoverUpTo).toHaveBeenCalledTimes(5);
    } finally {
      vi.useRealTimers();
    }
  });
});
