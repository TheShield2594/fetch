import type { Prisma } from "@prisma/client";
import { prisma } from "./prisma.js";
import type { ImportedWatch, ImportedWatchlistItem } from "./tracker-import.js";
import type { TrackerWatch } from "./trackers.js";

// What the website removed that Simkl or MDBList may still hold (#1524).
//
// Fetch pushes adds to those services but, unlike Trakt (lib/trakt-outbox.ts),
// kept no record of what it took away, so their next import put it straight
// back: an unmarked episode returned as watched, a watched film removed from
// the watchlist returned to it. Every removal is noted here, and their imports
// skip what it names:
//
// - a watchlist entry, while the note lasts: the service gives no date to tell
//   a later re-add from the entry that was removed;
// - a play dated at or before the removal; a play the service records after it
//   is a new watch, and comes in.
//
// Notes expire, so one the user has long forgotten can't hide a title for good.
// Removals are also pushed to the services where that is safe
// (lib/trackers.ts), but a failed or skipped push is covered by the note.

const DAY_MS = 24 * 60 * 60 * 1000;
export const WATCHLIST_REMOVAL_TTL_MS = 180 * DAY_MS;
export const HISTORY_REMOVAL_TTL_MS = 365 * DAY_MS;

type Db = Prisma.TransactionClient | typeof prisma;

/** A deleted play, as the routes that delete plays have it. */
export type RemovedPlay = {
  type: string;
  imdbId: string;
  seriesImdbId: string | null;
  season: number | null;
  episode: number | null;
};

export const watchlistRemovalKey = (item: { type: string; imdbId: string }) => `${item.type}:${item.imdbId}`;

const playKey = (play: RemovedPlay): string | null => {
  if (play.type === "movie") return `movie:${play.imdbId}`;
  if (play.season == null || play.episode == null) return null;
  return `episode:${play.seriesImdbId ?? play.imdbId}:${play.season}:${play.episode}`;
};

const importedWatchKey = (watch: ImportedWatch) =>
  watch.type === "movie" ? `movie:${watch.imdbId}` : `episode:${watch.seriesImdbId}:${watch.season}:${watch.episode}`;

const replaceNotes = async (db: Db, profileId: string, kind: "watchlist" | "history", keys: string[], now: Date) => {
  if (keys.length === 0) return;
  await db.trackerRemoval.deleteMany({ where: { profileId, kind, key: { in: keys } } });
  await db.trackerRemoval.createMany({
    data: keys.map((key) => ({ profileId, kind, key, removedAt: now })),
    skipDuplicates: true,
  });
};

/** Notes watchlist entries the website removed. */
export const recordWatchlistRemovals = async (
  profileId: string,
  items: { type: string; imdbId: string }[],
  now = new Date(),
  db: Db = prisma
): Promise<void> => {
  await replaceNotes(db, profileId, "watchlist", [...new Set(items.map(watchlistRemovalKey))], now);
};

/**
 * Notes the deleted plays, inside the transaction that deleted them. Answers
 * the titles and episodes that have no play left, which are the ones to unmark
 * on the services too: a deleted duplicate of a play that remains leaves the
 * title watched there as it is here.
 */
export const recordHistoryRemovals = async (
  tx: Db,
  profileId: string,
  plays: RemovedPlay[],
  now = new Date()
): Promise<TrackerWatch[]> => {
  const byKey = new Map<string, RemovedPlay>();
  for (const play of plays) {
    const key = playKey(play);
    if (key && !byKey.has(key)) byKey.set(key, play);
  }
  if (byKey.size === 0) return [];
  await replaceNotes(tx, profileId, "history", [...byKey.keys()], now);

  const movieIds = [...byKey.values()].filter((play) => play.type === "movie").map((play) => play.imdbId);
  const seriesIds = [
    ...new Set([...byKey.values()].filter((play) => play.type !== "movie").map((play) => play.seriesImdbId ?? play.imdbId)),
  ];
  const remaining = await tx.watchEvent.findMany({
    where: {
      profileId,
      OR: [
        ...(movieIds.length ? [{ type: "movie" as const, imdbId: { in: movieIds } }] : []),
        ...(seriesIds.length ? [{ type: "episode" as const, seriesImdbId: { in: seriesIds } }] : []),
      ],
    },
    select: { type: true, imdbId: true, seriesImdbId: true, season: true, episode: true },
  });
  const stillWatched = new Set(remaining.map(playKey).filter((key): key is string => key !== null));

  return [...byKey.entries()]
    .filter(([key]) => !stillWatched.has(key))
    .map(([, play]): TrackerWatch =>
      play.type === "movie"
        ? { type: "movie", imdbId: play.imdbId }
        : { type: "episode", seriesImdbId: play.seriesImdbId ?? play.imdbId, season: play.season, episode: play.episode }
    );
};

export type TrackerImportSkips = {
  watch: (watch: ImportedWatch) => boolean;
  watchlist: (item: ImportedWatchlistItem) => boolean;
  /** The noted watchlist entries, for a sync that reads the whole watchlist to forget those it no longer holds. */
  watchlistKeys: ReadonlySet<string>;
};

/** What a Simkl or MDBList import must leave out for [profileId]. Drops notes that have expired. */
export const loadTrackerImportSkips = async (profileId: string, now = new Date()): Promise<TrackerImportSkips> => {
  await prisma.trackerRemoval.deleteMany({
    where: {
      profileId,
      OR: [
        { kind: "watchlist", removedAt: { lt: new Date(now.getTime() - WATCHLIST_REMOVAL_TTL_MS) } },
        { kind: "history", removedAt: { lt: new Date(now.getTime() - HISTORY_REMOVAL_TTL_MS) } },
      ],
    },
  });
  const rows = await prisma.trackerRemoval.findMany({
    where: { profileId },
    select: { kind: true, key: true, removedAt: true },
  });
  const watchlistKeys = new Set(rows.filter((row) => row.kind === "watchlist").map((row) => row.key));
  const history = new Map(rows.filter((row) => row.kind === "history").map((row) => [row.key, row.removedAt]));
  return {
    watch: (watch) => {
      const removedAt = history.get(importedWatchKey(watch));
      // An undated play carries the sync's own time, which says nothing about when it happened.
      return removedAt !== undefined && (watch.undated === true || watch.watchedAt <= removedAt);
    },
    watchlist: (item) => watchlistKeys.has(watchlistRemovalKey(item)),
    watchlistKeys,
  };
};

/** [watch] with no date: a removal takes every play of the title or episode, whenever it was. */
export const withoutDate = <T extends { watchedAt?: Date }>(watch: T): T => {
  const copy = { ...watch };
  delete copy.watchedAt;
  return copy;
};

/** Forgets watchlist notes for entries the service no longer holds, so a later re-add there comes in. */
export const forgetWatchlistRemovals = async (profileId: string, keys: string[]): Promise<void> => {
  if (keys.length === 0) return;
  await prisma.trackerRemoval.deleteMany({ where: { profileId, kind: "watchlist", key: { in: keys } } });
};
