import type { Prisma } from "@prisma/client";
import { describe, expect, it, vi } from "vitest";

vi.mock("./prisma.js", () => ({ prisma: {} }));

import { batchUpsertWatchEvents, type WatchEventInput } from "./batch-watch-events.js";

const DAY = 24 * 60 * 60 * 1000;
const film = (watchedAt: Date): WatchEventInput => ({ type: "movie", imdbId: "tt1", seriesImdbId: null, season: null, episode: null, watchedAt });

const client = (stored: object[] = []) => {
  const createMany = vi.fn(async ({ data }: { data: object[] }) => ({ count: data.length }));
  const updateMany = vi.fn(async () => ({ count: 1 }));
  return { createMany, updateMany, tx: { watchEvent: { findMany: async () => stored, createMany, updateMany } } as unknown as Prisma.TransactionClient };
};

describe("batchUpsertWatchEvents", () => {
  // Looking for each row's day among all the title's plays took minutes here, with the server stopped meanwhile.
  it("takes a file of 200,000 plays of one title on as many days", async () => {
    const { tx, createMany } = client();
    const inputs = Array.from({ length: 200_000 }, (_, i) => film(new Date(i * DAY)));
    expect(await batchUpsertWatchEvents("p1", inputs, undefined, tx)).toBe(200_000);
    expect(createMany.mock.calls[0]![0].data).toHaveLength(200_000);
  });

  it("merges a day's rows, and counts every stored row of that day", async () => {
    const at = (time: string) => new Date(`2026-01-02T${time}Z`);
    const stored = ["00:00:00", "23:59:59"].map((time, i) => ({
      id: `s${i}`, type: "movie", imdbId: "tt1", seriesImdbId: null, season: null, episode: null, watchedAt: at(time), plays: 1,
    }));
    const { tx, createMany, updateMany } = client(stored);
    await batchUpsertWatchEvents("p1", [film(at("01:00:00")), film(at("12:00:00")), film(at("20:00:00")), film(new Date("2026-01-03T00:00:00Z")), film(new Date("2026-01-03T05:00:00Z"))], undefined, tx);
    // Three in the file against two stored: one more.
    expect(updateMany).toHaveBeenCalledExactlyOnceWith({ where: { id: "s0", plays: 1 }, data: { plays: 2 } });
    expect(createMany.mock.calls[0]![0].data).toEqual([expect.objectContaining({ plays: 2, watchedAt: new Date("2026-01-03T00:00:00Z") })]);
  });
});
