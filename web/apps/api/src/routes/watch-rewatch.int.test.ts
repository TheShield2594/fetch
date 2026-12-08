import { beforeAll, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { prisma } from "../lib/prisma.js";
import { buildIntApp, createProfile } from "../lib/test-fixtures/int-db.js";

// The rewatch flag (#1306) and moving a watch (#1303) both lean on SQL the
// unit suite only sees as a mock: the DISTINCT ON over the page's titles, and
// the one-per-day index a moved watch can run into.

let profileId = "";

vi.mock("../lib/profile.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/profile.js")>()),
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = profileId;
  },
}));

let app: FastifyInstance;

beforeAll(async () => {
  app = await buildIntApp((await import("./watch.js")).default);
});

type Row = { id: string; imdbId: string; season?: number; episode?: number; rewatch?: boolean };

describe("GET /watch/history rewatch flag (#1306)", () => {
  it("flags the second and later plays of a film and of an episode, not the first", async () => {
    profileId = (await createProfile()).id;
    const other = await createProfile();
    await prisma.watchEvent.createMany({
      data: [
        { profileId, type: "movie", imdbId: "tt-film", watchedAt: new Date("2025-01-01T20:00:00Z") },
        { profileId, type: "movie", imdbId: "tt-film", watchedAt: new Date("2026-01-01T20:00:00Z") },
        { profileId, type: "movie", imdbId: "tt-once", watchedAt: new Date("2026-01-02T20:00:00Z") },
        // Undated counts as earliest, even with a later placeholder date.
        { profileId, type: "movie", imdbId: "tt-undated", watchedAt: new Date("2026-01-05T20:00:00Z"), dateUnknown: true },
        { profileId, type: "movie", imdbId: "tt-undated", watchedAt: new Date("2025-06-01T20:00:00Z") },
        { profileId, type: "episode", imdbId: "tt-ep", seriesImdbId: "tt-show", season: 1, episode: 1, watchedAt: new Date("2025-02-01T20:00:00Z") },
        { profileId, type: "episode", imdbId: "tt-ep", seriesImdbId: "tt-show", season: 1, episode: 1, watchedAt: new Date("2026-02-01T20:00:00Z") },
        { profileId, type: "episode", imdbId: "tt-ep2", seriesImdbId: "tt-show", season: 1, episode: 2, watchedAt: new Date("2026-02-01T21:00:00Z") },
        // Another profile's earlier play is not this one's.
        { profileId: other.id, type: "movie", imdbId: "tt-once", watchedAt: new Date("2020-01-01T20:00:00Z") },
      ],
    });

    // A page of two still knows about the plays on later pages.
    const response = await app.inject({ method: "GET", url: "/watch/history?limit=2" });
    expect(response.statusCode).toBe(200);
    const page = response.json<{ history: Row[] }>().history;
    expect(page.map((e) => [e.imdbId, e.episode ?? null, e.rewatch])).toEqual([
      ["tt-ep2", 2, false],
      ["tt-ep", 1, true],
    ]);

    const all = (await app.inject({ method: "GET", url: "/watch/history?limit=50" })).json<{ history: Row[] }>();
    const flags = all.history.map((e) => `${e.imdbId}:${e.rewatch}`);
    expect(flags).toEqual([
      "tt-ep2:false",
      "tt-ep:true",
      "tt-undated:false", // the undated one, dated latest
      "tt-once:false",
      "tt-film:true",
      "tt-undated:true",
      "tt-ep:false",
      "tt-film:false",
    ]);
  });
});

describe("PATCH /watch/:eventId date (#1303)", () => {
  it("moves an episode and redoes the show's progress", async () => {
    profileId = (await createProfile()).id;
    const e1 = await prisma.watchEvent.create({
      data: { profileId, type: "episode", imdbId: "tt-a", seriesImdbId: "tt-show", season: 1, episode: 1, watchedAt: new Date("2026-01-01T20:00:00Z") },
    });
    await prisma.watchEvent.create({
      data: { profileId, type: "episode", imdbId: "tt-b", seriesImdbId: "tt-show", season: 1, episode: 2, watchedAt: new Date("2026-01-02T20:00:00Z") },
    });

    const response = await app.inject({
      method: "PATCH",
      url: `/watch/${e1.id}`,
      payload: { watchedAt: "2026-01-03T20:00:00.000Z" },
    });

    expect(response.statusCode).toBe(200);
    const progress = await prisma.seriesProgress.findUnique({ where: { profileId_seriesImdbId: { profileId, seriesImdbId: "tt-show" } } });
    expect(progress).toMatchObject({ lastSeason: 1, lastEpisode: 1, lastWatchedAt: new Date("2026-01-03T20:00:00Z") });
  });

  it("answers 409 when the title already has a watch that day", async () => {
    profileId = (await createProfile()).id;
    const first = await prisma.watchEvent.create({
      data: { profileId, type: "movie", imdbId: "tt-film", watchedAt: new Date("2026-01-01T20:00:00Z") },
    });
    await prisma.watchEvent.create({
      data: { profileId, type: "movie", imdbId: "tt-film", watchedAt: new Date("2026-01-05T20:00:00Z") },
    });

    const response = await app.inject({
      method: "PATCH",
      url: `/watch/${first.id}`,
      payload: { watchedAt: "2026-01-05T09:00:00.000Z" },
    });

    expect(response.statusCode).toBe(409);
  });
});
