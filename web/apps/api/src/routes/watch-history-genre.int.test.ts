import { beforeAll, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { prisma } from "../lib/prisma.js";
import { buildIntApp, createProfile } from "../lib/test-fixtures/int-db.js";

// History by genre (#1102): the filter is an `unnest` over the metadata row's
// genre array, matched case-insensitively against every stored spelling of the
// genre. The unit suite only sees the bound values; this asks Postgres.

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

const titles = async (genre: string) => {
  const response = await app.inject({ method: "GET", url: `/watch/history?genre=${encodeURIComponent(genre)}` });
  expect(response.statusCode).toBe(200);
  return (response.json() as { history: { name: string | null }[] }).history.map((row) => row.name).sort();
};

describe("GET /watch/history?genre=", () => {
  it("finds films and shows in every spelling Stats counts under the genre", async () => {
    profileId = (await createProfile()).id;
    const other = await createProfile();

    await prisma.metadata.createMany({
      data: [
        { imdbId: "tt-film", type: "movie", name: "Arrival", genres: ["Science Fiction", "Drama"] },
        { imdbId: "tt-show", type: "series", name: "The Expanse", genres: ["Sci-Fi & Fantasy"] },
        { imdbId: "tt-cine", type: "movie", name: "Moon", genres: ["Sci-Fi"] },
        { imdbId: "tt-drama", type: "movie", name: "Heat", genres: ["Crime", "Drama"] },
      ],
    });
    const watched = new Date("2026-05-01T20:00:00Z");
    await prisma.watchEvent.createMany({
      data: [
        { profileId, type: "movie", imdbId: "tt-film", watchedAt: watched },
        { profileId, type: "episode", imdbId: "tt-ep1", seriesImdbId: "tt-show", season: 1, episode: 1, watchedAt: watched },
        { profileId, type: "movie", imdbId: "tt-cine", watchedAt: watched },
        { profileId, type: "movie", imdbId: "tt-drama", watchedAt: watched },
        // Another profile's watch of a Drama is not this profile's.
        { profileId: other.id, type: "movie", imdbId: "tt-drama", watchedAt: watched },
      ],
    });

    expect(await titles("Science Fiction")).toEqual(["Arrival", "Moon", "The Expanse"]);
    expect(await titles("Fantasy")).toEqual(["The Expanse"]);
    expect(await titles("Drama")).toEqual(["Arrival", "Heat"]);
    expect(await titles("Western")).toEqual([]);
  });
});
