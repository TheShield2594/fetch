import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance, InjectOptions } from "fastify";
import { Prisma } from "@prisma/client";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import { first } from "../lib/test-fixtures/present.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

const prismaMock = {
  rating: { upsert: vi.fn(), findUnique: vi.fn(), findMany: vi.fn(), delete: vi.fn() },
};

vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));
vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
}));

const buildApp = (): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./ratings.js"));

const row = (over: Record<string, unknown> = {}) => ({
  imdbId: "tt1",
  type: "movie",
  season: 0,
  episode: 0,
  rating: 8,
  note: null,
  ratedAt: new Date("2026-01-01T00:00:00Z"),
  ...over,
});

describe("ratings routes", () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  describe("season ratings", () => {
    it("stores a season rating under its own type, keyed by the season number", async () => {
      prismaMock.rating.upsert.mockResolvedValue(row({ type: "season", imdbId: "tt2", season: 3, rating: 9 }));
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ratings",
        payload: { imdbId: "tt2", type: "season", season: 3, rating: 9 },
      });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.rating.upsert).toHaveBeenCalledWith(
        expect.objectContaining({
          where: {
            profileId_type_imdbId_season_episode: {
              profileId: PROFILE_ID,
              type: "season",
              imdbId: "tt2",
              season: 3,
              episode: 0,
            },
          },
        })
      );
      expect(res.json().rating).toMatchObject({ type: "season", season: 3, rating: 9 });
    });

    it("keeps a Specials rating apart from the show's own rating", async () => {
      // Season 0 is Specials. Were season ratings stored as series rows
      // carrying a season number, this would overwrite the rating for the show
      // itself — the reason `season` is a type of its own.
      prismaMock.rating.upsert.mockResolvedValue(row({ type: "season", imdbId: "tt2", season: 0, rating: 5 }));
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ratings",
        payload: { imdbId: "tt2", type: "season", season: 0, rating: 5 },
      });

      expect(res.statusCode).toBe(200);
      expect(prismaMock.rating.upsert).toHaveBeenCalledWith(
        expect.objectContaining({
          where: {
            profileId_type_imdbId_season_episode: {
              profileId: PROFILE_ID,
              type: "season",
              imdbId: "tt2",
              season: 0,
              episode: 0,
            },
          },
        })
      );
    });

    it("rejects a season rating with no season number", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ratings",
        payload: { imdbId: "tt2", type: "season", rating: 9 },
      });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toContain("season must be an integer");
      expect(prismaMock.rating.upsert).not.toHaveBeenCalled();
    });

    it("reads and deletes a season rating by its season number", async () => {
      prismaMock.rating.findUnique.mockResolvedValue(row({ type: "season", imdbId: "tt2", season: 2, rating: 7 }));
      prismaMock.rating.delete.mockResolvedValue({});
      const app = await buildApp();

      const read = await app.inject({ method: "GET", url: "/ratings/season/tt2?season=2" });
      expect(read.statusCode).toBe(200);
      expect(read.json().rating).toMatchObject({ type: "season", season: 2 });
      expect(prismaMock.rating.findUnique).toHaveBeenCalledWith({
        where: {
          profileId_type_imdbId_season_episode: {
            profileId: PROFILE_ID,
            type: "season",
            imdbId: "tt2",
            season: 2,
            episode: 0,
          },
        },
      });

      const removed = await app.inject({ method: "DELETE", url: "/ratings/season/tt2?season=2" });
      expect(removed.statusCode).toBe(204);
      expect(prismaMock.rating.delete).toHaveBeenCalledWith({
        where: {
          profileId_type_imdbId_season_episode: {
            profileId: PROFILE_ID,
            type: "season",
            imdbId: "tt2",
            season: 2,
            episode: 0,
          },
        },
      });
    });

    it("answers 204 when deleting a rating that doesn't exist", async () => {
      prismaMock.rating.delete.mockRejectedValueOnce(
        new Prisma.PrismaClientKnownRequestError("Record not found", { code: "P2025", clientVersion: "test" })
      );
      const app = await buildApp();

      const removed = await app.inject({ method: "DELETE", url: "/ratings/movie/tt1" });
      expect(removed.statusCode).toBe(204);
    });

    it("reports a failed delete instead of answering 204", async () => {
      prismaMock.rating.delete.mockRejectedValueOnce(new Error("connection lost"));
      const app = await buildApp();

      const removed = await app.inject({ method: "DELETE", url: "/ratings/movie/tt1" });
      expect(removed.statusCode).toBe(500);
    });

    it("refuses to read or delete a season rating with no season, rather than answering for Specials", async () => {
      // `season` omitted used to coerce to 0 — which is Specials, a real
      // rating for something else entirely.
      const app = await buildApp();

      const read = await app.inject({ method: "GET", url: "/ratings/season/tt2" });
      expect(read.statusCode).toBe(400);
      expect(prismaMock.rating.findUnique).not.toHaveBeenCalled();

      const removed = await app.inject({ method: "DELETE", url: "/ratings/season/tt2" });
      expect(removed.statusCode).toBe(400);
      expect(prismaMock.rating.delete).not.toHaveBeenCalled();
    });

    it("rejects a season number too large for the column to hold", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ratings",
        payload: { imdbId: "tt2", type: "season", season: 999_999_999, rating: 9 },
      });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.rating.upsert).not.toHaveBeenCalled();
    });

    it("rejects an episode number too large for the column to hold", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/ratings",
        payload: { imdbId: "tt2", type: "episode", season: 1, episode: 999_999_999, rating: 9 },
      });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.rating.upsert).not.toHaveBeenCalled();
    });

    it("names season alongside the other types when the type is unknown", async () => {
      const app = await buildApp();
      const res = await app.inject({ method: "GET", url: "/ratings/decade/tt2" });
      expect(res.statusCode).toBe(400);
      expect(res.json().error).toBe("type must be one of: movie, series, season, episode");
    });
  });

  describe("GET /ratings", () => {
    it("returns every rating for one title when filtering by imdbId", async () => {
      prismaMock.rating.findMany.mockResolvedValue([
        row({ type: "series", imdbId: "tt2" }),
        row({ type: "season", imdbId: "tt2", season: 1 }),
        row({ type: "episode", imdbId: "tt2", season: 1, episode: 4 }),
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/ratings?imdbId=tt2" });

      expect(res.statusCode).toBe(200);
      // A long-running show's oldest-rated episodes must not fall off the end
      // of the seasons panel; only a made-up title has more than this.
      expect(prismaMock.rating.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: { profileId: PROFILE_ID, imdbId: "tt2" } })
      );
      expect(first(prismaMock.rating.findMany.mock.calls, "prismaMock.rating.findMany call")[0]).toHaveProperty("take", 20_000);
      expect(res.json().ratings).toHaveLength(3);
    });

    it("still caps the unfiltered list", async () => {
      prismaMock.rating.findMany.mockResolvedValue([]);
      const app = await buildApp();

      await app.inject({ method: "GET", url: "/ratings" });

      expect(prismaMock.rating.findMany).toHaveBeenCalledWith(expect.objectContaining({ take: 50 }));
    });

    it("pages past the first 200 with offset, in a stable order", async () => {
      prismaMock.rating.findMany.mockResolvedValue([row({ imdbId: "tt201" })]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/ratings?type=movie&limit=200&offset=200" });

      expect(res.statusCode).toBe(200);
      const args = first(prismaMock.rating.findMany.mock.calls, "prismaMock.rating.findMany call")[0];
      expect(args).toMatchObject({ where: { profileId: PROFILE_ID, type: "movie" }, take: 200, skip: 200 });
      // A tiebreak after updatedAt, so ratings written in one instant don't
      // straddle two pages.
      expect(args.orderBy).toEqual([
        { updatedAt: "desc" },
        { type: "asc" },
        { imdbId: "asc" },
        { season: "asc" },
        { episode: "asc" },
      ]);
      expect(res.json().ratings).toEqual([expect.objectContaining({ imdbId: "tt201" })]);
    });

    it.each(["-5", "abc", ""])("ignores an invalid offset (%j), as it does an invalid limit", async (offset) => {
      prismaMock.rating.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: `/ratings?type=movie&offset=${offset}` });

      expect(res.statusCode).toBe(200);
      expect(first(prismaMock.rating.findMany.mock.calls, "prismaMock.rating.findMany call")[0]).not.toHaveProperty("skip");
    });
  });

  // #1434: what each route refuses, now declared as a schema. The type's
  // sentence and the hand-written ones are unchanged.
  describe("request checks", () => {
    const cases: [string, InjectOptions, string][] = [
      ["no body", { method: "POST", url: "/ratings" }, "body must be an object"],
      ["a missing imdbId", { method: "POST", url: "/ratings", payload: { type: "movie", rating: 8 } }, "imdbId is required"],
      ["a blank imdbId", { method: "POST", url: "/ratings", payload: { imdbId: " ", type: "movie", rating: 8 } }, "imdbId is required"],
      [
        "an unknown type",
        { method: "POST", url: "/ratings", payload: { imdbId: "tt1", type: "book", rating: 8 } },
        "type must be one of: movie, series, season, episode",
      ],
      ["a rating that isn't a number", { method: "POST", url: "/ratings", payload: { imdbId: "tt1", type: "movie", rating: "8" } }, "rating must be a number"],
      [
        "a rating out of range",
        { method: "POST", url: "/ratings", payload: { imdbId: "tt1", type: "movie", rating: 11 } },
        "rating must be a number between 1 and 10",
      ],
      [
        "a note past the limit",
        { method: "POST", url: "/ratings", payload: { imdbId: "tt1", type: "movie", rating: 8, note: "x".repeat(2_001) } },
        "note must be at most 2000 characters",
      ],
      ["a note that isn't a string", { method: "POST", url: "/ratings", payload: { imdbId: "tt1", type: "movie", rating: 8, note: 3 } }, "note must be a string"],
      ["an unknown type in the path", { method: "GET", url: "/ratings/book/tt1" }, "type must be one of: movie, series, season, episode"],
      ["an unknown type in the list filter", { method: "GET", url: "/ratings?type=book" }, "type must be one of: movie, series, season, episode"],
    ];

    it.each(cases)("refuses %s", async (_name, request, error) => {
      const app = await buildApp();
      const res = await app.inject(request);

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error });
      expect(prismaMock.rating.upsert).not.toHaveBeenCalled();
      expect(prismaMock.rating.findMany).not.toHaveBeenCalled();
    });

    it("still takes a null note", async () => {
      prismaMock.rating.upsert.mockResolvedValue(row());
      const app = await buildApp();
      const res = await app.inject({ method: "POST", url: "/ratings", payload: { imdbId: "tt1", type: "movie", rating: 8, note: null } });

      expect(res.statusCode).toBe(200);
    });
  });
});
