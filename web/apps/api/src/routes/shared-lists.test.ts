import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const LIST_ID = "22222222-2222-4222-8222-222222222222";

const prismaMock = {
  list: { findFirst: vi.fn(), findUnique: vi.fn(), findMany: vi.fn(), updateMany: vi.fn(), create: vi.fn(), count: vi.fn(async () => 0) },
  listItem: { findMany: vi.fn(), createMany: vi.fn() },
  metadata: { findMany: vi.fn() },
  item: { findMany: vi.fn() },
  $transaction: vi.fn(),
  $queryRaw: vi.fn(),
};
vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));
const backfillMissingMetadata = vi.fn();
vi.mock("../lib/metadata.js", () => ({ backfillMissingMetadata }));
const session = vi.hoisted(() => ({ signedIn: true }));
vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (
    request: { profileId?: string },
    reply: { code: (status: number) => { send: (body: unknown) => unknown } }
  ) => {
    if (!session.signedIn) return reply.code(401).send({ error: "Not signed in" });
    request.profileId = PROFILE_ID;
  },
}));

const buildApp = () => buildRouteApp(() => import("./shared-lists.js"));
const keyFor = async (generation: number) => (await import("../lib/share-keys.js")).deriveShareKey("list", LIST_ID, generation)!;

describe("shared lists", () => {
  const original = process.env.API_TOKEN;
  beforeEach(() => {
    vi.clearAllMocks();
    session.signedIn = true;
    prismaMock.$transaction.mockImplementation(async (run: (tx: typeof prismaMock) => unknown) => run(prismaMock));
    process.env.API_TOKEN = "a-test-token";
    prismaMock.list.updateMany.mockResolvedValue({ count: 1 });
    prismaMock.item.findMany.mockResolvedValue([]);
  });
  afterEach(() => {
    process.env.API_TOKEN = original;
  });

  it("shares a list of the calling profile and answers with its link", async () => {
    prismaMock.list.findFirst.mockResolvedValue({ id: LIST_ID, shareGeneration: null });
    prismaMock.list.findUnique.mockResolvedValue({ shareGeneration: null });

    const response = await (await buildApp()).inject({ method: "POST", url: `/lists/${LIST_ID}/share` });

    expect(response.json()).toEqual({ sharePath: `/shared/lists/${LIST_ID}/${await keyFor(1)}` });
    expect(prismaMock.list.findFirst).toHaveBeenCalledWith(
      expect.objectContaining({ where: { id: LIST_ID, profileId: PROFILE_ID } })
    );
    expect(prismaMock.list.updateMany).toHaveBeenCalledWith({
      where: { id: LIST_ID, shareGeneration: null },
      data: { shareGeneration: 1 },
    });
  });

  it("won't share a smart list (#1274)", async () => {
    prismaMock.list.findFirst.mockResolvedValue({ id: LIST_ID, kind: "smart", shareGeneration: null });

    const response = await (await buildApp()).inject({ method: "POST", url: `/lists/${LIST_ID}/share` });

    expect(response.statusCode).toBe(409);
    expect(prismaMock.list.updateMany).not.toHaveBeenCalled();
  });

  it("gives a re-shared list a new link rather than its old one", async () => {
    prismaMock.list.findFirst.mockResolvedValue({ id: LIST_ID, shareGeneration: -1 });
    prismaMock.list.findUnique.mockResolvedValue({ shareGeneration: -1 });

    const response = await (await buildApp()).inject({ method: "POST", url: `/lists/${LIST_ID}/share` });

    expect(response.json().sharePath).toBe(`/shared/lists/${LIST_ID}/${await keyFor(2)}`);
  });

  it("unshares by retiring the link, and won't touch another profile's list", async () => {
    prismaMock.list.findFirst.mockResolvedValueOnce({ id: LIST_ID, shareGeneration: 3 }).mockResolvedValueOnce(null);
    prismaMock.list.findUnique.mockResolvedValue({ shareGeneration: 3 });
    const app = await buildApp();

    expect((await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}/share` })).statusCode).toBe(204);
    expect(prismaMock.list.updateMany).toHaveBeenCalledWith({
      where: { id: LIST_ID, shareGeneration: 3 },
      data: { shareGeneration: -3 },
    });
    expect((await app.inject({ method: "DELETE", url: `/lists/${LIST_ID}/share` })).statusCode).toBe(404);
  });

  describe("the public page's data", () => {
    const shared = (shareGeneration: number | null) =>
      prismaMock.list.findUnique.mockResolvedValue({
        id: LIST_ID,
        name: "Films to watch together",
        description: null,
        shareGeneration,
        sortMode: "manual",
        ranked: false,
        _count: { items: 2 },
      });

    it("returns the list's name and titles, and nothing about whose it is", async () => {
      shared(1);
      prismaMock.listItem.findMany.mockResolvedValue([
        { type: "movie", imdbId: "tt1" },
        { type: "series", imdbId: "tt2" },
      ]);
      prismaMock.metadata.findMany.mockImplementation(async ({ where }: { where: { type: string } }) =>
        where.type === "movie"
          ? [{ imdbId: "tt1", type: "movie", name: "Dune", poster: "https://image.tmdb.org/p.jpg", year: 2021, genres: ["Sci-Fi"], rating: 8, tmdbId: 438631 }]
          : []
      );

      const response = await (await buildApp()).inject({ method: "GET", url: `/shared/lists/${LIST_ID}/${await keyFor(1)}` });

      expect(response.statusCode).toBe(200);
      const body = response.json();
      expect(body.list).toEqual({
        name: "Films to watch together",
        description: null,
        itemCount: 2,
        truncated: false,
        // No art chosen (#1006): automatic.
        coverUrl: null,
        backdropUrl: null,
        // #1268: its sort and whether it is numbered.
        sortMode: "manual",
        ranked: false,
      });
      expect(body.items).toEqual([
        // #1259: the TMDB id for the page's link out, null when unknown.
        { type: "movie", imdbId: "tt1", name: "Dune", year: 2021, poster: "https://image.tmdb.org/p.jpg", genres: ["Sci-Fi"], rating: 8, tmdbId: 438631 },
        { type: "series", imdbId: "tt2", name: "tt2", year: null, poster: null, genres: [], rating: null, tmdbId: null },
      ]);
      expect(JSON.stringify(body)).not.toContain(PROFILE_ID);
    });

    it("carries the cover and backdrop the owner chose (#1006)", async () => {
      prismaMock.list.findUnique.mockResolvedValue({
        id: LIST_ID,
        name: "Films to watch together",
        description: null,
        shareGeneration: 1,
        coverUrl: "https://image.tmdb.org/t/p/w500/dune.jpg",
        backdropUrl: "https://image.tmdb.org/t/p/original/dune-bg.jpg",
        _count: { items: 0 },
      });
      prismaMock.listItem.findMany.mockResolvedValue([]);

      const response = await (await buildApp()).inject({ method: "GET", url: `/shared/lists/${LIST_ID}/${await keyFor(1)}` });

      expect(response.json().list).toMatchObject({
        coverUrl: "https://image.tmdb.org/t/p/w500/dune.jpg",
        backdropUrl: "https://image.tmdb.org/t/p/original/dune-bg.jpg",
      });
    });

    it("says when the list is ranked, with its sort (#1268)", async () => {
      prismaMock.list.findUnique.mockResolvedValue({
        id: LIST_ID,
        name: "Top films",
        description: null,
        shareGeneration: 1,
        sortMode: "manual",
        ranked: true,
        _count: { items: 0 },
      });
      prismaMock.listItem.findMany.mockResolvedValue([]);

      const response = await (await buildApp()).inject({ method: "GET", url: `/shared/lists/${LIST_ID}/${await keyFor(1)}` });

      expect(response.json().list).toMatchObject({ sortMode: "manual", ranked: true });
    });

    // #1261: the website's server asks for this to fill in a link preview.
    it("answers ?fields=summary with the name and count only, without reading items", async () => {
      shared(1);

      const response = await (await buildApp()).inject({
        method: "GET",
        url: `/shared/lists/${LIST_ID}/${await keyFor(1)}?fields=summary`,
      });

      expect(response.statusCode).toBe(200);
      expect(response.json()).toEqual({ list: { name: "Films to watch together", itemCount: 2 } });
      expect(prismaMock.listItem.findMany).not.toHaveBeenCalled();
      expect(prismaMock.metadata.findMany).not.toHaveBeenCalled();
    });

    it("answers a summary for a wrong key with the same 404", async () => {
      shared(1);

      const response = await (await buildApp()).inject({
        method: "GET",
        url: `/shared/lists/${LIST_ID}/${await keyFor(2)}?fields=summary`,
      });

      expect(response.statusCode).toBe(404);
    });

    // #998: the owner's view falls back to the stored title; so does the link's.
    it("names a title still waiting on metadata by its stored title, and asks for the metadata", async () => {
      shared(1);
      prismaMock.listItem.findMany.mockResolvedValue([{ type: "series", imdbId: "tt2" }]);
      prismaMock.metadata.findMany.mockResolvedValue([]);
      prismaMock.item.findMany.mockResolvedValue([{ type: "series", imdbId: "tt2", title: "Severance" }]);

      const response = await (await buildApp()).inject({ method: "GET", url: `/shared/lists/${LIST_ID}/${await keyFor(1)}` });

      expect(response.json().items[0].name).toBe("Severance");
      expect(backfillMissingMetadata).toHaveBeenCalledWith([{ imdbId: "tt2", type: "series" }], expect.anything());
    });

    it("says when the list has more titles than the page carries", async () => {
      shared(1);
      prismaMock.list.findUnique.mockResolvedValue({
        id: LIST_ID,
        name: "Everything",
        description: null,
        shareGeneration: 1,
        _count: { items: 1500 },
      });
      prismaMock.listItem.findMany.mockResolvedValue([{ type: "movie", imdbId: "tt1" }]);
      prismaMock.metadata.findMany.mockResolvedValue([]);

      const response = await (await buildApp()).inject({ method: "GET", url: `/shared/lists/${LIST_ID}/${await keyFor(1)}` });

      expect(response.json().list).toMatchObject({ itemCount: 1500, truncated: true });
    });

    it.each([
      ["a wrong key", 1, "x".repeat(43)],
      ["a replaced link", 2, null],
      ["an unshared list", -1, null],
      ["a list never shared", null, null],
    ])("404s for %s", async (_label, generation, key) => {
      shared(generation);

      const response = await (await buildApp()).inject({
        method: "GET",
        url: `/shared/lists/${LIST_ID}/${key ?? (await keyFor(1))}`,
      });

      expect(response.statusCode).toBe(404);
      expect(prismaMock.listItem.findMany).not.toHaveBeenCalled();
    });

    it("404s for a list that doesn't exist, the same way", async () => {
      prismaMock.list.findUnique.mockResolvedValue(null);

      const response = await (await buildApp()).inject({ method: "GET", url: `/shared/lists/${LIST_ID}/${await keyFor(1)}` });

      expect(response.statusCode).toBe(404);
    });
  });

  // #1258: "Copy to my Fetch" on the shared page lands the signed-in app here.
  describe("copying a shared list", () => {
    const NEW_ID = "33333333-3333-4333-8333-333333333333";
    const source = (overrides: Record<string, unknown> = {}) =>
      prismaMock.list.findUnique.mockResolvedValue({
        id: LIST_ID,
        name: "Films to watch together",
        description: "For Fridays",
        shareGeneration: 1,
        sortMode: "manual",
        _count: { items: 3 },
        ...overrides,
      });
    const copy = async (key?: string) =>
      (await buildApp()).inject({ method: "POST", url: `/shared/lists/${LIST_ID}/${key ?? (await keyFor(1))}/copy` });

    beforeEach(() => {
      prismaMock.list.findMany.mockResolvedValue([{ name: "Watchlist" }]);
      prismaMock.list.create.mockImplementation(async ({ data }: { data: Record<string, unknown> }) => ({
        id: NEW_ID,
        description: null,
        position: null,
        createdAt: new Date("2026-12-01T00:00:00.000Z"),
        ...data,
      }));
      prismaMock.listItem.createMany.mockResolvedValue({ count: 0 });
    });

    it("copies every title into the caller's profile in the shared order, with positions", async () => {
      source();
      prismaMock.listItem.findMany.mockResolvedValue([
        { type: "series", imdbId: "tt3" },
        { type: "movie", imdbId: "tt1" },
        { type: "movie", imdbId: "tt2" },
      ]);

      const response = await copy();

      expect(response.statusCode).toBe(201);
      expect(prismaMock.listItem.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: { listId: LIST_ID }, take: 5001 })
      );
      expect(prismaMock.list.create).toHaveBeenCalledWith({
        data: {
          name: "Films to watch together",
          kind: "custom",
          profileId: PROFILE_ID,
          sortMode: "manual",
          description: "For Fridays",
        },
      });
      expect(prismaMock.listItem.createMany).toHaveBeenCalledWith({
        data: [
          { listId: NEW_ID, type: "series", imdbId: "tt3", position: 0 },
          { listId: NEW_ID, type: "movie", imdbId: "tt1", position: 1 },
          { listId: NEW_ID, type: "movie", imdbId: "tt2", position: 2 },
        ],
        skipDuplicates: true,
      });
      expect(response.json().list).toMatchObject({
        id: NEW_ID,
        name: "Films to watch together",
        kind: "custom",
        itemCount: 3,
        link: null,
        sharePath: null,
        coverUrl: null,
        backdropUrl: null,
      });
      // Nothing of the source's sharing, link or art goes along.
      const created = prismaMock.list.create.mock.calls[0]![0].data;
      expect(created).not.toHaveProperty("shareGeneration");
      expect(created).not.toHaveProperty("coverUrl");
      expect(created).not.toHaveProperty("backdropUrl");
      expect(created).not.toHaveProperty("link");
    });

    it("follows a metadata sort through the ordered keys", async () => {
      source({ sortMode: "year" });
      prismaMock.$queryRaw.mockResolvedValue([{ type: "movie", imdbId: "tt9" }]);

      await copy();

      expect(prismaMock.listItem.findMany).not.toHaveBeenCalled();
      expect(prismaMock.listItem.createMany).toHaveBeenCalledWith({
        data: [{ listId: NEW_ID, type: "movie", imdbId: "tt9", position: 0 }],
        skipDuplicates: true,
      });
    });

    it("names a second copy \"<name> (2)\"", async () => {
      source();
      prismaMock.listItem.findMany.mockResolvedValue([]);
      prismaMock.list.findMany.mockResolvedValue([{ name: "films to watch together" }, { name: "Films to watch together (2)" }]);

      const response = await copy();

      expect(response.json().list.name).toBe("Films to watch together (3)");
      expect(prismaMock.listItem.createMany).not.toHaveBeenCalled();
    });

    it.each([
      ["a wrong key", 1, "x".repeat(43)],
      ["a replaced link", 2, null],
      ["an unshared list", -1, null],
    ])("404s for %s, and creates nothing", async (_label, generation, key) => {
      source({ shareGeneration: generation });

      const response = await copy(key ?? undefined);

      expect(response.statusCode).toBe(404);
      expect(prismaMock.list.create).not.toHaveBeenCalled();
    });

    it("refuses a list too long to copy whole, before creating anything", async () => {
      source({ _count: { items: 5001 } });

      const response = await copy();

      expect(response.statusCode).toBe(422);
      expect(response.json().code).toBe("list_too_long");
      expect(prismaMock.list.create).not.toHaveBeenCalled();
      expect(prismaMock.listItem.findMany).not.toHaveBeenCalled();
    });

    it("refuses a list that grew past the cap after it was counted", async () => {
      source({ _count: { items: 5000 } });
      prismaMock.listItem.findMany.mockResolvedValue(
        Array.from({ length: 5001 }, (_, i) => ({ type: "movie", imdbId: `tt${i}` }))
      );

      const response = await copy();

      expect(response.statusCode).toBe(422);
      expect(prismaMock.list.create).not.toHaveBeenCalled();
    });

    it("keeps a numbered name within the 100-character cap", async () => {
      const { copyName } = await import("./shared-lists.js");
      const long = "x".repeat(120);
      expect(copyName(long, [])).toBe("x".repeat(100));
      const second = copyName(long, ["x".repeat(100)]);
      expect(second).toBe(`${"x".repeat(96)} (2)`);
      expect(second.length).toBe(100);
    });

    it("401s without a session", async () => {
      session.signedIn = false;
      source();

      const response = await copy();

      expect(response.statusCode).toBe(401);
      expect(prismaMock.list.create).not.toHaveBeenCalled();
    });
  });
});

// #1434: the params are declared, but a malformed id still answers 404 like
// any other wrong link, so a link says nothing about which lists exist.
describe("malformed shared-list links", () => {
  it("answers 404, not 400, for a list id that isn't a UUID", async () => {
    const response = await (await buildApp()).inject({ method: "GET", url: "/shared/lists/not-a-uuid/somekey" });

    expect(response.statusCode).toBe(404);
    expect(response.json()).toEqual({ error: "This list isn't shared, or the link is out of date." });
  });

  it("refuses a repeated fields query", async () => {
    const response = await (await buildApp()).inject({
      method: "GET",
      url: "/shared/lists/not-a-uuid/somekey?fields=summary&fields=summary",
    });

    expect(response.statusCode).toBe(400);
    expect(response.json()).toEqual({ error: "fields must be given at most once" });
  });
});
