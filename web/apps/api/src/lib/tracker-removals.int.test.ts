import { describe, expect, it } from "vitest";
import { prisma } from "./prisma.js";
import { createProfile } from "./test-fixtures/int-db.js";
import { importTrackerItems } from "./tracker-import.js";
import {
  HISTORY_REMOVAL_TTL_MS,
  forgetWatchlistRemovals,
  loadTrackerImportSkips,
  recordHistoryRemovals,
  recordWatchlistRemovals,
} from "./tracker-removals.js";

// What the website removed stays removed when Simkl or MDBList still has it (#1524).
describe("tracker removals", () => {
  const removedAt = new Date("2026-03-01T12:00:00Z");
  const episode = (episodeNumber: number, watchedAt: string) => ({
    type: "episode" as const,
    seriesImdbId: "tt5753856",
    season: 1,
    episode: episodeNumber,
    watchedAt: new Date(watchedAt),
  });

  it("keeps an unmarked episode out of the next import, but takes a later play of it", async () => {
    const profile = await createProfile("Sam");
    await recordHistoryRemovals(prisma, profile.id, [
      { type: "episode", imdbId: "tt5753856", seriesImdbId: "tt5753856", season: 1, episode: 3 },
    ], removedAt);

    const skips = await loadTrackerImportSkips(profile.id, removedAt);
    const summary = await importTrackerItems(
      profile.id,
      [episode(3, "2026-02-01T20:00:00Z"), episode(4, "2026-02-02T20:00:00Z")],
      [],
      undefined,
      skips
    );
    expect(summary).toMatchObject({ episodes: 1, skipped: 1 });

    const rewatch = await importTrackerItems(profile.id, [episode(3, "2026-03-05T20:00:00Z")], [], undefined, skips);
    expect(rewatch.episodes).toBe(1);
  });

  it("answers only the titles with no play left, to unmark on the services", async () => {
    const profile = await createProfile("Sam");
    // Two plays of Heat; one is deleted, so Heat stays watched. Arrival's only play goes.
    await prisma.watchEvent.create({
      data: { type: "movie", imdbId: "tt0113277", watchedAt: new Date("2026-01-01T20:00:00Z"), profileId: profile.id },
    });

    const unwatched = await recordHistoryRemovals(prisma, profile.id, [
      { type: "movie", imdbId: "tt0113277", seriesImdbId: null, season: null, episode: null },
      { type: "movie", imdbId: "tt2543164", seriesImdbId: null, season: null, episode: null },
      { type: "episode", imdbId: "tt5753856", seriesImdbId: "tt5753856", season: null, episode: null },
    ], removedAt);

    expect(unwatched).toEqual([{ type: "movie", imdbId: "tt2543164" }]);
    expect(await prisma.trackerRemoval.count({ where: { profileId: profile.id, kind: "history" } })).toBe(2);
  });

  it("keeps a removed watchlist entry out until the service no longer has it", async () => {
    const profile = await createProfile("Sam");
    const breakingBad = { type: "series" as const, imdbId: "tt0903747" };
    await recordWatchlistRemovals(profile.id, [breakingBad], removedAt);
    await recordWatchlistRemovals(profile.id, [breakingBad], removedAt);

    let skips = await loadTrackerImportSkips(profile.id, removedAt);
    expect([...skips.watchlistKeys]).toEqual(["series:tt0903747"]);
    expect((await importTrackerItems(profile.id, [], [breakingBad], undefined, skips)).watchlist).toBe(0);

    await forgetWatchlistRemovals(profile.id, [...skips.watchlistKeys]);
    skips = await loadTrackerImportSkips(profile.id, removedAt);
    expect((await importTrackerItems(profile.id, [], [breakingBad], undefined, skips)).watchlist).toBe(1);
  });

  it("forgets a note once it has expired", async () => {
    const profile = await createProfile("Sam");
    await recordHistoryRemovals(prisma, profile.id, [
      { type: "episode", imdbId: "tt5753856", seriesImdbId: "tt5753856", season: 1, episode: 3 },
    ], removedAt);

    const later = new Date(removedAt.getTime() + HISTORY_REMOVAL_TTL_MS + 1);
    const skips = await loadTrackerImportSkips(profile.id, later);

    expect(skips.watch(episode(3, "2026-02-01T20:00:00Z"))).toBe(false);
    expect(await prisma.trackerRemoval.count({ where: { profileId: profile.id } })).toBe(0);
  });

  it("goes with the profile", async () => {
    const profile = await createProfile("Sam");
    await recordWatchlistRemovals(profile.id, [{ type: "movie", imdbId: "tt0113277" }], removedAt);

    await prisma.profile.delete({ where: { id: profile.id } });

    expect(await prisma.trackerRemoval.count()).toBe(0);
  });
});
