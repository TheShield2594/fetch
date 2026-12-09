import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { prisma } from "../lib/prisma.js";
import { buildIntApp, createProfile } from "../lib/test-fixtures/int-db.js";

// DELETE /watch/movie/:imdbId removes in one raw statement that returns the
// rows it removed, and queues their Trakt removal in the same transaction; the
// unit suite only sees the mock.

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

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("DELETE /watch/movie/:imdbId", () => {
  it("removes every play of the film in this profile only, and queues Trakt the ids of the rows it removed", async () => {
    process.env.TRAKT_CLIENT_ID = "client-id";
    // Trakt unreachable: what was queued stays queued.
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("fetch failed")));
    profileId = (await createProfile()).id;
    await prisma.traktToken.create({
      data: { id: profileId, profileId, accessToken: "at", refreshToken: "rt", expiresAt: new Date("2030-01-01") },
    });
    const other = await createProfile();
    const at = new Date("2026-03-01T20:00:00Z");
    await prisma.watchEvent.createMany({
      data: [
        { profileId, type: "movie", imdbId: "tt-film", watchedAt: at, traktHistoryId: 9101n },
        { profileId, type: "movie", imdbId: "tt-film", watchedAt: new Date("2026-03-02T20:00:00Z") },
        { profileId, type: "movie", imdbId: "tt-other", watchedAt: at, traktHistoryId: 9102n },
        { profileId: other.id, type: "movie", imdbId: "tt-film", watchedAt: at, traktHistoryId: 9103n },
      ],
    });

    const response = await app.inject({ method: "DELETE", url: "/watch/movie/tt-film" });

    expect(response.statusCode).toBe(204);
    expect(await prisma.watchEvent.count({ where: { profileId, imdbId: "tt-film" } })).toBe(0);
    expect(await prisma.watchEvent.count({ where: { profileId, imdbId: "tt-other" } })).toBe(1);
    expect(await prisma.watchEvent.count({ where: { profileId: other.id } })).toBe(1);
    const queued = await prisma.traktHistoryOutbox.findMany();
    expect(queued).toEqual([expect.objectContaining({ profileId, action: "remove", historyIds: [9101n] })]);
  });
});
