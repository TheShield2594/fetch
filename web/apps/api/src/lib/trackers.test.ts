import { describe, expect, it, vi } from "vitest";
import type { FastifyBaseLogger } from "fastify";

// The real pushes reach the database; only the fan-out is under test here.
vi.mock("./simkl.js", () => ({ pushSimklWatched: vi.fn(), pushSimklWatchlistAdd: vi.fn(), pushSimklScrobble: vi.fn() }));
vi.mock("./mdblist.js", () => ({ pushMdbListWatched: vi.fn(), pushMdbListWatchlistAdd: vi.fn(), pushMdbListScrobble: vi.fn() }));
vi.mock("./media-servers.js", () => ({ pushPlayedToMediaServers: vi.fn(async () => undefined) }));

import { pushPlayedToMediaServers } from "./media-servers.js";
import {
  BEST_EFFORT_TRACKERS,
  pushScrobbleToTrackers,
  pushWatchedToTrackers,
  pushWatchlistAddToTrackers,
  type BestEffortTracker,
} from "./trackers.js";

const logger = {} as FastifyBaseLogger;

const fakeTracker = (name: string): BestEffortTracker => ({
  name,
  pushWatched: vi.fn(async () => undefined),
  pushWatchlistAdd: vi.fn(async () => undefined),
  pushScrobble: vi.fn(async () => undefined),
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
});
