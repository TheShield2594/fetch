import { beforeAll, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { prisma } from "../lib/prisma.js";
import { buildIntApp, createProfile } from "../lib/test-fixtures/int-db.js";

// The Stats routes whose answer is built in raw SQL. The unit suite only sees
// the bound values; this asks Postgres to do the grouping.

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

type Pattern = { weekdays: number[]; hours: number[]; timeZone: string };

const pattern = async (search: string): Promise<Pattern> => {
  const response = await app.inject({ method: "GET", url: `/watch/stats/pattern${search}` });
  expect(response.statusCode).toBe(200);
  return response.json<Pattern>();
};

describe("GET /watch/stats/detailed — top networks (#1317)", () => {
  it("groups shows on one network, ranks by episode plays, and counts a show with no network in the total", async () => {
    profileId = (await createProfile()).id;
    const other = await createProfile();

    await prisma.metadata.createMany({
      data: [
        { imdbId: "tt-a", type: "series", name: "Show A", network: "HBO" },
        { imdbId: "tt-b", type: "series", name: "Show B", network: "HBO" },
        { imdbId: "tt-c", type: "series", name: "Show C", network: "BBC One" },
        // Details never fetched: no network yet.
        { imdbId: "tt-d", type: "series", name: "Show D" },
        // A film of the same id is not the show's row.
        { imdbId: "tt-d", type: "movie", name: "Film D", network: "Netflix" },
      ],
    });
    const at = (day: number) => new Date(Date.UTC(2026, 4, day, 20));
    const episode = (seriesImdbId: string, n: number, plays = 1) => ({
      profileId,
      type: "episode" as const,
      imdbId: `${seriesImdbId}-e${n}`,
      seriesImdbId,
      season: 1,
      episode: n,
      watchedAt: at(n),
      plays,
    });
    await prisma.watchEvent.createMany({
      data: [
        episode("tt-a", 1),
        episode("tt-a", 2, 2),
        episode("tt-b", 1),
        episode("tt-c", 1),
        episode("tt-c", 2),
        episode("tt-c", 3),
        episode("tt-c", 4),
        episode("tt-c", 5),
        episode("tt-d", 1),
        // A show with no metadata row at all is watched too.
        episode("tt-e", 1),
        // Another profile's plays are not this profile's.
        { ...episode("tt-a", 3, 9), profileId: other.id },
      ],
    });

    const response = await app.inject({ method: "GET", url: "/watch/stats/detailed" });
    expect(response.statusCode).toBe(200);
    const body = response.json<{
      topNetworks: { network: string; shows: number; episodes: number }[];
      networkCoverage: { known: number; total: number };
    }>();

    expect(body.topNetworks).toEqual([
      { network: "BBC One", shows: 1, episodes: 5 },
      { network: "HBO", shows: 2, episodes: 4 },
    ]);
    expect(body.networkCoverage).toEqual({ known: 3, total: 5 });
  });
});

describe("GET /watch/stats/pattern (#1318)", () => {
  it("cuts weekdays and hours in the asked zone, and leaves undated watches out", async () => {
    profileId = (await createProfile()).id;
    const other = await createProfile();

    await prisma.watchEvent.createMany({
      data: [
        // Monday 5 January 2026, 23:30 UTC: 00:30 on Tuesday in Berlin (CET).
        { profileId, type: "movie", imdbId: "tt-late", watchedAt: new Date("2026-01-05T23:30:00Z"), plays: 2 },
        // An undated watch has no weekday or hour to count under.
        {
          profileId,
          type: "movie",
          imdbId: "tt-undated",
          watchedAt: new Date("2026-01-07T12:00:00Z"),
          dateUnknown: true,
        },
        // Another profile's watch is not this profile's.
        { profileId: other.id, type: "movie", imdbId: "tt-late", watchedAt: new Date("2026-01-05T23:30:00Z") },
      ],
    });

    const berlin = await pattern("?tz=Europe/Berlin");
    expect(berlin.timeZone).toBe("Europe/Berlin");
    expect(berlin.weekdays).toEqual([0, 2, 0, 0, 0, 0, 0]);
    expect(berlin.hours[0]).toBe(2);
    expect(berlin.hours.reduce((a, b) => a + b, 0)).toBe(2);

    // An unknown zone is UTC, where the same watch is Monday at 23h.
    const fallback = await pattern("?tz=Mars/Olympus");
    expect(fallback.timeZone).toBe("UTC");
    expect(fallback.weekdays).toEqual([2, 0, 0, 0, 0, 0, 0]);
    expect(fallback.hours[23]).toBe(2);
    expect(fallback.hours.reduce((a, b) => a + b, 0)).toBe(2);
  });
});
