import { WatchEventType, type Prisma } from "@prisma/client";
import type { FastifyBaseLogger } from "fastify";
import { prisma } from "./prisma.js";

/**
 * Resume points — Trakt's /sync/playback. One row per title per profile, moved
 * every time a player saves its position, and cleared once the title is watched.
 *
 * Episodes are identified by their series, the way `recordWatchEvent` stores
 * them: scrobble clients send either the episode's own id with `seriesImdbId`
 * beside it or the series id alone, and both have to land on the same row or a
 * resume point saved by one player would be invisible to the next.
 */

/** Twelve hours: longer than anything a player will report, finite so it cannot overflow an INTEGER column. */
export const MAX_PLAYBACK_SECONDS = 12 * 60 * 60;

export type PlaybackTarget = {
  type: WatchEventType;
  imdbId: string;
  seriesImdbId?: string | null | undefined;
  season?: number | null | undefined;
  episode?: number | null | undefined;
};

/**
 * For the two second fields, `undefined` means "not reported — keep what is
 * stored" and `null` means "clear it". A player that reports seconds on one
 * pause and nothing on the next must not lose the exact position it saved.
 */
export type PlaybackPosition = {
  progress?: number | null | undefined;
  positionSeconds?: number | null | undefined;
  durationSeconds?: number | null | undefined;
};

type ResolvedTarget = {
  key: string;
  type: WatchEventType;
  imdbId: string;
  season: number | null;
  episode: number | null;
};

/**
 * The row identity, or `null` for an episode with no season/episode number —
 * there is nothing to resume when the player cannot say which episode it was.
 */
export const resolvePlaybackTarget = (target: PlaybackTarget): ResolvedTarget | null => {
  if (target.type === "movie") {
    return { key: `movie:${target.imdbId}`, type: "movie", imdbId: target.imdbId, season: null, episode: null };
  }
  if (target.season == null || target.episode == null) return null;
  const imdbId = target.seriesImdbId || target.imdbId;
  return {
    key: `episode:${imdbId}:${target.season}:${target.episode}`,
    type: "episode",
    imdbId,
    season: target.season,
    episode: target.episode,
  };
};

const clampPercent = (value: number): number => Math.max(0, Math.min(100, value));

/**
 * A percentage from whatever the player reported. An explicit `progress` wins,
 * because that is what a Trakt-style client means by it; otherwise it is worked
 * out from the position, which is what a player that only knows seconds sends.
 */
export const resolveProgressPercent = (position: PlaybackPosition): number | null => {
  if (typeof position.progress === "number") return clampPercent(position.progress);
  const { positionSeconds, durationSeconds } = position;
  if (typeof positionSeconds === "number" && typeof durationSeconds === "number" && durationSeconds > 0) {
    return clampPercent((positionSeconds / durationSeconds) * 100);
  }
  return null;
};

/**
 * Saves (or moves) the resume point for a title. Returns `null` when there is
 * nothing to save: an episode with no numbers, or a position with neither a
 * percentage nor a position/duration pair to work one out from.
 */
export const savePlaybackProgress = async (
  profileId: string,
  target: PlaybackTarget,
  position: PlaybackPosition,
  pausedAt: Date = new Date()
) => {
  const resolved = resolvePlaybackTarget(target);
  const progress = resolveProgressPercent(position);
  if (!resolved || progress === null) return null;

  const data = {
    type: resolved.type,
    imdbId: resolved.imdbId,
    season: resolved.season,
    episode: resolved.episode,
    progress,
    pausedAt,
  };
  const { positionSeconds, durationSeconds } = position;
  return prisma.playbackProgress.upsert({
    where: { profileId_key: { profileId, key: resolved.key } },
    create: {
      profileId,
      key: resolved.key,
      ...data,
      positionSeconds: positionSeconds ?? null,
      durationSeconds: durationSeconds ?? null,
    },
    update: {
      ...data,
      ...(positionSeconds !== undefined ? { positionSeconds } : {}),
      ...(durationSeconds !== undefined ? { durationSeconds } : {}),
    },
  });
};

/**
 * How far a client's clock may be from ours, and how long after a finish a
 * second report of it still counts as the same finish. A TV replaying a
 * watch it couldn't confirm, a stop sent twice, a progress save that was
 * queued behind the stop: each lands within minutes of the finish it repeats.
 */
/** The share of a title played that counts as watching it: a stop at or past it records a watch. */
export const WATCHED_PROGRESS_PERCENT = 80;

export const SAME_FINISH_WINDOW_MS = 15 * 60 * 1000;

/**
 * A dated watch of [target] (a film, or one episode) between [from] and [to],
 * the latest one. What tells a repeated report of a finish from a new play.
 */
export const findWatchBetween = async (profileId: string, target: PlaybackTarget, from: Date, to: Date) => {
  const resolved = resolvePlaybackTarget(target);
  if (!resolved) return null;
  return prisma.watchEvent.findFirst({
    where: {
      profileId,
      type: resolved.type,
      // Episodes are stored against the series, as resume points are.
      imdbId: resolved.imdbId,
      ...(resolved.type === WatchEventType.episode ? { season: resolved.season, episode: resolved.episode } : {}),
      dateUnknown: false,
      watchedAt: { gte: from, lte: to },
    },
    orderBy: { watchedAt: "desc" },
  });
};

/**
 * Clears the resume point for a title once it has been watched.
 *
 * `watchedAt` bounds it: a watch recorded with an older date — a Trakt history
 * import, a backfilled "I saw this last year" — says nothing about the rewatch
 * the profile paused this evening, and must not throw that position away.
 *
 * Never throws. Recording the watch is what the caller came for; a resume point
 * that outlives it is a cosmetic leftover the next save or watch tidies up.
 */
export const clearPlaybackProgress = async (
  profileId: string,
  target: PlaybackTarget,
  watchedAt: Date,
  log?: FastifyBaseLogger
): Promise<void> => {
  const resolved = resolvePlaybackTarget(target);
  if (!resolved) return;
  try {
    // A watch dated by a client clock a few minutes behind ours still clears
    // the pause we stamped with our own clock just before it.
    const now = Date.now();
    const bound =
      Math.abs(now - watchedAt.getTime()) <= SAME_FINISH_WINDOW_MS && now > watchedAt.getTime()
        ? new Date(now)
        : watchedAt;
    await prisma.playbackProgress.deleteMany({
      where: { profileId, key: resolved.key, pausedAt: { lte: bound } },
    });
  } catch (error) {
    log?.warn(error, "Failed to clear playback progress after a watch");
  }
};

/**
 * The most recent watch of each title among `imdbIds` (films, or the series
 * of episodes), keyed like resume points. What decides whether a pause has
 * been overtaken by finishing the title.
 */
export const latestWatchByKey = async (
  profileId: string,
  imdbIds: string[],
  client: Prisma.TransactionClient = prisma
): Promise<Map<string, Date>> => {
  const latest = new Map<string, Date>();
  if (imdbIds.length === 0) return latest;
  // Episodes are stored against the series, so `imdbId` matches both kinds.
  const watches = await client.watchEvent.findMany({
    where: { profileId, imdbId: { in: imdbIds } },
    select: { type: true, imdbId: true, seriesImdbId: true, season: true, episode: true, watchedAt: true },
  });
  for (const watch of watches) {
    const key = resolvePlaybackTarget(watch)?.key;
    if (!key) continue;
    const seen = latest.get(key);
    if (!seen || seen < watch.watchedAt) latest.set(key, watch.watchedAt);
  }
  return latest;
};

/** What [overtakenPlayback] needs of a resume point. */
export type PlaybackRowRef = {
  id: string;
  type: WatchEventType;
  imdbId: string;
  season: number | null;
  episode: number | null;
  pausedAt: Date;
};

type WatchRef = {
  type: WatchEventType;
  imdbId: string;
  seriesImdbId: string | null;
  season: number | null;
  episode: number | null;
  watchedAt: Date;
};

/**
 * The resume points a later watch has overtaken: the title (or that episode)
 * was watched at or after the pause, or, for an episode, a later episode of
 * the same series was. Pure, so the rule is testable on its own.
 *
 * Specials (season 0) neither overtake nor are overtaken by the episode
 * order, which says nothing about them.
 */
export const findOvertakenPlayback = <T extends PlaybackRowRef>(rows: T[], watches: WatchRef[]): T[] => {
  const latestByKey = new Map<string, Date>();
  // Per series: the watches of regular episodes, to compare positions.
  const episodesBySeries = new Map<string, { season: number; episode: number; watchedAt: Date }[]>();
  for (const watch of watches) {
    const key = resolvePlaybackTarget(watch)?.key;
    if (key) {
      const seen = latestByKey.get(key);
      if (!seen || seen < watch.watchedAt) latestByKey.set(key, watch.watchedAt);
    }
    if (watch.type === WatchEventType.episode && watch.season && watch.season > 0 && watch.episode !== null) {
      const series = watch.seriesImdbId ?? watch.imdbId;
      const list = episodesBySeries.get(series) ?? [];
      list.push({ season: watch.season, episode: watch.episode, watchedAt: watch.watchedAt });
      episodesBySeries.set(series, list);
    }
  }
  return rows.filter((row) => {
    const key = resolvePlaybackTarget(row)?.key;
    const watched = key ? latestByKey.get(key) : undefined;
    if (watched && watched >= row.pausedAt) return true;
    if (row.type !== WatchEventType.episode || !row.season || row.season <= 0 || row.episode === null) return false;
    const { season, episode } = row as { season: number; episode: number };
    return (episodesBySeries.get(row.imdbId) ?? []).some(
      (w) =>
        w.watchedAt >= row.pausedAt && (w.season > season || (w.season === season && w.episode > episode))
    );
  });
};

/**
 * Drops the resume points among `rows` that a later watch has overtaken
 * ([findOvertakenPlayback]) and returns the rest.
 *
 * Watching in Fetch clears a title's resume point as it records the watch,
 * but watches that arrive by import — Trakt's history poll, a Trakt or Simkl
 * import, a file — are written in bulk without that step. Checking here, where
 * Continue Watching is read, covers every path: a show finished on Trakt
 * leaves Continue Watching the next time it is shown. The overtaken rows are
 * deleted too (best effort), so the check doesn't repeat.
 */
export const withoutOvertakenPlayback = async <T extends PlaybackRowRef>(
  profileId: string,
  rows: T[],
  log?: FastifyBaseLogger
): Promise<T[]> => {
  if (rows.length === 0) return rows;
  const imdbIds = [...new Set(rows.map((row) => row.imdbId))];
  const earliestPause = rows.reduce((min, row) => (row.pausedAt < min ? row.pausedAt : min), rows[0]!.pausedAt);
  const watches = await prisma.watchEvent.findMany({
    // A "date unknown" play carries a placeholder time (when it was imported),
    // which says nothing about whether it came after the pause.
    where: { profileId, imdbId: { in: imdbIds }, watchedAt: { gte: earliestPause }, dateUnknown: false },
    select: { type: true, imdbId: true, seriesImdbId: true, season: true, episode: true, watchedAt: true },
  });
  const overtaken = findOvertakenPlayback(rows, watches);
  if (overtaken.length === 0) return rows;
  const ids = new Set(overtaken.map((row) => row.id));
  try {
    // pausedAt bounds the delete: a pause saved since this read stays.
    await prisma.playbackProgress.deleteMany({
      where: {
        profileId,
        OR: overtaken.map((row) => ({ id: row.id, pausedAt: { lte: row.pausedAt } })),
      },
    });
  } catch (error) {
    log?.warn(error, "Failed to clear resume points overtaken by a later watch");
  }
  return rows.filter((row) => !ids.has(row.id));
};

export type PlaybackImportRow = {
  target: PlaybackTarget;
  progress: number;
  positionSeconds: number | null;
  durationSeconds: number | null;
  pausedAt: Date;
};

/** Upserts per transaction: enough to amortise the round trips, few enough to keep each one short. */
const IMPORT_CHUNK = 500;

/**
 * Restores resume points from a backup, and only forwards.
 *
 * The same rule as series progress, for the same reason: restoring last
 * month's file over a live profile must not rewind it. So a row is skipped
 * when the profile already holds a newer pause for that title, and when the
 * title has been watched at or after the pause — a resume point for something
 * finished since is the one thing worse than none, and recording that watch
 * is exactly what would have cleared it. The watch check sees the file's own
 * watch events too, because the caller imports those first.
 *
 * Within one file the newest pause per title wins, so a hand-edited backup
 * listing a title twice lands on one row rather than on whichever came last.
 * Returns how many points were written.
 *
 * Given `tx`, the reads and writes run in that transaction instead of in
 * short transactions of their own, so a caller restoring a whole backup can
 * have the points land or roll back with the rest of it.
 */
export const importPlaybackProgress = async (
  profileId: string,
  rows: PlaybackImportRow[],
  tx?: Prisma.TransactionClient
): Promise<number> => {
  const byKey = new Map<string, { row: PlaybackImportRow; resolved: ResolvedTarget }>();
  for (const row of rows) {
    const resolved = resolvePlaybackTarget(row.target);
    if (!resolved) continue;
    const seen = byKey.get(resolved.key);
    if (!seen || seen.row.pausedAt < row.pausedAt) byKey.set(resolved.key, { row, resolved });
  }
  if (byKey.size === 0) return 0;

  const keys = [...byKey.keys()];
  const imdbIds = [...new Set([...byKey.values()].map(({ resolved }) => resolved.imdbId))];

  const [existing, lastWatchByKey] = await Promise.all([
    (tx ?? prisma).playbackProgress.findMany({
      where: { profileId, key: { in: keys } },
      select: { key: true, pausedAt: true },
    }),
    latestWatchByKey(profileId, imdbIds, tx ?? prisma),
  ]);

  const pausedByKey = new Map(existing.map((row) => [row.key, row.pausedAt]));

  const writes = [...byKey.values()].filter(({ row, resolved }) => {
    const paused = pausedByKey.get(resolved.key);
    if (paused && paused >= row.pausedAt) return false;
    const watched = lastWatchByKey.get(resolved.key);
    return !(watched && watched >= row.pausedAt);
  });

  const upsert = (client: Prisma.TransactionClient, { row, resolved }: (typeof writes)[number]) => {
    const data = {
      type: resolved.type,
      imdbId: resolved.imdbId,
      season: resolved.season,
      episode: resolved.episode,
      progress: row.progress,
      positionSeconds: row.positionSeconds,
      durationSeconds: row.durationSeconds,
      pausedAt: row.pausedAt,
    };
    return client.playbackProgress.upsert({
      where: { profileId_key: { profileId, key: resolved.key } },
      create: { profileId, key: resolved.key, ...data },
      update: data,
    });
  };

  if (tx) {
    // A transaction runs its statements one after another on one connection
    // anyway, so there is nothing to batch here.
    for (const write of writes) await upsert(tx, write);
    return writes.length;
  }
  for (let i = 0; i < writes.length; i += IMPORT_CHUNK) {
    await prisma.$transaction(writes.slice(i, i + IMPORT_CHUNK).map((write) => upsert(prisma, write)));
  }
  return writes.length;
};
