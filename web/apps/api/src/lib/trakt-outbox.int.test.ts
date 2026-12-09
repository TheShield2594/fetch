import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyBaseLogger } from "fastify";
import { prisma } from "./prisma.js";
import { createProfile } from "./test-fixtures/int-db.js";
import { drainTraktOutbox, loadTraktImportSkips, queueTraktHistoryAdd, queueTraktRemovals } from "./trakt-outbox.js";
import { pollTraktHistory } from "./trakt-client.js";

// The Trakt history queue (#1409, #1410) against the real table, with Trakt
// played by a fake that keeps its own history.

const logger = {
  info: vi.fn(),
  warn: vi.fn(),
  error: vi.fn(),
  debug: vi.fn(),
  trace: vi.fn(),
  fatal: vi.fn(),
  silent: vi.fn(),
  child: vi.fn(),
} as unknown as FastifyBaseLogger;

type Play = { id: number; watched_at: string; movie: { title: string; ids: { imdb: string } } };

/** Trakt's history for one account, and whether it is reachable. */
const trakt = {
  plays: [] as Play[],
  nextId: 1000,
  down: false,
  requests: [] as string[],
};

const fakeTrakt = vi.fn(async (url: URL | string, init?: RequestInit) => {
  const href = new URL(String(url));
  trakt.requests.push(`${init?.method ?? "GET"} ${href.pathname}`);
  if (trakt.down) throw new TypeError("fetch failed");
  const json = (body: unknown, pageCount?: number) => ({
    ok: true,
    status: 200,
    headers: new Headers(pageCount !== undefined ? { "x-pagination-page-count": String(pageCount) } : {}),
    json: async () => body,
    text: async () => JSON.stringify(body),
  });
  const body = init?.body ? (JSON.parse(init.body as string) as Record<string, unknown>) : {};
  if (href.pathname === "/sync/history" && init?.method === "POST") {
    for (const movie of (body.movies ?? []) as { ids: { imdb: string }; watched_at: string }[]) {
      // Trakt keeps whole seconds.
      const at = new Date(Math.floor(Date.parse(movie.watched_at) / 1000) * 1000).toISOString();
      trakt.plays.push({ id: trakt.nextId++, watched_at: at, movie: { title: "Film", ids: movie.ids } });
    }
    return json({ added: { movies: 1 } });
  }
  if (href.pathname === "/sync/history/remove") {
    const ids = new Set((body.ids ?? []) as number[]);
    trakt.plays = trakt.plays.filter((play) => !ids.has(play.id));
    return json({ deleted: { movies: ids.size } });
  }
  if (href.pathname === "/sync/history/movies") {
    const startAt = href.searchParams.get("start_at");
    const endAt = href.searchParams.get("end_at");
    const plays = trakt.plays
      .filter((play) => !startAt || Date.parse(play.watched_at) >= Date.parse(startAt))
      .filter((play) => !endAt || Date.parse(play.watched_at) <= Date.parse(endAt))
      .sort((a, b) => Date.parse(b.watched_at) - Date.parse(a.watched_at));
    return json(plays, 1);
  }
  return json(href.pathname.startsWith("/sync/history") ? [] : {});
});

const connect = async (profileId: string, connectedAt = new Date("2026-01-01T00:00:00Z")) =>
  prisma.traktToken.create({
    data: { id: profileId, profileId, accessToken: "at", refreshToken: "rt", expiresAt: new Date("2030-01-01"), connectedAt },
  });

const watchedAt = new Date("2025-11-20T21:30:00.000Z");

/** A backdated movie play, marked here and queued for Trakt with it, as recording a watch does. */
const markBackdated = async (profileId: string, imdbId = "tt0133093") =>
  prisma.$transaction(async (tx) => {
    const event = await tx.watchEvent.create({ data: { profileId, type: "movie", imdbId, watchedAt } });
    await queueTraktHistoryAdd(tx, { watchEventId: event.id, profileId, type: "movie", imdbId, watchedAt });
    return event;
  });

/** What is still to do in the queue: finished removals stay a while, done. */
const pending = () => prisma.traktHistoryOutbox.count({ where: { state: { not: "done" } } });
const dueNow = () => prisma.traktHistoryOutbox.updateMany({ data: { nextAttemptAt: new Date() } });

/** Has Trakt take the next add but never answer: the request fails after the play landed. */
const addLandsThenFails = (gate?: Promise<void>, reached?: () => void) => {
  const original = fakeTrakt.getMockImplementation()!;
  fakeTrakt.mockImplementation(async (url, init) => {
    const href = new URL(String(url));
    if (href.pathname !== "/sync/history" || init?.method !== "POST") return original(url, init);
    fakeTrakt.mockImplementation(original);
    const body = JSON.parse(init.body as string) as { movies: { ids: { imdb: string }; watched_at: string }[] };
    trakt.plays.push({ id: 99, watched_at: body.movies[0]!.watched_at, movie: { title: "Film", ids: body.movies[0]!.ids } });
    reached?.();
    await gate;
    throw new TypeError("fetch failed");
  });
};

/** Unmarks a play the way the routes do: deleted, and its Trakt side queued, together. */
const unmark = async (profileId: string, eventId: string) => {
  await prisma.$transaction(async (tx) => {
    const event = await tx.watchEvent.delete({ where: { id: eventId } });
    await queueTraktRemovals(tx, profileId, [event]);
  });
};

describe("Trakt history queue", () => {
  let profileId = "";

  beforeEach(async () => {
    trakt.plays = [];
    trakt.down = false;
    trakt.requests = [];
    vi.stubGlobal("fetch", fakeTrakt);
    process.env.TRAKT_CLIENT_ID = "client-id";
    profileId = (await createProfile()).id;
    await connect(profileId);
    const { resetTraktClient } = await import("./trakt-client.js");
    resetTraktClient();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    fakeTrakt.mockClear();
  });

  it("sends a backdated play with its own date, and lets it go once the poll links it", async () => {
    const event = await markBackdated(profileId);
    await drainTraktOutbox(profileId, logger);

    expect(trakt.plays).toHaveLength(1);
    expect(trakt.plays[0]!.watched_at).toBe(watchedAt.toISOString());
    expect(await prisma.traktHistoryOutbox.findFirst()).toMatchObject({ state: "sent", cancelled: false });

    // The poll adopts the watch for the play rather than adding a second one.
    await pollTraktHistory(logger, profileId, { full: true });
    const rows = await prisma.watchEvent.findMany({ where: { profileId } });
    expect(rows).toEqual([expect.objectContaining({ id: event.id, traktHistoryId: BigInt(trakt.plays[0]!.id) })]);

    await dueNow();
    await drainTraktOutbox(profileId, logger);
    expect(await prisma.traktHistoryOutbox.count()).toBe(0);
  });

  it("unmarked before it was sent: the add never goes, and a full import brings nothing back", async () => {
    const event = await markBackdated(profileId);
    await unmark(profileId, event.id);

    expect(await prisma.traktHistoryOutbox.count()).toBe(0);
    await drainTraktOutbox(profileId, logger);
    expect(trakt.plays).toHaveLength(0);
    expect(trakt.requests.filter((request) => request.startsWith("POST"))).toEqual([]);

    await pollTraktHistory(logger, profileId, { full: true });
    expect(await prisma.watchEvent.count({ where: { profileId } })).toBe(0);
  });

  it("unmarked after it was sent but before the poll linked it: that play is found and removed, not another of the title", async () => {
    // An older play of the same film, already linked here.
    trakt.plays.push({ id: 7, watched_at: "2025-01-01T20:00:00.000Z", movie: { title: "Film", ids: { imdb: "tt0133093" } } });
    await prisma.watchEvent.create({
      data: { profileId, type: "movie", imdbId: "tt0133093", watchedAt: new Date("2025-01-01T20:00:00.000Z"), traktHistoryId: 7n },
    });

    const event = await markBackdated(profileId);
    await drainTraktOutbox(profileId, logger);
    expect(trakt.plays).toHaveLength(2);

    await unmark(profileId, event.id);
    expect(await prisma.traktHistoryOutbox.findFirst()).toMatchObject({ action: "add", cancelled: true });
    await drainTraktOutbox(profileId, logger);

    expect(trakt.plays.map((play) => play.id)).toEqual([7]);
    expect(await pending()).toBe(0);

    await pollTraktHistory(logger, profileId, { full: true });
    expect(await prisma.watchEvent.count({ where: { profileId } })).toBe(1);
  });

  it("a removal Trakt couldn't take is retried, and a full import meanwhile doesn't bring the play back", async () => {
    trakt.plays.push({ id: 42, watched_at: "2025-05-05T20:00:00.000Z", movie: { title: "Film", ids: { imdb: "tt0133093" } } });
    const event = await prisma.watchEvent.create({
      data: { profileId, type: "movie", imdbId: "tt0133093", watchedAt: new Date("2025-05-05T20:00:00.000Z"), traktHistoryId: 42n },
    });

    trakt.down = true;
    await unmark(profileId, event.id);
    await drainTraktOutbox(profileId, logger);
    const queued = await prisma.traktHistoryOutbox.findFirst();
    expect(queued).toMatchObject({ action: "remove", historyIds: [42n], attempts: 1 });
    expect(queued!.nextAttemptAt.getTime()).toBeGreaterThan(Date.now());

    // Trakt is back, but the play is still there: an import leaves it be.
    trakt.down = false;
    const { importedWatchEvents } = await pollTraktHistory(logger, profileId, { full: true });
    expect(importedWatchEvents.movies).toBe(0);
    expect(await prisma.watchEvent.count({ where: { profileId } })).toBe(0);

    // Due again: it goes through, and nothing is left to do.
    await dueNow();
    await drainTraktOutbox(profileId, logger);
    expect(trakt.plays).toHaveLength(0);
    expect(await pending()).toBe(0);

    // A poll that read the history before the removal went still holds the
    // play: it is still skipped, for a while.
    const connection = await prisma.traktToken.findUnique({ where: { id: profileId } });
    const { skips } = await loadTraktImportSkips(profileId, connection!.connectedAt);
    expect(skips({ id: 42, watched_at: "2025-05-05T20:00:00.000Z", movie: { ids: { imdb: "tt0133093" } } }, "movie")).toBe(true);

    await pollTraktHistory(logger, profileId, { full: true });
    expect(await prisma.watchEvent.count({ where: { profileId } })).toBe(0);
  });

  it("an add whose request failed after it was unmarked is looked for, and removed if it landed", async () => {
    const event = await markBackdated(profileId);
    addLandsThenFails();
    await drainTraktOutbox(profileId, logger);
    expect(await prisma.traktHistoryOutbox.findFirst()).toMatchObject({ state: "pending", attempts: 1 });

    await unmark(profileId, event.id);
    await drainTraktOutbox(profileId, logger);
    expect(trakt.plays).toHaveLength(0);
    expect(await pending()).toBe(0);
  });

  it("unmarked while the add is in flight: the play it put there is found and removed", async () => {
    const event = await markBackdated(profileId);
    let release!: () => void;
    let reached!: () => void;
    const posted = new Promise<void>((resolve) => (reached = resolve));
    addLandsThenFails(new Promise<void>((resolve) => (release = resolve)), reached);

    const drain = drainTraktOutbox(profileId, logger);
    await posted;
    await unmark(profileId, event.id);
    expect(await prisma.traktHistoryOutbox.findFirst()).toMatchObject({ state: "sending", cancelled: true });
    release();
    await drain;

    expect(await prisma.traktHistoryOutbox.findFirst()).toMatchObject({ state: "sent", cancelled: true });
    await drainTraktOutbox(profileId, logger);
    expect(trakt.plays).toHaveLength(0);
    expect(await pending()).toBe(0);
  });

  it("never takes a play Trakt already held for the one an add put there", async () => {
    // The same film at the same moment, added in another Trakt app.
    trakt.plays.push({ id: 7, watched_at: watchedAt.toISOString(), movie: { title: "Film", ids: { imdb: "tt0133093" } } });
    const event = await markBackdated(profileId);
    // The add never reaches Trakt.
    const original = fakeTrakt.getMockImplementation()!;
    fakeTrakt.mockImplementation(async (url, init) => {
      if (new URL(String(url)).pathname === "/sync/history" && init?.method === "POST") throw new TypeError("fetch failed");
      return original(url, init);
    });
    await drainTraktOutbox(profileId, logger);
    fakeTrakt.mockImplementation(original);
    expect(await prisma.traktHistoryOutbox.findFirst()).toMatchObject({ historyIds: [7n], attempts: 1 });

    await unmark(profileId, event.id);
    for (let attempt = 0; attempt < 3; attempt++) {
      await dueNow();
      await drainTraktOutbox(profileId, logger);
    }
    expect(trakt.plays.map((play) => play.id)).toEqual([7]);
    expect(await prisma.traktHistoryOutbox.count()).toBe(0);
    // Nor is it kept out of an import.
    await pollTraktHistory(logger, profileId, { full: true });
    expect(await prisma.watchEvent.count({ where: { profileId } })).toBe(1);
  });

  it("a send cut off by a restart is checked before it goes again: sent once if it landed, sent if it didn't", async () => {
    const leftSending = async () => {
      const event = await markBackdated(profileId);
      await prisma.traktHistoryOutbox.updateMany({
        data: { state: "sending", snapshotTaken: true, nextAttemptAt: new Date(Date.now() - 1000) },
      });
      return event;
    };

    // It never got there.
    await leftSending();
    await drainTraktOutbox(profileId, logger);
    await drainTraktOutbox(profileId, logger);
    expect(trakt.plays).toHaveLength(1);

    // It did: not sent twice.
    await prisma.traktHistoryOutbox.deleteMany();
    await prisma.watchEvent.deleteMany({ where: { profileId } });
    trakt.plays = [];
    await leftSending();
    trakt.plays.push({ id: 55, watched_at: watchedAt.toISOString(), movie: { title: "Film", ids: { imdb: "tt0133093" } } });
    await drainTraktOutbox(profileId, logger);
    await drainTraktOutbox(profileId, logger);
    expect(trakt.plays.map((play) => play.id)).toEqual([55]);
    expect(await prisma.traktHistoryOutbox.findFirst()).toMatchObject({ state: "sent" });
  });

  it("a send whose answer never came, then linked by a poll before the retry, isn't sent again", async () => {
    const event = await markBackdated(profileId);
    // Snapshot taken, the POST landed but its answer was lost: back in the
    // queue to be checked, not due until after a poll.
    await prisma.traktHistoryOutbox.updateMany({
      data: { state: "pending", snapshotTaken: true, attempts: 1, nextAttemptAt: new Date(Date.now() + 60_000) },
    });
    trakt.plays.push({ id: 55, watched_at: watchedAt.toISOString(), movie: { title: "Film", ids: { imdb: "tt0133093" } } });

    await pollTraktHistory(logger, profileId, { full: true });
    expect(await prisma.watchEvent.findUnique({ where: { id: event.id } })).toMatchObject({ traktHistoryId: 55n });

    await dueNow();
    await drainTraktOutbox(profileId, logger);
    await drainTraktOutbox(profileId, logger);
    expect(trakt.plays.map((play) => play.id)).toEqual([55]);
    expect(trakt.requests).not.toContain("POST /sync/history");
    expect(await pending()).toBe(0);
  });

  it("drops what was queued for a sign-in that has since been replaced", async () => {
    trakt.down = true;
    const event = await prisma.watchEvent.create({
      data: { profileId, type: "movie", imdbId: "tt0133093", watchedAt, traktHistoryId: 5n },
    });
    await unmark(profileId, event.id);
    expect(await prisma.traktHistoryOutbox.count()).toBe(1);

    // Signed in again, perhaps to another account.
    await prisma.traktToken.update({ where: { id: profileId }, data: { connectedAt: new Date() } });
    trakt.down = false;
    await drainTraktOutbox(profileId, logger);
    expect(trakt.requests.filter((request) => request.includes("/remove"))).toEqual([]);
    expect(await prisma.traktHistoryOutbox.count()).toBe(0);
  });
});
