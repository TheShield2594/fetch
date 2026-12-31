import { describe, expect, it, vi } from "vitest";

const findMany = vi.fn();
vi.mock("./prisma.js", () => ({ prisma: { traktHistoryOutbox: { findMany: (...a: unknown[]) => findMany(...a) } } }));

import { isQueuedPlay, loadTraktImportSkips } from "./trakt-outbox.js";

const at = Date.parse("2026-01-01T20:00:00Z");
const cancelled = (over: object) => ({ action: "add", itemType: "episode", imdbId: "tt1", season: 1, episode: 1, watchedAt: new Date(at), historyIds: [], ...over });
const episode = (number: number, time: number, ids: object = { imdb: "tt1" }, id = 1) =>
  ({ id, watched_at: new Date(time).toISOString(), show: { ids }, episode: { season: 1, number } }) as never;
const movie = (ids: object, time = at) => ({ id: 1, watched_at: new Date(time).toISOString(), movie: { ids } }) as never;

describe("loadTraktImportSkips", () => {
  it("skips a cancelled add's play, by title, episode and time", async () => {
    findMany.mockResolvedValue([
      cancelled({}),
      cancelled({ episode: 2, historyIds: [7n] }),
      cancelled({ itemType: "movie", imdbId: "tmdb:603", season: null, episode: null }),
      { action: "remove", historyIds: [99n] },
    ]);
    const { skips } = await loadTraktImportSkips("p1", null);

    // Either side of the match window, across the index's slots.
    for (const off of [-1500, -1, 0, 1, 1499, 1500]) expect(skips(episode(1, at + off), "episode")).toBe(true);
    for (const off of [-1501, 1501]) expect(skips(episode(1, at + off), "episode")).toBe(false);
    expect(skips(episode(3, at), "episode")).toBe(false);
    expect(skips(episode(1, at, { imdb: "tt2" }), "episode")).toBe(false);
    // Trakt held this one before the add was sent.
    expect(skips(episode(2, at, { imdb: "tt1" }, 7), "episode")).toBe(false);
    expect(skips(episode(2, at, { imdb: "tt1" }, 8), "episode")).toBe(true);
    expect(skips(movie({ tmdb: 603, imdb: "tt0133093" }), "movie")).toBe(true);
    expect(skips(movie({ tmdb: 604 }), "movie")).toBe(false);
    expect(skips(episode(5, at, {}, 99), "episode")).toBe(true);
  });

  it("agrees with isQueuedPlay for every pair", async () => {
    const rows = Array.from({ length: 40 }, (_, i) => cancelled({ episode: 1 + (i % 4), watchedAt: new Date(at + i * 700) }));
    findMany.mockResolvedValue(rows);
    const { skips } = await loadTraktImportSkips("p1", null);
    for (let i = 0; i < 300; i += 1) {
      const entry = episode(1 + (i % 5), at - 4000 + i * 113);
      expect(skips(entry, "episode")).toBe(rows.some((row) => isQueuedPlay(row, entry)));
    }
  });

  it("reads a long history against thousands of cancelled adds without comparing each pair", async () => {
    findMany.mockResolvedValue(Array.from({ length: 10_000 }, (_, i) => cancelled({ episode: i + 1 })));
    const { skips } = await loadTraktImportSkips("p1", null);
    let skipped = 0;
    for (let i = 0; i < 50_000; i += 1) if (skips(episode(i + 1, at), "episode")) skipped += 1;
    expect(skipped).toBe(10_000);
  });
});
