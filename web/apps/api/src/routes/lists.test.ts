import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import { P2002 } from "../lib/test-fixtures/prisma-errors.js";
import { listOrderFingerprint } from "@fetch/shared";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const LIST_ID = "22222222-2222-4222-8222-222222222222";
const OTHER_LIST_ID = "33333333-3333-4333-8333-333333333333";

const prismaMock = {
  list: {
    count: vi.fn(async () => 0),
    create: vi.fn(),
    findMany: vi.fn(),
    findFirst: vi.fn(),
    findUnique: vi.fn(),
    update: vi.fn(),
    updateMany: vi.fn(),
    delete: vi.fn(),
  },
  listItem: {
    create: vi.fn(),
    createMany: vi.fn(),
    findMany: vi.fn(),
    deleteMany: vi.fn(),
    updateMany: vi.fn(),
    count: vi.fn(),
  },
  item: { createMany: vi.fn(), findMany: vi.fn() },
  metadata: { findMany: vi.fn() },
  listLink: { findFirst: vi.fn(), findUnique: vi.fn() },
  listMember: { findUnique: vi.fn() },
  profileCollections: { findUnique: vi.fn(), updateMany: vi.fn() },
  profileDocument: { findUnique: vi.fn() },
  kV: { findUnique: vi.fn() },
  $transaction: vi.fn(),
  $queryRaw: vi.fn(),
  $executeRaw: vi.fn(),
};

const syncMetadata = vi.fn();
const backfillMissingMetadata = vi.fn();
const rememberClientMetadata = vi.fn();
const upsertMetadata = vi.fn();
const getTmdb = vi.fn();
const pushTraktWatchlistChange = vi.fn();
const isTraktConnected = vi.fn();
const pushWatchlistAddToTrackers = vi.fn();

vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));
vi.mock("../lib/metadata.js", () => ({
  syncMetadata: (...args: unknown[]) => syncMetadata(...args),
  backfillMissingMetadata: (...args: unknown[]) => backfillMissingMetadata(...args),
  rememberClientMetadata: (...args: unknown[]) => rememberClientMetadata(...args),
  upsertMetadata: (...args: unknown[]) => upsertMetadata(...args),
}));
vi.mock("../lib/tmdb-client.js", () => ({ getTmdb: () => getTmdb() }));
vi.mock("../lib/trakt-client.js", () => ({
  pushTraktWatchlistChange: (...args: unknown[]) => pushTraktWatchlistChange(...args),
  isTraktConnected: (...args: unknown[]) => isTraktConnected(...args),
}));
const pushWatchlistRemovalsToTrackers = vi.fn(async () => undefined);
vi.mock("../lib/trackers.js", () => ({
  pushWatchlistAddToTrackers: (...args: unknown[]) => pushWatchlistAddToTrackers(...args),
  pushWatchlistRemovalsToTrackers: (...args: unknown[]) => pushWatchlistRemovalsToTrackers(...(args as [])),
}));
const listLinks = {
  linkList: vi.fn(),
  unlinkList: vi.fn(),
  listLinkTargets: vi.fn(),
  syncListLink: vi.fn(),
  pushListLinkChange: vi.fn(),
  pushListLinkRename: vi.fn(),
};
vi.mock("../lib/list-links.js", async () => {
  // The pure parts (provider check, summary, error type) are the real ones;
  // everything that talks to a service or the database is mocked.
  const actual = await vi.importActual<typeof import("../lib/list-links.js")>("../lib/list-links.js");
  return {
    LIST_LINK_PROVIDERS: actual.LIST_LINK_PROVIDERS,
    isListLinkProvider: actual.isListLinkProvider,
    summarizeListLink: actual.summarizeListLink,
    ListLinkError: actual.ListLinkError,
    listLinkErrorMessage: actual.listLinkErrorMessage,
    linkList: (...args: unknown[]) => listLinks.linkList(...args),
    unlinkList: (...args: unknown[]) => listLinks.unlinkList(...args),
    listLinkTargets: (...args: unknown[]) => listLinks.listLinkTargets(...args),
    syncListLink: (...args: unknown[]) => listLinks.syncListLink(...args),
    pushListLinkChange: (...args: unknown[]) => listLinks.pushListLinkChange(...args),
    pushListLinkRename: (...args: unknown[]) => listLinks.pushListLinkRename(...args),
  };
});
const smartLists = { resolveSmartList: vi.fn(), ensureFresh: vi.fn() };
vi.mock("../lib/smart-lists.js", async () => {
  const actual = await vi.importActual<typeof import("../lib/smart-lists.js")>("../lib/smart-lists.js");
  return {
    ...actual,
    resolveSmartList: (...args: unknown[]) => smartLists.resolveSmartList(...args),
    ensureFresh: (...args: unknown[]) => smartLists.ensureFresh(...args),
  };
});
vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
}));

const buildApp = (): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./lists.js"));

const listRow = (over: Record<string, unknown> = {}) => ({
  id: LIST_ID,
  name: "Watchlist",
  kind: "watchlist",
  profileId: PROFILE_ID,
  createdAt: new Date("2026-01-01T00:00:00Z"),
  ...over,
});

/** A row as PATCH reads it back: with its link and its count of titles (#1435). */
const viewRow = (over: Record<string, unknown> = {}) => ({ ...listRow(over), link: null, _count: { items: 0 } });
const LIST_VIEW_INCLUDE = { link: true, _count: { select: { items: true } } };

const linkRow = (over: Record<string, unknown> = {}) => ({
  id: "44444444-4444-4444-8444-444444444444",
  listId: LIST_ID,
  profileId: PROFILE_ID,
  provider: "trakt",
  remoteId: "123",
  remoteName: "Weekend",
  snapshot: null,
  lastSyncedAt: null,
  lastError: null,
  createdAt: new Date("2026-01-01T00:00:00Z"),
  updatedAt: new Date("2026-01-01T00:00:00Z"),
  ...over,
});

describe("lists routes", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    syncMetadata.mockResolvedValue(undefined);
    pushTraktWatchlistChange.mockResolvedValue(undefined);
    isTraktConnected.mockResolvedValue(false);
    // The route runs its item upsert and list-item insert in one transaction;
    // running the callback against the same mock keeps assertions on the inner
    // calls working.
    prismaMock.$transaction.mockImplementation((fn: (tx: unknown) => unknown) => fn(prismaMock));
    prismaMock.profileCollections.findUnique.mockResolvedValue(null);
    prismaMock.profileDocument.findUnique.mockResolvedValue(null);
    prismaMock.kV.findUnique.mockResolvedValue(null);
    prismaMock.$queryRaw.mockResolvedValue([]);
    prismaMock.$executeRaw.mockResolvedValue(0);
    smartLists.resolveSmartList.mockResolvedValue(undefined);
    smartLists.ensureFresh.mockResolvedValue(undefined);
  });

  describe("request checks", () => {
    it.each([
      ["POST", "/lists", "name and kind are required"],
      ["PUT", "/lists/order", "ids must be an array of list ids"],
    ] as const)("keeps its sentence for a bodyless %s %s", async (method, url, error) => {
      const app = await buildApp();
      const res = await app.inject({ method, url });
      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error });
    });

    it("refuses a body that isn't an object", async () => {
      const app = await buildApp();
      const res = await app.inject({ method: "POST", url: "/lists", payload: ["x"] });
      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "body must be an object" });
    });

    const LIST_ID = "33333333-3333-4333-8333-333333333333";

    it.each([
      ["PUT", "/lists/not-a-uuid/link", { provider: "trakt", remoteId: "1" }],
      ["DELETE", "/lists/not-a-uuid/link", undefined],
      ["POST", "/lists/not-a-uuid/link/sync", undefined],
      ["DELETE", "/lists/not-a-uuid", undefined],
      ["GET", "/lists/not-a-uuid/uses", undefined],
      ["POST", "/lists/not-a-uuid/duplicate", undefined],
      ["GET", "/lists/not-a-uuid/art", undefined],
      ["PATCH", "/lists/not-a-uuid", { name: "x" }],
      ["PUT", "/lists/not-a-uuid/order", { from: [] }],
    ] as const)("refuses a malformed id on %s %s", async (method, url, payload) => {
      const app = await buildApp();
      const res = await app.inject(payload ? { method, url, payload } : { method, url });
      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "id must be a valid UUID" });
      expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
    });

    it.each([
      ["POST", "/lists/not-a-uuid/items/remove", { items: [] }],
      ["POST", "/lists/not-a-uuid/items/add", { items: [] }],
      ["DELETE", "/lists/not-a-uuid/items/movie/tt1", undefined],
      ["GET", "/lists/not-a-uuid/items", undefined],
      ["POST", "/lists/not-a-uuid/items", { type: "movie", imdbId: "tt0111161" }],
    ] as const)("refuses a malformed listId on %s %s", async (method, url, payload) => {
      const app = await buildApp();
      const res = await app.inject(payload ? { method, url, payload } : { method, url });
      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "listId must be a valid UUID" });
    });

    it("still marks the deprecated untyped item delete on its 400", async () => {
      const app = await buildApp();
      const res = await app.inject({ method: "DELETE", url: "/lists/not-a-uuid/items/tt1" });
      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "listId must be a valid UUID" });
      expect(res.headers.deprecation).toBeDefined();
    });

    it.each([
      `/lists?fields=summary&fields=summary`,
      `/lists/${LIST_ID}/items?limit=1&limit=2`,
      `/items/tt1/lists?type=movie&type=series`,
    ])("refuses a repeated query field: %s", async (url) => {
      const app = await buildApp();
      const res = await app.inject({ method: "GET", url });
      expect(res.statusCode).toBe(400);
      expect(res.json().error).toMatch(/ must be given at most once$/);
    });
  });

  describe("POST /lists", () => {
    it("stops at the most lists a profile can have", async () => {
      prismaMock.list.count.mockResolvedValueOnce(500);
      const app = await buildApp();
      const res = await app.inject({ method: "POST", url: "/lists", payload: { name: "One more", kind: "custom" } });
      expect(res.statusCode).toBe(409);
      expect(res.json()).toMatchObject({ code: "too_many_lists" });
      expect(prismaMock.list.create).not.toHaveBeenCalled();
    });

    it("creates a list scoped to the calling profile", async () => {
      prismaMock.list.create.mockResolvedValue(listRow({ name: "Weekend", kind: "custom" }));
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/lists",
        payload: { name: "  Weekend  ", kind: "custom" },
      });

      expect(res.statusCode).toBe(201);
      expect(prismaMock.list.create).toHaveBeenCalledWith({
        data: { name: "Weekend", kind: "custom", profileId: PROFILE_ID },
      });
      expect(res.json().list).toMatchObject({ name: "Weekend", itemCount: 0 });
    });

    it("rejects a kind that is not one of the known list kinds", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/lists",
        payload: { name: "Weekend", kind: "favourites" },
      });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.list.create).not.toHaveBeenCalled();
    });

    // A second watchlist is never the default — both lookups take the oldest of
    // the kind — so it would sync nothing, and the delete route now refuses to
    // remove anything of that kind, leaving it there for good.
    it.each(["watchlist", "collection"])("refuses to create another %s", async (kind) => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/lists",
        payload: { name: "Second", kind },
      });

      expect(res.statusCode).toBe(409);
      expect(res.json().error).toMatch(/only custom and smart lists/i);
      expect(prismaMock.list.create).not.toHaveBeenCalled();
    });

    it("rejects a name that is only whitespace", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/lists",
        payload: { name: "   ", kind: "custom" },
      });

      expect(res.statusCode).toBe(400);
    });

    // #1000: the web field stops at the same cap; this is the backstop for any
    // other client, and the edge spaces are trimmed before the count.
    it("rejects a name longer than the cap once trimmed", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/lists",
        payload: { name: ` ${"y".repeat(101)} `, kind: "custom" },
      });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toMatch(/at most 100 characters/);
      expect(prismaMock.list.create).not.toHaveBeenCalled();
    });

    it("accepts a name at the cap", async () => {
      prismaMock.list.create.mockResolvedValue(listRow({ name: "y".repeat(100) }));
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/lists",
        payload: { name: "y".repeat(100), kind: "custom" },
      });

      expect(res.statusCode).toBe(201);
      expect(prismaMock.list.create).toHaveBeenCalledWith({
        data: { name: "y".repeat(100), kind: "custom", profileId: PROFILE_ID },
      });
    });
  });

  describe("GET /lists", () => {
    it("returns each list with its item count", async () => {
      prismaMock.list.findMany.mockResolvedValue([
        { ...listRow(), _count: { items: 4 } },
        { ...listRow({ id: OTHER_LIST_ID, name: "Collection", kind: "collection" }), _count: { items: 0 } },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/lists" });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.list.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: { profileId: PROFILE_ID } })
      );
      expect(res.json().lists).toEqual([
        expect.objectContaining({ name: "Watchlist", itemCount: 4 }),
        expect.objectContaining({ name: "Collection", itemCount: 0 }),
      ]);
    });

    it("gives each list its description and up to four cover posters from one query", async () => {
      prismaMock.list.findMany.mockResolvedValue([
        { ...listRow({ kind: "custom", name: "Weekend", description: "Short ones" }), _count: { items: 5 } },
        { ...listRow({ id: OTHER_LIST_ID, name: "Collection", kind: "collection" }), _count: { items: 0 } },
      ]);
      prismaMock.$queryRaw.mockResolvedValue([
        { listId: LIST_ID, poster: "p1" },
        { listId: LIST_ID, poster: "p2" },
        { listId: LIST_ID, poster: "p3" },
        { listId: LIST_ID, poster: "p4" },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/lists" });

      // Covers for every list come from a single query, not one per list.
      expect(prismaMock.$queryRaw).toHaveBeenCalledTimes(1);
      expect(res.json().lists).toEqual([
        expect.objectContaining({ description: "Short ones", covers: ["p1", "p2", "p3", "p4"] }),
        expect.objectContaining({ description: null, covers: [] }),
      ]);
    });

    it("says which lists are ranked (#1268)", async () => {
      prismaMock.list.findMany.mockResolvedValue([
        { ...listRow({ kind: "custom", name: "Top ten", ranked: true }), _count: { items: 10 } },
        { ...listRow({ id: OTHER_LIST_ID, name: "Weekend", kind: "custom", ranked: false }), _count: { items: 2 } },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/lists" });

      expect(res.json().lists).toEqual([
        expect.objectContaining({ name: "Top ten", ranked: true }),
        expect.objectContaining({ name: "Weekend", ranked: false }),
      ]);
    });

    it("skips the cover query for a summary", async () => {
      prismaMock.list.findMany.mockResolvedValue([
        { ...listRow({ kind: "custom", name: "Weekend" }), _count: { items: 5 } },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/lists?fields=summary" });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.$queryRaw).not.toHaveBeenCalled();
      expect(res.json().lists).toEqual([expect.objectContaining({ name: "Weekend", itemCount: 5, covers: [] })]);
      // Nor where the lists show on the TV: only the index's badges want it.
      expect(prismaMock.profileCollections.findUnique).not.toHaveBeenCalled();
      expect(prismaMock.kV.findUnique).not.toHaveBeenCalled();
      expect(res.json().lists[0]).not.toHaveProperty("onTvHome");
    });

    it("says which lists are a Home folder on the TV and which are Stremio catalogs", async () => {
      const custom = (id: string, name: string) => ({ ...listRow({ id, name, kind: "custom" }), _count: { items: 1 } });
      prismaMock.list.findMany.mockResolvedValue([custom(LIST_ID, "Weekend"), custom(OTHER_LIST_ID, "Horror")]);
      prismaMock.profileCollections.findUnique.mockResolvedValue({
        collections: [{ id: "c", title: "Weekend", folders: [{ id: "f", title: "Weekend", sources: [{ provider: "fetch", listId: LIST_ID }] }] }],
      });
      prismaMock.kV.findUnique.mockResolvedValue({ value: JSON.stringify({ enabledCatalogs: [`list:${OTHER_LIST_ID}`] }) });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/lists" });

      expect(prismaMock.profileCollections.findUnique).toHaveBeenCalledWith(expect.objectContaining({ where: { profileId: PROFILE_ID } }));
      expect(res.json().lists).toEqual([
        expect.objectContaining({ id: LIST_ID, onTvHome: true, stremioCatalog: false }),
        expect.objectContaining({ id: OTHER_LIST_ID, onTvHome: false, stremioCatalog: true }),
      ]);
    });

    describe("the watchlist's Trakt mirroring (#1280)", () => {
      const threeKinds = () => [
        { ...listRow(), _count: { items: 1 } },
        { ...listRow({ id: OTHER_LIST_ID, name: "Collection", kind: "collection" }), _count: { items: 0 } },
        { ...listRow({ id: "55555555-5555-4555-8555-555555555555", name: "Weekend", kind: "custom" }), _count: { items: 0 } },
      ];

      it.each([
        ["/lists", true],
        ["/lists", false],
        ["/lists?fields=summary", true],
        ["/lists?fields=summary", false],
      ])("%s says traktMirror %s on the watchlist only", async (url, connected) => {
        prismaMock.list.findMany.mockResolvedValue(threeKinds());
        isTraktConnected.mockResolvedValue(connected);
        const app = await buildApp();

        const res = await app.inject({ method: "GET", url });

        expect(isTraktConnected).toHaveBeenCalledTimes(1);
        expect(isTraktConnected).toHaveBeenCalledWith(PROFILE_ID);
        const [watchlist, collection, custom] = res.json().lists;
        expect(watchlist.traktMirror).toBe(connected);
        expect(collection).not.toHaveProperty("traktMirror");
        expect(custom).not.toHaveProperty("traktMirror");
      });
    });

    it("refuses an unknown fields value", async () => {
      const app = await buildApp();
      const res = await app.inject({ method: "GET", url: "/lists?fields=everything" });
      expect(res.statusCode).toBe(400);
    });

    it("says which service a linked list is kept in step with", async () => {
      prismaMock.list.findMany.mockResolvedValue([
        {
          ...listRow({ kind: "custom", name: "Weekend" }),
          _count: { items: 2 },
          link: linkRow(),
        },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/lists" });

      expect(res.json().lists[0].link).toEqual({
        provider: "trakt",
        remoteId: "123",
        remoteName: "Weekend",
        lastSyncedAt: null,
        lastError: null,
      });
    });
  });

  describe("list links", () => {
    it("lists the profile's lists on a service to link to", async () => {
      listLinks.listLinkTargets.mockResolvedValue([{ id: "123", name: "Weekend", itemCount: 3 }]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/lists/link-targets/mdblist" });

      expect(res.statusCode).toBe(200);
      expect(listLinks.listLinkTargets).toHaveBeenCalledWith(PROFILE_ID, "mdblist", expect.anything());
      expect(res.json().lists).toEqual([{ id: "123", name: "Weekend", itemCount: 3 }]);
    });

    it("rejects a service lists can't be linked to", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/lists/link-targets/simkl" });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "provider must be one of: trakt, mdblist, tmdb" });
    });

    it("links a list and returns the first sync", async () => {
      const sync = { status: "ok", addedLocally: 1, removedLocally: 0, pushedAdds: 2, pushedRemovals: 0, kept: 0, error: null };
      listLinks.linkList.mockResolvedValue({ link: linkRow(), sync });
      prismaMock.listLink.findUnique.mockResolvedValue(linkRow());
      const app = await buildApp();

      const res = await app.inject({
        method: "PUT",
        url: `/lists/${LIST_ID}/link`,
        payload: { provider: "trakt", remoteId: " 123 " },
      });

      expect(res.statusCode).toBe(200);
      expect(listLinks.linkList).toHaveBeenCalledWith(PROFILE_ID, LIST_ID, "trakt", "123", expect.anything());
      expect(res.json()).toMatchObject({ link: { provider: "trakt", remoteId: "123" }, sync });
    });

    it("passes on why a link was refused", async () => {
      const { ListLinkError } = await import("../lib/list-links.js");
      listLinks.linkList.mockRejectedValue(new ListLinkError("Trakt is not connected for this profile", 409));
      const app = await buildApp();

      const res = await app.inject({
        method: "PUT",
        url: `/lists/${LIST_ID}/link`,
        payload: { provider: "trakt", remoteId: "new" },
      });

      expect(res.statusCode).toBe(409);
      expect(res.json().error).toMatch(/not connected/);
    });

    it("reports the service failing as a bad gateway", async () => {
      listLinks.linkList.mockRejectedValue(new Error("Trakt request failed (503) for /users/me/lists: <html>upstream</html>"));
      const app = await buildApp();

      const res = await app.inject({
        method: "PUT",
        url: `/lists/${LIST_ID}/link`,
        payload: { provider: "trakt", remoteId: "123" },
      });

      expect(res.statusCode).toBe(502);
      // What the service sent back is for the log, not the page.
      expect(res.json()).toEqual({ error: "The service didn't answer. Try again in a moment." });
    });

    it("unlinks without touching either list", async () => {
      listLinks.unlinkList.mockResolvedValue(true);
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}/link` });

      expect(res.statusCode).toBe(204);
      expect(listLinks.unlinkList).toHaveBeenCalledWith(PROFILE_ID, LIST_ID);
      expect(prismaMock.list.delete).not.toHaveBeenCalled();
    });

    it("syncs a linked list on request", async () => {
      prismaMock.listLink.findFirst.mockResolvedValue(linkRow());
      prismaMock.listLink.findUnique.mockResolvedValue(linkRow());
      listLinks.syncListLink.mockResolvedValue({ status: "ok" });
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: `/lists/${LIST_ID}/link/sync` });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.listLink.findFirst).toHaveBeenCalledWith({ where: { listId: LIST_ID, profileId: PROFILE_ID } });
    });

    it("pushes a rename of a custom list to its linked list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.list.update.mockResolvedValue(viewRow({ kind: "custom", name: "Renamed" }));
      const app = await buildApp();

      await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload: { name: "Renamed" } });

      expect(listLinks.pushListLinkRename).toHaveBeenCalledWith(LIST_ID, "Renamed", expect.anything());
    });
  });

  describe("a list's cover and backdrop (#1006)", () => {
    const POSTER = "https://image.tmdb.org/t/p/w500/solaris.jpg";
    const BACKDROP = "https://image.tmdb.org/t/p/original/solaris-bg.jpg";

    it("sets a member's poster as the cover and its background as the backdrop", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.list.update.mockResolvedValue(viewRow({ kind: "custom", coverUrl: POSTER, backdropUrl: BACKDROP }));
      prismaMock.$queryRaw.mockResolvedValue([{ found: 1 }]);
      const app = await buildApp();

      const res = await app.inject({
        method: "PATCH",
        url: `/lists/${LIST_ID}`,
        payload: { coverUrl: POSTER, backdropUrl: BACKDROP },
      });

      expect(res.statusCode).toBe(200);
      // Each checked against the list's own titles, by the right column.
      const [coverSql, backdropSql] = prismaMock.$queryRaw.mock.calls.map(([sql]) => sql as { sql: string; values: unknown[] });
      expect(coverSql!.sql).toContain("m.poster =");
      expect(coverSql!.values).toEqual([LIST_ID, POSTER]);
      expect(backdropSql!.sql).toContain("m.background =");
      expect(backdropSql!.values).toEqual([LIST_ID, BACKDROP]);
      expect(prismaMock.list.update).toHaveBeenCalledWith({
        where: { id: LIST_ID },
        data: { coverUrl: POSTER, backdropUrl: BACKDROP },
        include: LIST_VIEW_INCLUDE,
      });
    });

    it("goes back to automatic on null, with nothing to check", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.list.update.mockResolvedValue(viewRow({ kind: "custom" }));
      const app = await buildApp();

      const res = await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload: { coverUrl: null, backdropUrl: null } });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.$queryRaw).not.toHaveBeenCalled();
      expect(prismaMock.list.update).toHaveBeenCalledWith({
        where: { id: LIST_ID },
        data: { coverUrl: null, backdropUrl: null },
        include: LIST_VIEW_INCLUDE,
      });
    });

    it("refuses art that isn't a member title's", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.$queryRaw.mockResolvedValue([]);
      const app = await buildApp();

      const res = await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload: { coverUrl: POSTER } });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toBe("coverUrl must be the poster of a title in this list");
      expect(prismaMock.list.update).not.toHaveBeenCalled();
    });

    it.each([
      ["an http address", { coverUrl: "http://image.tmdb.org/t/p/w500/a.jpg" }],
      ["something that isn't a URL", { backdropUrl: "not a url" }],
      ["a number", { coverUrl: 7 }],
      ["a data URL", { backdropUrl: "data:image/png;base64,AAAA" }],
    ])("refuses %s before looking the list up", async (_label, payload) => {
      const app = await buildApp();

      const res = await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
      expect(prismaMock.list.update).not.toHaveBeenCalled();
    });

    it("returns both from GET /lists, null when automatic, in a summary too", async () => {
      prismaMock.list.findMany.mockResolvedValue([
        { ...listRow({ kind: "custom", name: "Picked", coverUrl: POSTER, backdropUrl: BACKDROP }), _count: { items: 1 } },
        { ...listRow({ id: OTHER_LIST_ID }), _count: { items: 0 } },
      ]);
      const app = await buildApp();

      for (const url of ["/lists", "/lists?fields=summary"]) {
        const res = await app.inject({ method: "GET", url });
        expect(res.json().lists).toEqual([
          expect.objectContaining({ coverUrl: POSTER, backdropUrl: BACKDROP }),
          expect.objectContaining({ coverUrl: null, backdropUrl: null }),
        ]);
      }
    });

    it("offers the list's posters and backgrounds once each, with their titles' names", async () => {
      prismaMock.list.findFirst.mockResolvedValue({ id: LIST_ID });
      prismaMock.$queryRaw.mockResolvedValue([
        { name: "Solaris", poster: POSTER, background: BACKDROP },
        { name: "Stalker", poster: "https://image.tmdb.org/t/p/w500/stalker.jpg", background: null },
        // The same art twice, and art that PATCH would refuse: neither offered again.
        { name: "Solaris (again)", poster: POSTER, background: "http://insecure.example/bg.jpg" },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/art` });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.list.findFirst).toHaveBeenCalledWith(
        expect.objectContaining({ where: { id: LIST_ID, profileId: PROFILE_ID } })
      );
      expect(res.json()).toEqual({
        posters: [
          { url: POSTER, name: "Solaris" },
          { url: "https://image.tmdb.org/t/p/w500/stalker.jpg", name: "Stalker" },
        ],
        backdrops: [{ url: BACKDROP, name: "Solaris" }],
      });
    });

    it("404s the art of another profile's list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/art` });

      expect(res.statusCode).toBe(404);
      expect(prismaMock.$queryRaw).not.toHaveBeenCalled();
    });
  });

  describe("PATCH /lists/:id", () => {
    it("renames a list the profile owns", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.list.update.mockResolvedValue(viewRow({ name: "Renamed" }));
      const app = await buildApp();

      const res = await app.inject({
        method: "PATCH",
        url: `/lists/${LIST_ID}`,
        payload: { name: "  Renamed  " },
      });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.list.update).toHaveBeenCalledWith({
        where: { id: LIST_ID },
        data: { name: "Renamed" },
        include: LIST_VIEW_INCLUDE,
      });
      // The shape GET /lists gives (#1435), not the row: no profile id.
      expect(res.json().list).toMatchObject({ id: LIST_ID, name: "Renamed", itemCount: 0, covers: [], link: null });
      expect(res.json().list).not.toHaveProperty("profileId");
    });

    it("sets a description without touching the name or the linked list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom", name: "Weekend" }));
      prismaMock.list.update.mockResolvedValue(viewRow({ kind: "custom", name: "Weekend", description: "Short" }));
      const app = await buildApp();

      const res = await app.inject({
        method: "PATCH",
        url: `/lists/${LIST_ID}`,
        payload: { description: "  Short  " },
      });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.list.update).toHaveBeenCalledWith({ where: { id: LIST_ID }, data: { description: "Short" }, include: LIST_VIEW_INCLUDE });
      expect(listLinks.pushListLinkRename).not.toHaveBeenCalled();
    });

    // #1268: numbered in its own order.
    it("turns ranking on and off, and refuses anything but a boolean", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.list.update.mockResolvedValue(viewRow());
      const app = await buildApp();

      const on = await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload: { ranked: true } });
      expect(on.statusCode).toBe(200);
      expect(prismaMock.list.update).toHaveBeenCalledWith({ where: { id: LIST_ID }, data: { ranked: true }, include: LIST_VIEW_INCLUDE });

      await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload: { ranked: false } });
      expect(prismaMock.list.update).toHaveBeenLastCalledWith({ where: { id: LIST_ID }, data: { ranked: false }, include: LIST_VIEW_INCLUDE });

      prismaMock.list.update.mockClear();
      for (const ranked of ["yes", 1, null]) {
        const res = await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload: { ranked } });
        expect(res.statusCode).toBe(400);
        expect(res.json().error).toBe("ranked must be a boolean");
      }
      expect(prismaMock.list.update).not.toHaveBeenCalled();
    });

    it("clears the description on an empty string", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.list.update.mockResolvedValue(viewRow());
      const app = await buildApp();

      await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload: { description: "" } });

      expect(prismaMock.list.update).toHaveBeenCalledWith({ where: { id: LIST_ID }, data: { description: null }, include: LIST_VIEW_INCLUDE });
    });

    it("rejects an over-long description and an empty body", async () => {
      const app = await buildApp();

      const long = await app.inject({
        method: "PATCH",
        url: `/lists/${LIST_ID}`,
        payload: { description: "x".repeat(281) },
      });
      const empty = await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload: {} });

      expect(long.statusCode).toBe(400);
      expect(empty.statusCode).toBe(400);
      expect(prismaMock.list.update).not.toHaveBeenCalled();
    });

    // #1000: the same cap as create, and the same message, so a form never
    // has to learn a second wording.
    it("rejects a rename longer than the cap once trimmed", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      const app = await buildApp();

      const res = await app.inject({
        method: "PATCH",
        url: `/lists/${LIST_ID}`,
        payload: { name: ` ${"y".repeat(101)} ` },
      });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toMatch(/at most 100 characters/);
      expect(prismaMock.list.update).not.toHaveBeenCalled();
    });

    it("rejects an id that is not a UUID before touching the database", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "PATCH", url: "/lists/not-a-uuid", payload: { name: "x" } });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
    });

    it("404s on a list belonging to another profile", async () => {
      // The lookup is scoped by profileId, so another profile's list simply
      // isn't found — it must not be reported as existing-but-forbidden.
      prismaMock.list.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload: { name: "x" } });

      expect(res.statusCode).toBe(404);
      expect(prismaMock.list.update).not.toHaveBeenCalled();
    });
  });

  describe("PUT /lists/order", () => {
    const THIRD_LIST_ID = "55555555-5555-4555-8555-555555555555";

    it("asks for the profile's lists in their arranged order, then creation order", async () => {
      prismaMock.list.findMany.mockResolvedValue([]);
      const app = await buildApp();

      await app.inject({ method: "GET", url: "/lists?fields=summary" });

      expect(prismaMock.list.findMany).toHaveBeenCalledWith(
        expect.objectContaining({
          orderBy: [{ position: { sort: "asc", nulls: "last" } }, { createdAt: "asc" }, { id: "asc" }],
        })
      );
    });

    it("returns each list's position, null when never arranged", async () => {
      prismaMock.list.findMany.mockResolvedValue([
        { ...listRow({ id: OTHER_LIST_ID, kind: "custom", name: "Horror", position: 0 }), _count: { items: 1 } },
        { ...listRow(), _count: { items: 0 } },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/lists?fields=summary" });

      expect(res.json().lists.map((list: { position: number | null }) => list.position)).toEqual([0, null]);
    });

    it("writes the named custom lists' positions in one transaction and unarranges the rest", async () => {
      prismaMock.list.findMany.mockResolvedValue([{ id: LIST_ID }, { id: OTHER_LIST_ID }, { id: THIRD_LIST_ID }]);
      prismaMock.list.updateMany.mockResolvedValue({ count: 1 });
      const app = await buildApp();

      const res = await app.inject({ method: "PUT", url: "/lists/order", payload: { ids: [OTHER_LIST_ID, LIST_ID] } });

      expect(res.statusCode).toBe(204);
      // Only this profile's custom lists can be named.
      expect(prismaMock.list.findMany).toHaveBeenCalledWith({
        where: { profileId: PROFILE_ID, kind: { in: ["custom", "smart"] } },
        select: { id: true },
      });
      expect(prismaMock.$transaction).toHaveBeenCalledTimes(1);
      expect(prismaMock.list.updateMany).toHaveBeenNthCalledWith(1, {
        where: { profileId: PROFILE_ID, kind: { in: ["custom", "smart"] }, id: { notIn: [OTHER_LIST_ID, LIST_ID] } },
        data: { position: null },
      });
      expect(prismaMock.list.updateMany).toHaveBeenNthCalledWith(2, {
        where: { id: OTHER_LIST_ID, profileId: PROFILE_ID },
        data: { position: 0 },
      });
      expect(prismaMock.list.updateMany).toHaveBeenNthCalledWith(3, {
        where: { id: LIST_ID, profileId: PROFILE_ID },
        data: { position: 1 },
      });
    });

    it("refuses another profile's list, or a built-in one, and changes nothing", async () => {
      // THIRD_LIST_ID is not among this profile's custom lists: another
      // profile's list, or this profile's watchlist, reads the same here.
      prismaMock.list.findMany.mockResolvedValue([{ id: LIST_ID }]);
      const app = await buildApp();

      const res = await app.inject({ method: "PUT", url: "/lists/order", payload: { ids: [LIST_ID, THIRD_LIST_ID] } });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toContain(THIRD_LIST_ID);
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
      expect(prismaMock.list.updateMany).not.toHaveBeenCalled();
    });

    it.each([
      ["no ids", {}],
      ["ids that aren't an array", { ids: LIST_ID }],
      ["an id that isn't a uuid", { ids: ["nope"] }],
      ["a list named twice", { ids: [LIST_ID, LIST_ID] }],
    ])("refuses %s", async (_label, payload) => {
      const app = await buildApp();

      const res = await app.inject({ method: "PUT", url: "/lists/order", payload });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.list.findMany).not.toHaveBeenCalled();
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });
  });

  describe("PUT /lists/:id/order", () => {
    const order = [
      { type: "movie", imdbId: "tt2" },
      { type: "series", imdbId: "tt1" },
    ];

    it("writes positions for the named items in one transaction", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.findMany.mockResolvedValue([
        { type: "series", imdbId: "tt1" },
        { type: "movie", imdbId: "tt2" },
        { type: "movie", imdbId: "tt3" },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "PUT", url: `/lists/${LIST_ID}/order`, payload: { items: order } });

      expect(res.statusCode).toBe(204);
      expect(prismaMock.$transaction).toHaveBeenCalledTimes(1);
      // Everything goes back to unarranged first, so a title the body leaves
      // out sorts after the ones it names.
      expect(prismaMock.listItem.updateMany).toHaveBeenCalledWith({
        where: { listId: LIST_ID },
        data: { position: null },
      });
      const [sql] = prismaMock.$executeRaw.mock.calls[0] as [{ values: unknown[] }];
      expect(sql.values).toEqual(["movie", "tt2", 0, "series", "tt1", 1, LIST_ID]);
    });

    it("refuses an item that isn't in the list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.findMany.mockResolvedValue([{ type: "series", imdbId: "tt1" }]);
      const app = await buildApp();

      const res = await app.inject({ method: "PUT", url: `/lists/${LIST_ID}/order`, payload: { items: order } });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });

    it.each([
      ["no items", {}],
      ["a bad type", { items: [{ type: "episode", imdbId: "tt1" }] }],
      ["a duplicate", { items: [order[0], order[0]] }],
    ])("rejects %s before looking the list up", async (_label, payload) => {
      const app = await buildApp();

      const res = await app.inject({ method: "PUT", url: `/lists/${LIST_ID}/order`, payload });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
    });

    it("applies a move to the stretch it names and keeps the rest in place", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.findMany.mockResolvedValue([
        { type: "movie", imdbId: "tt0" },
        { type: "series", imdbId: "tt1" },
        { type: "movie", imdbId: "tt2" },
        { type: "movie", imdbId: "tt3" },
      ]);
      const app = await buildApp();

      const res = await app.inject({
        method: "PUT",
        url: `/lists/${LIST_ID}/order`,
        payload: { items: order, from: 1 },
      });

      expect(res.statusCode).toBe(204);
      expect(prismaMock.listItem.findMany).toHaveBeenCalledWith(
        expect.objectContaining({
          orderBy: [{ position: { sort: "asc", nulls: "last" } }, { addedAt: "desc" }, { type: "asc" }, { imdbId: "asc" }],
        })
      );
      expect(prismaMock.listItem.updateMany).not.toHaveBeenCalled();
      const [sql] = prismaMock.$executeRaw.mock.calls[0] as [{ values: unknown[] }];
      expect(sql.values).toEqual([
        ["movie", "movie", "series", "movie"],
        ["tt0", "tt2", "tt1", "tt3"],
        [0, 1, 2, 3],
        LIST_ID,
      ]);
    });

    it("refuses a move whose stretch no longer holds those titles", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.findMany.mockResolvedValue([
        { type: "movie", imdbId: "tt2" },
        { type: "movie", imdbId: "tt3" },
        { type: "series", imdbId: "tt1" },
      ]);
      const app = await buildApp();

      const res = await app.inject({
        method: "PUT",
        url: `/lists/${LIST_ID}/order`,
        payload: { items: order, from: 1 },
      });

      expect(res.statusCode).toBe(409);
      expect(prismaMock.$executeRaw).not.toHaveBeenCalled();
    });

    it("rejects a from that isn't a non-negative integer", async () => {
      const app = await buildApp();
      const res = await app.inject({
        method: "PUT",
        url: `/lists/${LIST_ID}/order`,
        payload: { items: order, from: -1 },
      });
      expect(res.statusCode).toBe(400);
      expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
    });

    // #1394: a reorder based on an order someone else has changed since.
    describe("expected", () => {
      const current = [
        { type: "movie", imdbId: "tt0" },
        { type: "series", imdbId: "tt1" },
        { type: "movie", imdbId: "tt2" },
        { type: "movie", imdbId: "tt3" },
      ];

      it("applies a move whose stretch is still in the order the caller read", async () => {
        prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
        prismaMock.listItem.findMany.mockResolvedValue(current);
        const app = await buildApp();

        const res = await app.inject({
          method: "PUT",
          url: `/lists/${LIST_ID}/order`,
          payload: { items: order, from: 1, expected: listOrderFingerprint(current.slice(1, 3)) },
        });

        expect(res.statusCode).toBe(204);
        expect(prismaMock.$executeRaw).toHaveBeenCalledTimes(1);
      });

      it("refuses a move whose stretch holds the same titles in another order", async () => {
        prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
        prismaMock.listItem.findMany.mockResolvedValue(current);
        const app = await buildApp();

        // Read as tt2, tt1; another tab has since put tt1 first.
        const res = await app.inject({
          method: "PUT",
          url: `/lists/${LIST_ID}/order`,
          payload: { items: order, from: 1, expected: listOrderFingerprint([current[2]!, current[1]!]) },
        });

        expect(res.statusCode).toBe(409);
        expect(prismaMock.$executeRaw).not.toHaveBeenCalled();
      });

      it("writes a whole order based on the order the list still has", async () => {
        prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
        prismaMock.listItem.findMany.mockResolvedValue(current);
        const app = await buildApp();

        const res = await app.inject({
          method: "PUT",
          url: `/lists/${LIST_ID}/order`,
          payload: { items: order, expected: listOrderFingerprint(current) },
        });

        expect(res.statusCode).toBe(204);
        expect(prismaMock.listItem.updateMany).toHaveBeenCalledWith({
          where: { listId: LIST_ID },
          data: { position: null },
        });
        const [sql] = prismaMock.$executeRaw.mock.calls[0] as [{ values: unknown[] }];
        expect(sql.values).toEqual([["movie", "series"], ["tt2", "tt1"], [0, 1], LIST_ID]);
      });

      it("refuses a whole order based on a stale one and changes nothing", async () => {
        prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
        prismaMock.listItem.findMany.mockResolvedValue(current);
        const app = await buildApp();

        const res = await app.inject({
          method: "PUT",
          url: `/lists/${LIST_ID}/order`,
          payload: { items: order, expected: listOrderFingerprint([...current].reverse()) },
        });

        expect(res.statusCode).toBe(409);
        expect(prismaMock.listItem.updateMany).not.toHaveBeenCalled();
        expect(prismaMock.$executeRaw).not.toHaveBeenCalled();
      });

      it("still refuses a title that isn't in the list", async () => {
        prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
        prismaMock.listItem.findMany.mockResolvedValue(current.slice(1, 2));
        const app = await buildApp();

        const res = await app.inject({
          method: "PUT",
          url: `/lists/${LIST_ID}/order`,
          payload: { items: order, expected: listOrderFingerprint(current.slice(1, 2)) },
        });

        expect(res.statusCode).toBe(400);
        expect(prismaMock.$executeRaw).not.toHaveBeenCalled();
      });
    });

    // #1394: a merge's new titles after an arranged list's own.
    describe("append", () => {
      it("places the named unarranged titles after the arranged ones in the order given", async () => {
        prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
        prismaMock.listItem.findMany.mockResolvedValue([
          { type: "movie", imdbId: "tt0", position: 0 },
          { type: "series", imdbId: "tt1", position: 1 },
          { type: "movie", imdbId: "tt2", position: null },
          { type: "movie", imdbId: "tt3", position: null },
          { type: "movie", imdbId: "tt4", position: null },
        ]);
        const app = await buildApp();

        const res = await app.inject({
          method: "PUT",
          url: `/lists/${LIST_ID}/order`,
          payload: {
            items: [
              { type: "movie", imdbId: "tt3" },
              { type: "movie", imdbId: "tt9" },
              { type: "movie", imdbId: "tt2" },
            ],
            append: true,
          },
        });

        expect(res.statusCode).toBe(204);
        expect(prismaMock.listItem.updateMany).not.toHaveBeenCalled();
        // tt9 has left the list: skipped, not refused. tt4 isn't named, so it
        // stays unarranged (not written), for a later append to place.
        const [sql] = prismaMock.$executeRaw.mock.calls[0] as [{ values: unknown[] }];
        expect(sql.values).toEqual([
          ["movie", "series", "movie", "movie"],
          ["tt0", "tt1", "tt3", "tt2"],
          [0, 1, 2, 3],
          LIST_ID,
        ]);
      });

      it("leaves a named title another request has already placed where it is", async () => {
        prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
        // Another tab arranged the list with tt2 first after the merge added it.
        prismaMock.listItem.findMany.mockResolvedValue([
          { type: "movie", imdbId: "tt2", position: 0 },
          { type: "movie", imdbId: "tt0", position: 1 },
        ]);
        const app = await buildApp();

        const res = await app.inject({
          method: "PUT",
          url: `/lists/${LIST_ID}/order`,
          payload: { items: [{ type: "movie", imdbId: "tt2" }], append: true },
        });

        expect(res.statusCode).toBe(204);
        expect(prismaMock.$executeRaw).not.toHaveBeenCalled();
      });

      it.each([
        ["from", { from: 0 }],
        ["expected", { expected: "abc" }],
      ])("can't be combined with %s", async (_label, extra) => {
        const app = await buildApp();
        const res = await app.inject({
          method: "PUT",
          url: `/lists/${LIST_ID}/order`,
          payload: { items: order, append: true, ...extra },
        });
        expect(res.statusCode).toBe(400);
        expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
      });
    });

    it.each([
      ["an empty expected", { expected: "" }],
      ["a non-boolean append", { append: "yes" }],
    ])("rejects %s before looking the list up", async (_label, extra) => {
      const app = await buildApp();
      const res = await app.inject({ method: "PUT", url: `/lists/${LIST_ID}/order`, payload: { items: order, ...extra } });
      expect(res.statusCode).toBe(400);
      expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
    });

    it("404s on another profile's list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "PUT", url: `/lists/${LIST_ID}/order`, payload: { items: order } });

      expect(res.statusCode).toBe(404);
    });
  });

  describe("POST /lists/:listId/items/remove", () => {
    const items = [
      { type: "movie", imdbId: "tt1" },
      { type: "series", imdbId: "tt2" },
      { type: "movie", imdbId: "tt-gone" },
    ];

    it("removes the named items in one delete and reports the ones it found", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.findMany.mockResolvedValue([
        { type: "movie", imdbId: "tt1" },
        { type: "series", imdbId: "tt2" },
      ]);
      prismaMock.listItem.deleteMany.mockResolvedValue({ count: 2 });
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: `/lists/${LIST_ID}/items/remove`, payload: { items } });

      expect(res.statusCode).toBe(200);
      expect(res.json().removed).toEqual(items.slice(0, 2));
      expect(prismaMock.listItem.deleteMany).toHaveBeenCalledTimes(1);
      expect(prismaMock.listItem.deleteMany).toHaveBeenCalledWith({
        where: { listId: LIST_ID, OR: items },
      });
      expect(listLinks.pushListLinkChange).toHaveBeenCalledTimes(2);
      expect(listLinks.pushListLinkChange).toHaveBeenCalledWith(
        LIST_ID,
        "remove",
        { type: "series", imdbId: "tt2" },
        expect.anything()
      );
    });

    it("mirrors each removal to Trakt for a watchlist", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "watchlist" }));
      prismaMock.listItem.findMany.mockResolvedValue([
        { type: "movie", imdbId: "tt1" },
        { type: "series", imdbId: "tt2" },
      ]);
      prismaMock.listItem.deleteMany.mockResolvedValue({ count: 2 });
      const app = await buildApp();

      await app.inject({ method: "POST", url: `/lists/${LIST_ID}/items/remove`, payload: { items } });

      await vi.waitFor(() => expect(pushTraktWatchlistChange).toHaveBeenCalledTimes(2));
      expect(pushTraktWatchlistChange).toHaveBeenCalledWith(
        "remove",
        { type: "series", imdbId: "tt2" },
        expect.anything(),
        PROFILE_ID
      );
      expect(listLinks.pushListLinkChange).not.toHaveBeenCalled();
    });

    it("caps how many titles one call can name", async () => {
      const app = await buildApp();
      const tooMany = Array.from({ length: 501 }, (_, i) => ({ type: "movie", imdbId: `tt${i}` }));

      const res = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items/remove`,
        payload: { items: tooMany },
      });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.listItem.deleteMany).not.toHaveBeenCalled();
    });

    it("404s on another profile's list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: `/lists/${LIST_ID}/items/remove`, payload: { items } });

      expect(res.statusCode).toBe(404);
      expect(prismaMock.listItem.deleteMany).not.toHaveBeenCalled();
    });
  });

  describe("POST /lists/resolve (#1271)", () => {
    const payload = (imdbId: string, type: "movie" | "series", name: string) => ({
      imdbId,
      type,
      tmdbId: 1,
      name,
      year: 1999,
      poster: `https://image.tmdb.org/t/p/w500/${imdbId}.jpg`,
      background: null,
      description: `About ${name}`,
      genres: type === "movie" ? ["Crime"] : ["Drama"],
      rating: 8.5,
      voteCount: null,
      totalSeasons: null,
      totalEpisodes: null,
      runtime: null,
      certification: null,
      status: null,
      network: null,
      releaseDate: null,
    });
    const resolveReference = vi.fn(async (line: string) => {
      if (line === "tt0110912" || line === "imdb.com/title/tt0110912") return [payload("tt0110912", "movie", "Pulp Fiction")];
      if (line === "https://www.imdb.com/title/tt0133093/") return [payload("tt0133093", "movie", "The Matrix")];
      if (line === "https://www.themoviedb.org/tv/1399") return [payload("tt0944947", "series", "Game of Thrones")];
      if (line === "tt9999999") return [];
      return null;
    });

    beforeEach(() => {
      getTmdb.mockResolvedValue({ resolveReference });
      upsertMetadata.mockResolvedValue(undefined);
    });

    it("resolves an IMDb id, an IMDb link and a TMDB link, and skips free text and unknown ids", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/lists/resolve",
        payload: {
          lines: [
            "tt0110912",
            " https://www.imdb.com/title/tt0133093/ ",
            "",
            "https://www.themoviedb.org/tv/1399",
            "Pulp Fiction",
            "tt9999999",
          ],
        },
      });

      expect(res.statusCode).toBe(200);
      // Genres and rating too, so the list's filters see a pasted title at once.
      expect(res.json()).toEqual({
        results: [
          { line: "tt0110912", type: "movie", imdbId: "tt0110912", name: "Pulp Fiction", year: 1999, poster: "https://image.tmdb.org/t/p/w500/tt0110912.jpg", description: "About Pulp Fiction", genres: ["Crime"], rating: 8.5 },
          { line: "https://www.imdb.com/title/tt0133093/", type: "movie", imdbId: "tt0133093", name: "The Matrix", year: 1999, poster: "https://image.tmdb.org/t/p/w500/tt0133093.jpg", description: "About The Matrix", genres: ["Crime"], rating: 8.5 },
          { line: "https://www.themoviedb.org/tv/1399", type: "series", imdbId: "tt0944947", name: "Game of Thrones", year: 1999, poster: "https://image.tmdb.org/t/p/w500/tt0944947.jpg", description: "About Game of Thrones", genres: ["Drama"], rating: 8.5 },
        ],
        skipped: [
          { line: "Pulp Fiction", reason: "not recognised" },
          { line: "tt9999999", reason: "not found" },
        ],
      });
      // Stored as a search's results are, so an added title has its metadata.
      expect(upsertMetadata).toHaveBeenCalledTimes(3);
    });

    it("looks a repeated line up once, and shows a title two lines name once", async () => {
      resolveReference.mockClear();
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/lists/resolve",
        payload: { lines: ["tt0110912", " tt0110912 ", "imdb.com/title/tt0110912"] },
      });

      expect(res.statusCode).toBe(200);
      expect(resolveReference).toHaveBeenCalledTimes(2);
      expect(res.json().results).toEqual([expect.objectContaining({ line: "tt0110912", imdbId: "tt0110912" })]);
      expect(res.json().skipped).toEqual([]);
    });

    it("refuses more than 100 lines without asking TMDB", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/lists/resolve",
        payload: { lines: Array.from({ length: 101 }, (_, i) => `tt${String(1000000 + i)}`) },
      });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toBe("At most 100 lines at a time");
      expect(getTmdb).not.toHaveBeenCalled();
    });

    it("refuses a body without lines, or with no line in it", async () => {
      const app = await buildApp();

      const missing = await app.inject({ method: "POST", url: "/lists/resolve", payload: { lines: "tt0110912" } });
      const empty = await app.inject({ method: "POST", url: "/lists/resolve", payload: { lines: ["", "  "] } });

      expect(missing.statusCode).toBe(400);
      expect(empty.statusCode).toBe(400);
      expect(getTmdb).not.toHaveBeenCalled();
    });
  });

  describe("POST /lists/:listId/items/add", () => {
    const items = [
      { type: "movie", imdbId: "tt1", title: "One" },
      { type: "series", imdbId: "tt2" },
      { type: "movie", imdbId: "tt99" },
    ];

    it("adds the titles not yet in the list in one insert and reports them", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.findMany.mockResolvedValue([{ type: "movie", imdbId: "tt99" }]);
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: `/lists/${LIST_ID}/items/add`, payload: { items } });

      expect(res.statusCode).toBe(200);
      expect(res.json().added).toEqual([
        { type: "movie", imdbId: "tt1" },
        { type: "series", imdbId: "tt2" },
      ]);
      expect(prismaMock.listItem.createMany).toHaveBeenCalledTimes(1);
      expect(prismaMock.listItem.createMany).toHaveBeenCalledWith({
        data: [
          { listId: LIST_ID, type: "movie", imdbId: "tt1" },
          { listId: LIST_ID, type: "series", imdbId: "tt2" },
        ],
        skipDuplicates: true,
      });
      expect(prismaMock.item.createMany).toHaveBeenCalledWith({
        data: [
          { type: "movie", imdbId: "tt1", title: "One" },
          { type: "series", imdbId: "tt2" },
        ],
        skipDuplicates: true,
      });
      expect(listLinks.pushListLinkChange).toHaveBeenCalledTimes(2);
      expect(listLinks.pushListLinkChange).toHaveBeenCalledWith(
        LIST_ID,
        "add",
        { type: "series", imdbId: "tt2" },
        expect.anything()
      );
    });

    it("mirrors each add to Trakt and the other trackers for a watchlist", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "watchlist" }));
      prismaMock.listItem.findMany.mockResolvedValue([]);
      const app = await buildApp();

      await app.inject({ method: "POST", url: `/lists/${LIST_ID}/items/add`, payload: { items } });

      await vi.waitFor(() => expect(pushWatchlistAddToTrackers).toHaveBeenCalledTimes(3));
      expect(pushTraktWatchlistChange).toHaveBeenCalledWith(
        "add",
        { type: "series", imdbId: "tt2" },
        expect.anything(),
        PROFILE_ID
      );
      expect(listLinks.pushListLinkChange).not.toHaveBeenCalled();
    });

    it("gives an Item row that already existed the name sent with it, in one update", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.findMany.mockResolvedValue([]);
      const app = await buildApp();

      await app.inject({ method: "POST", url: `/lists/${LIST_ID}/items/add`, payload: { items } });

      expect(prismaMock.$executeRaw).toHaveBeenCalledTimes(1);
      const sql = prismaMock.$executeRaw.mock.calls[0]![0] as { values: unknown[] };
      // Only the titled one: tt2 and tt99 were sent without a name and keep theirs.
      expect(sql.values).toEqual([["movie"], ["tt1"], ["One"]]);
    });

    it("adds nothing when every title is already there", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.findMany.mockResolvedValue(items.map(({ type, imdbId }) => ({ type, imdbId })));
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: `/lists/${LIST_ID}/items/add`, payload: { items } });

      expect(res.json().added).toEqual([]);
      expect(prismaMock.listItem.createMany).not.toHaveBeenCalled();
    });

    // #1001: an Undo re-adds with the addedAt each title had, so the order and
    // the recent strip read the same after it as before the removal. A fresh
    // add sends none and keeps the default.
    it("restores the addedAt each title had, and refuses one from the future or malformed", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.findMany.mockResolvedValue([]);
      const app = await buildApp();
      const addedAt = new Date(Date.now() - 86_400_000).toISOString();

      const res = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items/add`,
        payload: { items: [{ type: "movie", imdbId: "tt1", addedAt }, { type: "series", imdbId: "tt2" }] },
      });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.listItem.createMany).toHaveBeenCalledWith({
        data: [
          { listId: LIST_ID, type: "movie", imdbId: "tt1", addedAt: new Date(addedAt) },
          { listId: LIST_ID, type: "series", imdbId: "tt2" },
        ],
        skipDuplicates: true,
      });

      const future = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items/add`,
        payload: {
          items: [{ type: "movie", imdbId: "tt3", addedAt: new Date(Date.now() + 60_000).toISOString() }],
        },
      });
      expect(future.statusCode).toBe(400);
      expect(future.json().error).toMatch(/cannot be in the future/);

      const malformed = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items/add`,
        payload: { items: [{ type: "movie", imdbId: "tt3", addedAt: "not a date" }] },
      });
      expect(malformed.statusCode).toBe(400);
      expect(malformed.json().error).toMatch(/ISO timestamp/);
    });

    it("caps how many titles one call can name, and refuses a bad id", async () => {
      const app = await buildApp();
      const tooMany = Array.from({ length: 501 }, (_, i) => ({ type: "movie", imdbId: `tt${i}` }));

      const res = await app.inject({ method: "POST", url: `/lists/${LIST_ID}/items/add`, payload: { items: tooMany } });
      expect(res.statusCode).toBe(400);

      const bad = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items/add`,
        payload: { items: [{ type: "movie", imdbId: "not an id" }] },
      });
      expect(bad.statusCode).toBe(400);
      expect(prismaMock.listItem.createMany).not.toHaveBeenCalled();
    });

    it("404s on another profile's list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: `/lists/${LIST_ID}/items/add`, payload: { items } });

      expect(res.statusCode).toBe(404);
      expect(prismaMock.listItem.createMany).not.toHaveBeenCalled();
    });
  });

  describe("DELETE /lists/:id", () => {
    it("deletes a list the profile owns", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ name: "Sci-Fi Night", kind: "custom" }));
      prismaMock.list.delete.mockResolvedValue(listRow({ kind: "custom" }));
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}` });

      expect(res.statusCode).toBe(204);
      expect(prismaMock.list.delete).toHaveBeenCalledWith({ where: { id: LIST_ID } });
    });

    // Items cascade off the list, so a delete here doesn't just remove a
    // container the app would recreate — it empties a watch history's worth of
    // entries with no way back.
    it("refuses to delete the default watchlist", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}` });

      expect(res.statusCode).toBe(409);
      expect(res.json().error).toMatch(/watchlist/i);
      expect(prismaMock.list.delete).not.toHaveBeenCalled();
    });

    // An install can already hold two watchlists — the lookup used to key on the
    // name as well as the kind, so a rename spawned a second one. The younger row
    // is not the default, syncs nothing, and has to stay removable.
    it("deletes a duplicate watchlist that isn't the default one", async () => {
      const duplicate = listRow({ id: OTHER_LIST_ID, createdAt: new Date("2026-02-01T00:00:00Z") });
      prismaMock.list.findFirst
        .mockResolvedValueOnce(duplicate) // the row addressed by the URL
        .mockResolvedValueOnce(listRow()); // the older row, which is the default
      prismaMock.list.delete.mockResolvedValue(duplicate);
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${OTHER_LIST_ID}` });

      expect(res.statusCode).toBe(204);
      expect(prismaMock.list.delete).toHaveBeenCalledWith({ where: { id: OTHER_LIST_ID } });
    });

    it("refuses to delete the default collection", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ name: "Collection", kind: "collection" }));
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}` });

      expect(res.statusCode).toBe(409);
      expect(res.json().error).toMatch(/collection/i);
      expect(prismaMock.list.delete).not.toHaveBeenCalled();
    });

    it("404s when the list is not the profile's", async () => {
      prismaMock.list.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}` });

      expect(res.statusCode).toBe(404);
      expect(prismaMock.list.delete).not.toHaveBeenCalled();
    });

    // #997: a row left pointing at a deleted list could only say it was missing.
    it("takes the list's Home-folder sources with it, in the same transaction, as the next version", async () => {
      const homeFolders = [
        {
          id: "c1",
          title: "Family",
          folders: [
            {
              id: "f1",
              title: "Movie night",
              sources: [
                { provider: "fetch", listId: LIST_ID, title: "Sci-Fi Night" },
                { provider: "fetch", listId: OTHER_LIST_ID, title: "Comedies" },
              ],
            },
            { id: "f2", title: "Weekend", sources: [{ provider: "fetch", listId: LIST_ID }] },
          ],
        },
      ];
      prismaMock.list.findFirst.mockResolvedValue(listRow({ name: "Sci-Fi Night", kind: "custom" }));
      prismaMock.list.delete.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.profileCollections.findUnique.mockResolvedValue({ collections: homeFolders, version: 7 });
      prismaMock.profileCollections.updateMany.mockResolvedValue({ count: 1 });
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}` });

      expect(res.statusCode).toBe(204);
      expect(prismaMock.$transaction).toHaveBeenCalledTimes(1);
      const write = prismaMock.profileCollections.updateMany.mock.calls[0]![0] as {
        where: unknown;
        data: { collections: typeof homeFolders; version: number };
      };
      expect(write.where).toEqual({ profileId: PROFILE_ID, version: 7 });
      expect(write.data.version).toBe(8);
      // The folders stay, with what else they hold.
      expect(write.data.collections[0]!.folders).toEqual([
        { id: "f1", title: "Movie night", sources: [{ provider: "fetch", listId: OTHER_LIST_ID, title: "Comedies" }] },
        { id: "f2", title: "Weekend", sources: [] },
      ]);
      expect(prismaMock.list.delete).toHaveBeenCalledWith({ where: { id: LIST_ID } });
    });

    it("re-reads the Home folders when another save lands between the read and the write", async () => {
      const folders = (version: number) => ({
        collections: [{ id: "c1", title: "Family", folders: [{ id: "f1", title: "F", sources: [{ provider: "fetch", listId: LIST_ID }] }] }],
        version,
      });
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.list.delete.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.profileCollections.findUnique.mockResolvedValueOnce(folders(7)).mockResolvedValueOnce(folders(8));
      prismaMock.profileCollections.updateMany.mockResolvedValueOnce({ count: 0 }).mockResolvedValueOnce({ count: 1 });
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}` });

      expect(res.statusCode).toBe(204);
      expect(prismaMock.profileCollections.updateMany.mock.calls[1]![0]).toMatchObject({
        where: { profileId: PROFILE_ID, version: 8 },
        data: { version: 9 },
      });
    });

    it("leaves the Home folders alone when no source names the list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.list.delete.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.profileCollections.findUnique.mockResolvedValue({
        collections: [{ id: "c1", title: "Family", folders: [{ id: "f1", title: "F", sources: [{ provider: "fetch", listId: OTHER_LIST_ID }] }] }],
        version: 2,
      });
      const app = await buildApp();

      expect((await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}` })).statusCode).toBe(204);
      expect(prismaMock.profileCollections.updateMany).not.toHaveBeenCalled();
    });
  });

  describe("GET /lists/:id/uses", () => {
    afterEach(() => {
      vi.unstubAllEnvs();
    });

    it("says which Home folders it fills, and that it is a Home row, a Stremio catalog and shared", async () => {
      // A share link is only live where API_TOKEN keys it.
      vi.stubEnv("API_TOKEN", "test-token");
      prismaMock.list.findFirst.mockResolvedValue({ id: LIST_ID, shareGeneration: 2 });
      prismaMock.profileCollections.findUnique.mockResolvedValue({
        collections: [
          { id: "c1", title: "Family", folders: [{ id: "f1", title: "Movie night", sources: [{ provider: "fetch", listId: LIST_ID }] }] },
        ],
      });
      prismaMock.kV.findUnique.mockResolvedValue({ value: JSON.stringify({ enabledCatalogs: [`list:${LIST_ID}`] }) });
      prismaMock.list.findMany.mockResolvedValue([{ id: LIST_ID }]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/uses` });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ homeFolders: ["Family › Movie night"], homeRow: true, stremioCatalog: true, shared: true });
    });

    it("says none of them for a list hidden from Home, not in Stremio and not shared", async () => {
      prismaMock.list.findFirst.mockResolvedValue({ id: LIST_ID, shareGeneration: -2 });
      prismaMock.profileDocument.findUnique.mockResolvedValue({
        document: { rows: [{ key: `list:${LIST_ID}`, hidden: true }] },
        version: 1,
        updatedAt: new Date(),
      });
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/uses` });

      expect(res.json()).toEqual({ homeFolders: [], homeRow: false, stremioCatalog: false, shared: false });
    });

    it("404s for a list that isn't the profile's", async () => {
      prismaMock.list.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      expect((await app.inject({ method: "GET", url: `/lists/${LIST_ID}/uses` })).statusCode).toBe(404);
    });
  });

  describe("POST /lists/:id/duplicate (#1263)", () => {
    const NEW_LIST_ID = "55555555-5555-4555-8555-555555555555";
    const added = (day: number) => new Date(`2026-02-0${day}T00:00:00Z`);
    const sourceRow = (over: Record<string, unknown> = {}) => ({
      name: "Weekend",
      description: "Short ones",
      sortMode: "manual",
      ranked: true,
      coverUrl: "https://img.example/cover.jpg",
      backdropUrl: "https://img.example/backdrop.jpg",
      items: [
        { type: "movie", imdbId: "tt0000002", addedAt: added(2), position: 0 },
        { type: "series", imdbId: "tt0000001", addedAt: added(1), position: 1 },
        { type: "movie", imdbId: "tt0000003", addedAt: added(3), position: null },
      ],
      ...over,
    });
    const createdRow = (data: Record<string, unknown>) => ({
      id: NEW_LIST_ID,
      position: null,
      createdAt: new Date("2026-03-01T00:00:00Z"),
      description: null,
      coverUrl: null,
      backdropUrl: null,
      ranked: false,
      ...data,
    });

    beforeEach(() => {
      prismaMock.list.findMany.mockResolvedValue([{ name: "Weekend" }]);
      prismaMock.list.create.mockImplementation(({ data }: { data: Record<string, unknown> }) =>
        Promise.resolve(createdRow(data))
      );
      prismaMock.listItem.createMany.mockResolvedValue({ count: 3 });
    });

    it("won't copy a list too long for one reorder", async () => {
      const [item] = sourceRow().items;
      prismaMock.list.findFirst.mockResolvedValue(sourceRow({ items: Array.from({ length: 5_001 }, () => item) }));
      const app = await buildApp();
      const res = await app.inject({ method: "POST", url: `/lists/${LIST_ID}/duplicate` });
      expect(res.statusCode).toBe(422);
      expect(res.json()).toMatchObject({ code: "list_too_long" });
      expect(prismaMock.list.create).not.toHaveBeenCalled();
    });

    it("copies the description, sort, items and their places in My order into a new custom list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(sourceRow());
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: `/lists/${LIST_ID}/duplicate` });

      expect(res.statusCode).toBe(201);
      expect(prismaMock.list.findFirst).toHaveBeenCalledWith(
        expect.objectContaining({ where: { id: LIST_ID, profileId: PROFILE_ID } })
      );
      expect(prismaMock.list.create).toHaveBeenCalledWith({
        data: {
          name: "Copy of Weekend",
          kind: "custom",
          profileId: PROFILE_ID,
          sortMode: "manual",
          ranked: true,
          description: "Short ones",
          coverUrl: "https://img.example/cover.jpg",
          backdropUrl: "https://img.example/backdrop.jpg",
        },
      });
      expect(prismaMock.listItem.createMany).toHaveBeenCalledWith({
        data: [
          { listId: NEW_LIST_ID, type: "movie", imdbId: "tt0000002", addedAt: added(2), position: 0 },
          { listId: NEW_LIST_ID, type: "series", imdbId: "tt0000001", addedAt: added(1), position: 1 },
          { listId: NEW_LIST_ID, type: "movie", imdbId: "tt0000003", addedAt: added(3), position: null },
        ],
        skipDuplicates: true,
      });
      expect(res.json().list).toMatchObject({
        id: NEW_LIST_ID,
        name: "Copy of Weekend",
        kind: "custom",
        sortMode: "manual",
        itemCount: 3,
        coverUrl: "https://img.example/cover.jpg",
        backdropUrl: "https://img.example/backdrop.jpg",
        // Never linked or shared: those belong to the source.
        link: null,
        sharePath: null,
      });
    });

    it("copies the watchlist into a custom list, keeping its sort", async () => {
      prismaMock.list.findFirst.mockResolvedValue(
        sourceRow({ name: "Watchlist", description: null, sortMode: "added", ranked: false, coverUrl: null, backdropUrl: null })
      );
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: `/lists/${LIST_ID}/duplicate` });

      expect(res.statusCode).toBe(201);
      expect(prismaMock.list.create).toHaveBeenCalledWith({
        data: { name: "Copy of Watchlist", kind: "custom", profileId: PROFILE_ID, sortMode: "added", ranked: false },
      });
      expect(res.json().list).toMatchObject({ kind: "custom", sortMode: "added" });
    });

    it("never copies the link or the share", async () => {
      prismaMock.list.findFirst.mockResolvedValue(sourceRow());
      const app = await buildApp();

      await app.inject({ method: "POST", url: `/lists/${LIST_ID}/duplicate` });

      // Neither is read from the source, so neither can be written to the copy.
      const { select } = prismaMock.list.findFirst.mock.calls[0]![0] as { select: Record<string, unknown> };
      expect(select).not.toHaveProperty("link");
      expect(select).not.toHaveProperty("shareGeneration");
      const { data } = prismaMock.list.create.mock.calls[0]![0] as { data: Record<string, unknown> };
      expect(data).not.toHaveProperty("shareGeneration");
      expect(data).not.toHaveProperty("link");
    });

    it("keeps the name within the cap, and numbers it when the copy's name is taken", async () => {
      const long = "x".repeat(100);
      prismaMock.list.findFirst.mockResolvedValue(sourceRow({ name: long }));
      prismaMock.list.findMany.mockResolvedValue([{ name: long }, { name: `Copy of ${long}`.slice(0, 100) }]);
      const app = await buildApp();

      await app.inject({ method: "POST", url: `/lists/${LIST_ID}/duplicate` });

      const { data } = prismaMock.list.create.mock.calls[0]![0] as { data: { name: string } };
      expect(data.name).toHaveLength(100);
      expect(data.name).toMatch(/^Copy of x+ \(2\)$/);
    });

    it("makes no items for an empty list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(sourceRow({ items: [] }));
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: `/lists/${LIST_ID}/duplicate` });

      expect(res.statusCode).toBe(201);
      expect(prismaMock.listItem.createMany).not.toHaveBeenCalled();
      expect(res.json().list.itemCount).toBe(0);
    });

    it("404s for another profile's list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: `/lists/${OTHER_LIST_ID}/duplicate` });

      expect(res.statusCode).toBe(404);
      expect(prismaMock.list.create).not.toHaveBeenCalled();
    });

    it("refuses a bad id", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/lists/not-a-uuid/duplicate" });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
    });
  });

  describe("POST /lists/:listId/items — titles without an IMDb id", () => {
    it("adds a kitsu: series under its canonical id and keeps the name the TV sent", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "watchlist" }));
      prismaMock.listItem.create.mockResolvedValue({ listId: LIST_ID, type: "series", imdbId: "kitsu:1376" });
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items`,
        payload: { type: "series", imdbId: "Kitsu:1376", title: "Cowboy Bebop", poster: "https://img/cb.jpg" },
      });

      expect(res.statusCode).toBe(201);
      expect(prismaMock.listItem.create).toHaveBeenCalledWith({
        data: { listId: LIST_ID, type: "series", imdbId: "kitsu:1376" },
      });
      expect(rememberClientMetadata).toHaveBeenCalledWith("kitsu:1376", "series", {
        name: "Cowboy Bebop",
        poster: "https://img/cb.jpg",
      });
      await app.close();
    });

    it("rejects an id that is neither IMDb's nor a known prefix", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items`,
        payload: { type: "movie", imdbId: "something-else" },
      });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.listItem.create).not.toHaveBeenCalled();
      await app.close();
    });
  });

  describe("POST /lists/:listId/items", () => {
    it("adds an item and mirrors the add to Trakt for a watchlist", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "watchlist" }));
      prismaMock.listItem.create.mockResolvedValue({ listId: LIST_ID, type: "movie", imdbId: "tt0111161" });
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items`,
        payload: { type: "movie", imdbId: " tt0111161 ", title: " The Shawshank Redemption " },
      });

      expect(res.statusCode).toBe(201);
      expect(prismaMock.item.createMany).toHaveBeenCalledWith({
        data: [{ type: "movie", imdbId: "tt0111161", title: "The Shawshank Redemption" }],
        skipDuplicates: true,
      });
      expect(pushTraktWatchlistChange).toHaveBeenCalledWith(
        "add",
        { type: "movie", imdbId: "tt0111161" },
        expect.anything(),
        PROFILE_ID
      );
    });

    it("does not push to Trakt for a custom list", async () => {
      // Only the watchlist mirrors to Trakt; a custom list is local-only.
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.create.mockResolvedValue({ listId: LIST_ID, type: "series", imdbId: "tt0903747" });
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items`,
        payload: { type: "series", imdbId: "tt0903747" },
      });

      expect(res.statusCode).toBe(201);
      expect(pushTraktWatchlistChange).not.toHaveBeenCalled();
      // ...but goes to the Trakt or MDBList list it is linked to, if any.
      expect(listLinks.pushListLinkChange).toHaveBeenCalledWith(
        LIST_ID,
        "add",
        { type: "series", imdbId: "tt0903747" },
        expect.anything()
      );
    });

    it("returns 409 rather than 500 when the item is already in the list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.$transaction.mockRejectedValue(P2002);
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items`,
        payload: { type: "movie", imdbId: "tt0111161" },
      });

      expect(res.statusCode).toBe(409);
      expect(res.json().error).toMatch(/already exists/i);
    });

    it("validates the body before looking the list up", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items`,
        payload: { type: "book", imdbId: "tt0111161" },
      });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
    });

    it("rejects a non-string title instead of storing it", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items`,
        payload: { type: "movie", imdbId: "tt1", title: 42 },
      });

      expect(res.statusCode).toBe(400);
    });

    // #1001: an Undo re-adds with the addedAt the title had; a fresh add sends
    // none and keeps the default.
    it("restores the addedAt a title had, and refuses one from the future", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.create.mockResolvedValue({ listId: LIST_ID, type: "movie", imdbId: "tt1" });
      const app = await buildApp();
      const addedAt = new Date(Date.now() - 86_400_000).toISOString();

      const res = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items`,
        payload: { type: "movie", imdbId: "tt1", addedAt },
      });

      expect(res.statusCode).toBe(201);
      expect(prismaMock.listItem.create).toHaveBeenCalledWith({
        data: { listId: LIST_ID, type: "movie", imdbId: "tt1", addedAt: new Date(addedAt) },
      });

      const future = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items`,
        payload: { type: "movie", imdbId: "tt2", addedAt: new Date(Date.now() + 60_000).toISOString() },
      });
      expect(future.statusCode).toBe(400);
      expect(future.json().error).toMatch(/cannot be in the future/);
      expect(prismaMock.listItem.create).toHaveBeenCalledTimes(1);
    });
  });

  describe("DELETE /lists/:listId/items/:imdbId", () => {
    it("infers the type when exactly one item matches", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.findMany.mockResolvedValue([{ type: "series" }]);
      prismaMock.listItem.deleteMany.mockResolvedValue({ count: 1 });
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}/items/tt0903747` });

      expect(res.statusCode).toBe(204);
      expect(prismaMock.listItem.deleteMany).toHaveBeenCalledWith({
        where: { listId: LIST_ID, imdbId: "tt0903747", type: "series" },
      });
    });

    it("asks for a type when a movie and a series share the imdbId", async () => {
      // Both rows would otherwise be deleted by one ambiguous request.
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.listItem.findMany.mockResolvedValue([{ type: "movie" }, { type: "series" }]);
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}/items/tt1` });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toMatch(/type=movie or \?type=series/);
      expect(prismaMock.listItem.deleteMany).not.toHaveBeenCalled();
    });

    it("404s when nothing matches the imdbId", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.listItem.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}/items/tt1` });

      expect(res.statusCode).toBe(404);
    });

    it("mirrors the removal to Trakt for a watchlist", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "watchlist" }));
      prismaMock.listItem.deleteMany.mockResolvedValue({ count: 1 });
      const app = await buildApp();

      const res = await app.inject({
        method: "DELETE",
        url: `/lists/${LIST_ID}/items/tt1?type=movie`,
      });

      expect(res.statusCode).toBe(204);
      expect(pushTraktWatchlistChange).toHaveBeenCalledWith(
        "remove",
        { type: "movie", imdbId: "tt1" },
        expect.anything(),
        PROFILE_ID
      );
      // Noted for Simkl's and MDBList's imports, and sent to MDBList (#1524).
      expect(pushWatchlistRemovalsToTrackers).toHaveBeenCalledWith(
        PROFILE_ID,
        [{ type: "movie", imdbId: "tt1" }],
        expect.anything()
      );
    });

    it("sends the removal to the linked list for a custom list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.deleteMany.mockResolvedValue({ count: 1 });
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}/items/tt1?type=movie` });

      expect(res.statusCode).toBe(204);
      expect(listLinks.pushListLinkChange).toHaveBeenCalledWith(
        LIST_ID,
        "remove",
        { type: "movie", imdbId: "tt1" },
        expect.anything()
      );
    });

    it("is marked deprecated with a link to the docs", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.findMany.mockResolvedValue([{ type: "series" }]);
      prismaMock.listItem.deleteMany.mockResolvedValue({ count: 1 });
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}/items/tt1` });

      expect(res.statusCode).toBe(204);
      expect(res.headers.deprecation).toBe("true");
      expect(res.headers.link).toBe(
        '<https://github.com/TheShield2594/fetch/blob/main/web/docs/api.md#deprecated-routes>; rel="deprecation"'
      );
    });
  });

  describe("DELETE /lists/:listId/items/:type/:imdbId", () => {
    it("deletes the row matching both type and imdbId", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.deleteMany.mockResolvedValue({ count: 1 });
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}/items/movie/tt1` });

      expect(res.statusCode).toBe(204);
      expect(prismaMock.listItem.deleteMany).toHaveBeenCalledWith({
        where: { listId: LIST_ID, type: "movie", imdbId: "tt1" },
      });      expect(listLinks.pushListLinkChange).toHaveBeenCalledWith(
        LIST_ID,
        "remove",
        { type: "movie", imdbId: "tt1" },
        expect.anything()
      );
    });

    it("404s when the row does not exist", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.listItem.deleteMany.mockResolvedValue({ count: 0 });
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}/items/movie/tt1` });

      expect(res.statusCode).toBe(404);
    });

    it("is not marked deprecated", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      prismaMock.listItem.deleteMany.mockResolvedValue({ count: 1 });
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}/items/movie/tt1` });

      expect(res.statusCode).toBe(204);
      expect(res.headers.deprecation).toBeUndefined();
      expect(res.headers.link).toBeUndefined();
    });
  });

  describe("GET /lists/items", () => {
    it("answers every list's rows for the profile in one call, reading each title's metadata once", async () => {
      prismaMock.listItem.findMany.mockResolvedValue([
        { listId: LIST_ID, type: "movie", imdbId: "tt1", addedAt: new Date("2026-01-02T00:00:00Z") },
        { listId: OTHER_LIST_ID, type: "movie", imdbId: "tt1", addedAt: new Date("2026-01-01T00:00:00Z") },
        { listId: OTHER_LIST_ID, type: "series", imdbId: "tt2", addedAt: new Date("2026-01-01T00:00:00Z") },
      ]);
      prismaMock.metadata.findMany.mockImplementation(({ where }: { where: { type: string } }) =>
        Promise.resolve(
          where.type === "movie"
            ? [{ imdbId: "tt1", type: "movie", name: "A Movie", poster: null, year: 2020, genres: [], rating: null }]
            : []
        )
      );
      prismaMock.item.findMany.mockResolvedValue([{ imdbId: "tt2", type: "series", title: "A Show" }]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/lists/items" });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.listItem.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: { list: { profileId: PROFILE_ID, kind: { not: "smart" } } } })
      );
      expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
      const items = res.json().items;
      expect(items.map((i: { listId: string }) => i.listId)).toEqual([LIST_ID, OTHER_LIST_ID, OTHER_LIST_ID]);
      expect(items[0].metadata).toMatchObject({ name: "A Movie" });
      expect(items[2]).toMatchObject({ title: "A Show", metadata: null });
      expect(prismaMock.metadata.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: { type: "movie", imdbId: { in: ["tt1"] } } })
      );
    });
  });

  describe("GET /lists/:listId/items", () => {
    it("joins metadata onto each item", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.listItem.findMany.mockResolvedValue([
        { listId: LIST_ID, type: "movie", imdbId: "tt1", addedAt: new Date("2026-01-01T00:00:00Z") },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([
        { imdbId: "tt1", type: "movie", name: "A Movie", poster: null, year: 2020, genres: ["Drama"], rating: 7.5 },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items` });

      expect(res.statusCode).toBe(200);
      expect(res.json().items[0].metadata).toMatchObject({ name: "A Movie", year: 2020 });
      expect(prismaMock.item.findMany).not.toHaveBeenCalled();
    });

    it("falls back to the captured title and schedules a backfill when metadata is missing", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.listItem.findMany.mockResolvedValue([
        { listId: LIST_ID, type: "movie", imdbId: "tt1", addedAt: new Date("2026-01-01T00:00:00Z") },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([]);
      prismaMock.item.findMany.mockResolvedValue([{ imdbId: "tt1", type: "movie", title: "A Movie" }]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items` });

      expect(res.statusCode).toBe(200);
      expect(res.json().items[0]).toMatchObject({ title: "A Movie", metadata: null });
      expect(backfillMissingMetadata).toHaveBeenCalledWith(
        [{ imdbId: "tt1", type: "movie" }],
        expect.anything()
      );
    });

    it("keeps a movie and a series sharing an imdbId apart", async () => {
      // Metadata is keyed on imdbId *and* type — keying on imdbId alone would
      // show the movie's poster on the series row.
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.listItem.findMany.mockResolvedValue([
        { listId: LIST_ID, type: "movie", imdbId: "tt1", addedAt: new Date("2026-01-02T00:00:00Z") },
        { listId: LIST_ID, type: "series", imdbId: "tt1", addedAt: new Date("2026-01-01T00:00:00Z") },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([
        { imdbId: "tt1", type: "movie", name: "The Movie", poster: null, year: 2020, genres: [], rating: null },
      ]);
      prismaMock.item.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items` });

      const items = res.json().items;
      expect(items[0].metadata).toMatchObject({ name: "The Movie" });
      expect(items[1].metadata).toBeNull();
    });

    it("returns the whole list and no cursor when no limit is asked for", async () => {
      // The web list page has no paging UI; a default page size here would
      // silently truncate it.
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.listItem.findMany.mockResolvedValue([
        { listId: LIST_ID, type: "movie", imdbId: "tt1", addedAt: new Date("2026-01-01T00:00:00Z") },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([]);
      prismaMock.item.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items` });

      expect(res.statusCode).toBe(200);
      expect(res.json().nextCursor).toBeUndefined();
      expect(prismaMock.listItem.findMany).toHaveBeenCalledWith(
        expect.not.objectContaining({ take: expect.anything() })
      );
    });

    it("pushes the type filter into the query instead of returning both types", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.listItem.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items?type=series` });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.listItem.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: { listId: LIST_ID, type: "series" } })
      );
    });

    it("rejects a type that is not a list item type", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items?type=game` });

      expect(res.statusCode).toBe(400);
      // Rejected before the list is even looked up.
      expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
    });

    it("hands back a cursor when a limit leaves rows behind, and trims the probe row", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      // The route asks for limit + 1 to learn whether another page exists.
      prismaMock.listItem.findMany.mockResolvedValue([
        { listId: LIST_ID, type: "movie", imdbId: "tt1", addedAt: new Date("2026-01-03T00:00:00Z") },
        { listId: LIST_ID, type: "movie", imdbId: "tt2", addedAt: new Date("2026-01-02T00:00:00Z") },
        { listId: LIST_ID, type: "movie", imdbId: "tt3", addedAt: new Date("2026-01-01T00:00:00Z") },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([]);
      prismaMock.item.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items?limit=2` });

      expect(prismaMock.listItem.findMany).toHaveBeenCalledWith(expect.objectContaining({ take: 3 }));
      const body = res.json();
      expect(body.items.map((item: { imdbId: string }) => item.imdbId)).toEqual(["tt1", "tt2"]);
      // Points at the last row served, not the probe row that was dropped.
      expect(Buffer.from(body.nextCursor, "base64url").toString()).toBe("movie:tt2");
    });

    it("omits the cursor when the last page comes back short", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.listItem.findMany.mockResolvedValue([
        { listId: LIST_ID, type: "movie", imdbId: "tt1", addedAt: new Date("2026-01-01T00:00:00Z") },
      ]);
      prismaMock.metadata.findMany.mockResolvedValue([]);
      prismaMock.item.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items?limit=2` });

      expect(res.json().items).toHaveLength(1);
      expect(res.json().nextCursor).toBeUndefined();
    });

    it("resumes after the cursor row", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.listItem.findMany.mockResolvedValue([]);
      const app = await buildApp();
      const cursor = Buffer.from("series:tt9").toString("base64url");

      const res = await app.inject({
        method: "GET",
        url: `/lists/${LIST_ID}/items?cursor=${cursor}`,
      });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.listItem.findMany).toHaveBeenCalledWith(
        expect.objectContaining({
          cursor: { listId_type_imdbId: { listId: LIST_ID, type: "series", imdbId: "tt9" } },
          skip: 1,
        })
      );
    });

    it("pages in My order, then by the whole unique tuple so a page boundary inside a tie is stable", async () => {
      // The list's own order comes first (clients show the rows as they come);
      // an import stamps a whole batch with one addedAt, and never-arranged rows
      // share a NULL position, so ordering on those alone would let a cursor
      // repeat or skip the rows that tie.
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.listItem.findMany.mockResolvedValue([]);
      const app = await buildApp();

      await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items` });

      expect(prismaMock.listItem.findMany).toHaveBeenCalledWith(
        expect.objectContaining({
          orderBy: [
            { position: { sort: "asc", nulls: "last" } },
            { addedAt: "desc" },
            { type: "asc" },
            { imdbId: "asc" },
          ],
        })
      );
    });

    it("caps an oversized limit rather than rejecting it", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow());
      prismaMock.listItem.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items?limit=100000` });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.listItem.findMany).toHaveBeenCalledWith(expect.objectContaining({ take: 501 }));
    });

    it.each(["0", "-1", "1.5", "abc", ""])("rejects limit=%j", async (limit) => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items?limit=${limit}` });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.listItem.findMany).not.toHaveBeenCalled();
    });

    it.each([
      ["not base64 at all", "!!!!"],
      ["a tuple with an unknown type", Buffer.from("game:tt1").toString("base64url")],
      ["a tuple with no imdbId", Buffer.from("movie:").toString("base64url")],
      ["a value with no separator", Buffer.from("movie").toString("base64url")],
    ])("rejects %s as a cursor", async (_label, cursor) => {
      const app = await buildApp();

      const res = await app.inject({
        method: "GET",
        url: `/lists/${LIST_ID}/items?cursor=${encodeURIComponent(cursor)}`,
      });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.listItem.findMany).not.toHaveBeenCalled();
    });
  });

  describe("GET /items/:imdbId/lists", () => {
    it("reports every list of the profile holding the item", async () => {
      prismaMock.listItem.findMany.mockResolvedValue([
        {
          type: "movie",
          addedAt: new Date("2026-01-01T00:00:00Z"),
          list: { id: LIST_ID, name: "Watchlist", kind: "watchlist" },
        },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/items/tt1/lists" });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.listItem.findMany).toHaveBeenCalledWith(
        expect.objectContaining({
          where: expect.objectContaining({ imdbId: "tt1", list: { profileId: PROFILE_ID } }),
        })
      );
      expect(res.json().lists[0]).toMatchObject({ listName: "Watchlist", listKind: "watchlist" });
    });

    it("ignores a type filter that is not a valid item type", async () => {
      prismaMock.listItem.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/items/tt1/lists?type=book" });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.listItem.findMany).toHaveBeenCalledWith(
        expect.objectContaining({
          where: expect.not.objectContaining({ type: expect.anything() }),
        })
      );
    });
  });
  describe("smart lists (#1274)", () => {
    const RULES = { mediaType: "MOVIE", sortBy: "vote_average.desc", filters: { withGenres: "27", voteAverageGte: 7 } };
    const smartRow = (over: Record<string, unknown> = {}) =>
      listRow({ name: "Good horror", kind: "smart", rules: RULES, rulesResolvedAt: new Date(), ...over });

    it("creates a smart list with its rules and resolves it before answering", async () => {
      getTmdb.mockResolvedValue({});
      prismaMock.list.create.mockResolvedValue(smartRow({ rulesResolvedAt: null }));
      prismaMock.list.findUnique.mockResolvedValue(smartRow());
      prismaMock.listItem.count.mockResolvedValue(100);
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/lists",
        payload: { name: "Good horror", kind: "smart", rules: { ...RULES, filters: { ...RULES.filters, bogus: 1 } } },
      });

      expect(res.statusCode).toBe(201);
      expect(prismaMock.list.create).toHaveBeenCalledWith({
        data: expect.objectContaining({ kind: "smart", rules: RULES }),
      });
      expect(smartLists.resolveSmartList).toHaveBeenCalledWith(LIST_ID, expect.anything());
      expect(res.json().list.itemCount).toBe(100);
    });

    it("still answers 201 when the first resolve fails", async () => {
      getTmdb.mockResolvedValue({});
      prismaMock.list.create.mockResolvedValue(smartRow({ rulesResolvedAt: null }));
      prismaMock.list.findUnique.mockResolvedValue(smartRow({ rulesResolvedAt: null }));
      prismaMock.listItem.count.mockResolvedValue(0);
      smartLists.resolveSmartList.mockRejectedValue(new Error("TMDB is down"));
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/lists", payload: { name: "Good horror", kind: "smart", rules: RULES } });

      expect(res.statusCode).toBe(201);
      expect(res.json().list.itemCount).toBe(0);
    });

    it.each([
      [undefined, /rules must be an object/],
      [{ mediaType: "BOOK" }, /mediaType/],
      [{ mediaType: "TV", sortBy: "popularity; drop" }, /sortBy/],
      [{ mediaType: "TV", filters: { year: "2020" } }, /filters.year must be a number/],
      [{ mediaType: "TV", filters: { withGenres: 27 } }, /filters.withGenres must be text/],
    ])("refuses invalid rules %j", async (rules, message) => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/lists", payload: { name: "Smart", kind: "smart", rules } });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toMatch(message);
      expect(prismaMock.list.create).not.toHaveBeenCalled();
    });

    it("refuses rules on a custom list", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/lists", payload: { name: "Plain", kind: "custom", rules: RULES } });

      expect(res.statusCode).toBe(400);
    });

    it("re-resolves at once when PATCH changes the rules", async () => {
      prismaMock.list.findFirst.mockResolvedValue(smartRow());
      prismaMock.list.update.mockResolvedValue({ ...smartRow({ rulesResolvedAt: null }), link: null, _count: { items: 0 } });
      prismaMock.list.findUnique.mockResolvedValue({ ...smartRow(), link: null, _count: { items: 0 } });
      const app = await buildApp();

      const res = await app.inject({
        method: "PATCH",
        url: `/lists/${LIST_ID}`,
        payload: { rules: { mediaType: "TV" } },
      });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.list.update).toHaveBeenCalledWith({
        where: { id: LIST_ID },
        data: { rules: { mediaType: "TV" }, rulesResolvedAt: null },
        include: LIST_VIEW_INCLUDE,
      });
      expect(smartLists.resolveSmartList).toHaveBeenCalledWith(LIST_ID, expect.anything());
    });

    it("refuses rules on a list that isn't smart", async () => {
      prismaMock.list.findFirst.mockResolvedValue(listRow({ kind: "custom" }));
      const app = await buildApp();

      const res = await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload: { rules: RULES } });

      expect(res.statusCode).toBe(409);
      expect(prismaMock.list.update).not.toHaveBeenCalled();
    });

    it("allows a sort change on a smart list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(smartRow());
      prismaMock.list.update.mockResolvedValue({ ...smartRow({ sortMode: "rating" }), link: null, _count: { items: 0 } });
      const app = await buildApp();

      const res = await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload: { sortMode: "rating" } });

      expect(res.statusCode).toBe(200);
      expect(smartLists.resolveSmartList).not.toHaveBeenCalled();
    });

    const item = { type: "movie", imdbId: "tt0111161" };
    it.each([
      ["POST", `/lists/${LIST_ID}/items`, item],
      ["POST", `/lists/${LIST_ID}/items/add`, { items: [item] }],
      ["POST", `/lists/${LIST_ID}/items/remove`, { items: [item] }],
      ["DELETE", `/lists/${LIST_ID}/items/movie/tt0111161`, undefined],
      ["DELETE", `/lists/${LIST_ID}/items/tt0111161?type=movie`, undefined],
      ["PUT", `/lists/${LIST_ID}/order`, { items: [item] }],
    ] as const)("refuses %s %s with 409", async (method, url, payload) => {
      prismaMock.list.findFirst.mockResolvedValue(smartRow());
      const app = await buildApp();

      const res = await app.inject({ method, url, ...(payload ? { payload } : {}) });

      expect(res.statusCode).toBe(409);
      expect(res.json().error).toBe("Smart lists fill themselves; edit the rules instead");
      expect(prismaMock.listItem.create).not.toHaveBeenCalled();
      expect(prismaMock.listItem.createMany).not.toHaveBeenCalled();
      expect(prismaMock.listItem.deleteMany).not.toHaveBeenCalled();
      expect(prismaMock.$executeRaw).not.toHaveBeenCalled();
    });

    it("refreshes a smart list before reading its items", async () => {
      const list = smartRow({ sortMode: "manual" });
      prismaMock.list.findFirst.mockResolvedValue(list);
      prismaMock.listItem.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items` });

      expect(res.statusCode).toBe(200);
      expect(smartLists.ensureFresh).toHaveBeenCalledWith(list, expect.anything());
    });

    it("lets a smart list be deleted", async () => {
      prismaMock.list.findFirst.mockResolvedValue(smartRow());
      prismaMock.profileCollections.findUnique.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}` });

      expect(res.statusCode).toBe(204);
      expect(prismaMock.list.delete).toHaveBeenCalledWith({ where: { id: LIST_ID } });
    });

    it("returns a smart list's rules from GET /lists", async () => {
      prismaMock.list.findMany.mockResolvedValue([{ ...smartRow(), _count: { items: 3 }, link: null }]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/lists?fields=summary" });

      expect(res.statusCode).toBe(200);
      expect(res.json().lists[0]).toMatchObject({ kind: "smart", rules: RULES, itemCount: 3 });
    });
  });

  // #1016: a list another profile in the account shared with this one.
  describe("a shared list", () => {
    const OWNER_ID = "55555555-5555-4555-8555-555555555555";
    const adult = { accountId: "66666666-6666-4666-8666-666666666666", isKidsProfile: false };
    const sharedAs = (role: "view" | "edit") => {
      // Not this profile's own list, so the share is what is read.
      prismaMock.list.findFirst.mockResolvedValue(null);
      prismaMock.listMember.findUnique.mockResolvedValue({
        listId: LIST_ID,
        profileId: PROFILE_ID,
        role,
        list: { ...listRow({ kind: "custom", name: "Movie night", profileId: OWNER_ID }), profile: adult },
        profile: adult,
      });
    };

    it("passes an editor's add on to the owner's linked list", async () => {
      sharedAs("edit");
      prismaMock.listItem.create.mockResolvedValue({ listId: LIST_ID, type: "movie", imdbId: "tt1" });
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: `/lists/${LIST_ID}/items`,
        payload: { type: "movie", imdbId: "tt1", title: "One" },
      });

      expect(res.statusCode).toBe(201);
      // pushListLinkChange pushes with the link's own profile, the owner's.
      expect(listLinks.pushListLinkChange).toHaveBeenCalledWith(
        LIST_ID,
        "add",
        { type: "movie", imdbId: "tt1" },
        expect.anything()
      );
    });

    it("403s a viewer's add, remove and reorder without touching the list", async () => {
      sharedAs("view");
      const app = await buildApp();

      const ref = { type: "movie", imdbId: "tt1" };
      const responses = await Promise.all([
        app.inject({ method: "POST", url: `/lists/${LIST_ID}/items`, payload: ref }),
        app.inject({ method: "POST", url: `/lists/${LIST_ID}/items/add`, payload: { items: [ref] } }),
        app.inject({ method: "POST", url: `/lists/${LIST_ID}/items/remove`, payload: { items: [ref] } }),
        app.inject({ method: "DELETE", url: `/lists/${LIST_ID}/items/movie/tt1` }),
        app.inject({ method: "PUT", url: `/lists/${LIST_ID}/order`, payload: { items: [ref] } }),
      ]);

      expect(responses.map((res) => res.statusCode)).toEqual([403, 403, 403, 403, 403]);
      expect(prismaMock.listItem.create).not.toHaveBeenCalled();
      expect(prismaMock.listItem.deleteMany).not.toHaveBeenCalled();
      expect(prismaMock.$executeRaw).not.toHaveBeenCalled();
    });

    it("403s an editor's rename and delete", async () => {
      sharedAs("edit");
      const app = await buildApp();

      const rename = await app.inject({ method: "PATCH", url: `/lists/${LIST_ID}`, payload: { name: "Mine now" } });
      const remove = await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}` });

      expect(rename.statusCode).toBe(403);
      expect(remove.statusCode).toBe(403);
      expect(prismaMock.list.update).not.toHaveBeenCalled();
      expect(prismaMock.list.delete).not.toHaveBeenCalled();
    });

    it("lets a viewer read the items", async () => {
      sharedAs("view");
      prismaMock.listItem.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/lists/${LIST_ID}/items` });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ items: [] });
    });
  });
});
