import { beforeEach, describe, expect, it, vi } from "vitest";
import { first } from "./test-fixtures/present.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const WATCHLIST_ID = "99999999-9999-4999-8999-999999999999";

const prismaMock = {
  listItem: { findMany: vi.fn() },
  item: { findMany: vi.fn() },
  metadata: { findMany: vi.fn() },
  watchEvent: { groupBy: vi.fn() },
  seriesProgress: { findMany: vi.fn() },
};

vi.mock("./prisma.js", () => ({ prisma: prismaMock }));
vi.mock("./rpdb.js", () => ({
  getRpdbApiKey: vi.fn(async () => null),
  withRpdbPoster: (_id: string, poster: string | null | undefined) => poster ?? null,
}));
vi.mock("./watchlist.js", () => ({
  getDefaultWatchlist: vi.fn(async () => ({ id: WATCHLIST_ID })),
}));
vi.mock("./dropped-shows.js", () => ({
  getDroppedSeriesIds: vi.fn(async () => new Set<string>()),
}));
vi.mock("./metadata.js", () => ({ backfillMissingMetadata: vi.fn() }));

const load = async () => import("./stremio-helpers.js");

describe("list catalog helpers", () => {
  beforeEach(() => {
    vi.resetModules();
    vi.clearAllMocks();
    prismaMock.item.findMany.mockResolvedValue([]);
    prismaMock.metadata.findMany.mockResolvedValue([]);
  });

  const seedList = (names: string[]) => {
    prismaMock.listItem.findMany.mockResolvedValue(names.map((_, i) => ({ imdbId: `tt${i}` })));
    prismaMock.metadata.findMany.mockResolvedValue(
      names.map((name, i) => ({
        imdbId: `tt${i}`,
        name,
        poster: null,
        year: null,
        description: null,
        genres: [],
        rating: null,
      }))
    );
  };

  it("caps the watchlist scan instead of fetching every row", async () => {
    seedList(["Zulu", "Alpha", "Mike"]);
    const { getWatchlistMetas } = await load();

    await getWatchlistMetas("movie", 2, PROFILE_ID);

    const args = first(prismaMock.listItem.findMany.mock.calls, "prismaMock.listItem.findMany call")[0];
    expect(args.where).toEqual({ listId: WATCHLIST_ID, type: "movie" });
    expect(args.take).toBe(1000);
    expect(args.orderBy).toEqual({ addedAt: "desc" });
  });

  it("still returns the alphabetically-first page up to the limit", async () => {
    seedList(["Zulu", "Alpha", "Mike"]);
    const { getWatchlistMetas } = await load();

    const metas = await getWatchlistMetas("movie", 2, PROFILE_ID);

    expect(metas.map((m) => m.name)).toEqual(["Alpha", "Mike"]);
  });

  it("serves a custom list in its own order, not by name", async () => {
    // The rows come back from the database already in My order; the names
    // would sort them the other way round.
    seedList(["Bravo", "Alpha"]);
    const { getCustomListMetas } = await load();

    const metas = await getCustomListMetas("list-1", "series", 10);

    const args = first(prismaMock.listItem.findMany.mock.calls, "prismaMock.listItem.findMany call")[0];
    expect(args.where).toEqual({ listId: "list-1", type: "series" });
    expect(args.orderBy).toEqual([
      { position: { sort: "asc", nulls: "last" } },
      { addedAt: "desc" },
      { type: "asc" },
      { imdbId: "asc" },
    ]);
    expect(metas.map((m) => m.name)).toEqual(["Bravo", "Alpha"]);
  });

  it("lets the database take the custom-list page rather than hydrating the whole list", async () => {
    seedList(["Bravo"]);
    const { getCustomListMetas } = await load();

    await getCustomListMetas("list-1", "movie", 20);
    const small = first(prismaMock.listItem.findMany.mock.calls, "prismaMock.listItem.findMany call")[0];
    expect(small.take).toBe(20);

    prismaMock.listItem.findMany.mockClear();
    await getCustomListMetas("list-1", "movie", 100_000);
    const huge = first(prismaMock.listItem.findMany.mock.calls, "prismaMock.listItem.findMany call")[0];
    expect(huge.take).toBe(1000);
  });

  it("skips into the custom list for a later page", async () => {
    seedList(["Bravo"]);
    const { getCustomListMetas } = await load();

    await getCustomListMetas("list-1", "movie", 100, 200);
    const args = first(prismaMock.listItem.findMany.mock.calls, "prismaMock.listItem.findMany call")[0];
    expect(args.skip).toBe(200);
    expect(args.take).toBe(100);
  });
});
