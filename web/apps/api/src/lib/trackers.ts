import type { FastifyBaseLogger } from "fastify";
import { pushSimklScrobble, pushSimklWatched, pushSimklWatchlistAdd } from "./simkl.js";
import { pushMdbListScrobble, pushMdbListWatched, pushMdbListWatchlistAdd } from "./mdblist.js";
import { pushPlayedToMediaServers } from "./media-servers.js";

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
};

export const BEST_EFFORT_TRACKERS: readonly BestEffortTracker[] = [
  { name: "Simkl", pushWatched: pushSimklWatched, pushWatchlistAdd: pushSimklWatchlistAdd, pushScrobble: pushSimklScrobble },
  { name: "MDBList", pushWatched: pushMdbListWatched, pushWatchlistAdd: pushMdbListWatchlistAdd, pushScrobble: pushMdbListScrobble },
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
