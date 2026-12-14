import { describe, expect, it, vi } from "vitest";
import type { FastifyBaseLogger } from "fastify";

// The real pushes reach the database; only the fan-out is under test here.
vi.mock("./simkl.js", () => ({
  pushSimklWatched: vi.fn(),
  pushSimklWatchlistAdd: vi.fn(),
  pushSimklScrobble: vi.fn(),
  pushSimklHistoryRemove: vi.fn(),
}));
vi.mock("./mdblist.js", () => ({
  pushMdbListWatched: vi.fn(),
  pushMdbListWatchlistAdd: vi.fn(),
  pushMdbListScrobble: vi.fn(),
  pushMdbListWatchedRemove: vi.fn(),
  pushMdbListWatchlistRemove: vi.fn(),
}));
vi.mock("./media-servers.js", () => ({ pushPlayedToMediaServers: vi.fn(async () => undefined) }));
vi.mock("./tracker-removals.js", () => ({ recordWatchlistRemovals: vi.fn(async () => undefined) }));

import { pushPlayedToMediaServers } from "./media-servers.js";
import { recordWatchlistRemovals } from "./tracker-removals.js";
import {
  BEST_EFFORT_TRACKERS,
  pushHistoryRemovalsToTrackers,
  pushScrobbleToTrackers,
  pushWatchedToTrackers,
  pushWatchlistAddToTrackers,
  pushWatchlistRemovalsToTrackers,
  type BestEffortTracker,
} from "./trackers.js";

const logger = {} as FastifyBaseLogger;

const fakeTracker = (name: string): BestEffortTracker => ({
  name,
  pushWatched: vi.fn(async () => undefined),
  pushWatchlistAdd: vi.fn(async () => undefined),
  pushScrobble: vi.fn(async () => undefined),
  pushHistoryRemove: vi.fn(async () => undefined),
});

describe("best-effort trackers (#1437)", () => {
  it("lists Simkl and MDBList, and not Trakt", () => {
    expect(BEST_EFFORT_TRACKERS.map((tracker) => tracker.name)).toEqual(["Simkl", "MDBList"]);
  });

  it("sends a finished play to every tracker and to the media servers", async () => {
    const trackers = [fakeTracker("a"), fakeTracker("b")];
    const watch = { type: "movie" as const, imdbId: "tt1" };
    await pushWatchedToTrackers("p1", watch, logger, trackers);
    for (const tracker of trackers) expect(tracker.pushWatched).toHaveBeenCalledWith("p1", watch, logger);
    expect(pushPlayedToMediaServers).toHaveBeenCalledWith("p1", watch, logger);
  });

  it("sends watchlist adds and scrobbles to every tracker", async () => {
    const trackers = [fakeTracker("a"), fakeTracker("b")];
    const item = { type: "series" as const, imdbId: "tt2" };
    const scrobble = { profileId: "p1", type: "movie" as const, imdbId: "tt3", progress: 50 };
    await pushWatchlistAddToTrackers("p1", item, logger, trackers);
    await pushScrobbleToTrackers("pause", scrobble, logger, trackers);
    for (const tracker of trackers) {
      expect(tracker.pushWatchlistAdd).toHaveBeenCalledWith("p1", item, logger);
      expect(tracker.pushScrobble).toHaveBeenCalledWith("pause", scrobble, logger);
    }
  });

  it("notes watchlist removals and sends them to the trackers that can take them (#1524)", async () => {
    const withRemove = { ...fakeTracker("a"), pushWatchlistRemove: vi.fn(async () => undefined) };
    const withoutRemove = fakeTracker("b");
    const items = [{ type: "movie" as const, imdbId: "tt4" }];
    await pushWatchlistRemovalsToTrackers("p1", items, logger, [withRemove, withoutRemove]);
    expect(recordWatchlistRemovals).toHaveBeenCalledWith("p1", items);
    expect(withRemove.pushWatchlistRemove).toHaveBeenCalledWith("p1", items[0], logger);
  });

  it("sends unmarks to every tracker (#1524)", async () => {
    const trackers = [fakeTracker("a"), fakeTracker("b")];
    const watch = { type: "episode" as const, seriesImdbId: "tt5", season: 1, episode: 3 };
    await pushHistoryRemovalsToTrackers("p1", [watch], logger, trackers);
    for (const tracker of trackers) expect(tracker.pushHistoryRemove).toHaveBeenCalledWith("p1", watch, logger);
  });

  it("leaves Simkl's watchlist alone, whose removal also wipes history", () => {
    const [simkl, mdbList] = BEST_EFFORT_TRACKERS;
    expect(simkl?.pushWatchlistRemove).toBeUndefined();
    expect(mdbList?.pushWatchlistRemove).toBeDefined();
  });
});
