import { ItemType, ListItemType, Prisma } from "@prisma/client";
import {
  TRAKT_BACKFILL_MAX_PAGES,
  TraktClient,
  type TraktHistoryPage,
  computeTokenExpiresAt,
  setTraktRefreshListener,
  type TraktLastActivities,
  type TraktPlayCounts,
  type TraktPlaybackPayload,
  type TraktScrobblePayload,
  type TraktWatchlistMutationPayload,
} from "../trakt.js";
import { parseBool } from "@fetch/shared";
import { prisma } from "./prisma.js";
import { upsertSeriesProgressIfNewer } from "./series-progress.js";
import { importPlaybackProgress, latestWatchByKey, resolvePlaybackTarget, type PlaybackImportRow, type PlaybackTarget } from "./playback.js";
import { getDefaultWatchlist } from "./watchlist.js";
import {
  TRAKT_HISTORY_BACKFILLED_AT_KEY,
  TRAKT_HISTORY_BACKLOG_KEY,
  TRAKT_LAST_ACTIVITIES_KEY,
  TRAKT_LAST_POLLED_AT_KEY,
  TRAKT_WATCHLIST_SNAPSHOT_KEY,
} from "./owner-keys.js";
import { connectionKvKey } from "./profile-connections.js";
import { watchEventDedupWhere, type WatchEventDedupKey } from "./watch-event-dedup.js";
import type { SeriesProgressCandidate } from "./types.js";
import type { FastifyRequest } from "fastify";
import { TRAKT_ID_SOURCES, externalIdsFor, normalizeContentId } from "./content-id.js";
import { sendAdminAlert, traktSignInAlert } from "./admin-alerts.js";
import { drainTraktOutbox, loadTraktImportSkips, queueTraktHistoryAdd, queueTraktRemovals } from "./trakt-outbox.js";
import { isUniqueConstraintError } from "./prisma-tolerant.js";

export { computeTokenExpiresAt };

// Each profile connects its own Trakt account, as in the TV app. One client
// per connected profile: each holds that profile's tokens, and refreshes them
// into that profile's row.
const traktClients = new Map<string, TraktClient>();
// Bumped by every reset. A client still being built when its profile signs in
// again holds the old sign-in's tokens: it isn't cached, so the next caller
// builds one from the new sign-in.
let clientsGeneration = 0;
const clientGenerations = new Map<string, number>();
const generationOf = (profileId: string) => `${clientsGeneration}:${clientGenerations.get(profileId) ?? 0}`;

export const getTraktClient = async (profileId: string): Promise<TraktClient> => {
  let client = traktClients.get(profileId);
  if (!client) {
    const generation = generationOf(profileId);
    client = await TraktClient.create(prisma, profileId);
    if (generationOf(profileId) === generation) traktClients.set(profileId, client);
  }
  return client;
};

// Profiles already alerted for a Trakt sign-in that can't be renewed, so the
// poll retrying every few minutes doesn't send one each time. Cleared when the
// token refreshes again or the profile reconnects. In memory: after a restart
// a still-broken sign-in alerts once more, which is no bad thing. A profile
// counts as alerted only once a channel took the alert; one whose send is in
// flight is held off separately, and a send that reached no channel leaves the
// next rejection free to try again.
const traktReconnectAlerted = new Set<string>();
const traktReconnectSending = new Set<string>();
// Profiles whose refresh token Trakt last refused: only signing in again
// helps. A stored expiry in the past is not this: the client renews an expired
// access token on its next request, so `/trakt/status` reports this instead
// (#1156). In memory: after a restart the next poll finds it again.
const traktSignInRejected = new Set<string>();

/** Trakt refused this profile's refresh token: syncing has stopped until it signs in again. */
export const traktNeedsReconnect = (profileId: string): boolean => traktSignInRejected.has(profileId);

setTraktRefreshListener({
  rejected: (profileId, logger) => {
    traktSignInRejected.add(profileId);
    if (traktReconnectAlerted.has(profileId) || traktReconnectSending.has(profileId)) return;
    traktReconnectSending.add(profileId);
    void (async () => {
      const profile = await prisma.profile.findUnique({ where: { id: profileId }, select: { name: true } });
      const delivered = await sendAdminAlert(traktSignInAlert(profile?.name ?? "a profile"), logger);
      if (delivered > 0) traktReconnectAlerted.add(profileId);
    })()
      .catch((error: unknown) => logger.warn({ error }, "Trakt sign-in alert could not be sent"))
      .finally(() => traktReconnectSending.delete(profileId));
  },
  refreshed: (profileId) => {
    traktSignInRejected.delete(profileId);
    traktReconnectAlerted.delete(profileId);
  },
});

/** Drops a cached client, after its profile reconnects or disconnects. No profile drops them all. */
export const resetTraktClient = (profileId?: string) => {
  if (profileId === undefined) {
    clientsGeneration++;
    traktClients.clear();
    traktReconnectAlerted.clear();
    traktSignInRejected.clear();
  } else {
    clientGenerations.set(profileId, (clientGenerations.get(profileId) ?? 0) + 1);
    traktClients.delete(profileId);
    traktReconnectAlerted.delete(profileId);
    traktSignInRejected.delete(profileId);
  }
};

export const isTraktConfigured = (): boolean =>
  !!process.env.TRAKT_CLIENT_ID?.trim();

export const isTraktConnected = async (profileId: string): Promise<boolean> => {
  if (!isTraktConfigured()) return false;
  const token = await prisma.traktToken.findUnique({ where: { id: profileId } });
  return !!token;
};

/** Every profile with Trakt connected, for the scheduled poll. */
export const listTraktProfiles = async (): Promise<string[]> => {
  if (!isTraktConfigured()) return [];
  const rows = await prisma.traktToken.findMany({ select: { id: true }, orderBy: { updatedAt: "asc" } });
  return rows.map((row) => row.id);
};

/**
 * The profile whose Trakt connection its activity goes to: its own, if it has
 * connected one. Null otherwise, so one profile's watching never reaches
 * another's Trakt.
 */
const traktOwnerForProfile = async (profileId: string): Promise<string | null> =>
  (await isTraktConnected(profileId)) ? profileId : null;

export type TraktScrobbleAction = "start" | "pause" | "stop";

export type TraktScrobbleParams = {
  type: "movie" | "episode";
  imdbId: string;
  // Callers pass these straight through from a watch event, where they are
  // already optional; a missing field and an undefined one mean the same thing
  // to every reader of this, so the type says so.
  seriesImdbId?: string | null | undefined;
  season?: number | null | undefined;
  episode?: number | null | undefined;
  progress: number;
  /** Whose play this is. It goes to that profile's own Trakt, if connected. */
  profileId: string;
};

/**
 * Pushes a live playback transition to Trakt, mirroring what Trakt's own
 * apps/plugins do. Best-effort: never throws, returns null on any failure
 * or when Trakt isn't connected. On "stop", a non-null return is the Trakt
 * history id created for the watch (only when progress crossed Trakt's own
 * completion threshold).
 */
export const pushTraktScrobble = async (
  action: TraktScrobbleAction,
  params: TraktScrobbleParams,
  logger: FastifyRequest["log"]
): Promise<bigint | null> => {
  if (params.type === "episode" && (params.season == null || params.episode == null)) return null;
  // A title Trakt has no id for (an anime catalog's) stays off Trakt.
  const ids = externalIdsFor(params.type === "movie" ? params.imdbId : (params.seriesImdbId ?? params.imdbId), TRAKT_ID_SOURCES);
  if (!ids) return null;
  const owner = await traktOwnerForProfile(params.profileId);
  if (!owner) return null;

  try {
    const client = await getTraktClient(owner);
    const progress = Math.max(0, Math.min(100, Math.round(params.progress)));

    const payload: TraktScrobblePayload =
      params.type === "movie"
        ? { movie: { ids }, progress }
        : {
            show: { ids },
            episode: { season: params.season as number, number: params.episode as number },
            progress
          };

    const response =
      action === "start"
        ? await client.scrobbleStart(payload, logger)
        : action === "pause"
          ? await client.scrobblePause(payload, logger)
          : await client.scrobbleStop(payload, logger);

    return response.id != null ? BigInt(response.id) : null;
  } catch (error) {
    logger.warn({ error, action }, "Trakt scrobble push failed");
    return null;
  }
};

/**
 * How far in the past a watch can be and still go to Trakt as a scrobble.
 * A scrobble is dated by Trakt to the moment it arrives, which is right for a
 * play that just ended and wrong for one marked watched last week: that one
 * goes in through `/sync/history` with its own date instead.
 */
const SCROBBLE_RECENT_MS = 10 * 60 * 1000;

type WatchSyncParams = {
  type: "movie" | "episode";
  imdbId: string;
  seriesImdbId?: string | null | undefined;
  season?: number | null | undefined;
  episode?: number | null | undefined;
  profileId: string;
};

const isBackdated = (watchedAt: Date | null | undefined): watchedAt is Date =>
  !!watchedAt && Date.now() - watchedAt.getTime() > SCROBBLE_RECENT_MS;

/**
 * The Trakt side of recording an older watch — marked watched with a past
 * date, or a play put back by an Undo — queued inside the transaction that
 * records it (lib/trakt-outbox.ts): it goes to `/sync/history` with its own
 * `watched_at`, so Trakt keeps the date, and is retried until Trakt has it.
 * Being in the same transaction, an unmark that follows always finds it, and
 * a mark that couldn't queue it isn't recorded either. Answers whether it
 * queued; pass that to syncWatchEventToTrakt once the transaction committed.
 *
 * That endpoint returns no history ids, so the row stays unlinked until the
 * next poll links it: the play's activity moves Trakt's last_activities, which
 * has the poll walk the history, and the entry it finds there has this row's
 * timestamp (the same day at the least), which is how the poll adopts an
 * unlinked row rather than adding a second one.
 */
export const queueBackdatedTraktAdd = (
  tx: Prisma.TransactionClient,
  watchEvent: { id: string; traktHistoryId: bigint | null; watchedAt?: Date | null | undefined },
  params: WatchSyncParams
): Promise<boolean> => {
  const watchedAt = watchEvent.watchedAt;
  if (watchEvent.traktHistoryId != null || !isBackdated(watchedAt) || !isTraktConfigured()) return Promise.resolve(false);
  return queueTraktHistoryAdd(tx, { ...params, watchEventId: watchEvent.id, watchedAt });
};

/**
 * Pushes a completed watch to Trakt's history (if not already synced), once
 * the transaction that recorded it has committed.
 *
 * A play that just ended goes as a scrobble, as Trakt's own apps send one,
 * and the history id the scrobble returns is stored on the row, so a later
 * pollTraktHistory() run recognizes it and doesn't import it as a duplicate.
 * That part is fire-and-forget.
 *
 * An older one was queued with the watch (queueBackdatedTraktAdd); this sends
 * the queue.
 */
export const syncWatchEventToTrakt = (
  watchEvent: { id: string; traktHistoryId: bigint | null; watchedAt?: Date | null | undefined },
  params: WatchSyncParams,
  logger: FastifyRequest["log"],
  traktQueued = false
): void => {
  if (watchEvent.traktHistoryId != null) return;

  if (isBackdated(watchEvent.watchedAt)) {
    if (traktQueued) void drainTraktOutbox(params.profileId, logger);
    return;
  }

  void (async () => {
    const historyId = await pushTraktScrobble("stop", { ...params, progress: 100 }, logger);
    if (historyId == null) return;
    try {
      await prisma.watchEvent.update({ where: { id: watchEvent.id }, data: { traktHistoryId: historyId } });
    } catch (error) {
      logger.warn({ error }, "Failed to persist Trakt history id on watch event");
    }
  })();
};

/**
 * Queues deleted watches' plays to come off Trakt's history, inside the
 * transaction that deletes them, so a play removed here doesn't come back with
 * the next full import (lib/trakt-outbox.ts). Pass the deleted rows; then call
 * sendTraktRemovals once the transaction has committed. A no-op when the
 * profile hasn't connected Trakt.
 */
export const queueTraktHistoryRemovals = (
  tx: Prisma.TransactionClient,
  profileId: string,
  rows: { id: string; traktHistoryId: bigint | null }[]
): Promise<boolean> => (isTraktConfigured() ? queueTraktRemovals(tx, profileId, rows) : Promise.resolve(false));

/** Sends what queueTraktHistoryRemovals queued, in the background. Never throws. */
export const sendTraktRemovals = (profileId: string, queued: boolean, logger: FastifyRequest["log"]): void => {
  if (queued) void drainTraktOutbox(profileId, logger);
};

export type WatchlistItemRef = { type: "movie" | "series"; imdbId: string };

const toTraktWatchlistPayload = (item: WatchlistItemRef): TraktWatchlistMutationPayload | null => {
  const ids = externalIdsFor(item.imdbId, TRAKT_ID_SOURCES);
  if (!ids) return null;
  return item.type === "movie" ? { movies: [{ ids }] } : { shows: [{ ids }] };
};

/**
 * Best-effort: pushes a single watchlist add/remove to Trakt. Never throws,
 * no-ops when Trakt isn't connected.
 */
export const pushTraktWatchlistChange = async (
  action: "add" | "remove",
  item: WatchlistItemRef,
  logger: FastifyRequest["log"],
  profileId: string
): Promise<void> => {
  const payload = toTraktWatchlistPayload(item);
  if (!payload) return;
  const owner = await traktOwnerForProfile(profileId);
  if (!owner) return;

  try {
    const client = await getTraktClient(owner);
    if (action === "add") {
      await client.addToWatchlist(payload, logger);
    } else {
      await client.removeFromWatchlist(payload, logger);
    }
  } catch (error) {
    logger.warn({ error, action, item }, "Trakt watchlist push failed");
  }
};

/**
 * Whether a removal on Trakt removes the item locally too.
 *
 * On by default: the watchlist is a two-way sync, and one where adds travel
 * both ways but removals only one reads as broken — clear a title on Trakt, or
 * let Trakt clear it because it was watched, and it sat here indefinitely.
 *
 * What makes that safe is the guard in `syncTraktWatchlist`, not this switch: a
 * Trakt watchlist that has gone entirely empty is treated as a fault and never
 * mirrored, so a broken or reset account cannot empty the local one.
 *
 * `TRAKT_WATCHLIST_MIRROR_DELETES=false` makes Trakt add-only again, for anyone
 * who wants nothing to leave their library on a third party's say-so. Read per
 * sync rather than once at import, so a test can flip it.
 */
const mirrorDeletesEnabled = () => parseBool(process.env.TRAKT_WATCHLIST_MIRROR_DELETES, true);

const watchlistSnapshotKey = (item: WatchlistItemRef) => `${item.type}:${item.imdbId}`;

const readWatchlistSnapshot = async (owner: string): Promise<Set<string> | null> => {
  const row = await prisma.kV.findUnique({ where: { key: connectionKvKey(TRAKT_WATCHLIST_SNAPSHOT_KEY, owner) } });
  if (!row) return null;
  try {
    return new Set(JSON.parse(row.value) as string[]);
  } catch {
    return null;
  }
};

const writeWatchlistSnapshot = async (owner: string, keys: Set<string>): Promise<void> => {
  const value = JSON.stringify([...keys]);
  const key = connectionKvKey(TRAKT_WATCHLIST_SNAPSHOT_KEY, owner);
  await prisma.kV.upsert({
    where: { key },
    create: { key, value, updatedAt: new Date() },
    update: { value, updatedAt: new Date() },
  });
};

/**
 * Reconciliation between Trakt's watchlist and the local default watchlist.
 * Items present on Trakt but missing locally are added. Local items that were
 * never confirmed on Trakt (e.g. a push that failed at add-time) are retried
 * instead of deleted, so a transient failure can't silently drop an item.
 *
 * Items that disappeared from Trakt since the last sync are only removed
 * locally too, unless TRAKT_WATCHLIST_MIRROR_DELETES is off; then they are kept
 * and counted in `keptLocally`.
 */
export const syncTraktWatchlist = async (
  logger: FastifyRequest["log"],
  profileId: string
): Promise<{
  addedLocally: number;
  removedLocally: number;
  keptLocally: number;
  pushedToTrakt: number;
}> => {
  const owner = await traktOwnerForProfile(profileId);
  if (!owner) {
    return { addedLocally: 0, removedLocally: 0, keptLocally: 0, pushedToTrakt: 0 };
  }

  const client = await getTraktClient(owner);
  const [watchlistMovies, watchlistShows] = await Promise.all([
    client.fetchWatchlistMovies(logger),
    client.fetchWatchlistShows(logger),
  ]);

  const previousSnapshot = await readWatchlistSnapshot(owner);

  const watchlist = await getDefaultWatchlist(profileId);
  const localItems = await prisma.listItem.findMany({ where: { listId: watchlist.id } });
  const localByKey = new Map(localItems.map((item) => [`${item.type}:${item.imdbId}`, item]));

  // Trakt names each title by its IMDb and TMDB ids, and a local row can be keyed by either
  // (`tmdb:603` for a title added without an IMDb id). Each Trakt item takes the key of the
  // local row it matches, else its IMDb id, else `tmdb:<id>`. Matching on the IMDb id alone
  // pushed every `tmdb:` row back to Trakt as an unconfirmed add and inserted Trakt's copy as a
  // second row, which no removal could clear (#1525).
  const traktItems: WatchlistItemRef[] = [];
  const duplicateRows: (typeof localItems)[number][] = [];
  const takeTraktItem = (type: "movie" | "series", ids: { imdb?: string | null; tmdb?: number | null } | undefined) => {
    const candidates = [ids?.imdb, ids?.tmdb != null ? `tmdb:${ids.tmdb}` : null]
      .map((id) => normalizeContentId(id))
      .filter((id): id is string => !!id);
    if (candidates.length === 0) return;
    const matching = candidates.filter((id) => localByKey.has(`${type}:${id}`));
    // The same title saved under both ids by an earlier sync: keep one row.
    for (const extra of matching.slice(1)) duplicateRows.push(localByKey.get(`${type}:${extra}`)!);
    traktItems.push({ type, imdbId: matching[0] ?? candidates[0]! });
  };
  for (const entry of watchlistMovies) takeTraktItem("movie", entry.movie?.ids);
  for (const entry of watchlistShows) takeTraktItem("series", entry.show?.ids);
  const traktKeys = new Set(traktItems.map(watchlistSnapshotKey));

  // Keys that were on Trakt and locally last sync, are still on Trakt now, but
  // are no longer present locally: a local removal whose push to Trakt must
  // have failed. Without this check, the loop below would treat them as new
  // Trakt-side adds and silently resurrect the item the user just removed.
  const pendingRemovalRetryKeys = previousSnapshot
    ? new Set([...previousSnapshot].filter((key) => traktKeys.has(key) && !localByKey.has(key)))
    : new Set<string>();

  // A Trakt watchlist that has gone *entirely* empty since the last sync is far
  // more likely to be a service that broke, an account that was reset, or a
  // token now pointing somewhere else than a user who deliberately cleared
  // every item. Errors can't reach this point (the client throws on any
  // non-2xx), but a healthy-looking 200 carrying `[]` can — and honouring it
  // would empty the local watchlist too. Refuse the whole deletion pass in that
  // case, whatever TRAKT_WATCHLIST_MIRROR_DELETES says.
  const traktWentEmpty = traktKeys.size === 0 && !!previousSnapshot && previousSnapshot.size > 0;
  if (traktWentEmpty) {
    logger.warn(
      { previouslyOnTrakt: previousSnapshot.size },
      "Trakt returned an empty watchlist where it previously had items — skipping mirror deletions"
    );
  }
  const mirrorDeletes = mirrorDeletesEnabled() && !traktWentEmpty;

  let addedLocally = 0;
  let removedLocally = 0;
  let keptLocally = 0;
  let pushedToTrakt = 0;

  for (const row of duplicateRows) {
    await prisma.listItem.delete({
      where: { listId_type_imdbId: { listId: row.listId, type: row.type, imdbId: row.imdbId } },
    });
    localByKey.delete(`${row.type}:${row.imdbId}`);
    removedLocally += 1;
  }

  for (const item of traktItems) {
    const key = watchlistSnapshotKey(item);
    if (localByKey.has(key)) continue;

    if (pendingRemovalRetryKeys.has(key)) {
      await pushTraktWatchlistChange("remove", item, logger, profileId);
      pushedToTrakt += 1;
      continue;
    }

    const itemType = item.type === "movie" ? ItemType.movie : ItemType.series;
    await prisma.item.upsert({
      where: { type_imdbId: { type: itemType, imdbId: item.imdbId } },
      create: { type: itemType, imdbId: item.imdbId },
      update: {},
    });

    try {
      await prisma.listItem.create({
        data: { listId: watchlist.id, type: item.type as ListItemType, imdbId: item.imdbId },
      });
      addedLocally += 1;
    } catch (error) {
      if (!isUniqueConstraintError(error)) throw error;
    }
  }

  // Items kept locally despite being gone from Trakt. They are written into the
  // snapshot alongside the live Trakt keys so the next run still classifies them
  // as "was on Trakt, isn't now" and keeps them again. Leaving them out would
  // make the next run read them as a local add that never reached Trakt and
  // push them straight back up — resurrecting on Trakt exactly what the user
  // removed there.
  const keptKeys = new Set<string>();

  if (previousSnapshot) {
    for (const [key, item] of localByKey) {
      if (traktKeys.has(key)) continue;

      if (previousSnapshot.has(key)) {
        if (!mirrorDeletes) {
          keptKeys.add(key);
          keptLocally += 1;
          continue;
        }
        await prisma.listItem.delete({
          where: { listId_type_imdbId: { listId: item.listId, type: item.type, imdbId: item.imdbId } },
        });
        removedLocally += 1;
      } else {
        await pushTraktWatchlistChange(
          "add",
          { type: item.type as "movie" | "series", imdbId: item.imdbId },
          logger,
          profileId
        );
        pushedToTrakt += 1;
      }
    }
  }

  await writeWatchlistSnapshot(owner, new Set([...traktKeys, ...keptKeys]));

  return { addedLocally, removedLocally, keptLocally, pushedToTrakt };
};

/**
 * TRAKT_HISTORY_BACKFILLED_AT_KEY is set once the account's full history has been imported at least once.
 *
 * Separate from the watermark above because the two answer different
 * questions. An install that has been polling since before backfills existed
 * has a watermark — it just never covered anything before it — so the
 * watermark alone can't distinguish "up to date" from "up to date since the
 * week it was connected". Absent marker means the history was never imported
 * in full, whatever the watermark says, and the next poll fixes that.
 */
const hasCompletedBackfill = async (owner: string): Promise<boolean> => {
  const row = await prisma.kV.findUnique({ where: { key: connectionKvKey(TRAKT_HISTORY_BACKFILLED_AT_KEY, owner) } });
  if (!row) return false;
  const partial = readPartialBackfill(row.value);
  // A backfill the page cap cut short counts as done while the cap is where it
  // was: walking the same pages again would stop at the same play, every
  // poll, at a thousand requests a time. Raising TRAKT_BACKFILL_MAX_PAGES
  // makes the next poll try again with room to reach the rest.
  return partial === null || partial.maxPages >= TRAKT_BACKFILL_MAX_PAGES;
};

/**
 * The marker a cut-short backfill leaves: when, and under what page cap. A
 * complete one is a bare timestamp, as it always was.
 */
type PartialBackfill = { partial: true; at: string; maxPages: number };

const readPartialBackfill = (value: string): PartialBackfill | null => {
  if (!value.startsWith("{")) return null;
  try {
    const parsed = JSON.parse(value) as Partial<PartialBackfill>;
    return parsed.partial === true && typeof parsed.maxPages === "number" ? (parsed as PartialBackfill) : null;
  } catch {
    return null;
  }
};

/**
 * When the account's movie and episode history last changed, as Trakt reports
 * it. A play added in another app with a date in the past moves these, though
 * its `watched_at` is older than any watermark — which is how the poll knows
 * there is something its window can't see.
 */
type HistoryActivities = {
  movies: string | null;
  episodes: string | null;
  /** The account's total plays when these were read (`/users/me/stats`), when known. */
  moviePlays?: number | null;
  episodePlays?: number | null;
};

const toHistoryActivities = (raw: TraktLastActivities | null | undefined): HistoryActivities | null => {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  const at = (value: unknown) => (typeof value === "string" && !Number.isNaN(Date.parse(value)) ? value : null);
  const activities = { movies: at(raw.movies?.watched_at), episodes: at(raw.episodes?.watched_at) };
  return activities.movies || activities.episodes ? activities : null;
};

const storedPlays = (value: unknown): number | null =>
  typeof value === "number" && Number.isFinite(value) && value >= 0 ? value : null;

const readStoredActivities = async (owner: string): Promise<HistoryActivities | null> => {
  const row = await prisma.kV.findUnique({ where: { key: connectionKvKey(TRAKT_LAST_ACTIVITIES_KEY, owner) } });
  if (!row) return null;
  try {
    const parsed = JSON.parse(row.value) as {
      movies?: unknown;
      episodes?: unknown;
      moviePlays?: unknown;
      episodePlays?: unknown;
    };
    const activities = toHistoryActivities({
      movies: { watched_at: parsed?.movies as string | null },
      episodes: { watched_at: parsed?.episodes as string | null },
    });
    return activities
      ? { ...activities, moviePlays: storedPlays(parsed?.moviePlays), episodePlays: storedPlays(parsed?.episodePlays) }
      : null;
  } catch {
    return null;
  }
};

const activityAdvanced = (previous: string | null | undefined, current: string | null | undefined): boolean =>
  !!previous && !!current && Date.parse(current) > Date.parse(previous);

/**
 * Whether the history moved since `previous` in a way these entries don't
 * account for: its activity time advanced, yet nothing here was watched after
 * the last change already seen. A play just finished (here or in any Trakt
 * app) is dated around its own activity, so it explains the change; a play
 * added with a past date, or a removal, doesn't.
 */
const changedOutsideWindow = (
  previous: string | null,
  current: string | null,
  entries: { watched_at?: string }[]
): boolean => {
  if (!activityAdvanced(previous, current)) return false;
  const since = Date.parse(previous!);
  return !entries.some((entry) => entry.watched_at !== undefined && Date.parse(entry.watched_at) > since);
};

/** The entries watched after `previous` — plays the last poll can't have seen. */
const playsSince = (previous: string | null, entries: { watched_at?: string }[]): number => {
  if (!previous) return 0;
  const since = Date.parse(previous);
  return entries.filter((entry) => entry.watched_at !== undefined && Date.parse(entry.watched_at) > since).length;
};

/**
 * Whether the account gained more plays than the window shows as new: a play
 * added with a past date landed beside a live one, which explained the
 * activity change on its own. Only growth counts — the walk it triggers can
 * only bring plays in — and a play count that lags (Trakt caches stats) reads
 * low, so it never triggers one by mistake.
 */
export const gainedUnseenPlays = (
  previousPlays: number | null | undefined,
  currentPlays: number | null | undefined,
  newInWindow: number
): boolean =>
  typeof previousPlays === "number" && typeof currentPlays === "number" && currentPlays - previousPlays > newInWindow;

/**
 * History a capped walk didn't reach, per kind, for later polls to carry on
 * through (#1411, #1412). Trakt answers newest-first, so a walk the page cap
 * stops leaves everything between its lower bound and the oldest play it read
 * unread: that range is kept here, and each poll reads the next stretch of it,
 * until none is left.
 *
 * `startAt` null is "from the beginning", as a capped reconcile of the whole
 * history leaves. `page` is where to carry on within the range when a whole
 * stretch of plays shared one time (a season marked watched at once in
 * another app) and the range couldn't shrink by time.
 */
type HistoryGap = { startAt: string | null; endAt: string; page: number };
type HistoryBacklog = { movies?: HistoryGap | undefined; episodes?: HistoryGap | undefined };

const isGap = (value: unknown): value is HistoryGap => {
  if (!value || typeof value !== "object") return false;
  const gap = value as Partial<HistoryGap>;
  return (
    typeof gap.endAt === "string" &&
    !Number.isNaN(Date.parse(gap.endAt)) &&
    (gap.startAt === null || (typeof gap.startAt === "string" && !Number.isNaN(Date.parse(gap.startAt)))) &&
    typeof gap.page === "number" &&
    Number.isInteger(gap.page) &&
    gap.page >= 1
  );
};

const readBacklog = async (owner: string): Promise<HistoryBacklog> => {
  const row = await prisma.kV.findUnique({ where: { key: connectionKvKey(TRAKT_HISTORY_BACKLOG_KEY, owner) } });
  if (!row) return {};
  try {
    const parsed = JSON.parse(row.value) as Record<string, unknown>;
    const backlog: HistoryBacklog = {};
    if (isGap(parsed.movies)) backlog.movies = parsed.movies;
    if (isGap(parsed.episodes)) backlog.episodes = parsed.episodes;
    return backlog;
  } catch {
    return {};
  }
};

/**
 * What is left of a range after a walk through it that the page cap stopped:
 * everything up to the oldest play read. It ends a second after that play
 * (Trakt keeps whole seconds), so plays sharing its time that the cap cut off
 * are read whether Trakt's `end_at` includes its bound or not; reading the
 * ones already in again is a no-op, by history id. When that wouldn't make the
 * range any shorter — every play read shared one time — the range stays and
 * the next walk starts past the pages read instead, so it always moves on.
 */
const remainingGap = (
  range: { startAt: string | null; endAt: string | null; page: number },
  pagesRead: number,
  items: { watched_at?: string }[]
): HistoryGap | null => {
  const oldest = items
    .map((entry) => (entry.watched_at ? Date.parse(entry.watched_at) : NaN))
    .filter((time) => !Number.isNaN(time))
    .reduce<number | null>((min, time) => (min === null || time < min ? time : min), null);
  if (oldest === null) return range.endAt ? { startAt: range.startAt, endAt: range.endAt, page: range.page + pagesRead } : null;
  const endAt = oldest + 1000;
  if (range.endAt === null || endAt < Date.parse(range.endAt)) {
    return { startAt: range.startAt, endAt: new Date(endAt).toISOString(), page: 1 };
  }
  return { startAt: range.startAt, endAt: range.endAt, page: range.page + pagesRead };
};

/** History entries with each Trakt play once, the first kept. */
const uniquePlays = <T extends { id?: number }>(entries: T[]): T[] => {
  const seen = new Set<number>();
  return entries.filter((entry) => entry.id == null || (!seen.has(entry.id) && !!seen.add(entry.id)));
};

/** Two unread ranges as one, covering both: re-reading what lies between is a no-op, by history id. */
const mergeGaps = (a: HistoryGap | undefined, b: HistoryGap | null): HistoryGap | undefined => {
  if (!b) return a;
  if (!a) return b;
  const startAt =
    a.startAt === null || b.startAt === null ? null : Date.parse(a.startAt) < Date.parse(b.startAt) ? a.startAt : b.startAt;
  const endAt = Date.parse(a.endAt) > Date.parse(b.endAt) ? a.endAt : b.endAt;
  return { startAt, endAt, page: 1 };
};

/**
 * Where the next history poll starts, or `null` for "no lower bound — import
 * everything Trakt has".
 *
 * A missing or unreadable watermark means this install has never successfully
 * imported history, so the only safe answer is the whole account. The previous
 * 7-day default quietly made the first sync a *window*: everything watched
 * before that week never arrived, and because the poll then wrote a watermark,
 * no later run ever went back for it — leaving a library that looks like it
 * only ever contained the last month.
 */
const getTraktPollStartAt = async (owner: string): Promise<Date | null> => {
  const kvValue = await prisma.kV.findUnique({ where: { key: connectionKvKey(TRAKT_LAST_POLLED_AT_KEY, owner) } });

  if (!kvValue) return null;

  const parsed = new Date(kvValue.value);
  if (Number.isNaN(parsed.getTime())) return null;

  return parsed;
};

type HistoryPoll = ReturnType<typeof pollTraktHistoryOnce>;
/** Each profile's running poll, and the one waiting for it (with whether it will read everything). */
const pollsInFlight = new Map<string, { settled: Promise<unknown>; waiting: { full: boolean; run: HistoryPoll } | null }>();

/**
 * Imports Trakt play history into watch events: pollTraktHistoryOnce, below.
 *
 * One poll of a profile at a time: a "Sync now" or an import beside the
 * scheduled poll waits for it. Each reads and writes the watermark and the
 * backlog, and two at once could have the one that finished last overwrite
 * a stretch the other left for later with its own older view.
 *
 * At most one waits: it starts after every request that joins it, so it answers
 * them all, and it reads everything if any of them asked for that. Without the
 * limit one profile could queue hours of full backfills, and the scheduled poll
 * of every other profile waits its turn behind them.
 */
export const pollTraktHistory = (
  logger: FastifyRequest["log"],
  profileId: string,
  options: { full?: boolean } = {}
): HistoryPoll => {
  const start = (full: boolean): HistoryPoll => {
    const run = pollTraktHistoryOnce(logger, profileId, { full });
    const current = {
      settled: run.then(
        () => undefined,
        () => undefined
      ),
      waiting: null,
    };
    pollsInFlight.set(profileId, current);
    void current.settled.then(() => {
      // Kept while one waits, which replaces it as it starts.
      if (pollsInFlight.get(profileId) === current && !current.waiting) pollsInFlight.delete(profileId);
    });
    return run;
  };

  const running = pollsInFlight.get(profileId);
  if (!running) return start(options.full === true);
  if (running.waiting) {
    running.waiting.full ||= options.full === true;
    return running.waiting.run;
  }
  const waiting = { full: options.full === true, run: null as unknown as HistoryPoll };
  waiting.run = running.settled.then(() => start(waiting.full));
  running.waiting = waiting;
  return waiting.run;
};

/**
 * Imports Trakt play history into watch events.
 *
 * Incremental by default (from the last successful poll), but runs as a
 * complete backfill whenever this install has never imported the full history
 * — including installs upgraded from the version that only ever fetched a
 * 7-day window, which heal on their next poll without anyone having to know
 * that's what they need. Pass `{ full: true }` to force one regardless.
 */
const pollTraktHistoryOnce = async (
  logger: FastifyRequest["log"],
  profileId: string,
  options: { full?: boolean } = {}
) => {
  // Disconnecting Trakt is a supported ending, not a fault. Without this the
  // scheduled poll keeps running against a token that no longer exists, throws
  // every interval, and files a recurring failure in Settings → Sync Status —
  // so leaving Trakt looks like something broke. Every other Trakt entry point
  // in this file already checks first.
  const owner = await traktOwnerForProfile(profileId);
  if (!owner) {
    return {
      since: null,
      fullBackfill: false,
      truncated: false,
      backlog: false,
      polledAt: new Date().toISOString(),
      importedWatchEvents: { movies: 0, episodes: 0 },
      updatedSeriesProgress: 0,
    };
  }

  // Queued changes first (lib/trakt-outbox.ts): a play waiting to come off
  // Trakt is gone by the time the history is read, if Trakt lets it go.
  await drainTraktOutbox(owner, logger);

  // The sign-in this poll reads, pinned before its client is taken: a sign-in
  // replaced meanwhile resets the client, and is caught below.
  const readConnectedAt = async () =>
    (await prisma.traktToken.findUnique({ where: { id: owner }, select: { connectedAt: true } }))?.connectedAt ?? null;
  const connectedAt = await readConnectedAt();
  // A client cached from an earlier sign-in, before the reconnect's reset ran,
  // is built again from this one.
  const sameSignIn = (c: TraktClient) => (c.connectedAt?.getTime() ?? null) === (connectedAt?.getTime() ?? null);
  let client = await getTraktClient(owner);
  if (!sameSignIn(client)) {
    resetTraktClient(owner);
    client = await getTraktClient(owner);
  }
  const pollStartAt =
    options.full || !(await hasCompletedBackfill(owner)) ? null : await getTraktPollStartAt(owner);
  const lastPolledKey = connectionKvKey(TRAKT_LAST_POLLED_AT_KEY, owner);
  const backfilledKey = connectionKvKey(TRAKT_HISTORY_BACKFILLED_AT_KEY, owner);
  const pollCompletedAt = new Date();
  const pollStartAtIso = pollStartAt?.toISOString();
  const isBackfill = pollStartAtIso === undefined;

  if (isBackfill) {
    logger.info("Trakt history poll running as a full backfill — importing the account's entire history");
  }

  // Read before the history, so a change landing while the walk runs is
  // still news to the next poll. Best-effort: without it the poll is the
  // plain watermark window it always was.
  const activities = toHistoryActivities(
    await client.fetchLastActivities(logger).catch((error: unknown) => {
      logger.warn({ error }, "Trakt last_activities unavailable; polling the watermark window only");
      return null;
    })
  );
  const previousActivities = isBackfill ? null : await readStoredActivities(owner);

  const [movieFetch, episodeFetch] = await Promise.all([
    client.fetchMovieHistory(logger, pollStartAtIso),
    client.fetchEpisodeHistory(logger, pollStartAtIso),
  ]);
  let movieHistory = movieFetch.items;
  let episodeHistory = episodeFetch.items;
  const windowTruncated = movieFetch.truncated || episodeFetch.truncated;

  // What this poll leaves unread, per kind, for the next one (#1411, #1412).
  // A window the page cap stopped leaves the stretch between the watermark and
  // the oldest play it reached; the watermark itself moves on regardless.
  const backlog: HistoryBacklog = isBackfill ? {} : await readBacklog(owner);
  const nextBacklog: HistoryBacklog = {};
  if (!isBackfill) {
    const window = { startAt: pollStartAtIso ?? null, endAt: null, page: 1 };
    if (movieFetch.truncated) {
      nextBacklog.movies = remainingGap(window, TRAKT_BACKFILL_MAX_PAGES, movieFetch.items) ?? undefined;
    }
    if (episodeFetch.truncated) {
      nextBacklog.episodes = remainingGap(window, TRAKT_BACKFILL_MAX_PAGES, episodeFetch.items) ?? undefined;
    }
  }

  // The next stretch of what earlier polls left unread, under the backfill
  // cap, newest first. Read through, it's done; stopped again, what is left of
  // it waits for the next poll — always less, so the backlog runs out.
  const readBacklogStretch = async <T extends { watched_at?: string }>(
    gap: HistoryGap | undefined,
    read: (gap: HistoryGap) => Promise<TraktHistoryPage<T>>
  ): Promise<{ items: T[]; truncated: boolean; left: HistoryGap | null } | null> => {
    if (!gap) return null;
    const stretch = await read(gap);
    return {
      items: stretch.items,
      truncated: stretch.truncated,
      left: stretch.truncated ? remainingGap(gap, TRAKT_BACKFILL_MAX_PAGES, stretch.items) : null,
    };
  };
  const [movieStretch, episodeStretch] = await Promise.all([
    readBacklogStretch(backlog.movies, (gap) =>
      client.fetchHistoryRange("movies", logger, { startAt: gap.startAt, endAt: gap.endAt, firstPage: gap.page })
    ),
    readBacklogStretch(backlog.episodes, (gap) =>
      client.fetchHistoryRange("episodes", logger, { startAt: gap.startAt, endAt: gap.endAt, firstPage: gap.page })
    ),
  ]);
  // Read with the window, so a backlog of plays explains the activity they
  // moved, rather than looking like a change outside the window.
  if (movieStretch) {
    movieHistory = [...movieHistory, ...movieStretch.items];
    nextBacklog.movies = mergeGaps(nextBacklog.movies, movieStretch.left);
  }
  if (episodeStretch) {
    episodeHistory = [...episodeHistory, ...episodeStretch.items];
    nextBacklog.episodes = mergeGaps(nextBacklog.episodes, episodeStretch.left);
  }
  if (backlog.movies || backlog.episodes) {
    logger.info(
      {
        movies: backlog.movies ? (nextBacklog.movies ? "continues" : "done") : undefined,
        episodes: backlog.episodes ? (nextBacklog.episodes ? "continues" : "done") : undefined,
      },
      "Trakt history poll carried on through history an earlier capped walk didn't reach"
    );
  }
  // A play added on Trakt with a date before the watermark — "watched last
  // week", a whole season marked in another app — is outside the window, which
  // filters on `watched_at`. Trakt's activity time still moves for it, so when
  // that moved and nothing in the window was watched since the last change
  // seen, the change is somewhere further back: walk the whole history for that
  // kind (under the backfill cap) and let the history-id dedup below skip what
  // is already here. Only then, so a quiet account costs one extra request a
  // poll and a live play costs none.
  //
  // A live play beside a backdated one explains the activity change by itself,
  // so when the activity moved the account's play totals are read too: more
  // new plays than the window shows means one landed outside it.
  const historyMoved =
    !!activities &&
    (!previousActivities ||
      activityAdvanced(previousActivities.movies, activities.movies) ||
      activityAdvanced(previousActivities.episodes, activities.episodes) ||
      previousActivities.moviePlays == null ||
      previousActivities.episodePlays == null);
  const playCounts: TraktPlayCounts | null = historyMoved
    ? await client.fetchPlayCounts(logger).catch((error: unknown) => {
        logger.warn({ error }, "Trakt stats unavailable; judging history changes by activity times only");
        return null;
      })
    : null;
  if (activities) {
    activities.moviePlays = playCounts?.movies ?? previousActivities?.moviePlays ?? null;
    activities.episodePlays = playCounts?.episodes ?? previousActivities?.episodePlays ?? null;
  }

  let widenMovies = false;
  let widenEpisodes = false;
  let wideTruncated = false;
  if (!isBackfill && !windowTruncated && previousActivities && activities) {
    widenMovies =
      changedOutsideWindow(previousActivities.movies, activities.movies, movieHistory) ||
      (activityAdvanced(previousActivities.movies, activities.movies) &&
        gainedUnseenPlays(
          previousActivities.moviePlays,
          playCounts?.movies,
          playsSince(previousActivities.movies, movieHistory)
        ));
    widenEpisodes =
      changedOutsideWindow(previousActivities.episodes, activities.episodes, episodeHistory) ||
      (activityAdvanced(previousActivities.episodes, activities.episodes) &&
        gainedUnseenPlays(
          previousActivities.episodePlays,
          playCounts?.episodes,
          playsSince(previousActivities.episodes, episodeHistory)
        ));
    if (widenMovies || widenEpisodes) {
      logger.info(
        { movies: widenMovies, episodes: widenEpisodes },
        "Trakt history changed outside the poll window; reconciling the full history"
      );
      const [wideMovies, wideEpisodes] = await Promise.all([
        widenMovies ? client.fetchMovieHistory(logger) : null,
        widenEpisodes ? client.fetchEpisodeHistory(logger) : null,
      ]);
      // The whole history, newest first, with what the backlog stretch read
      // beyond it; each play once.
      if (wideMovies) movieHistory = uniquePlays([...wideMovies.items, ...(movieStretch?.items ?? [])]);
      if (wideEpisodes) episodeHistory = uniquePlays([...wideEpisodes.items, ...(episodeStretch?.items ?? [])]);
      // Cut short, everything older than the oldest play it reached is still
      // unread: kept for the next polls to carry on through, rather than
      // recorded as reconciled with the backdated play perhaps never found.
      const whole = { startAt: null, endAt: null, page: 1 };
      if (wideMovies?.truncated) {
        nextBacklog.movies = mergeGaps(nextBacklog.movies, remainingGap(whole, TRAKT_BACKFILL_MAX_PAGES, wideMovies.items));
      }
      if (wideEpisodes?.truncated) {
        nextBacklog.episodes = mergeGaps(
          nextBacklog.episodes,
          remainingGap(whole, TRAKT_BACKFILL_MAX_PAGES, wideEpisodes.items)
        );
      }
      if (wideMovies?.truncated || wideEpisodes?.truncated) {
        wideTruncated = true;
        logger.warn(
          { maxPages: TRAKT_BACKFILL_MAX_PAGES },
          "Trakt history reconcile was cut short by TRAKT_BACKFILL_MAX_PAGES; the next polls carry on through the older history"
        );
      }
    }
    // Without play totals a backdated play beside a live one can't be told
    // apart, so an advanced activity that wasn't reconciled is not recorded as
    // seen: the next poll judges the same change again, with stats if Trakt
    // answers then.
    if (!playCounts) {
      if (!widenMovies && activityAdvanced(previousActivities.movies, activities.movies)) {
        activities.movies = previousActivities.movies;
      }
      if (!widenEpisodes && activityAdvanced(previousActivities.episodes, activities.episodes)) {
        activities.episodes = previousActivities.episodes;
      }
    }
  }

  // Only titles that gained a play here leave the watchlist, for a kind read
  // beyond its window (below).
  const onlyNewPlaysMovies = widenMovies || !!movieStretch;
  const onlyNewPlaysEpisodes = widenEpisodes || !!episodeStretch;
  const truncated = windowTruncated || wideTruncated || !!movieStretch?.truncated || !!episodeStretch?.truncated;
  const backlogLeft = !!(nextBacklog.movies || nextBacklog.episodes);

  // Plays on their way off this Trakt account, taken off it lately, or
  // unmarked after being sent there, aren't brought back in (lib/trakt-outbox.ts).
  // Read after the history, so a removal that finished while it was read is
  // still among them. Taken out of the run before anything counts or imports.
  // History read for a sign-in that has since been replaced belongs to the old
  // account: nothing of it is imported, and the next poll reads the new one.
  if (!sameSignIn(client) || ((await readConnectedAt())?.getTime() ?? null) !== (connectedAt?.getTime() ?? null)) {
    logger.info({ profileId: owner }, "Trakt sign-in changed during the history poll; nothing imported");
    return {
      since: pollStartAtIso ?? null,
      fullBackfill: false,
      truncated: false,
      backlog: false,
      polledAt: pollCompletedAt.toISOString(),
      importedWatchEvents: { movies: 0, episodes: 0 },
      updatedSeriesProgress: 0,
    };
  }
  const { skips } = await loadTraktImportSkips(owner, connectedAt);
  movieHistory = movieHistory.filter((entry) => !skips(entry, "movie"));
  episodeHistory = episodeHistory.filter((entry) => !skips(entry, "episode"));

  const importedWatchEvents = { movies: 0, episodes: 0 };
  const seriesProgressByImdb = new Map<string, SeriesProgressCandidate>();
  // One title upsert per item rather than per play. A backfill can carry
  // hundreds of plays of the same show, and each upsert is a database round
  // trip that writes the value already there.
  const upsertedTitles = new Set<string>();
  // Titles this run stored a new play for ("movie:tt…" / "series:tt…").
  const titlesWithNewPlays = new Set<string>();

  // How many plays this run carries for each item, counted before anything is
  // written. A row's aggregate play count may only be dropped when the backfill
  // is bringing at least that many individual plays in to replace it — see
  // reconcileExistingEvent.
  const playsInThisRun = new Map<string, number>();
  if (isBackfill) {
    for (const entry of movieHistory) {
      const imdbId = entry.movie?.ids?.imdb;
      if (!imdbId || !entry.watched_at) continue;
      const key = `movie:${imdbId}`;
      playsInThisRun.set(key, (playsInThisRun.get(key) ?? 0) + 1);
    }
    for (const entry of episodeHistory) {
      const seriesImdbId = entry.show?.ids?.imdb;
      const season = entry.episode?.season;
      const episode = entry.episode?.number;
      if (!seriesImdbId || !entry.watched_at || season === undefined || episode === undefined) continue;
      const key = `episode:${seriesImdbId}:${season}:${episode}`;
      playsInThisRun.set(key, (playsInThisRun.get(key) ?? 0) + 1);
    }
  }

  // Reconciles a history entry against the event already stored for it.
  //
  // Beyond stamping the Trakt id on a legacy row, a backfill has to undo the
  // aggregate play counts the watched-list import writes (one row carrying
  // every play of an item), since it is bringing those same plays in as
  // individual events and counting both would double them.
  //
  // Only when this run actually carries them all, though. `plays` also climbs
  // from local scrobbles, which reach Trakt best-effort and may never have
  // arrived — and a backfill can be cut short by its page cap. Dropping a row
  // to a single play on the strength of one matching history entry would throw
  // away every play the import cannot account for, so the count has to cover
  // the row before it is replaced.
  const reconcileExistingEvent = async (
    existingEvent: { id: string; traktHistoryId: bigint | null; plays: number },
    historyId: bigint | null,
    playsKey: string
  ) => {
    const data: { traktHistoryId?: bigint; plays?: number } = {};
    if (historyId && existingEvent.traktHistoryId == null) data.traktHistoryId = historyId;
    if (
      isBackfill &&
      existingEvent.traktHistoryId == null &&
      existingEvent.plays > 1 &&
      (playsInThisRun.get(playsKey) ?? 0) >= existingEvent.plays
    ) {
      data.plays = 1;
    }
    if (Object.keys(data).length === 0) return "stored" as const;
    // Stamping an id is conditional on the row still having none. Two polls of
    // one profile can overlap (a "Sync now" beside the scheduled one), and both
    // can pick the same unlinked same-day row for different history entries; an
    // unconditional write would let the second overwrite the first's id and
    // drop that entry for good. The loser is told, and stores its entry itself.
    try {
      const { count } = await prisma.watchEvent.updateMany({
        where: data.traktHistoryId ? { id: existingEvent.id, traktHistoryId: null } : { id: existingEvent.id },
        data,
      });
      // The row was stamped (or removed) since it was read.
      if (count === 0) return "taken" as const;
    } catch (error) {
      // This entry's id landed on another row meanwhile: it is stored.
      if (isUniqueConstraintError(error)) return "stored" as const;
      throw error;
    }
    return "stored" as const;
  };

  // The create the two loops below reach when the lookup found nothing, guarded
  // against another writer having filled that gap in between.
  //
  // Which uniqueness rejects it depends on the entry. One carrying a Trakt id is
  // keyed by `traktHistoryId` and sits outside `watchevent_dedup_key`, which is
  // partial on that column being null — so one history entry stays one row and a
  // same-day rewatch imports as the two plays it was. One without an id falls
  // under the dedup key like every other writer's rows do, and the row that beat
  // it there may carry any timestamp within the same UTC day.
  //
  // Either way the watch is now stored, which is what the import wanted. Re-read
  // and reconcile, so an overlapping "Sync now" costs nothing rather than a 500
  // that abandons the rest of the poll.
  const createOrReconcileEvent = async (
    data: Prisma.WatchEventUncheckedCreateInput,
    historyId: bigint | null,
    dedupKey: WatchEventDedupKey,
    playsKey: string
  ) => {
    try {
      await prisma.watchEvent.create({ data });
    } catch (error) {
      if (!isUniqueConstraintError(error)) throw error;
      const winner = historyId
        ? await prisma.watchEvent.findUnique({ where: { traktHistoryId: historyId } })
        : await prisma.watchEvent.findFirst({ where: watchEventDedupWhere(dedupKey) });
      if (winner) await reconcileExistingEvent(winner, historyId, playsKey);
    }
  };

  // The last place a history entry can already be stored: a row another writer
  // recorded for the same title on the same UTC day — a Plex webhook, a TV's
  // mark-watched, a Letterboxd import — that has no Trakt id yet. That is the
  // same watch, and creating a second row for it is how one evening used to show
  // up twice in history once Trakt was connected. Only rows without an id are
  // adopted, so a second Trakt entry on the same day (a real rewatch) still
  // finds nothing here and imports as its own play.
  // A row already linked to a different history entry is that entry's play,
  // never this one's — even at the same timestamp, which it can have once it was
  // adopted above. (Its own id was looked up first, by `findUnique`.)
  const unlinkedIf = (historyId: bigint | null) => (historyId ? { traktHistoryId: null } : {});

  const findSameDayUnlinked = (historyId: bigint | null, key: WatchEventDedupKey) =>
    historyId ? prisma.watchEvent.findFirst({ where: { ...watchEventDedupWhere(key), traktHistoryId: null } }) : null;

  for (const entry of movieHistory) {
    const imdbId = entry.movie?.ids?.imdb;
    const watchedAt = entry.watched_at;
    if (!imdbId || !watchedAt) continue;

    const watchedAtDate = new Date(watchedAt);
    const historyId = entry.id != null ? BigInt(entry.id) : null;
    const title = entry.movie?.title?.trim();
    if (title && !upsertedTitles.has(`movie:${imdbId}`)) {
      await prisma.item.upsert({
        where: { type_imdbId: { type: ItemType.movie, imdbId } },
        create: { type: ItemType.movie, imdbId, title },
        update: { title },
      });
      upsertedTitles.add(`movie:${imdbId}`);
    }

    // Each Trakt history entry represents exactly one play. Re-polling an
    // already-imported entry (e.g. overlapping windows) must be a no-op,
    // not increment plays again. Also fall back to matching a legacy row
    // (imported before traktHistoryId tracking existed, so its
    // traktHistoryId is still null) so it gets backfilled instead of
    // duplicated.
    const existingEvent =
      (historyId ? await prisma.watchEvent.findUnique({ where: { traktHistoryId: historyId } }) : null) ??
      (await prisma.watchEvent.findFirst({
        where: { profileId, type: "movie", imdbId, watchedAt: watchedAtDate, ...unlinkedIf(historyId) },
      })) ??
      (await findSameDayUnlinked(historyId, { profileId, type: "movie", imdbId, watchedAt: watchedAtDate }));

    if (!existingEvent || (await reconcileExistingEvent(existingEvent, historyId, `movie:${imdbId}`)) === "taken") {
      titlesWithNewPlays.add(`movie:${imdbId}`);
      await createOrReconcileEvent(
        { type: "movie", imdbId, watchedAt: watchedAtDate, plays: 1, traktHistoryId: historyId, profileId },
        historyId,
        { profileId, type: "movie", imdbId, watchedAt: watchedAtDate },
        `movie:${imdbId}`
      );
    }

    importedWatchEvents.movies += 1;
  }

  for (const entry of episodeHistory) {
    const seriesImdbId = entry.show?.ids?.imdb;
    const watchedAt = entry.watched_at;
    const season = entry.episode?.season;
    const episode = entry.episode?.number;

    if (!seriesImdbId || !watchedAt || season === undefined || episode === undefined) continue;

    const watchedAtDate = new Date(watchedAt);
    const historyId = entry.id != null ? BigInt(entry.id) : null;
    const seriesTitle = entry.show?.title?.trim();
    if (seriesTitle && !upsertedTitles.has(`series:${seriesImdbId}`)) {
      await prisma.item.upsert({
        where: { type_imdbId: { type: ItemType.series, imdbId: seriesImdbId } },
        create: { type: ItemType.series, imdbId: seriesImdbId, title: seriesTitle },
        update: { title: seriesTitle },
      });
      upsertedTitles.add(`series:${seriesImdbId}`);
    }

    // imdbId mirrors seriesImdbId for episode events, matching the convention
    // used by recordWatchEvent() for scrobbles from other sources (Plex,
    // Jellyfin, generic scrobble), so the same watch can't be double-counted
    // across import paths. Also fall back to matching a legacy row (imported
    // before traktHistoryId tracking existed) so it gets backfilled instead
    // of duplicated.
    const existingEvent =
      (historyId ? await prisma.watchEvent.findUnique({ where: { traktHistoryId: historyId } }) : null) ??
      (await prisma.watchEvent.findFirst({
        where: { profileId, type: "episode", seriesImdbId, season, episode, watchedAt: watchedAtDate, ...unlinkedIf(historyId) },
      })) ??
      (await findSameDayUnlinked(historyId, {
        profileId,
        type: "episode",
        imdbId: seriesImdbId,
        season,
        episode,
        watchedAt: watchedAtDate,
      }));

    if (
      !existingEvent ||
      (await reconcileExistingEvent(existingEvent, historyId, `episode:${seriesImdbId}:${season}:${episode}`)) ===
        "taken"
    ) {
      titlesWithNewPlays.add(`series:${seriesImdbId}`);
      await createOrReconcileEvent(
        {
          type: "episode",
          imdbId: seriesImdbId,
          seriesImdbId,
          season,
          episode,
          watchedAt: watchedAtDate,
          plays: 1,
          traktHistoryId: historyId,
          profileId,
        },
        historyId,
        { profileId, type: "episode", imdbId: seriesImdbId, season, episode, watchedAt: watchedAtDate },
        `episode:${seriesImdbId}:${season}:${episode}`
      );
    }

    const existing = seriesProgressByImdb.get(seriesImdbId);
    if (
      !existing ||
      watchedAtDate.getTime() > existing.lastWatchedAt.getTime() ||
      (watchedAtDate.getTime() === existing.lastWatchedAt.getTime() &&
        (season > existing.lastSeason ||
          (season === existing.lastSeason && episode > existing.lastEpisode)))
    ) {
      seriesProgressByImdb.set(seriesImdbId, {
        lastSeason: season,
        lastEpisode: episode,
        lastWatchedAt: watchedAtDate,
      });
    }

    importedWatchEvents.episodes += 1;
  }

  for (const [seriesImdbId, progress] of seriesProgressByImdb.entries()) {
    await upsertSeriesProgressIfNewer(profileId, seriesImdbId, progress);
  }

  // What was watched in another Trakt app comes off the watchlist here as it
  // would have had it been watched here. Imported lazily: that module pushes
  // its removals through this one.
  // A reconcile walks the whole history of a kind, and a title watched years
  // ago and re-added to the watchlist since must stay there: for a widened
  // kind only titles that gained a play in this run count.
  const watchedTitles = [
    ...movieHistory
      .map((entry) => entry.movie?.ids?.imdb)
      .filter((id): id is string => !!id && (!onlyNewPlaysMovies || titlesWithNewPlays.has(`movie:${id}`)))
      .map((imdbId) => ({ type: "movie" as const, imdbId })),
    ...[...seriesProgressByImdb.keys()]
      .filter((imdbId) => !onlyNewPlaysEpisodes || titlesWithNewPlays.has(`series:${imdbId}`))
      .map((imdbId) => ({ type: "series" as const, imdbId })),
  ];
  if (watchedTitles.length > 0) {
    const { removeWatchedFromWatchlist } = await import("./watchlist-watched.js");
    await removeWatchedFromWatchlist(profileId, watchedTitles, logger);
  }

  // Written only after every event above landed, so a run that throws part-way
  // is retried from the same point rather than skipped over — and written
  // together, so a backfill can never record its watermark while failing to
  // record that it was a backfill, which would leave the account looking
  // fully imported when it isn't.
  //
  // A walk the page cap cut short never arrived at its oldest plays (Trakt
  // answers newest-first). An incremental one still moves the watermark on,
  // and keeps the stretch it didn't reach in the backlog, which the next polls
  // read on through (#1412): holding the watermark instead had every poll read
  // the same newest pages again, and one that couldn't get past them never
  // would. A backfill records its watermark too, since everything newer than
  // its oldest play is in, but marks itself partial rather than complete.
  if (windowTruncated) {
    logger.warn(
      { fullBackfill: isBackfill, maxPages: TRAKT_BACKFILL_MAX_PAGES },
      isBackfill
        ? "Trakt history backfill was cut short by TRAKT_BACKFILL_MAX_PAGES: the oldest plays were not imported. Raise it to import the rest."
        : "Trakt history poll was cut short by its page cap; the next polls carry on through the plays it didn't reach"
    );
  }
  const backfillMarker = windowTruncated
    ? JSON.stringify({ partial: true, at: pollCompletedAt.toISOString(), maxPages: TRAKT_BACKFILL_MAX_PAGES })
    : pollCompletedAt.toISOString();
  const activitiesKey = connectionKvKey(TRAKT_LAST_ACTIVITIES_KEY, owner);
  const backlogKey = connectionKvKey(TRAKT_HISTORY_BACKLOG_KEY, owner);
  // A window the cap stopped was never judged for changes outside it (above),
  // so the activity it saw isn't recorded as seen: the next poll judges it.
  const activitiesValue = activities && !(windowTruncated && !isBackfill) ? JSON.stringify(activities) : null;
  const kvWrite = (key: string, value: string) =>
    prisma.kV.upsert({
      where: { key },
      create: { key, value, updatedAt: pollCompletedAt },
      update: { value, updatedAt: pollCompletedAt },
    });
  // A backfill read everything it could from the top, so an older backlog is
  // either in now or behind the partial marker.
  const backlogWrite = backlogLeft
    ? [kvWrite(backlogKey, JSON.stringify(nextBacklog))]
    : isBackfill || backlog.movies || backlog.episodes
      ? [prisma.kV.deleteMany({ where: { key: backlogKey } })]
      : [];
  await prisma.$transaction([
    kvWrite(lastPolledKey, pollCompletedAt.toISOString()),
    ...(isBackfill ? [kvWrite(backfilledKey, backfillMarker)] : []),
    ...(activitiesValue ? [kvWrite(activitiesKey, activitiesValue)] : []),
    ...backlogWrite,
  ]);

  return {
    since: pollStartAtIso ?? null,
    fullBackfill: isBackfill,
    // Cut short by the page cap this run: the window or a reconcile.
    truncated,
    // History an earlier or this capped walk left unread, which the next
    // polls carry on through.
    backlog: backlogLeft,
    polledAt: pollCompletedAt.toISOString(),
    importedWatchEvents,
    updatedSeriesProgress: seriesProgressByImdb.size,
  };
};

export type TraktPlaybackSyncSummary = { fetched: number; resumePoints: number; removedFromTrakt: number };

type TraktPausedTitle = { traktId: number | null; key: string; row: PlaybackImportRow };

const toPausedTitle = (entry: TraktPlaybackPayload): TraktPausedTitle | null => {
  const pausedAt = entry.paused_at ? new Date(entry.paused_at) : null;
  if (!pausedAt || Number.isNaN(pausedAt.getTime())) return null;
  if (typeof entry.progress !== "number" || !Number.isFinite(entry.progress)) return null;

  // Episodes are keyed by their series, as every other writer stores them.
  const showImdbId = entry.show?.ids?.imdb;
  const target: PlaybackTarget | null = entry.movie
    ? entry.movie.ids?.imdb
      ? { type: "movie", imdbId: entry.movie.ids.imdb }
      : null
    : showImdbId
      ? { type: "episode", imdbId: showImdbId, season: entry.episode?.season, episode: entry.episode?.number }
      : null;
  const resolved = target ? resolvePlaybackTarget(target) : null;
  if (!target || !resolved) return null;

  return {
    traktId: typeof entry.id === "number" ? entry.id : null,
    key: resolved.key,
    row: {
      target,
      progress: Math.max(0, Math.min(100, entry.progress)),
      positionSeconds: null,
      durationSeconds: null,
      pausedAt,
    },
  };
};

/**
 * Brings Trakt's resume points (`/sync/playback`) into the profile's Continue
 * Watching, the way the TV reads them, so something paused in another Trakt
 * client shows up here too.
 *
 * Only ever forward, through importPlaybackProgress: a pause Fetch already
 * holds a newer one of is left alone, and so is a title watched since Trakt
 * saw the pause. Trakt only knows a percentage, so the seconds come from the
 * duration a player already reported for that title, when one did; without
 * that a pause Fetch itself sent to Trakt would come back and lose its exact
 * position.
 *
 * A title finished in Fetch since its pause has its Trakt entry deleted, as
 * the TV does, so Trakt's own apps stop offering to resume it. Best-effort per
 * entry: a delete that fails is retried on the next poll.
 */
export const syncTraktPlayback = async (
  logger: FastifyRequest["log"],
  profileId: string
): Promise<TraktPlaybackSyncSummary> => {
  const owner = await traktOwnerForProfile(profileId);
  if (!owner) return { fetched: 0, resumePoints: 0, removedFromTrakt: 0 };

  const client = await getTraktClient(owner);
  const [movies, episodes] = await Promise.all([
    client.fetchPlayback("movies", logger),
    client.fetchPlayback("episodes", logger),
  ]);
  const paused = [...movies, ...episodes].flatMap((entry) => toPausedTitle(entry) ?? []);
  if (paused.length === 0) return { fetched: 0, resumePoints: 0, removedFromTrakt: 0 };

  const keys = [...new Set(paused.map((title) => title.key))];
  const imdbIds = [...new Set(paused.map((title) => title.row.target.imdbId))];
  const [stored, lastWatchByKey] = await Promise.all([
    prisma.playbackProgress.findMany({
      where: { profileId, key: { in: keys } },
      select: { key: true, durationSeconds: true },
    }),
    latestWatchByKey(profileId, imdbIds),
  ]);

  const durationByKey = new Map(stored.map((row) => [row.key, row.durationSeconds]));
  for (const title of paused) {
    const duration = durationByKey.get(title.key);
    if (duration && duration > 0) {
      title.row.durationSeconds = duration;
      title.row.positionSeconds = Math.round((duration * title.row.progress) / 100);
    }
  }

  const resumePoints = await importPlaybackProgress(profileId, paused.map((title) => title.row));

  let removedFromTrakt = 0;
  for (const title of paused) {
    const watchedAt = lastWatchByKey.get(title.key);
    if (title.traktId === null || !watchedAt || watchedAt < title.row.pausedAt) continue;
    try {
      await client.removePlayback(title.traktId, logger);
      removedFromTrakt += 1;
    } catch (error) {
      logger.warn({ error, key: title.key }, "Failed to remove a finished title's Trakt playback entry");
    }
  }

  return { fetched: paused.length, resumePoints, removedFromTrakt };
};
