import { beforeAll, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { prisma } from "../lib/prisma.js";
import { buildIntApp, createProfile } from "../lib/test-fixtures/int-db.js";

// DELETE /watch/movie/:imdbId removes in one raw statement that returns the
// Trakt ids it removed; the unit suite only sees the mock.

let profileId = "";

vi.mock("../lib/profile.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/profile.js")>()),
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = profileId;
  },
}));

const removeTraktHistory = vi.fn();
vi.mock("../lib/trakt-client.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/trakt-client.js")>()),
  removeTraktHistory: (...args: unknown[]) => removeTraktHistory(...args),
}));

let app: FastifyInstance;

beforeAll(async () => {
  app = await buildIntApp((await import("./watch.js")).default);
});

describe("DELETE /watch/movie/:imdbId", () => {
  it("removes every play of the film in this profile only, and sends Trakt the ids of the rows it removed", async () => {
    profileId = (await createProfile()).id;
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
    expect(removeTraktHistory).toHaveBeenCalledTimes(1);
    const [calledProfile, ids] = removeTraktHistory.mock.calls[0]!;
    expect(calledProfile).toBe(profileId);
    expect([...(ids as (bigint | null)[])].sort()).toEqual([9101n, null].sort());
  });
});
