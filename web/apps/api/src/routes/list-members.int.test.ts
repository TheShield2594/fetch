import { beforeAll, describe, expect, it, vi } from "vitest";
import type { FastifyInstance, FastifyPluginAsync } from "fastify";
import { ListKind, ListMemberRole } from "@prisma/client";
import { prisma } from "../lib/prisma.js";
import { buildIntApp } from "../lib/test-fixtures/int-db.js";

// Collaborative lists (#1016) against Postgres: who may do what to a list
// shared within an account, the cascades, and that a shared list stays out of
// everything still scoped to the profile's own lists.

let profileId = "";

vi.mock("../lib/profile.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/profile.js")>()),
  // A request can name its caller in a header, for two callers' requests in
  // flight at once; otherwise it is whoever `as` last named.
  resolveProfile: async (request: { profileId?: string; headers: Record<string, unknown> }) => {
    const caller = request.headers["x-test-profile"];
    request.profileId = typeof caller === "string" ? caller : profileId;
  },
}));

// The one place a linked list's change leaves the server: MDBList's client.
const mdblist = vi.hoisted(() => ({ changeMdbListListItems: vi.fn() }));
vi.mock("../lib/mdblist.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/mdblist.js")>()),
  changeMdbListListItems: (...args: unknown[]) => mdblist.changeMdbListListItems(...args),
}));

let app: FastifyInstance;

beforeAll(async () => {
  const lists = (await import("./lists.js")).default;
  const members = (await import("./list-members.js")).default;
  const shared = (await import("./shared-lists.js")).default;
  const all: FastifyPluginAsync = async (instance) => {
    await instance.register(lists);
    await instance.register(members);
    await instance.register(shared);
  };
  app = await buildIntApp(all);
});

const ITEMS = ["tt1", "tt2", "tt3", "tt4", "tt5", "tt6", "tt7", "tt8"];

/**
 * One account with an owner, a collaborator who can edit, one who can view, a
 * profile the list isn't shared with, and a kids profile; and a profile in
 * another account. The owner's custom list holds ITEMS.
 */
const seed = async () => {
  const account = await prisma.account.create({ data: { username: "home", passwordHash: "x" } });
  const elsewhere = await prisma.account.create({ data: { username: "away", passwordHash: "x" } });
  const make = (name: string, data: { accountId?: string; isKidsProfile?: boolean } = {}) =>
    prisma.profile.create({ data: { name, accountId: account.id, ...data } });
  const owner = await make("Alex");
  const editor = await make("Blake");
  const viewer = await make("Casey");
  const stranger = await make("Drew");
  const kid = await make("Eli", { isKidsProfile: true });
  const outsider = await prisma.profile.create({ data: { name: "Finn", accountId: elsewhere.id } });

  const list = await prisma.list.create({ data: { name: "Movie night", kind: ListKind.custom, profileId: owner.id } });
  for (const imdbId of ITEMS) {
    await prisma.listItem.create({ data: { listId: list.id, type: "movie", imdbId } });
  }
  // One at a time, so the editor's share is the older one.
  // Explicit share times: two creates can land in the same millisecond, and
  // members are listed oldest share first.
  const sharedAt = Date.now();
  await prisma.listMember.create({
    data: { listId: list.id, profileId: editor.id, role: ListMemberRole.edit, createdAt: new Date(sharedAt - 1000) },
  });
  await prisma.listMember.create({
    data: { listId: list.id, profileId: viewer.id, role: ListMemberRole.view, createdAt: new Date(sharedAt) },
  });
  return { account, owner, editor, viewer, stranger, kid, outsider, list };
};

type Seeded = Awaited<ReturnType<typeof seed>>;

const as = (profile: { id: string }) => {
  profileId = profile.id;
};

const inject = (method: "GET" | "POST" | "PUT" | "PATCH" | "DELETE", url: string, payload?: unknown) =>
  app.inject({ method, url, ...(payload !== undefined ? { payload: payload as object } : {}) });

const itemsOf = async (listId: string) =>
  (await prisma.listItem.findMany({ where: { listId }, orderBy: { imdbId: "asc" } })).map((row) => row.imdbId);

type Who = "owner" | "editor" | "viewer" | "stranger";
const WHO: Who[] = ["owner", "editor", "viewer", "stranger"];

/**
 * Each route, what it answers each of the four, and the request each one
 * makes (an index per caller, so writes by the owner and the editor never
 * collide on the same title).
 */
const MATRIX: {
  route: string;
  expected: Record<Who, number>;
  call: (s: Seeded, index: number) => Promise<{ statusCode: number }>;
}[] = [
  {
    route: "GET /lists/:id/items",
    expected: { owner: 200, editor: 200, viewer: 200, stranger: 404 },
    call: (s) => inject("GET", `/lists/${s.list.id}/items`),
  },
  {
    route: "POST /lists/:id/items",
    expected: { owner: 201, editor: 201, viewer: 403, stranger: 404 },
    call: (s, i) => inject("POST", `/lists/${s.list.id}/items`, { type: "movie", imdbId: `tt10${i}`, title: "New" }),
  },
  {
    route: "POST /lists/:id/items/add",
    expected: { owner: 200, editor: 200, viewer: 403, stranger: 404 },
    call: (s, i) => inject("POST", `/lists/${s.list.id}/items/add`, { items: [{ type: "movie", imdbId: `tt20${i}` }] }),
  },
  {
    route: "POST /lists/:id/items/remove",
    expected: { owner: 200, editor: 200, viewer: 403, stranger: 404 },
    call: (s, i) => inject("POST", `/lists/${s.list.id}/items/remove`, { items: [{ type: "movie", imdbId: ITEMS[i]! }] }),
  },
  {
    route: "DELETE /lists/:id/items/:type/:imdbId",
    expected: { owner: 204, editor: 204, viewer: 403, stranger: 404 },
    call: (s, i) => inject("DELETE", `/lists/${s.list.id}/items/movie/${ITEMS[i]!}`),
  },
  {
    route: "DELETE /lists/:id/items/:imdbId (deprecated)",
    expected: { owner: 204, editor: 204, viewer: 403, stranger: 404 },
    call: (s, i) => inject("DELETE", `/lists/${s.list.id}/items/${ITEMS[i]!}`),
  },
  {
    route: "PUT /lists/:id/order",
    expected: { owner: 204, editor: 204, viewer: 403, stranger: 404 },
    call: async (s) =>
      inject("PUT", `/lists/${s.list.id}/order`, {
        items: (await itemsOf(s.list.id)).reverse().map((imdbId) => ({ type: "movie", imdbId })),
      }),
  },
  {
    route: "PATCH /lists/:id",
    expected: { owner: 200, editor: 403, viewer: 403, stranger: 404 },
    call: (s, i) => inject("PATCH", `/lists/${s.list.id}`, { name: `Renamed ${i}` }),
  },
  {
    route: "POST /lists/:id/duplicate",
    expected: { owner: 201, editor: 201, viewer: 201, stranger: 404 },
    call: (s) => inject("POST", `/lists/${s.list.id}/duplicate`),
  },
  {
    route: "GET /lists/:id/art",
    expected: { owner: 200, editor: 403, viewer: 403, stranger: 404 },
    call: (s) => inject("GET", `/lists/${s.list.id}/art`),
  },
  {
    route: "GET /lists/:id/uses",
    expected: { owner: 200, editor: 403, viewer: 403, stranger: 404 },
    call: (s) => inject("GET", `/lists/${s.list.id}/uses`),
  },
  {
    route: "DELETE /lists/:id/link",
    // The owner's list isn't linked: the route's own 404.
    expected: { owner: 404, editor: 403, viewer: 403, stranger: 404 },
    call: (s) => inject("DELETE", `/lists/${s.list.id}/link`),
  },
  {
    route: "POST /lists/:id/link/sync",
    expected: { owner: 404, editor: 403, viewer: 403, stranger: 404 },
    call: (s) => inject("POST", `/lists/${s.list.id}/link/sync`),
  },
  {
    route: "POST /lists/:id/share",
    expected: { owner: 200, editor: 403, viewer: 403, stranger: 404 },
    call: (s) => inject("POST", `/lists/${s.list.id}/share`),
  },
  {
    route: "DELETE /lists/:id/share",
    expected: { owner: 204, editor: 403, viewer: 403, stranger: 404 },
    call: (s) => inject("DELETE", `/lists/${s.list.id}/share`),
  },
  {
    route: "GET /lists/:id/members",
    expected: { owner: 200, editor: 403, viewer: 403, stranger: 404 },
    call: (s) => inject("GET", `/lists/${s.list.id}/members`),
  },
  {
    route: "PUT /lists/:id/members/:profileId",
    expected: { owner: 200, editor: 403, viewer: 403, stranger: 404 },
    call: (s) => inject("PUT", `/lists/${s.list.id}/members/${s.stranger.id}`, { role: "view" }),
  },
  {
    route: "DELETE /lists/:id/members/:profileId",
    // The owner removes the viewer last, so the viewer's own call above still counts.
    expected: { owner: 204, editor: 403, viewer: 403, stranger: 404 },
    call: (s) => inject("DELETE", `/lists/${s.list.id}/members/${s.viewer.id}`),
  },
];

describe("the permission matrix", () => {
  it.each(MATRIX)("$route", async ({ expected, call }) => {
    const s = await seed();
    // The owner goes last: a share or a member it changes must not move what
    // the others are answered.
    const order: Who[] = ["editor", "viewer", "stranger", "owner"];
    const got: Partial<Record<Who, number>> = {};
    for (const who of order) {
      as(s[who]);
      got[who] = (await call(s, WHO.indexOf(who))).statusCode;
    }
    expect(got).toEqual(expected);
  });

  it("DELETE /lists/:id is the owner's alone", async () => {
    const s = await seed();
    for (const who of ["editor", "viewer"] as const) {
      as(s[who]);
      expect((await inject("DELETE", `/lists/${s.list.id}`)).statusCode).toBe(403);
    }
    as(s.stranger);
    expect((await inject("DELETE", `/lists/${s.list.id}`)).statusCode).toBe(404);
    as(s.owner);
    expect((await inject("DELETE", `/lists/${s.list.id}`)).statusCode).toBe(204);
    // The shares go with it.
    expect(await prisma.listMember.count()).toBe(0);
  });

  it("PUT /lists/:id/link is the owner's alone", async () => {
    const s = await seed();
    for (const who of ["editor", "viewer"] as const) {
      as(s[who]);
      const response = await inject("PUT", `/lists/${s.list.id}/link`, { provider: "mdblist", remoteId: "7" });
      expect(response.statusCode).toBe(403);
    }
  });

  it("a collaborator's writes land in the owner's list", async () => {
    const s = await seed();
    as(s.editor);
    await inject("POST", `/lists/${s.list.id}/items`, { type: "movie", imdbId: "tt900", title: "Added by Blake" });
    await inject("DELETE", `/lists/${s.list.id}/items/movie/tt1`);
    expect(await itemsOf(s.list.id)).toEqual([...ITEMS.slice(1), "tt900"].sort());
    // And nowhere else: the editor has no list of their own from it.
    expect(await prisma.list.count({ where: { profileId: s.editor.id } })).toBe(0);
  });
});

describe("sharing a list", () => {
  it("lists who it is shared with and who else in the account it could be", async () => {
    const s = await seed();
    as(s.owner);
    const response = await inject("GET", `/lists/${s.list.id}/members`);
    expect(response.statusCode).toBe(200);
    const body = response.json<{ members: { name: string; role: string }[]; available: { name: string }[] }>();
    expect(body.members.map(({ name, role }) => ({ name, role }))).toEqual([
      { name: "Blake", role: "edit" },
      { name: "Casey", role: "view" },
    ]);
    // Not the owner, the kids profile or the other account's profile.
    expect(body.available.map(({ name }) => name)).toEqual(["Drew"]);
  });

  it("changes a role, and stops sharing", async () => {
    const s = await seed();
    as(s.owner);
    expect((await inject("PUT", `/lists/${s.list.id}/members/${s.editor.id}`, { role: "view" })).statusCode).toBe(200);
    as(s.editor);
    expect(
      (await inject("POST", `/lists/${s.list.id}/items`, { type: "movie", imdbId: "tt900" })).statusCode
    ).toBe(403);

    as(s.owner);
    expect((await inject("DELETE", `/lists/${s.list.id}/members/${s.editor.id}`)).statusCode).toBe(204);
    as(s.editor);
    expect((await inject("GET", `/lists/${s.list.id}/items`)).statusCode).toBe(404);
  });

  it("refuses a kids profile, another account's profile, the owner and a bad role", async () => {
    const s = await seed();
    as(s.owner);
    const share = (target: string, role: unknown = "view") =>
      inject("PUT", `/lists/${s.list.id}/members/${target}`, { role });
    expect((await share(s.kid.id)).statusCode).toBe(400);
    expect((await share(s.outsider.id)).statusCode).toBe(404);
    expect((await share(s.owner.id)).statusCode).toBe(400);
    const badRole = await share(s.stranger.id, "admin");
    expect(badRole.statusCode).toBe(400);
    expect(badRole.json()).toEqual({ error: "role must be one of: view, edit" });
    expect(await prisma.listMember.count()).toBe(2);
  });

  it("refuses malformed ids and query fields before reading anything", async () => {
    const s = await seed();
    as(s.owner);
    const cases: Array<[Promise<{ statusCode: number; json: () => unknown }>, string]> = [
      [inject("PUT", `/lists/not-a-uuid/members/${s.stranger.id}`, { role: "view" }), "id must be a valid UUID"],
      [inject("PUT", `/lists/${s.list.id}/members/not-a-uuid`, { role: "view" }), "profileId must be a valid UUID"],
      [inject("PUT", `/lists/${s.list.id}/members/${s.stranger.id}`, {}), "role is required"],
      [inject("DELETE", `/lists/${s.list.id}/members/not-a-uuid`), "profileId must be a valid UUID"],
      [inject("GET", "/lists/not-a-uuid/members"), "id must be a valid UUID"],
      [inject("DELETE", "/lists/not-a-uuid/membership"), "id must be a valid UUID"],
      [inject("GET", "/lists/shared?fields=everything"), "fields must be one of: summary"],
    ];
    for (const [pending, error] of cases) {
      const response = await pending;
      expect(response.statusCode).toBe(400);
      expect(response.json()).toEqual({ error });
    }
    expect(await prisma.listMember.count()).toBe(2);
  });

  it("refuses the watchlist, the collection and a smart list", async () => {
    const s = await seed();
    as(s.owner);
    for (const kind of [ListKind.watchlist, ListKind.collection, ListKind.smart]) {
      const list = await prisma.list.create({ data: { name: kind, kind, profileId: s.owner.id } });
      const response = await inject("PUT", `/lists/${list.id}/members/${s.stranger.id}`, { role: "view" });
      expect(response.statusCode).toBe(409);
    }
  });

  it("refuses a kids profile sharing its own list", async () => {
    const s = await seed();
    const list = await prisma.list.create({ data: { name: "Cartoons", kind: ListKind.custom, profileId: s.kid.id } });
    as(s.kid);
    const response = await inject("PUT", `/lists/${list.id}/members/${s.stranger.id}`, { role: "view" });
    expect(response.statusCode).toBe(403);
  });

  it("stops counting a share once either profile becomes a kids profile", async () => {
    const s = await seed();
    await prisma.profile.update({ where: { id: s.editor.id }, data: { isKidsProfile: true } });
    as(s.editor);
    expect((await inject("GET", `/lists/${s.list.id}/items`)).statusCode).toBe(404);
    expect((await inject("GET", "/lists/shared")).json()).toEqual({ lists: [] });

    await prisma.profile.update({ where: { id: s.owner.id }, data: { isKidsProfile: true } });
    as(s.viewer);
    expect((await inject("GET", `/lists/${s.list.id}/items`)).statusCode).toBe(404);
  });

  it("stops counting a share once the profiles are in different accounts", async () => {
    const s = await seed();
    await prisma.profile.update({ where: { id: s.viewer.id }, data: { accountId: s.outsider.accountId } });
    as(s.viewer);
    expect((await inject("GET", `/lists/${s.list.id}/items`)).statusCode).toBe(404);
  });
});

describe("what a collaborator sees", () => {
  it("GET /lists/shared: the list, whose it is, the role and the count", async () => {
    const s = await seed();
    as(s.editor);
    const response = await inject("GET", "/lists/shared");
    expect(response.statusCode).toBe(200);
    const [entry, ...rest] = response.json<{ lists: Record<string, unknown>[] }>().lists;
    expect(rest).toEqual([]);
    expect(entry).toMatchObject({
      id: s.list.id,
      name: "Movie night",
      kind: "custom",
      role: "edit",
      itemCount: ITEMS.length,
      owner: { profileId: s.owner.id, name: "Alex" },
    });

    as(s.stranger);
    expect((await inject("GET", "/lists/shared?fields=summary")).json()).toEqual({ lists: [] });
  });

  it("GET /lists leaves shared lists out", async () => {
    const s = await seed();
    as(s.editor);
    const response = await inject("GET", "/lists");
    expect(response.json<{ lists: { id: string }[] }>().lists.map((list) => list.id)).not.toContain(s.list.id);
    // Nor does the Shelf's union of the profile's lists, or a title's lists.
    const all = await inject("GET", "/lists/items");
    expect(all.json<{ items: unknown[] }>().items).toEqual([]);
    const lists = await inject("GET", "/items/tt1/lists");
    expect(lists.json<{ lists: unknown[] }>().lists).toEqual([]);
  });

  it("GET /items/:imdbId/lists?include=shared adds the shared lists holding the title", async () => {
    const s = await seed();
    as(s.editor);
    const response = await inject("GET", "/items/tt1/lists?type=movie&include=shared");
    expect(response.json<{ lists: unknown[] }>().lists).toEqual([
      expect.objectContaining({ listId: s.list.id, listName: "Movie night", shared: true }),
    ]);
    as(s.stranger);
    expect((await inject("GET", "/items/tt1/lists?include=shared")).json()).toEqual({ lists: [] });
  });

  it("can leave the list", async () => {
    const s = await seed();
    as(s.viewer);
    expect((await inject("DELETE", `/lists/${s.list.id}/membership`)).statusCode).toBe(204);
    expect((await inject("GET", `/lists/${s.list.id}/items`)).statusCode).toBe(404);
    expect((await inject("DELETE", `/lists/${s.list.id}/membership`)).statusCode).toBe(404);
    // The list itself is untouched.
    expect(await itemsOf(s.list.id)).toEqual(ITEMS);
  });
});

describe("cascades", () => {
  it("deleting the owner's profile deletes the list and its shares", async () => {
    const s = await seed();
    await prisma.profile.delete({ where: { id: s.owner.id } });
    expect(await prisma.list.count({ where: { id: s.list.id } })).toBe(0);
    expect(await prisma.listMember.count()).toBe(0);
  });

  it("deleting a collaborator's profile deletes only their share", async () => {
    const s = await seed();
    await prisma.profile.delete({ where: { id: s.editor.id } });
    expect(await prisma.list.count({ where: { id: s.list.id } })).toBe(1);
    expect(await prisma.listMember.findMany({ select: { profileId: true } })).toEqual([{ profileId: s.viewer.id }]);
  });
});

describe("a linked list", () => {
  it("passes a collaborator's add and remove on through the owner's link", async () => {
    const s = await seed();
    await prisma.listLink.create({
      data: { listId: s.list.id, profileId: s.owner.id, provider: "mdblist", remoteId: "77", remoteName: "Movie night" },
    });
    mdblist.changeMdbListListItems.mockReset();
    mdblist.changeMdbListListItems.mockResolvedValue(undefined);

    as(s.editor);
    expect((await inject("POST", `/lists/${s.list.id}/items`, { type: "movie", imdbId: "tt900" })).statusCode).toBe(201);
    expect((await inject("DELETE", `/lists/${s.list.id}/items/movie/tt1`)).statusCode).toBe(204);

    await vi.waitFor(() => expect(mdblist.changeMdbListListItems).toHaveBeenCalledTimes(2));
    expect(mdblist.changeMdbListListItems).toHaveBeenCalledWith(s.owner.id, "77", "add", [{ type: "movie", imdbId: "tt900" }]);
    expect(mdblist.changeMdbListListItems).toHaveBeenCalledWith(s.owner.id, "77", "remove", [{ type: "movie", imdbId: "tt1" }]);
  });
});

describe("arranging a shared list", () => {
  const orderOf = async (listId: string) =>
    (await prisma.listItem.findMany({ where: { listId }, orderBy: [{ position: "asc" }] })).map((row) => row.imdbId);
  const move = (s: Seeded, by: { id: string }, from: number, imdbIds: string[]) =>
    app.inject({
      method: "PUT",
      url: `/lists/${s.list.id}/order`,
      headers: { "x-test-profile": by.id },
      payload: { from, items: imdbIds.map((imdbId) => ({ type: "movie", imdbId })) },
    });

  it("keeps both of two disjoint moves the owner and an editor save at once", async () => {
    const s = await seed();
    as(s.owner);
    const arranged = await inject("PUT", `/lists/${s.list.id}/order`, {
      items: ITEMS.map((imdbId) => ({ type: "movie", imdbId })),
    });
    expect(arranged.statusCode).toBe(204);

    // A transaction of the test's holds the list's titles, so neither move can
    // write until both have started: a plain read isn't blocked by it, so
    // without the list taking one move at a time both would read tt1..tt8,
    // and the later write would put the other's pair back.
    let release!: () => void;
    const released = new Promise<void>((resolve) => {
      release = resolve;
    });
    let holding!: () => void;
    const held = new Promise<void>((resolve) => {
      holding = resolve;
    });
    const holder = prisma.$transaction(
      async (tx) => {
        await tx.$queryRaw`SELECT 1 FROM "ListItem" WHERE "listId" = ${s.list.id}::uuid FOR UPDATE`;
        holding();
        await released;
      },
      { timeout: 20_000 }
    );
    await held;
    const moves = Promise.all([move(s, s.owner, 0, ["tt2", "tt1"]), move(s, s.editor, 2, ["tt4", "tt3"])]);
    // Both moves are waiting on a lock: the holder's, or one on the other's.
    await vi.waitFor(
      async () => {
        const [row] = await prisma.$queryRaw<{ waiting: number }[]>`
          SELECT count(*)::int AS waiting FROM pg_stat_activity
          WHERE datname = current_database() AND wait_event_type = 'Lock'
        `;
        expect(row?.waiting).toBe(2);
      },
      { timeout: 10_000, interval: 20 }
    );
    release();
    await holder;
    const [byOwner, byEditor] = await moves;
    expect(byOwner.statusCode).toBe(204);
    expect(byEditor.statusCode).toBe(204);
    expect(await orderOf(s.list.id)).toEqual(["tt2", "tt1", "tt4", "tt3", ...ITEMS.slice(4)]);
  });

  it("still applies one move after another", async () => {
    const s = await seed();
    as(s.owner);
    await inject("PUT", `/lists/${s.list.id}/order`, { items: ITEMS.map((imdbId) => ({ type: "movie", imdbId })) });
    expect((await move(s, s.owner, 0, ["tt2", "tt1"])).statusCode).toBe(204);
    expect((await move(s, s.editor, 2, ["tt4", "tt3"])).statusCode).toBe(204);
    expect(await orderOf(s.list.id)).toEqual(["tt2", "tt1", "tt4", "tt3", ...ITEMS.slice(4)]);
  });
});
