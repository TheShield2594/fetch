import type { Prisma } from "@prisma/client";
import type { FastifyBaseLogger } from "fastify";
import type { TraktEpisodeHistoryPayload, TraktMovieHistoryPayload } from "../trakt.js";
import { TRAKT_ID_SOURCES, externalIdsFor } from "./content-id.js";
import { prisma } from "./prisma.js";

/*
 * Trakt history changes that must reach Trakt, kept in TraktHistoryOutbox until
 * they have (#1409, #1410).
 *
 * Both were fire-and-forget before, and both could bring back a play the user
 * had removed. A removal that failed was only logged, and the local row that
 * held its Trakt id was already gone, so nothing could try again. And a play
 * marked watched with a past date goes to /sync/history, which answers with no
 * history id: unmarked before the next poll linked it, it had no id to remove,
 * so it stayed on Trakt. Either way the next full import recreated the watch.
 *
 * Now an add is queued, and an unmark queues its removal in the same
 * transaction as the local delete. An unmark that finds an add of the play
 * still queued cancels it; one that finds it already sent has the worker find
 * that play on Trakt, by its item and time, and remove it.
 *
 * Every change is for the Trakt sign-in it was queued under, and is dropped if
 * the profile disconnects or signs in again: it may be another account now.
 */

const SEND_LEASE_MS = 10 * 60 * 1000;
const MAX_BACKOFF_MS = 6 * 60 * 60 * 1000;
// A sent add the poll never linked, or a change Trakt kept refusing, stops
// being tried after this.
const GIVE_UP_AFTER_MS = 30 * 24 * 60 * 60 * 1000;
// How long a sent add waits between checks for the poll to have linked it.
const LINK_CHECK_MS = 15 * 60 * 1000;
// How far from the time it was sent with a play on Trakt may be and still be
// that play: Trakt keeps whole seconds.
const PLAY_MATCH_MS = 1500;
// A cancelled add whose play Trakt doesn't show is looked for this many times
// before it counts as never having landed.
const RESOLVE_ATTEMPTS = 3;
const DRAIN_BATCH = 100;

type Tx = Prisma.TransactionClient;
type Logger = FastifyBaseLogger;

type QueuedPlay = {
  itemType: string | null;
  imdbId: string | null;
  season: number | null;
  episode: number | null;
  watchedAt: Date | null;
};

const backoff = (attempts: number) => Math.min(MAX_BACKOFF_MS, 60_000 * 2 ** Math.max(0, attempts - 1));

const errorText = (error: unknown) => (error instanceof Error ? error.message : String(error)).slice(0, 500);

/**
 * Queues a backdated play for Trakt's history. Nothing is queued when the
 * profile hasn't connected Trakt, or for a title Trakt has no id for. The
 * caller drains the queue afterwards.
 */
export const queueTraktHistoryAdd = async (play: {
  watchEventId: string;
  profileId: string;
  type: "movie" | "episode";
  imdbId: string;
  seriesImdbId?: string | null | undefined;
  season?: number | null | undefined;
  episode?: number | null | undefined;
  watchedAt: Date;
}): Promise<boolean> => {
  if (play.type === "episode" && (play.season == null || play.episode == null)) return false;
  const imdbId = play.type === "movie" ? play.imdbId : (play.seriesImdbId ?? play.imdbId);
  if (!externalIdsFor(imdbId, TRAKT_ID_SOURCES)) return false;
  const token = await prisma.traktToken.findUnique({ where: { id: play.profileId }, select: { connectedAt: true } });
  if (!token) return false;
  await prisma.traktHistoryOutbox.create({
    data: {
      profileId: play.profileId,
      connectedAt: token.connectedAt,
      action: "add",
      watchEventId: play.watchEventId,
      itemType: play.type,
      imdbId,
      season: play.type === "episode" ? play.season! : null,
      episode: play.type === "episode" ? play.episode! : null,
      watchedAt: play.watchedAt,
      historyIds: [],
    },
  });
  return true;
};

/**
 * Queues the Trakt side of deleting these watch events, inside the transaction
 * that deletes them, so the two land together or not at all. Answers whether
 * there is anything to send, for the caller to drain the queue once it has
 * committed.
 *
 * A row linked to a Trakt play has that play removed by id. An unlinked row's
 * add, if one is queued, is dropped when it was never sent, and otherwise
 * cancelled: the worker then finds that play on Trakt and removes it.
 */
export const queueTraktRemovals = async (
  tx: Tx,
  profileId: string,
  rows: { id: string; traktHistoryId: bigint | null }[]
): Promise<boolean> => {
  if (rows.length === 0) return false;
  const token = await tx.traktToken.findUnique({ where: { id: profileId }, select: { connectedAt: true } });
  if (!token) return false;

  const linked = rows.filter((row) => row.traktHistoryId != null);
  const unlinkedIds = rows.filter((row) => row.traktHistoryId == null).map((row) => row.id);
  const historyIds = [...new Set(linked.map((row) => row.traktHistoryId!.toString()))].map((id) => BigInt(id));
  let queued = false;

  // A linked play's add has done its work.
  if (linked.length > 0) {
    await tx.traktHistoryOutbox.deleteMany({
      where: { profileId, action: "add", watchEventId: { in: linked.map((row) => row.id) } },
    });
  }
  if (unlinkedIds.length > 0) {
    // Never tried: it simply never goes. One tried before may have landed
    // even though the request failed, so it is looked for like a sent one.
    await tx.traktHistoryOutbox.deleteMany({
      where: { profileId, action: "add", watchEventId: { in: unlinkedIds }, state: "pending", attempts: 0 },
    });
    const cancelled = await tx.traktHistoryOutbox.updateMany({
      where: { profileId, action: "add", watchEventId: { in: unlinkedIds } },
      data: { cancelled: true },
    });
    // Due now, except one being sent this moment: its sender sees the flag.
    await tx.traktHistoryOutbox.updateMany({
      where: { profileId, action: "add", watchEventId: { in: unlinkedIds }, state: { not: "sending" } },
      data: { nextAttemptAt: new Date() },
    });
    queued = cancelled.count > 0;
  }
  if (historyIds.length > 0) {
    await tx.traktHistoryOutbox.create({
      data: { profileId, connectedAt: token.connectedAt, action: "remove", historyIds },
    });
    queued = true;
  }
  return queued;
};

type HistoryEntry = TraktMovieHistoryPayload | TraktEpisodeHistoryPayload;

/** Whether a Trakt history entry is the play a queued add sent. */
export const isQueuedPlay = (play: QueuedPlay, entry: HistoryEntry): boolean => {
  if (!play.imdbId || !play.watchedAt || !entry.watched_at) return false;
  const ids = externalIdsFor(play.imdbId, TRAKT_ID_SOURCES);
  if (!ids) return false;
  const entryIds: Record<string, unknown> | undefined =
    play.itemType === "movie"
      ? (entry as TraktMovieHistoryPayload).movie?.ids
      : (entry as TraktEpisodeHistoryPayload).show?.ids;
  if (!entryIds || !Object.entries(ids).some(([key, value]) => entryIds[key] === value)) return false;
  if (play.itemType === "episode") {
    const episode = (entry as TraktEpisodeHistoryPayload).episode;
    if (episode?.season !== play.season || episode?.number !== play.episode) return false;
  }
  return Math.abs(Date.parse(entry.watched_at) - play.watchedAt.getTime()) <= PLAY_MATCH_MS;
};

/**
 * What a history import must leave alone while queued changes are still on
 * their way: plays waiting to be removed from Trakt, and plays an unmark
 * cancelled after they were sent. Importing either would recreate a watch the
 * user removed.
 */
export const loadTraktImportSkips = async (
  profileId: string
): Promise<{ skips: (entry: HistoryEntry, kind: "movie" | "episode") => boolean }> => {
  const rows = await prisma.traktHistoryOutbox.findMany({
    where: { profileId, OR: [{ action: "remove" }, { action: "add", cancelled: true }] },
  });
  if (!rows?.length) return { skips: () => false };
  const removing = new Set(rows.flatMap((row) => (row.action === "remove" ? row.historyIds.map(String) : [])));
  const cancelled = rows.filter((row) => row.action === "add");
  return {
    skips: (entry, kind) =>
      (entry.id != null && removing.has(String(entry.id))) ||
      cancelled.some((row) => row.itemType === kind && isQueuedPlay(row, entry)),
  };
};

type OutboxRow = NonNullable<Awaited<ReturnType<typeof prisma.traktHistoryOutbox.findFirst>>>;
type Client = Awaited<ReturnType<typeof import("./trakt-client.js").getTraktClient>>;

const historyAddPayload = (row: OutboxRow) => {
  const ids = externalIdsFor(row.imdbId ?? "", TRAKT_ID_SOURCES);
  if (!ids || !row.watchedAt) return null;
  const watched_at = row.watchedAt.toISOString();
  return row.itemType === "movie"
    ? { movies: [{ ids, watched_at }] }
    : row.season != null && row.episode != null
      ? { shows: [{ ids, seasons: [{ number: row.season, episodes: [{ number: row.episode, watched_at }] }] }] }
      : null;
};

const retryLater = (row: OutboxRow, error: unknown) =>
  prisma.traktHistoryOutbox.updateMany({
    where: { id: row.id },
    data: {
      attempts: row.attempts + 1,
      nextAttemptAt: new Date(Date.now() + backoff(row.attempts + 1)),
      lastError: errorText(error),
    },
  });

const sendAdd = async (row: OutboxRow, client: Client, logger: Logger) => {
  const payload = historyAddPayload(row);
  if (!payload) {
    await prisma.traktHistoryOutbox.deleteMany({ where: { id: row.id } });
    return;
  }
  // Claimed first: an unmark landing meanwhile either deletes it before this
  // (and the claim finds nothing) or sees it being sent and cancels it.
  const { count } = await prisma.traktHistoryOutbox.updateMany({
    where: { id: row.id, state: "pending", cancelled: false },
    data: { state: "sending", nextAttemptAt: new Date(Date.now() + SEND_LEASE_MS) },
  });
  if (count === 0) return;
  try {
    await client.addToHistory(payload, logger);
    await prisma.traktHistoryOutbox.updateMany({
      where: { id: row.id },
      data: { state: "sent", attempts: 0, lastError: null, nextAttemptAt: new Date() },
    });
  } catch (error) {
    logger.warn({ error }, "Trakt history add failed; it will be retried");
    // Tried again later. Once tried it counts as possibly on Trakt: an unmark
    // from now on has it looked for rather than just dropped.
    await prisma.traktHistoryOutbox.updateMany({
      where: { id: row.id, cancelled: false },
      data: {
        state: "pending",
        attempts: row.attempts + 1,
        nextAttemptAt: new Date(Date.now() + backoff(row.attempts + 1)),
        lastError: errorText(error),
      },
    });
    // Cancelled while it was in flight: whether it landed is unknown, so it is
    // looked for, and removed if it did.
    await prisma.traktHistoryOutbox.updateMany({
      where: { id: row.id, cancelled: true },
      data: { state: "sent", attempts: 0, nextAttemptAt: new Date(), lastError: errorText(error) },
    });
  }
};

/** A sent add whose play was unmarked: finds that play on Trakt and removes it. */
const resolveCancelledAdd = async (row: OutboxRow, client: Client, logger: Logger) => {
  if (!row.watchedAt || (row.itemType !== "movie" && row.itemType !== "episode")) {
    await prisma.traktHistoryOutbox.deleteMany({ where: { id: row.id } });
    return;
  }
  try {
    const at = row.watchedAt.getTime();
    const range = {
      startAt: new Date(at - PLAY_MATCH_MS - 1000).toISOString(),
      endAt: new Date(at + PLAY_MATCH_MS + 1000).toISOString(),
      maxPages: 5,
    };
    const { items } =
      row.itemType === "movie"
        ? await client.fetchHistoryRange("movies", logger, range)
        : await client.fetchHistoryRange("episodes", logger, range);
    const candidates = (items as HistoryEntry[]).filter((entry) => entry.id != null && isQueuedPlay(row, entry));
    // Never another watch's play: one linked to a row here, or one already
    // on its way off Trakt, is not this one.
    const candidateIds = candidates.map((entry) => BigInt(entry.id!));
    const [linked, removing] = await Promise.all([
      candidateIds.length
        ? prisma.watchEvent.findMany({ where: { traktHistoryId: { in: candidateIds } }, select: { traktHistoryId: true } })
        : [],
      candidateIds.length
        ? prisma.traktHistoryOutbox.findMany({ where: { profileId: row.profileId, action: "remove" }, select: { historyIds: true } })
        : [],
    ]);
    const taken = new Set([
      ...linked.map((event) => String(event.traktHistoryId)),
      ...removing.flatMap((other) => other.historyIds.map(String)),
    ]);
    const play = candidates
      .filter((entry) => !taken.has(String(entry.id)))
      .sort((a, b) => Math.abs(Date.parse(a.watched_at!) - at) - Math.abs(Date.parse(b.watched_at!) - at))[0];

    if (!play) {
      // Not there (yet): looked for again a few times, then taken as never
      // having landed.
      if (row.attempts + 1 >= RESOLVE_ATTEMPTS) {
        await prisma.traktHistoryOutbox.deleteMany({ where: { id: row.id } });
      } else {
        await retryLater(row, new Error("play not found on Trakt yet"));
      }
      return;
    }
    await client.removeFromHistory([play.id!], logger);
    await prisma.traktHistoryOutbox.deleteMany({ where: { id: row.id } });
  } catch (error) {
    logger.warn({ error }, "Removing an unmarked play from Trakt failed; it will be retried");
    await retryLater(row, error);
  }
};

const sendRemoval = async (row: OutboxRow, client: Client, logger: Logger) => {
  const ids = row.historyIds.map(Number);
  if (ids.length === 0) {
    await prisma.traktHistoryOutbox.deleteMany({ where: { id: row.id } });
    return;
  }
  try {
    await client.removeFromHistory(ids, logger);
    await prisma.traktHistoryOutbox.deleteMany({ where: { id: row.id } });
  } catch (error) {
    logger.warn({ error, count: ids.length }, "Trakt history removal failed; it will be retried");
    await retryLater(row, error);
  }
};

/** A sent add goes once the poll linked its play, or its watch is gone. */
const settleSentAdd = async (row: OutboxRow) => {
  const event = row.watchEventId
    ? await prisma.watchEvent.findUnique({ where: { id: row.watchEventId }, select: { traktHistoryId: true } })
    : null;
  if (!event || event.traktHistoryId != null) {
    await prisma.traktHistoryOutbox.deleteMany({ where: { id: row.id } });
    return;
  }
  await prisma.traktHistoryOutbox.updateMany({
    where: { id: row.id },
    data: { nextAttemptAt: new Date(Date.now() + LINK_CHECK_MS) },
  });
};

const drainOnce = async (profileId: string, logger: Logger): Promise<void> => {
  const now = new Date();
  const due = await prisma.traktHistoryOutbox.findMany({
    where: { profileId, nextAttemptAt: { lte: now } },
    orderBy: { createdAt: "asc" },
    take: DRAIN_BATCH,
  });
  if (!due?.length) return;

  const token = await prisma.traktToken.findUnique({ where: { id: profileId }, select: { connectedAt: true } });
  // Disconnected, or signed in again since: those changes were for an account
  // this profile may no longer have.
  const current = token?.connectedAt?.getTime();
  const stale = due.filter((row) => current === undefined || row.connectedAt.getTime() !== current);
  if (stale.length > 0) {
    await prisma.traktHistoryOutbox.deleteMany({ where: { id: { in: stale.map((row) => row.id) } } });
  }
  const live = due.filter((row) => !stale.includes(row));
  if (live.length === 0) return;

  const { getTraktClient } = await import("./trakt-client.js");
  const client = await getTraktClient(profileId);
  for (const row of live) {
    if (now.getTime() - row.createdAt.getTime() > GIVE_UP_AFTER_MS) {
      logger.warn({ action: row.action, lastError: row.lastError }, "Giving up on a Trakt history change after 30 days");
      await prisma.traktHistoryOutbox.deleteMany({ where: { id: row.id } });
      continue;
    }
    if (row.action === "remove") {
      await sendRemoval(row, client, logger);
    } else if (row.state === "pending") {
      if (row.cancelled) {
        // Tried before and cancelled since: it may have landed.
        await prisma.traktHistoryOutbox.updateMany({ where: { id: row.id }, data: { state: "sent", attempts: 0 } });
        await resolveCancelledAdd({ ...row, state: "sent", attempts: 0 }, client, logger);
      } else {
        await sendAdd(row, client, logger);
      }
    } else if (row.state === "sending") {
      // Its sender stopped (a restart) without saying how it went. Sending it
      // again could put the play on Trakt twice, so it counts as sent: the
      // poll links it if it landed.
      await prisma.traktHistoryOutbox.updateMany({ where: { id: row.id, state: "sending" }, data: { state: "sent", nextAttemptAt: new Date() } });
    } else if (row.cancelled) {
      await resolveCancelledAdd(row, client, logger);
    } else {
      await settleSentAdd(row);
    }
  }
};

const draining = new Map<string, { promise: Promise<void>; again: boolean }>();

/**
 * Sends what is due in a profile's queue. One drain per profile at a time; one
 * asked for while another runs runs again after it, so nothing queued
 * meanwhile waits for the next poll. Never throws.
 */
export const drainTraktOutbox = (profileId: string, logger: Logger): Promise<void> => {
  const running = draining.get(profileId);
  if (running) {
    running.again = true;
    return running.promise;
  }
  const entry = { promise: Promise.resolve(), again: false };
  entry.promise = (async () => {
    try {
      do {
        entry.again = false;
        await drainOnce(profileId, logger);
      } while (entry.again);
    } catch (error) {
      logger.warn({ error }, "Trakt history queue could not be sent; it will be retried");
    } finally {
      draining.delete(profileId);
    }
  })();
  draining.set(profileId, entry);
  return entry.promise;
};
