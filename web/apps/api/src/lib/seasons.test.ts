import { beforeEach, describe, expect, it, vi } from "vitest";
import { seasonsCache } from "./cache.js";

const getSeasons = vi.fn();
vi.mock("./tmdb-client.js", () => ({ getTmdb: async () => ({ getSeasons }) }));

const { getSeasonsForImdbId } = await import("./seasons.js");

beforeEach(() => {
  vi.clearAllMocks();
  seasonsCache.clear();
});

describe("getSeasonsForImdbId", () => {
  it("asks TMDB once for callers that miss the cache together", async () => {
    const seasons = [{ seasonNumber: 1, name: "Season 1", episodeCount: 10, airYear: 2020, poster: null }];
    getSeasons.mockResolvedValue(seasons);
    const all = await Promise.all([1, 2, 3].map(() => getSeasonsForImdbId("tt1", 5)));
    expect(all).toEqual([seasons, seasons, seasons]);
    expect(getSeasons).toHaveBeenCalledTimes(1);
    expect(await getSeasonsForImdbId("tt1", 5)).toEqual(seasons);
    expect(getSeasons).toHaveBeenCalledTimes(1);
  });

  it("answers nothing, and doesn't remember it, when TMDB fails", async () => {
    getSeasons.mockRejectedValueOnce(new Error("down")).mockResolvedValueOnce([]);
    expect(await getSeasonsForImdbId("tt1", 5)).toEqual([]);
    await getSeasonsForImdbId("tt1", 5);
    expect(getSeasons).toHaveBeenCalledTimes(2);
  });
});
