import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance, InjectOptions } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const TAG_ID = "22222222-2222-4222-8222-222222222222";

const prismaMock = {
  tag: { findMany: vi.fn(), findFirst: vi.fn(), upsert: vi.fn(), update: vi.fn(), deleteMany: vi.fn() },
  itemTag: { upsert: vi.fn(), deleteMany: vi.fn(), findMany: vi.fn() },
};

vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));
vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
}));

const buildApp = (): Promise<FastifyInstance> => buildRouteApp(() => import("./tags.js"));

const tagRow = (over: Record<string, unknown> = {}) => ({
  id: TAG_ID,
  name: "comfort",
  createdAt: new Date("2026-01-01T00:00:00Z"),
  ...over,
});

describe("tags routes", () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  describe("GET /tags", () => {
    it("returns every tag of the profile with its item count", async () => {
      prismaMock.tag.findMany.mockResolvedValue([{ ...tagRow(), _count: { items: 3 } }]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/tags" });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.tag.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: { profileId: PROFILE_ID } })
      );
      expect(res.json().tags[0]).toMatchObject({ name: "comfort", itemCount: 3 });
    });

    it("scopes to one item when type and imdbId are given", async () => {
      prismaMock.tag.findMany.mockResolvedValue([tagRow()]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/tags?type=movie&imdbId=tt1" });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.tag.findMany).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { profileId: PROFILE_ID, items: { some: { type: "movie", imdbId: "tt1" } } },
        })
      );
      // The item-scoped shape has no count to report.
      expect(res.json().tags[0]).not.toHaveProperty("itemCount");
    });

    it("rejects imdbId without a type", async () => {
      // Half a filter would silently widen to every tag on the profile.
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/tags?imdbId=tt1" });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.tag.findMany).not.toHaveBeenCalled();
    });

    it("rejects a type that is not an item type", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/tags?type=book&imdbId=tt1" });

      expect(res.statusCode).toBe(400);
    });
  });

  describe("POST /tags", () => {
    it("returns the existing tag rather than failing on a duplicate name", async () => {
      prismaMock.tag.upsert.mockResolvedValue(tagRow());
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/tags", payload: { name: "  comfort  " } });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.tag.upsert).toHaveBeenCalledWith({
        where: { profileId_name: { profileId: PROFILE_ID, name: "comfort" } },
        create: { profileId: PROFILE_ID, name: "comfort" },
        update: {},
      });
    });

    it("rejects an empty name", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/tags", payload: { name: "   " } });

      expect(res.statusCode).toBe(400);
    });

    it("caps the name at 50 characters", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/tags", payload: { name: "a".repeat(51) } });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.tag.upsert).not.toHaveBeenCalled();
    });

    it("accepts a name of exactly 50 characters", async () => {
      prismaMock.tag.upsert.mockResolvedValue(tagRow({ name: "a".repeat(50) }));
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/tags", payload: { name: "a".repeat(50) } });

      expect(res.statusCode).toBe(200);
    });
  });

  describe("DELETE /tags/:tagId", () => {
    it("only deletes within the calling profile", async () => {
      prismaMock.tag.deleteMany.mockResolvedValue({ count: 1 });
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: `/tags/${TAG_ID}` });

      expect(res.statusCode).toBe(204);
      expect(prismaMock.tag.deleteMany).toHaveBeenCalledWith({
        where: { id: TAG_ID, profileId: PROFILE_ID },
      });
    });

    it("rejects an id that is not a UUID before it reaches the database", async () => {
      // `Tag.id` is a uuid column: Postgres errors on a malformed value rather
      // than matching nothing, so without this guard a bad request would
      // surface as a 500.
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: "/tags/not-a-uuid" });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toBe("tagId must be a valid UUID");
      expect(prismaMock.tag.deleteMany).not.toHaveBeenCalled();
    });
  });

  describe("PATCH /tags/:tagId", () => {
    it("renames the profile's tag to the trimmed name", async () => {
      prismaMock.tag.findFirst.mockResolvedValueOnce(tagRow()).mockResolvedValueOnce(null);
      prismaMock.tag.update.mockResolvedValue(tagRow({ name: "cosy" }));
      const app = await buildApp();

      const res = await app.inject({ method: "PATCH", url: `/tags/${TAG_ID}`, payload: { name: "  cosy " } });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.tag.findFirst).toHaveBeenNthCalledWith(1, { where: { id: TAG_ID, profileId: PROFILE_ID } });
      expect(prismaMock.tag.update).toHaveBeenCalledWith({ where: { id: TAG_ID }, data: { name: "cosy" } });
      expect(res.json().tag).toMatchObject({ id: TAG_ID, name: "cosy" });
    });

    it("409s when another of the profile's tags has the name", async () => {
      prismaMock.tag.findFirst
        .mockResolvedValueOnce(tagRow())
        .mockResolvedValueOnce(tagRow({ id: "33333333-3333-4333-8333-333333333333", name: "cosy" }));
      const app = await buildApp();

      const res = await app.inject({ method: "PATCH", url: `/tags/${TAG_ID}`, payload: { name: "cosy" } });

      expect(res.statusCode).toBe(409);
      expect(prismaMock.tag.update).not.toHaveBeenCalled();
    });

    it("409s when the name is taken between the check and the write", async () => {
      const { Prisma } = await import("@prisma/client");
      prismaMock.tag.findFirst.mockResolvedValueOnce(tagRow()).mockResolvedValueOnce(null);
      prismaMock.tag.update.mockRejectedValue(
        new Prisma.PrismaClientKnownRequestError("Unique constraint failed", { code: "P2002", clientVersion: "test" })
      );
      const app = await buildApp();

      const res = await app.inject({ method: "PATCH", url: `/tags/${TAG_ID}`, payload: { name: "cosy" } });

      expect(res.statusCode).toBe(409);
    });

    it("404s on a tag that isn't the profile's", async () => {
      prismaMock.tag.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "PATCH", url: `/tags/${TAG_ID}`, payload: { name: "cosy" } });

      expect(res.statusCode).toBe(404);
      expect(prismaMock.tag.update).not.toHaveBeenCalled();
    });

    it("rejects an empty name, a name over 50 characters and a malformed id", async () => {
      const app = await buildApp();

      const empty = await app.inject({ method: "PATCH", url: `/tags/${TAG_ID}`, payload: { name: "  " } });
      const long = await app.inject({ method: "PATCH", url: `/tags/${TAG_ID}`, payload: { name: "a".repeat(51) } });
      const badId = await app.inject({ method: "PATCH", url: "/tags/not-a-uuid", payload: { name: "cosy" } });

      expect(empty.statusCode).toBe(400);
      expect(long.statusCode).toBe(400);
      expect(badId.statusCode).toBe(400);
      expect(prismaMock.tag.findFirst).not.toHaveBeenCalled();
    });
  });

  describe("GET /tags/:tagId/items", () => {
    it("lists the tag's titles, looking the tag up within the profile", async () => {
      prismaMock.tag.findFirst.mockResolvedValue({ id: TAG_ID });
      prismaMock.itemTag.findMany.mockResolvedValue([
        { type: "movie", imdbId: "tt1" },
        { type: "episode", imdbId: "tt2" },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/tags/${TAG_ID}/items` });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.tag.findFirst).toHaveBeenCalledWith(
        expect.objectContaining({ where: { id: TAG_ID, profileId: PROFILE_ID } })
      );
      expect(prismaMock.itemTag.findMany).toHaveBeenCalledWith(expect.objectContaining({ where: { tagId: TAG_ID } }));
      expect(res.json()).toEqual({
        items: [
          { type: "movie", imdbId: "tt1" },
          { type: "episode", imdbId: "tt2" },
        ],
      });
    });

    it("404s on another profile's tag without reading its items", async () => {
      prismaMock.tag.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/tags/${TAG_ID}/items` });

      expect(res.statusCode).toBe(404);
      expect(prismaMock.itemTag.findMany).not.toHaveBeenCalled();
    });

    it("rejects a malformed id", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/tags/not-a-uuid/items" });

      expect(res.statusCode).toBe(400);
    });
  });

  describe("POST /tags/assign", () => {
    it("creates the tag by name and links it to the item", async () => {
      prismaMock.tag.upsert.mockResolvedValue(tagRow());
      prismaMock.itemTag.upsert.mockResolvedValue({});
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/tags/assign",
        payload: { tagName: " comfort ", type: "series", imdbId: " tt0903747 " },
      });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.itemTag.upsert).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { tagId_type_imdbId: { tagId: TAG_ID, type: "series", imdbId: "tt0903747" } },
        })
      );
    });

    it("is idempotent — re-assigning does not error", async () => {
      prismaMock.tag.upsert.mockResolvedValue(tagRow());
      prismaMock.itemTag.upsert.mockResolvedValue({});
      const app = await buildApp();

      const payload = { tagName: "comfort", type: "movie", imdbId: "tt1" };
      const first = await app.inject({ method: "POST", url: "/tags/assign", payload });
      const second = await app.inject({ method: "POST", url: "/tags/assign", payload });

      expect(first.statusCode).toBe(200);
      expect(second.statusCode).toBe(200);
    });

    it("rejects a missing tagName", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/tags/assign",
        payload: { type: "movie", imdbId: "tt1" },
      });

      expect(res.statusCode).toBe(400);
    });

    it("rejects an unknown item type", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/tags/assign",
        payload: { tagName: "comfort", type: "book", imdbId: "tt1" },
      });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.tag.upsert).not.toHaveBeenCalled();
    });
  });

  describe("DELETE /tags/assign", () => {
    it("unlinks the tag from the item", async () => {
      prismaMock.tag.findFirst.mockResolvedValue(tagRow());
      prismaMock.itemTag.deleteMany.mockResolvedValue({ count: 1 });
      const app = await buildApp();

      const res = await app.inject({
        method: "DELETE",
        url: "/tags/assign",
        payload: { tagId: TAG_ID, type: "movie", imdbId: "tt1" },
      });

      expect(res.statusCode).toBe(204);
      expect(prismaMock.itemTag.deleteMany).toHaveBeenCalledWith({
        where: { tagId: TAG_ID, type: "movie", imdbId: "tt1" },
      });
    });

    it("404s on a tag owned by another profile", async () => {
      prismaMock.tag.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({
        method: "DELETE",
        url: "/tags/assign",
        payload: { tagId: TAG_ID, type: "movie", imdbId: "tt1" },
      });

      expect(res.statusCode).toBe(404);
      expect(prismaMock.itemTag.deleteMany).not.toHaveBeenCalled();
    });

    it("rejects a tagId in the body that is not a UUID", async () => {
      // Same uuid column, reached through the body rather than the path.
      const app = await buildApp();

      const res = await app.inject({
        method: "DELETE",
        url: "/tags/assign",
        payload: { tagId: "not-a-uuid", type: "movie", imdbId: "tt1" },
      });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toBe("tagId must be a valid UUID");
      expect(prismaMock.tag.findFirst).not.toHaveBeenCalled();
    });
  });

  // What a malformed request is told, now that the schemas answer it (#1434).
  describe("request checks", () => {
    const cases: Array<[string, InjectOptions, string]> = [
      ["a blank name", { method: "POST", url: "/tags", payload: { name: "  " } }, "name must not be empty"],
      ["a missing name", { method: "POST", url: "/tags", payload: {} }, "name is required"],
      [
        "a name over 50 characters once trimmed",
        { method: "POST", url: "/tags", payload: { name: ` ${"x".repeat(51)} ` } },
        "name must be 50 characters or fewer",
      ],
      [
        "an unknown item type",
        { method: "POST", url: "/tags/assign", payload: { tagName: "comfort", type: "book", imdbId: "tt1" } },
        "type must be one of: movie, series, episode",
      ],
      [
        "a blank imdbId",
        { method: "POST", url: "/tags/assign", payload: { tagName: "comfort", type: "movie", imdbId: " " } },
        "imdbId must not be empty",
      ],
      [
        "a tag id that isn't a UUID",
        { method: "DELETE", url: "/tags/assign", payload: { tagId: "nope", type: "movie", imdbId: "tt1" } },
        "tagId must be a valid UUID",
      ],
      ["a malformed tag id in the path", { method: "GET", url: "/tags/nope/items" }, "tagId must be a valid UUID"],
      ["an unknown type filter", { method: "GET", url: "/tags?type=book&imdbId=tt1" }, "type must be one of: movie, series, episode"],
      ["a type filter without imdbId", { method: "GET", url: "/tags?type=movie" }, "type and imdbId are required together"],
    ];

    it.each(cases)("refuses %s", async (_name, request, error) => {
      const app = await buildApp();

      const res = await app.inject(request);

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error });
      expect(prismaMock.tag.upsert).not.toHaveBeenCalled();
      expect(prismaMock.tag.findFirst).not.toHaveBeenCalled();
      expect(prismaMock.tag.findMany).not.toHaveBeenCalled();
    });

    it("takes an upper-case UUID, as the hand-written check did", async () => {
      prismaMock.tag.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/tags/${TAG_ID.toUpperCase().replace("4222", "4AAA")}/items` });

      expect(res.statusCode).toBe(404);
    });
  });
});
