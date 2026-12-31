import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

// The mocks the export route tests share (lib/test-fixtures/export-route-mocks.ts),
// loaded once through vi.hoisted so the factories below and the tests hold the
// same instances.
const {
  playbackLibMock,
  prismaMock,
  profileCreateMock,
  profileModuleMock,
  resetMocks,
  seriesProgressLibMock,
  watchlistMock,
} = await vi.hoisted(() => import("../lib/test-fixtures/export-route-mocks.js"));

vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));
vi.mock("../lib/profile.js", async (importOriginal) =>
  profileModuleMock(await importOriginal<typeof import("../lib/profile.js")>())
);
// The account import creates profiles through POST /profiles' rules, which
// profiles.test.ts covers; here it only has to be asked, in the transaction.
vi.mock("../lib/profile-create.js", () => profileCreateMock);
vi.mock("../lib/sessions.js", () => ({ findAdminAccountId: vi.fn(async () => null) }));
vi.mock("../lib/watchlist.js", () => watchlistMock);
vi.mock("../lib/series-progress.js", () => seriesProgressLibMock);
// The forward-only restore is the library's to prove, against a real database
// (playback.int.test.ts). Here it only has to receive what validation let through.
vi.mock("../lib/playback.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/playback.js")>()),
  ...playbackLibMock,
}));

// `bodyLimit` mirrors the configurable ceiling index.ts sets from
// MAX_BODY_SIZE_MB; the row caps below it only come into play once a
// deployment has raised the byte ceiling enough to fit that many rows.
const buildApp = (bodyLimit?: number): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./export.js"), bodyLimit ? { bodyLimit } : {});

describe("export routes: CSV import", () => {
  beforeEach(() => {
    resetMocks();
  });

  describe("POST /import/csv — CSV parsing", () => {
    it("rejects when csv field is missing", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/import/csv", payload: {} });
      expect(response.statusCode).toBe(400);
    });

    it("rejects when the required header columns are missing", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/csv",
        payload: { csv: "foo,bar\n1,2" },
      });
      expect(response.statusCode).toBe(400);
    });

    it("imports a simple movie row", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/import/csv",
        payload: { csv: "imdbId,type,watchedAt\ntt1,movie,2024-01-01T00:00:00Z" },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json().summary).toEqual({ imported: 1, skipped: 0 });
      expect(prismaMock.watchEvent.createMany).toHaveBeenCalledWith({
        data: [expect.objectContaining({ imdbId: "tt1", type: "movie" })],
        skipDuplicates: true,
      });
    });

    it("imports a quoted field", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const csv = 'imdbId,type,watchedAt\n"tt1",movie,2024-01-01T00:00:00Z';
      const response = await app.inject({ method: "POST", url: "/import/csv", payload: { csv } });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.watchEvent.createMany).toHaveBeenCalledWith({
        data: [expect.objectContaining({ imdbId: "tt1" })],
        skipDuplicates: true,
      });
    });

    it("skips rows with missing required fields and counts them", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const csv = "imdbId,type,watchedAt\n,movie,2024-01-01T00:00:00Z\ntt2,movie,2024-01-02T00:00:00Z";
      const response = await app.inject({ method: "POST", url: "/import/csv", payload: { csv } });

      expect(response.json().summary).toEqual({ imported: 1, skipped: 1 });
    });

    it("skips rows with an invalid type", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const csv = "imdbId,type,watchedAt\ntt1,bogus,2024-01-01T00:00:00Z";
      const response = await app.inject({ method: "POST", url: "/import/csv", payload: { csv } });

      expect(response.json().summary).toEqual({ imported: 0, skipped: 1 });
    });

    it("skips blank lines without counting them as imported or skipped", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const csv = "imdbId,type,watchedAt\ntt1,movie,2024-01-01T00:00:00Z\n\n";
      const response = await app.inject({ method: "POST", url: "/import/csv", payload: { csv } });

      expect(response.json().summary).toEqual({ imported: 1, skipped: 0 });
    });

    it("leaves a matching episode row alone when the CSV carries the same watch again", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([
        {
          id: "existing-ep",
          type: "episode",
          imdbId: "tt900",
          seriesImdbId: "tt900",
          season: 1,
          episode: 2,
          watchedAt: new Date("2024-01-01T00:00:00Z"),
          plays: 1,
        },
      ]);
      const app = await buildApp();

      const csv = "imdbId,type,season,episode,watchedAt\ntt900,episode,1,2,2024-01-01T00:00:00Z";
      const response = await app.inject({ method: "POST", url: "/import/csv", payload: { csv } });

      expect(response.statusCode).toBe(200);
      // Importing the same watch twice is not a rewatch.
      expect(prismaMock.watchEvent.createMany).not.toHaveBeenCalled();
      expect(prismaMock.watchEvent.updateMany).not.toHaveBeenCalled();
    });

    it("returns 200 with an empty summary when the CSV has only a header row", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/csv",
        payload: { csv: "imdbId,type,watchedAt" },
      });
      // header parses, but there are no data rows to import — should be empty summary, not a crash
      expect(response.statusCode).toBe(200);
      expect(response.json().summary).toEqual({ imported: 0, skipped: 0 });
    });
  });

  describe("POST /import/csv — input validation", () => {
    it("skips a row whose imdbId isn't an IMDb id", async () => {
      const app = await buildApp();
      const csv = "imdbId,type,watchedAt\nnot-an-id,movie,2024-01-01T00:00:00Z";
      const response = await app.inject({ method: "POST", url: "/import/csv", payload: { csv } });

      expect(response.json().summary).toEqual({ imported: 0, skipped: 1 });
    });

    it("skips a row whose season would overflow the column", async () => {
      const app = await buildApp();
      const csv = "imdbId,type,season,episode,watchedAt\ntt1,episode,1e20,1,2024-01-01T00:00:00Z";
      const response = await app.inject({ method: "POST", url: "/import/csv", payload: { csv } });

      expect(response.json().summary).toEqual({ imported: 0, skipped: 1 });
    });
  });

  describe("parseCsv", () => {
    it("keeps commas and escaped quotes inside a quoted field", async () => {
      const { parseCsv } = await import("../lib/export/csv.js");
      expect(parseCsv('a,b\n"x,y","he said ""hi"""')).toEqual([
        ["a", "b"],
        ["x,y", 'he said "hi"'],
      ]);
    });

    // #1264: the web app's "Export as IMDb CSV" of one list comes back in
    // through the imdb-list import, quoting and series included.
    it("reads back the web app's IMDb export of a list", async () => {
      const { parseCsv } = await import("../lib/export/csv.js");
      const { parseImdbList } = await import("../lib/external-import.js");
      const exported =
        "Position,Const,Title,Title Type,Year\r\n" +
        '1,tt0190332,"Crouching Tiger, ""Hidden"" Dragon",movie,2000\r\n' +
        "2,tt0903747,Breaking Bad,tvSeries,2008\r\n";
      const [head, ...rows] = parseCsv(exported)!;
      const header = head!.map((h) => h.trim().toLowerCase());

      expect(rows[0]![2]).toBe('Crouching Tiger, "Hidden" Dragon');
      expect(parseImdbList(rows.filter((row) => row.some((cell) => cell.trim())), (name) => header.indexOf(name))).toEqual([
        { type: "movie", imdbId: "tt0190332" },
        { type: "series", imdbId: "tt0903747" },
      ]);
    });
  });
});
