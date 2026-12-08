import { beforeAll, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { ListKind } from "@prisma/client";
import { prisma } from "../lib/prisma.js";
import { buildIntApp, createProfile } from "../lib/test-fixtures/int-db.js";

// A list's covers and its manual order are both raw SQL — a window function
// over the list's items joined to their metadata, and one UPDATE over a VALUES
// table — which a mocked Prisma only checks the *shape* of. These run them
// against Postgres, and ask what actually comes back.

let profileId = "";

vi.mock("../lib/profile.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/profile.js")>()),
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = profileId;
  },
}));

let app: FastifyInstance;

beforeAll(async () => {
  app = await buildIntApp((await import("./lists.js")).default);
});

const poster = (imdbId: string) => `https://image.tmdb.org/t/p/w500/${imdbId}.jpg`;

/**
 * A custom list holding `ids` (added oldest first, a minute apart), with a
 * poster for every title except those in `noPoster`.
 */
const seedList = async (ids: string[], noPoster: string[] = []) => {
  const profile = await createProfile();
  profileId = profile.id;
  const list = await prisma.list.create({ data: { name: "Picks", kind: ListKind.custom, profileId } });
  const start = Date.parse("2026-01-01T00:00:00Z");
  for (const [index, imdbId] of ids.entries()) {
    await prisma.listItem.create({
      data: { listId: list.id, type: "movie", imdbId, addedAt: new Date(start + index * 60_000) },
    });
    await prisma.metadata.upsert({
      where: { imdbId_type: { imdbId, type: "movie" } },
      create: { imdbId, type: "movie", name: imdbId, poster: noPoster.includes(imdbId) ? null : poster(imdbId) },
      update: { poster: noPoster.includes(imdbId) ? null : poster(imdbId) },
    });
  }
  return list;
};

const coversOf = async (listId: string): Promise<string[]> => {
  const response = await app.inject({ method: "GET", url: "/lists" });
  const lists = response.json<{ lists: { id: string; covers: string[] }[] }>().lists;
  return lists.find((l) => l.id === listId)!.covers;
};

const ref = (imdbId: string) => ({ type: "movie", imdbId });

describe("list covers", () => {
  it("are the four newest posters while the list has never been arranged", async () => {
    const list = await seedList(["tt1", "tt2", "tt3", "tt4", "tt5"]);

    expect(await coversOf(list.id)).toEqual(["tt5", "tt4", "tt3", "tt2"].map(poster));
  });

  it("skip a title with no poster rather than leaving a hole", async () => {
    const list = await seedList(["tt1", "tt2", "tt3"], ["tt3"]);

    expect(await coversOf(list.id)).toEqual(["tt2", "tt1"].map(poster));
  });

  it("follow the list's own order once it has one", async () => {
    const list = await seedList(["tt1", "tt2", "tt3", "tt4", "tt5"]);

    const saved = await app.inject({
      method: "PUT",
      url: `/lists/${list.id}/order`,
      payload: { items: ["tt1", "tt3", "tt5", "tt2", "tt4"].map(ref) },
    });

    expect(saved.statusCode).toBe(204);
    expect(await coversOf(list.id)).toEqual(["tt1", "tt3", "tt5", "tt2"].map(poster));
  });
});

describe("arranging a list", () => {
  it("writes each named item's position and clears the rest", async () => {
    const list = await seedList(["tt1", "tt2", "tt3"]);
    await app.inject({ method: "PUT", url: `/lists/${list.id}/order`, payload: { items: ["tt1", "tt2", "tt3"].map(ref) } });

    await app.inject({ method: "PUT", url: `/lists/${list.id}/order`, payload: { items: ["tt3", "tt1"].map(ref) } });

    const rows = await prisma.listItem.findMany({ where: { listId: list.id }, orderBy: { imdbId: "asc" } });
    expect(rows.map((row) => [row.imdbId, row.position])).toEqual([["tt1", 1], ["tt2", null], ["tt3", 0]]);
  });

  it("changes nothing when an item isn't in the list", async () => {
    const list = await seedList(["tt1", "tt2"]);

    const response = await app.inject({
      method: "PUT",
      url: `/lists/${list.id}/order`,
      payload: { items: ["tt2", "tt9"].map(ref) },
    });

    expect(response.statusCode).toBe(400);
    const rows = await prisma.listItem.findMany({ where: { listId: list.id } });
    expect(rows.every((row) => row.position === null)).toBe(true);
  });
});

describe("arranging the lists themselves", () => {
  const listIds = async () =>
    (await app.inject({ method: "GET", url: "/lists?fields=summary" })).json<{ lists: { id: string }[] }>().lists.map((l) => l.id);

  it("keeps creation order until arranged, then serves the arranged order", async () => {
    const first = await seedList([]);
    // Explicit timestamps: rows made in the same millisecond would tie on
    // createdAt and fall back to their random ids.
    const at = (seconds: number) => new Date(first.createdAt.getTime() + seconds * 1000);
    const second = await prisma.list.create({ data: { name: "B", kind: ListKind.custom, profileId, createdAt: at(1) } });
    const third = await prisma.list.create({ data: { name: "C", kind: ListKind.custom, profileId, createdAt: at(2) } });

    expect(await listIds()).toEqual([first.id, second.id, third.id]);

    const saved = await app.inject({ method: "PUT", url: "/lists/order", payload: { ids: [third.id, first.id] } });

    expect(saved.statusCode).toBe(204);
    // The one left out goes after the arranged ones.
    expect(await listIds()).toEqual([third.id, first.id, second.id]);
  });

  it("changes nothing when an id is another profile's list", async () => {
    const theirs = await seedList([]);
    profileId = (await createProfile("Someone else")).id;
    const mine = await prisma.list.create({ data: { name: "Mine", kind: ListKind.custom, profileId } });

    const response = await app.inject({ method: "PUT", url: "/lists/order", payload: { ids: [mine.id, theirs.id] } });

    expect(response.statusCode).toBe(400);
    const rows = await prisma.list.findMany({ where: { id: { in: [mine.id, theirs.id] } } });
    expect(rows.every((row) => row.position === null)).toBe(true);
  });
});

describe("a list's chosen cover (#1006)", () => {
  it("takes a member's poster, offers it, and refuses one from another list", async () => {
    const other = await seedList(["tt9"]);
    const list = await seedList(["tt1", "tt2"]);

    const art = await app.inject({ method: "GET", url: `/lists/${list.id}/art` });
    expect(art.json().posters.map((choice: { url: string }) => choice.url)).toEqual(["tt2", "tt1"].map(poster));

    const ok = await app.inject({ method: "PATCH", url: `/lists/${list.id}`, payload: { coverUrl: poster("tt1") } });
    expect(ok.statusCode).toBe(200);
    expect((await prisma.list.findUnique({ where: { id: list.id } }))!.coverUrl).toBe(poster("tt1"));

    const refused = await app.inject({ method: "PATCH", url: `/lists/${list.id}`, payload: { coverUrl: poster("tt9") } });
    expect(refused.statusCode).toBe(400);
    expect((await prisma.list.findUnique({ where: { id: list.id } }))!.coverUrl).toBe(poster("tt1"));
    expect(other.id).not.toBe(list.id);
  });
});

describe("removing several titles at once", () => {
  it("removes exactly the named ones and reports them", async () => {
    const list = await seedList(["tt1", "tt2", "tt3"]);

    const response = await app.inject({
      method: "POST",
      url: `/lists/${list.id}/items/remove`,
      payload: { items: ["tt1", "tt3", "tt9"].map(ref) },
    });

    expect(response.statusCode).toBe(200);
    expect(response.json().removed).toEqual(expect.arrayContaining(["tt1", "tt3"].map(ref)));
    expect(response.json().removed).toHaveLength(2);
    const left = await prisma.listItem.findMany({ where: { listId: list.id } });
    expect(left.map((row) => row.imdbId)).toEqual(["tt2"]);
  });

  it("won't touch another profile's list", async () => {
    const list = await seedList(["tt1"]);
    profileId = (await createProfile("Someone else")).id;

    const response = await app.inject({
      method: "POST",
      url: `/lists/${list.id}/items/remove`,
      payload: { items: [ref("tt1")] },
    });

    expect(response.statusCode).toBe(404);
    expect(await prisma.listItem.count({ where: { listId: list.id } })).toBe(1);
  });
});

describe("paging a list's items", () => {
  // Every page, followed by its cursor, until the route says there are no more.
  const pageThrough = async (listId: string, limit: number): Promise<string[]> => {
    const seen: string[] = [];
    let cursor: string | undefined;
    for (let guard = 0; guard < 50; guard += 1) {
      const query = `limit=${limit}${cursor ? `&cursor=${cursor}` : ""}`;
      const response = await app.inject({ method: "GET", url: `/lists/${listId}/items?${query}` });
      expect(response.statusCode).toBe(200);
      const body = response.json<{ items: { imdbId: string }[]; nextCursor?: string }>();
      seen.push(...body.items.map((item) => item.imdbId));
      if (!body.nextCursor) return seen;
      cursor = body.nextCursor;
    }
    throw new Error("paging never ended");
  };

  it("comes back newest first while the list has never been arranged", async () => {
    const list = await seedList(["tt1", "tt2", "tt3", "tt4", "tt5"]);

    expect(await pageThrough(list.id, 2)).toEqual(["tt5", "tt4", "tt3", "tt2", "tt1"]);
  });

  it("follows My order, then the titles added since, with no page repeating or skipping one", async () => {
    const list = await seedList(["tt1", "tt2", "tt3", "tt4", "tt5"]);
    await app.inject({ method: "PUT", url: `/lists/${list.id}/order`, payload: { items: ["tt4", "tt1", "tt3"].map(ref) } });
    // Two titles added after the arrangement, in one batch with one timestamp,
    // the way an import stamps them — the tie a page boundary can land inside.
    const batchAt = new Date("2026-02-01T00:00:00Z");
    for (const imdbId of ["tt7", "tt6"]) {
      await prisma.listItem.create({ data: { listId: list.id, type: "movie", imdbId, addedAt: batchAt } });
    }

    const expected = ["tt4", "tt1", "tt3", "tt6", "tt7", "tt5", "tt2"];
    for (const limit of [1, 2, 3, 4]) {
      expect(await pageThrough(list.id, limit)).toEqual(expected);
    }
    const whole = await app.inject({ method: "GET", url: `/lists/${list.id}/items` });
    expect(whole.json<{ items: { imdbId: string }[] }>().items.map((item) => item.imdbId)).toEqual(expected);
  });
});

describe("a list served as a catalog row", () => {
  it("comes in My order, a page at a time", async () => {
    const list = await seedList(["tt1", "tt2", "tt3", "tt4", "tt5"]);
    await app.inject({ method: "PUT", url: `/lists/${list.id}/order`, payload: { items: ["tt2", "tt5"].map(ref) } });
    const { getCustomListMetas } = await import("../lib/stremio-helpers.js");

    const pages = [
      await getCustomListMetas(list.id, "movie", 2, 0),
      await getCustomListMetas(list.id, "movie", 2, 2),
      await getCustomListMetas(list.id, "movie", 2, 4),
    ];

    expect(pages.map((page) => page.map((meta) => meta.id))).toEqual([["tt2", "tt5"], ["tt4", "tt3"], ["tt1"]]);
  });
});

// #1190: a list's sort is the list's, so the TV row, its Stremio catalog and
// every browser read it, not just the browser that picked it.
describe("a list's own sort", () => {
  /** tt1–tt5 with names, years and ratings that each put them in a different order. */
  const seedSortable = async () => {
    const list = await seedList(["tt1", "tt2", "tt3", "tt4", "tt5"]);
    const rows: [string, string, number | null, number | null][] = [
      ["tt1", "delta", 1999, 6.1],
      ["tt2", "Alpha", 2021, null],
      ["tt3", "charlie", null, 8.4],
      ["tt4", "bravo", 2021, 7.0],
      ["tt5", "Echo", 1985, 7.0],
    ];
    for (const [imdbId, name, year, rating] of rows) {
      await prisma.metadata.update({ where: { imdbId_type: { imdbId, type: "movie" } }, data: { name, year, rating } });
    }
    return list;
  };

  const setSort = (listId: string, sortMode: unknown) =>
    app.inject({ method: "PATCH", url: `/lists/${listId}`, payload: { sortMode } });

  const pageThrough = async (listId: string, limit: number): Promise<string[]> => {
    const seen: string[] = [];
    let cursor: string | undefined;
    for (let guard = 0; guard < 50; guard += 1) {
      const query = `limit=${limit}${cursor ? `&cursor=${cursor}` : ""}`;
      const body = (await app.inject({ method: "GET", url: `/lists/${listId}/items?${query}` })).json<{
        items: { imdbId: string }[];
        nextCursor?: string;
      }>();
      seen.push(...body.items.map((item) => item.imdbId));
      if (!body.nextCursor) return seen;
      cursor = body.nextCursor;
    }
    throw new Error("paging never ended");
  };

  it("starts in My order, and is saved on the list", async () => {
    const list = await seedSortable();
    const index = (await app.inject({ method: "GET", url: "/lists" })).json<{ lists: { id: string; sortMode: string }[] }>();
    expect(index.lists.find((l) => l.id === list.id)!.sortMode).toBe("manual");

    const saved = await setSort(list.id, "year");
    expect(saved.statusCode).toBe(200);
    expect(saved.json().list.sortMode).toBe("year");
    expect((await prisma.list.findUniqueOrThrow({ where: { id: list.id } })).sortMode).toBe("year");
  });

  it("refuses a sort that isn't one", async () => {
    const list = await seedSortable();
    expect((await setSort(list.id, "random")).statusCode).toBe(400);
  });

  it.each([
    // Name A–Z whatever the case; year and rating highest first, unknowns
    // last, ties in My order (newest first here, never arranged).
    ["name", ["tt2", "tt4", "tt3", "tt1", "tt5"]],
    ["year", ["tt4", "tt2", "tt1", "tt5", "tt3"]],
    ["rating", ["tt3", "tt5", "tt4", "tt1", "tt2"]],
    ["added", ["tt5", "tt4", "tt3", "tt2", "tt1"]],
  ])("serves the items sorted by %s, a page at a time with none repeated or skipped", async (sortMode, expected) => {
    const list = await seedSortable();
    await setSort(list.id, sortMode);

    for (const limit of [1, 2, 3, 10]) {
      expect(await pageThrough(list.id, limit)).toEqual(expected);
    }
    const whole = await app.inject({ method: "GET", url: `/lists/${list.id}/items` });
    expect(whole.json<{ items: { imdbId: string }[] }>().items.map((item) => item.imdbId)).toEqual(expected);
  });

  it("is the order the TV row and the Stremio catalog get, a page at a time", async () => {
    const list = await seedSortable();
    const { getCustomListMetas } = await import("../lib/stremio-helpers.js");

    const pages = [
      await getCustomListMetas(list.id, "movie", 2, 0, "rating"),
      await getCustomListMetas(list.id, "movie", 2, 2, "rating"),
      await getCustomListMetas(list.id, "movie", 2, 4, "rating"),
    ];

    expect(pages.map((page) => page.map((meta) => meta.id))).toEqual([["tt3", "tt5"], ["tt4", "tt1"], ["tt2"]]);
  });
});
