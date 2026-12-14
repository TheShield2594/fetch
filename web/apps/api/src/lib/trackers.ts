import type { FastifyBaseLogger } from "fastify";
import { pushSimklHistoryRemove, pushSimklScrobble, pushSimklWatched, pushSimklWatchlistAdd } from "./simkl.js";
import {
  pushMdbListScrobble,
  pushMdbListWatched,
  pushMdbListWatchedRemove,
  pushMdbListWatchlistAdd,
  pushMdbListWatchlistRemove,
} from "./mdblist.js";
import { pushPlayedToMediaServers } from "./media-servers.js";
import { recordWatchlistRemovals } from "./tracker-removals.js";

// What Fetch sends out to the tracking services a profile has connected,
// beside Trakt (lib/trakt-client.ts, which also keeps a history id per play):
// Simkl and MDBList, as the TV sends to them, and the profile's Plex, Jellyfin
// and Emby servers, where a play is marked played. Every push is best-effort and
// never throws, so the callers fire these without awaiting.

export type TrackerWatch =
  | { type: "movie"; imdbId: string; watchedAt?: Date }
  | { type: "episode"; seriesImdbId: string; season: number | null | undefined; episode: number | null | undefined; watchedAt?: Date };

export type TrackerWatchlistItem = { type: "movie" | "series"; imdbId: string };


export type TrackerScrobble = {
  profileId: string;
  type: "movie" | "episode";
  imdbId: string;
  seriesImdbId?: string | null | undefined;
  season?: number | null | undefined;
  episode?: number | null | undefined;
  progress: number;
};

export type ScrobbleAction = "start" | "pause" | "stop";

/**
 * What a best-effort tracker accepts from Fetch (#1437). Each push checks for
 * itself whether the profile connected the service, and never throws.
 *
 * Trakt is not one of these on purpose: its history pushes are queued in an
 * outbox and retried (lib/trakt-outbox.ts), its watchlist sync retries failed
 * pushes, and its scrobble keeps the history id of each play, so it has its
 * own entry points in lib/trakt-client.ts. Simkl's and MDBList's pushes are
 * best-effort: a failed one is logged, not retried.
 */
export type BestEffortTracker = {
  name: string;
  pushWatched: (profileId: string, watch: TrackerWatch, logger: FastifyBaseLogger) => Promise<unknown>;
  pushWatchlistAdd: (profileId: string, item: TrackerWatchlistItem, logger: FastifyBaseLogger) => Promise<unknown>;
  pushScrobble: (action: ScrobbleAction, params: TrackerScrobble, logger: FastifyBaseLogger) => Promise<unknown>;
  /** Unmarks a title or episode that has no play left here. */
  pushHistoryRemove: (profileId: string, watch: TrackerWatch, logger: FastifyBaseLogger) => Promise<unknown>;
  /** Absent where removing would do more than remove (Simkl's also wipes history). */
  pushWatchlistRemove?: (profileId: string, item: TrackerWatchlistItem, logger: FastifyBaseLogger) => Promise<unknown>;
};

export const BEST_EFFORT_TRACKERS: readonly BestEffortTracker[] = [
  {
    name: "Simkl",
    pushWatched: pushSimklWatched,
    pushWatchlistAdd: pushSimklWatchlistAdd,
    pushScrobble: pushSimklScrobble,
    pushHistoryRemove: pushSimklHistoryRemove,
  },
  {
    name: "MDBList",
    pushWatched: pushMdbListWatched,
    pushWatchlistAdd: pushMdbListWatchlistAdd,
    pushScrobble: pushMdbListScrobble,
    pushHistoryRemove: pushMdbListWatchedRemove,
    pushWatchlistRemove: pushMdbListWatchlistRemove,
  },
];

/** A finished play, to every best-effort tracker and the profile's media servers. */
export const pushWatchedToTrackers = async (
  profileId: string,
  watch: TrackerWatch,
  logger: FastifyBaseLogger,
  trackers: readonly BestEffortTracker[] = BEST_EFFORT_TRACKERS
) => {
  await Promise.all([
    ...trackers.map((tracker) => tracker.pushWatched(profileId, watch, logger)),
    pushPlayedToMediaServers(profileId, watch, logger),
  ]);
};

export const pushWatchlistAddToTrackers = async (
  profileId: string,
  item: TrackerWatchlistItem,
  logger: FastifyBaseLogger,
  trackers: readonly BestEffortTracker[] = BEST_EFFORT_TRACKERS
) => {
  await Promise.all(trackers.map((tracker) => tracker.pushWatchlistAdd(profileId, item, logger)));
};

export const pushScrobbleToTrackers = async (
  action: ScrobbleAction,
  params: TrackerScrobble,
  logger: FastifyBaseLogger,
  trackers: readonly BestEffortTracker[] = BEST_EFFORT_TRACKERS
) => {
  await Promise.all(trackers.map((tracker) => tracker.pushScrobble(action, params, logger)));
};

/**
 * Titles removed from the profile's watchlist here (#1524): noted, so Simkl's
 * and MDBList's imports don't put them back, and removed on MDBList too. Never
 * throws.
 */
export const pushWatchlistRemovalsToTrackers = async (
  profileId: string,
  items: TrackerWatchlistItem[],
  logger: FastifyBaseLogger,
  trackers: readonly BestEffortTracker[] = BEST_EFFORT_TRACKERS
) => {
  if (items.length === 0) return;
  try {
    await recordWatchlistRemovals(profileId, items);
  } catch (error) {
    logger.warn({ error }, "Noting watchlist removals for the trackers failed");
  }
  const removers = trackers.flatMap((tracker) => (tracker.pushWatchlistRemove ? [tracker.pushWatchlistRemove] : []));
  for (const item of items) {
    await Promise.all(removers.map((remove) => remove(profileId, item, logger)));
  }
};

/**
 * Unmarks, on Simkl and MDBList, the titles and episodes that have no play left
 * here: what `recordHistoryRemovals` answered inside the transaction that
 * deleted them. Never throws.
 */
export const pushHistoryRemovalsToTrackers = async (
  profileId: string,
  watches: TrackerWatch[],
  logger: FastifyBaseLogger,
  trackers: readonly BestEffortTracker[] = BEST_EFFORT_TRACKERS
) => {
  for (const watch of watches) {
    await Promise.all(trackers.map((tracker) => tracker.pushHistoryRemove(profileId, watch, logger)));
  }
};
