import { beforeEach, describe, expect, it, vi } from "vitest";

const prismaMock = { metadata: { findUnique: vi.fn(), updateMany: vi.fn().mockResolvedValue({ count: 1 }) } };
vi.mock("./prisma.js", () => ({ prisma: prismaMock }));

const fetchMetadata = vi.fn();
vi.mock("./metadata.js", () => ({ fetchMetadata: (...a: unknown[]) => fetchMetadata(...a) }));
vi.mock("./tmdb-client.js", () => ({ getTmdb: vi.fn() }));
vi.mock("./rpdb.js", () => ({
  getRpdbApiKey: async () => null,
  withRpdbPoster: (_id: string, poster: string | null) => poster,
}));
vi.mock("./settings.js", () => ({ getRegionSetting: async () => "US", getLanguageSetting: async () => "en-US" }));

const { loadMeta } = await import("./detail.js");
const { detailRefetchCooldownCache } = await import("./cache.js");

const row = (over: Record<string, unknown> = {}) => ({
  imdbId: "tt1",
  type: "movie",
  name: "A Film",
  poster: null,
  runtime: 100,
  releaseDate: "2020-01-01",
  network: null,
  imdbRating: 7.1,
  rtScore: null,
  mcScore: null,
  ...over,
});

describe("loadMeta", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    detailRefetchCooldownCache.clear();
  });

  it("serves a complete row without asking TMDB", async () => {
    prismaMock.metadata.findUnique.mockResolvedValue(row());

    expect(await loadMeta("movie", "tt1", null)).toMatchObject({ name: "A Film" });
    expect(fetchMetadata).not.toHaveBeenCalled();
  });

  it("refetches a row with no scores once, then serves it from the row", async () => {
    // What every title looks like on an install with no OMDb key saved.
    prismaMock.metadata.findUnique.mockResolvedValue(row({ imdbRating: null }));
    fetchMetadata.mockResolvedValue({ name: "A Film", poster: null });

    await loadMeta("movie", "tt1", null);
    await loadMeta("movie", "tt1", null);
    await loadMeta("movie", "tt1", null);

    expect(fetchMetadata).toHaveBeenCalledTimes(1);
  });

  it("serves the row it has when TMDB fails, and asks again next time", async () => {
    prismaMock.metadata.findUnique.mockResolvedValue(row({ runtime: null }));
    fetchMetadata.mockRejectedValue(new Error("tmdb down"));

    expect(await loadMeta("movie", "tt1", null)).toMatchObject({ name: "A Film" });
    await loadMeta("movie", "tt1", null);

    expect(fetchMetadata).toHaveBeenCalledTimes(2);
  });

  it("still fails for a title it has nothing to show for", async () => {
    prismaMock.metadata.findUnique.mockResolvedValue(null);
    fetchMetadata.mockRejectedValue(new Error("tmdb down"));

    await expect(loadMeta("movie", "tt1", null)).rejects.toThrow("tmdb down");
  });

  it("returns null for a title TMDB doesn't know and no row holds", async () => {
    prismaMock.metadata.findUnique.mockResolvedValue(null);
    fetchMetadata.mockResolvedValue(null);

    expect(await loadMeta("movie", "tt1", null)).toBeNull();
  });
});

describe("loadSpecials (#1308)", () => {
  it("doesn't keep a failed season list as no specials, and asks again next time", async () => {
    const { getTmdb } = await import("./tmdb-client.js");
    const { specialsCache, seasonsCache } = await import("./cache.js");
    specialsCache.clear();
    seasonsCache.clear();
    prismaMock.metadata.findUnique.mockResolvedValue({ tmdbId: 9 });
    const getSeasonList = vi
      .fn()
      .mockResolvedValueOnce({ seasons: [], specials: null, failed: true })
      .mockResolvedValueOnce({ seasons: [], specials: null, failed: true })
      .mockResolvedValue({ seasons: [], specials: { episodeCount: 3 } });
    vi.mocked(getTmdb).mockResolvedValue({ getSeasonList } as never);
    const { loadSpecials } = await import("./detail.js");

    expect(await loadSpecials("tt-specials")).toBeNull();
    expect(specialsCache.has("specials:tt-specials")).toBe(false);
    expect(seasonsCache.has("seasons:tt-specials")).toBe(false);
    expect(await loadSpecials("tt-specials")).toEqual({ episodeCount: 3 });
  });

  it("keeps a show's confirmed lack of specials", async () => {
    const { getTmdb } = await import("./tmdb-client.js");
    const { specialsCache, seasonsCache } = await import("./cache.js");
    specialsCache.clear();
    seasonsCache.clear();
    prismaMock.metadata.findUnique.mockResolvedValue({ tmdbId: 9 });
    const getSeasonList = vi.fn().mockResolvedValue({ seasons: [], specials: null });
    vi.mocked(getTmdb).mockResolvedValue({ getSeasonList } as never);
    const { loadSpecials } = await import("./detail.js");

    expect(await loadSpecials("tt-none")).toBeNull();
    expect(await loadSpecials("tt-none")).toBeNull();
    expect(getSeasonList).toHaveBeenCalledTimes(1);
  });
});

describe("loadVideos (#1093)", () => {
  it("degrades to none when TMDB fails", async () => {
    const { getTmdb } = await import("./tmdb-client.js");
    const { videosCache } = await import("./cache.js");
    videosCache.clear();
    prismaMock.metadata.findUnique.mockResolvedValue({ tmdbId: 9 });
    vi.mocked(getTmdb).mockResolvedValue({ getVideos: vi.fn().mockRejectedValue(new Error("tmdb down")) } as never);
    const { loadVideos } = await import("./detail.js");

    expect(await loadVideos("movie", "tt-videos")).toEqual([]);
  });

  it("returns and caches what TMDB lists", async () => {
    const { getTmdb } = await import("./tmdb-client.js");
    const { videosCache } = await import("./cache.js");
    videosCache.clear();
    prismaMock.metadata.findUnique.mockResolvedValue({ tmdbId: 9 });
    const getVideos = vi.fn().mockResolvedValue([{ key: "official001", name: "Trailer", site: "YouTube" }]);
    vi.mocked(getTmdb).mockResolvedValue({ getVideos } as never);
    const { loadVideos } = await import("./detail.js");

    expect(await loadVideos("movie", "tt-cached")).toHaveLength(1);
    expect(await loadVideos("movie", "tt-cached")).toHaveLength(1);
    expect(getVideos).toHaveBeenCalledTimes(1);
  });
});

describe("loadCollection (#1015)", () => {
  const franchise = {
    id: 10,
    name: "Toy Story Collection",
    parts: [
      { imdbId: "tt0114709", name: "Toy Story", year: 1995, poster: null, releaseDate: "1995-11-22" },
      { imdbId: "tt0120363", name: "Toy Story 2", year: 1999, poster: null, releaseDate: "1999-10-30" },
    ],
  };

  beforeEach(async () => {
    const { collectionCache, collectionRefCache } = await import("./cache.js");
    collectionCache.clear();
    collectionRefCache.clear();
    prismaMock.metadata.updateMany.mockClear();
  });

  it("uses the franchise stored on the row, and caches its parts", async () => {
    const { getTmdb } = await import("./tmdb-client.js");
    prismaMock.metadata.findUnique.mockResolvedValue({ collectionId: 10, collectionName: "Toy Story Collection", tmdbId: 862 });
    const getCollection = vi.fn().mockResolvedValue(franchise);
    const getMovieCollectionRef = vi.fn();
    vi.mocked(getTmdb).mockResolvedValue({ getCollection, getMovieCollectionRef } as never);
    const { loadCollection } = await import("./detail.js");

    expect(await loadCollection("tt0114709")).toEqual(franchise);
    expect(await loadCollection("tt0114709")).toEqual(franchise);
    expect(getCollection).toHaveBeenCalledTimes(1);
    expect(getCollection).toHaveBeenCalledWith(10);
    expect(getMovieCollectionRef).not.toHaveBeenCalled();
  });

  it("asks TMDB for a row stored before the column, and writes the answer back", async () => {
    const { getTmdb } = await import("./tmdb-client.js");
    prismaMock.metadata.findUnique.mockResolvedValue({ collectionId: null, collectionName: null, tmdbId: 862 });
    const getMovieCollectionRef = vi.fn().mockResolvedValue({ id: 10, name: "Toy Story Collection" });
    vi.mocked(getTmdb).mockResolvedValue({ getCollection: vi.fn().mockResolvedValue(franchise), getMovieCollectionRef } as never);
    const { loadCollection } = await import("./detail.js");

    expect(await loadCollection("tt0114709")).toEqual(franchise);
    expect(getMovieCollectionRef).toHaveBeenCalledWith(862);
    expect(prismaMock.metadata.updateMany).toHaveBeenCalledWith({
      where: { imdbId: "tt0114709", type: "movie" },
      data: { collectionId: 10, collectionName: "Toy Story Collection" },
    });
  });

  it("is null for a film in no franchise, and when TMDB fails", async () => {
    const { getTmdb } = await import("./tmdb-client.js");
    prismaMock.metadata.findUnique.mockResolvedValue({ collectionId: null, collectionName: null, tmdbId: 603 });
    vi.mocked(getTmdb).mockResolvedValue({ getMovieCollectionRef: vi.fn().mockResolvedValue(null), getCollection: vi.fn() } as never);
    const { loadCollection } = await import("./detail.js");
    expect(await loadCollection("tt0133093")).toBeNull();

    vi.mocked(getTmdb).mockResolvedValue({ getMovieCollectionRef: vi.fn().mockRejectedValue(new Error("tmdb down")) } as never);
    expect(await loadCollection("tt-down")).toBeNull();
    expect(prismaMock.metadata.updateMany).not.toHaveBeenCalled();
  });
});
