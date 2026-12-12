import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import { MAX_IMPORT_ROWS } from "../lib/import-validation.js";
import { recordNotFound } from "../lib/test-fixtures/prisma-errors.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

const prismaMock = {
  profile: { findUnique: vi.fn(), findMany: vi.fn(), update: vi.fn() },
  profileCollections: { findUnique: vi.fn(), upsert: vi.fn() },
  list: { findMany: vi.fn(), findFirst: vi.fn(), create: vi.fn(), update: vi.fn() },
  watchEvent: { findMany: vi.fn(), update: vi.fn(), updateMany: vi.fn(), createMany: vi.fn() },
  seriesProgress: { findMany: vi.fn() },
  rating: { findMany: vi.fn(), createMany: vi.fn(), updateMany: vi.fn() },
  listItem: { createMany: vi.fn(), count: vi.fn(), updateMany: vi.fn() },
  playbackProgress: { findMany: vi.fn() },
  tag: { findMany: vi.fn(), createMany: vi.fn() },
  itemTag: { createMany: vi.fn() },
  kV: { findMany: vi.fn(), createMany: vi.fn(), findUnique: vi.fn(), update: vi.fn(), deleteMany: vi.fn() },
  profileDocument: { findMany: vi.fn(), createMany: vi.fn() },
  // The import's writes run in one interactive transaction. Here the
  // transaction client is the mock itself, so a test sees every write it would
  // make; `transactionLog` records whether the callback finished, which is
  // what tells a committed import from a rolled-back one.
  $transaction: vi.fn(),
  // The row lock the account import takes on a profile it merges into.
  $executeRaw: vi.fn(),
};
const transactionLog: { committed: number; rolledBack: number } = { committed: 0, rolledBack: 0 };

vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

const profileLibMock = { hasParentalAuthority: vi.fn(), invalidateProfileCache: vi.fn(), mayEditProfile: vi.fn() };
vi.mock("../lib/profile.js", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../lib/profile.js")>();
  return {
    invalidateProfileCache: profileLibMock.invalidateProfileCache,
    resolveProfile: async (request: { profileId?: string }) => {
      request.profileId = PROFILE_ID;
    },
    loosensParentalLimits: actual.loosensParentalLimits,
    withoutLoosenedLimits: actual.withoutLoosenedLimits,
    hasParentalAuthority: profileLibMock.hasParentalAuthority,
    mayEditProfile: profileLibMock.mayEditProfile,
    PARENTAL_AUTHORITY_RESPONSE: actual.PARENTAL_AUTHORITY_RESPONSE,
  };
});

// The account import creates profiles through POST /profiles' rules, which
// profiles.test.ts covers; here it only has to be asked, in the transaction.
const profileCreateMock = { createProfileForRequest: vi.fn() };
vi.mock("../lib/profile-create.js", () => profileCreateMock);
vi.mock("../lib/sessions.js", () => ({ findAdminAccountId: vi.fn(async () => null) }));

const watchlistMock = { getDefaultWatchlist: vi.fn() };
vi.mock("../lib/watchlist.js", () => watchlistMock);

const seriesProgressLibMock = {
  upsertSeriesProgressIfNewer: vi.fn(),
  batchUpsertSeriesProgressIfNewer: vi.fn(),
};
vi.mock("../lib/series-progress.js", () => seriesProgressLibMock);

// The forward-only restore is the library's to prove, against a real database
// (playback.int.test.ts). Here it only has to receive what validation let through.
const playbackLibMock = { importPlaybackProgress: vi.fn() };
vi.mock("../lib/playback.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/playback.js")>()),
  ...playbackLibMock,
}));

const resetMocks = () => {
  vi.clearAllMocks();
  prismaMock.profile.findUnique.mockResolvedValue({ name: "Default" });
  prismaMock.list.findMany.mockResolvedValue([]);
  prismaMock.watchEvent.findMany.mockResolvedValue([]);
  // Mirrors a clean insert: every row asked for lands. Tests that care about the
  // skipDuplicates path override this to report fewer.
  prismaMock.watchEvent.createMany.mockImplementation(({ data }: { data: unknown[] }) => ({ count: data.length }));
  prismaMock.listItem.createMany.mockResolvedValue({ count: 0 });
  prismaMock.seriesProgress.findMany.mockResolvedValue([]);
  prismaMock.rating.findMany.mockResolvedValue([]);
  prismaMock.rating.createMany.mockResolvedValue({ count: 0 });
  prismaMock.rating.updateMany.mockResolvedValue({ count: 0 });
  prismaMock.playbackProgress.findMany.mockResolvedValue([]);
  prismaMock.profileCollections.findUnique.mockResolvedValue(null);
  prismaMock.profileCollections.upsert.mockResolvedValue({});
  prismaMock.profile.update.mockResolvedValue({});
  playbackLibMock.importPlaybackProgress.mockImplementation(async (_profileId: string, rows: unknown[]) => rows.length);
  profileLibMock.hasParentalAuthority.mockResolvedValue(true);
  // An open profile, or one whose PIN was entered: tests of a locked one say so.
  profileLibMock.mayEditProfile.mockImplementation((_request: unknown, profile: { pinHash: string | null }) => !profile.pinHash);
  prismaMock.profile.findMany.mockResolvedValue([]);
  prismaMock.listItem.count.mockResolvedValue(0);
  prismaMock.tag.findMany.mockResolvedValue([]);
  prismaMock.tag.createMany.mockImplementation(({ data }: { data: unknown[] }) => ({ count: data.length }));
  prismaMock.itemTag.createMany.mockImplementation(({ data }: { data: unknown[] }) => ({ count: data.length }));
  prismaMock.kV.findMany.mockResolvedValue([]);
  prismaMock.kV.createMany.mockImplementation(({ data }: { data: unknown[] }) => ({ count: data.length }));
  prismaMock.profileDocument.findMany.mockResolvedValue([]);
  prismaMock.profileDocument.createMany.mockImplementation(({ data }: { data: unknown[] }) => ({ count: data.length }));
  transactionLog.committed = 0;
  transactionLog.rolledBack = 0;
  prismaMock.$transaction.mockImplementation(async (work: (tx: typeof prismaMock) => Promise<unknown>) => {
    try {
      const result = await work(prismaMock);
      transactionLog.committed += 1;
      return result;
    } catch (error) {
      transactionLog.rolledBack += 1;
      throw error;
    }
  });
};

const EMPTY_SUMMARY = {
  lists: 0,
  listItems: 0,
  watchEvents: 0,
  seriesProgress: 0,
  ratings: 0,
  playback: 0,
  collections: 0,
  profileSettings: false,
  parentalLimitsSkipped: [],
  tags: 0,
  taggedItems: 0,
  droppedShows: 0,
  tvSettings: false,
  homeLayout: false,
};

// `bodyLimit` mirrors the configurable ceiling index.ts sets from
// MAX_BODY_SIZE_MB; the row caps below it only come into play once a
// deployment has raised the byte ceiling enough to fit that many rows.
const buildApp = (bodyLimit?: number): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./export.js"), bodyLimit ? { bodyLimit } : {});

describe("export routes", () => {
  beforeEach(() => {
    resetMocks();
  });

  describe("POST /import — version validation", () => {
    it("rejects a payload with no version field", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/import", payload: { lists: [] } });
      expect(response.statusCode).toBe(400);
      expect(response.json()).toEqual(expect.objectContaining({ error: expect.stringContaining("version") }));
    });

    it("rejects a payload with a mismatched version", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/import", payload: { version: 99, lists: [] } });
      expect(response.statusCode).toBe(400);
    });

    it("accepts a payload with the correct version and an empty body otherwise", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/import", payload: { version: 1 } });
      expect(response.statusCode).toBe(200);
      expect(response.json()).toEqual(expect.objectContaining({ status: "imported", summary: EMPTY_SUMMARY }));
    });

    it("accepts a version 2 payload", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/import", payload: { version: 2 } });
      expect(response.statusCode).toBe(200);
      expect(response.json().summary).toEqual(EMPTY_SUMMARY);
    });
  });

  describe("POST /import — watch event dedup", () => {
    it("creates a watch event when none exists yet for that day", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 1,
          watchEvents: [
            { type: "movie", imdbId: "tt1", watchedAt: "2024-01-01T00:00:00Z", plays: 1 },
          ],
        },
      });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.watchEvent.createMany).toHaveBeenCalledWith({
        data: [expect.objectContaining({ imdbId: "tt1", type: "movie", plays: 1 })],
        skipDuplicates: true,
      });
      expect(response.json().summary.watchEvents).toBe(1);
    });

    it("restores titles known by a tmdb: or kitsu: id, and skips ids it doesn't recognise", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 1,
          watchEvents: [
            { type: "movie", imdbId: "tmdb:603", watchedAt: "2024-01-01T00:00:00Z", plays: 1 },
            {
              type: "episode",
              imdbId: "kitsu:1376",
              seriesImdbId: "kitsu:1376",
              season: 1,
              episode: 5,
              watchedAt: "2024-01-02T00:00:00Z",
              plays: 1,
            },
            { type: "movie", imdbId: "not-an-id", watchedAt: "2024-01-03T00:00:00Z", plays: 1 },
          ],
        },
      });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.watchEvent.createMany).toHaveBeenCalledWith({
        data: [
          expect.objectContaining({ imdbId: "tmdb:603", type: "movie" }),
          expect.objectContaining({ imdbId: "kitsu:1376", seriesImdbId: "kitsu:1376", season: 1, episode: 5 }),
        ],
        skipDuplicates: true,
      });
      expect(response.json().summary.watchEvents).toBe(2);
    });

    it("raises plays on a matching watch event to the file's count instead of creating a new row", async () => {
      prismaMock.watchEvent.findMany.mockResolvedValue([
        {
          id: "existing-1",
          type: "movie",
          imdbId: "tt1",
          seriesImdbId: null,
          season: null,
          episode: null,
          watchedAt: new Date("2024-01-01T00:00:00Z"),
          plays: 1,
        },
      ]);
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 1,
          watchEvents: [{ type: "movie", imdbId: "tt1", watchedAt: "2024-01-01T00:00:00Z", plays: 2 }],
        },
      });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.watchEvent.createMany).not.toHaveBeenCalled();
      expect(prismaMock.watchEvent.updateMany).toHaveBeenCalledWith({
        where: { id: "existing-1", plays: 1 },
        data: { plays: 2 },
      });
    });

    it("skips a watch event entry with an invalid date", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: { version: 1, watchEvents: [{ type: "movie", imdbId: "tt1", watchedAt: "not-a-date" }] },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json().summary.watchEvents).toBe(0);
      expect(prismaMock.watchEvent.createMany).not.toHaveBeenCalled();
    });

    it("skips a watch event entry with an invalid type", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: { version: 1, watchEvents: [{ type: "bogus", imdbId: "tt1", watchedAt: "2024-01-01T00:00:00Z" }] },
      });

      expect(response.json().summary.watchEvents).toBe(0);
    });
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

  describe("profile settings and collections", () => {
    const OLD_LIST = "55555555-5555-4555-8555-555555555555";
    const NEW_LIST = "66666666-6666-4666-8666-666666666666";
    const collection = {
      id: "c1",
      title: "Family",
      folders: [{ id: "f1", title: "Movies", sources: [{ provider: "fetch", listId: OLD_LIST, title: "Family night" }] }],
    };

    it("exports the profile's settings, its collections and its list ids", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({
        name: "Kid",
        avatarColorHex: "#43A047",
        avatarId: "fetch:panda",
        profileBackgroundId: null,
        usesPrimaryAddons: true,
        usesPrimaryPlugins: false,
        isKidsProfile: true,
        maxRating: "PARENTAL_GUIDANCE",
        allowUnrated: false,
      });
      prismaMock.list.findMany.mockResolvedValue([{ id: OLD_LIST, name: "Family night", kind: "custom", items: [] }]);
      prismaMock.profileCollections.findUnique.mockResolvedValue({ collections: [collection] });
      const app = await buildApp();

      const body = (await app.inject({ method: "GET", url: "/export" })).json();

      expect(body.profile.settings).toMatchObject({ avatarId: "fetch:panda", isKidsProfile: true, maxRating: "PARENTAL_GUIDANCE" });
      expect(body.collections).toEqual([collection]);
      expect(body.lists[0].id).toBe(OLD_LIST);
    });

    it("restores settings, and points website-list sources at the restored list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(null);
      prismaMock.list.create.mockResolvedValue({ id: NEW_LIST });
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 1,
          profile: { name: "Kid", settings: { avatarId: "fetch:panda", maxRating: "TEENS" } },
          lists: [{ id: OLD_LIST, name: "Family night", kind: "custom", items: [] }],
          collections: [collection],
        },
      });

      expect(response.json()).toMatchObject({ summary: { collections: 1, profileSettings: true } });
      expect(prismaMock.profile.update).toHaveBeenCalledWith(
        expect.objectContaining({ data: { avatarId: "fetch:panda", maxRating: "TEENS" } })
      );
      const saved = prismaMock.profileCollections.upsert.mock.calls[0]![0].create.collections;
      expect(saved[0].folders[0].sources[0].listId).toBe(NEW_LIST);
    });

    describe("parental limits", () => {
      const KIDS = { name: "Kid", isKidsProfile: true, maxRating: "PARENTAL_GUIDANCE", allowUnrated: false };
      const importSettings = async (settings: Record<string, unknown>) => {
        const app = await buildApp();
        return app.inject({
          method: "POST",
          url: "/import",
          payload: { version: 1, profile: { name: "Kid", settings } },
        });
      };

      it("does not let a kids profile without authority lift its limits, but restores the rest", async () => {
        prismaMock.profile.findUnique.mockResolvedValue(KIDS);
        profileLibMock.hasParentalAuthority.mockResolvedValue(false);

        const response = await importSettings({
          avatarId: "fetch:panda",
          isKidsProfile: false,
          maxRating: "ADULTS_ONLY",
          allowUnrated: true,
        });

        expect(response.statusCode).toBe(200);
        expect(response.json().summary).toMatchObject({
          profileSettings: true,
          parentalLimitsSkipped: ["isKidsProfile", "maxRating", "allowUnrated"],
        });
        expect(prismaMock.profile.update).toHaveBeenCalledWith(
          expect.objectContaining({ data: { avatarId: "fetch:panda" } })
        );
      });

      it("writes nothing when the only settings were a refused loosening", async () => {
        prismaMock.profile.findUnique.mockResolvedValue(KIDS);
        profileLibMock.hasParentalAuthority.mockResolvedValue(false);

        const response = await importSettings({ isKidsProfile: false });

        expect(response.json().summary).toMatchObject({ profileSettings: false, parentalLimitsSkipped: ["isKidsProfile"] });
        expect(prismaMock.profile.update).not.toHaveBeenCalled();
      });

      it("still applies a tightening from a kids profile", async () => {
        prismaMock.profile.findUnique.mockResolvedValue(KIDS);
        profileLibMock.hasParentalAuthority.mockResolvedValue(false);

        const response = await importSettings({ maxRating: "ALL_AGES", allowUnrated: true });

        expect(response.json().summary.parentalLimitsSkipped).toEqual(["allowUnrated"]);
        expect(prismaMock.profile.update).toHaveBeenCalledWith(
          expect.objectContaining({ data: { maxRating: "ALL_AGES" } })
        );
      });

      it("lets a request with parental authority lift the limits", async () => {
        prismaMock.profile.findUnique.mockResolvedValue(KIDS);
        profileLibMock.hasParentalAuthority.mockResolvedValue(true);

        const response = await importSettings({ isKidsProfile: false, maxRating: null });

        expect(response.json().summary.parentalLimitsSkipped).toEqual([]);
        expect(prismaMock.profile.update).toHaveBeenCalledWith(
          expect.objectContaining({ data: { isKidsProfile: false, maxRating: null } })
        );
      });

      it("only writes a limit if the stored limits are still the ones it was checked against", async () => {
        const TEENS = { ...KIDS, maxRating: "TEENS" };
        prismaMock.profile.findUnique.mockResolvedValue(TEENS);
        profileLibMock.hasParentalAuthority.mockResolvedValue(false);

        await importSettings({ maxRating: "TEENS" });

        expect(prismaMock.profile.update).toHaveBeenCalledWith(
          expect.objectContaining({
            where: { id: PROFILE_ID, isKidsProfile: true, maxRating: "TEENS", allowUnrated: false },
            data: { maxRating: "TEENS" },
          })
        );
      });

      it("re-checks after a grown-up tightens the limits mid-import, so the import can't undo it", async () => {
        // Read as TEENS, so the file's TEENS is not a loosening; a parent then
        // sets ALL_AGES before the write, which the guarded write notices.
        prismaMock.profile.findUnique
          .mockResolvedValueOnce({ ...KIDS, maxRating: "TEENS" })
          .mockResolvedValueOnce({ ...KIDS, maxRating: "ALL_AGES" });
        prismaMock.profile.update.mockRejectedValueOnce(recordNotFound());
        profileLibMock.hasParentalAuthority.mockResolvedValue(false);

        const response = await importSettings({ avatarId: "fetch:panda", maxRating: "TEENS" });

        expect(response.json().summary).toMatchObject({ profileSettings: true, parentalLimitsSkipped: ["maxRating"] });
        expect(prismaMock.profile.update).toHaveBeenLastCalledWith(
          expect.objectContaining({ data: { avatarId: "fetch:panda" } })
        );
      });

      it("gives up on the limits, not the rest, when they keep changing", async () => {
        prismaMock.profile.findUnique.mockResolvedValue(KIDS);
        // Every guarded write misses; the unguarded one for the rest lands.
        prismaMock.profile.update.mockImplementation(async ({ where }: { where: Record<string, unknown> }) => {
          if ("maxRating" in where) throw recordNotFound();
          return {};
        });
        profileLibMock.hasParentalAuthority.mockResolvedValue(true);

        const response = await importSettings({ avatarId: "fetch:panda", maxRating: "TEENS" });

        expect(prismaMock.profile.update).toHaveBeenCalledTimes(4);
        expect(response.json().summary).toMatchObject({ profileSettings: true, parentalLimitsSkipped: ["maxRating"] });
        expect(prismaMock.profile.update).toHaveBeenCalledWith(
          expect.objectContaining({ data: { avatarId: "fetch:panda" } })
        );
      });
    });

    it("keeps collections the profile already has rather than overwriting them", async () => {
      prismaMock.profileCollections.findUnique.mockResolvedValue({ collections: [{ ...collection, title: "Mine" }] });
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: { version: 1, collections: [collection] },
      });

      expect(response.json().summary.collections).toBe(0);
      expect(prismaMock.profileCollections.upsert).not.toHaveBeenCalled();
    });
  });

  describe("POST /import — input validation", () => {
    it("survives a null element in every array instead of crashing", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 1,
          lists: [null, "nope", 7],
          watchEvents: [null],
          seriesProgress: [null],
          ratings: [null],
          collections: [null],
        },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json().summary).toEqual(EMPTY_SUMMARY);
    });

    it("skips rows whose imdbId isn't an IMDb id", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 1,
          lists: [{ name: "Faves", kind: "custom", items: [{ type: "movie", imdbId: "../../etc/passwd" }] }],
          watchEvents: [{ type: "movie", imdbId: "not-an-id", watchedAt: "2024-01-01T00:00:00Z" }],
          seriesProgress: [
            { seriesImdbId: "nope", lastSeason: 1, lastEpisode: 1, lastWatchedAt: "2024-01-01T00:00:00Z" },
          ],
          ratings: [{ imdbId: "42", type: "movie", rating: 8, ratedAt: "2024-01-01T00:00:00Z" }],
        },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json().summary).toEqual(
        expect.objectContaining({ listItems: 0, watchEvents: 0, seriesProgress: 0, ratings: 0 })
      );
      expect(prismaMock.listItem.createMany).not.toHaveBeenCalled();
      expect(prismaMock.rating.createMany).not.toHaveBeenCalled();
    });

    it("skips a season/episode that would overflow the 32-bit column", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 1,
          watchEvents: [
            { type: "episode", imdbId: "tt1", season: 1e20, episode: 1, watchedAt: "2024-01-01T00:00:00Z" },
          ],
          seriesProgress: [
            { seriesImdbId: "tt1", lastSeason: 1e20, lastEpisode: 1, lastWatchedAt: "2024-01-01T00:00:00Z" },
          ],
        },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json().summary).toEqual(
        expect.objectContaining({ watchEvents: 0, seriesProgress: 0 })
      );
    });

    it("skips a rating outside the 0-10 scale", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 1,
          ratings: [
            { imdbId: "tt1", type: "movie", rating: 1e20, ratedAt: "2024-01-01T00:00:00Z" },
            { imdbId: "tt2", type: "movie", rating: -5, ratedAt: "2024-01-01T00:00:00Z" },
            { imdbId: "tt3", type: "movie", rating: 7.5, ratedAt: "2024-01-01T00:00:00Z" },
          ],
        },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json().summary.ratings).toBe(1);
      expect(prismaMock.rating.createMany).toHaveBeenCalledWith(
        expect.objectContaining({
          data: [expect.objectContaining({ imdbId: "tt3", rating: 7.5 })],
        })
      );
    });

    it("rejects a collection with more rows than the import limit", async () => {
      const app = await buildApp(256 * 1024 * 1024);
      const watchEvents = Array.from({ length: MAX_IMPORT_ROWS + 1 }, () => ({
        type: "movie",
        imdbId: "tt1",
        watchedAt: "2024-01-01T00:00:00Z",
      }));

      const response = await app.inject({ method: "POST", url: "/import", payload: { version: 1, watchEvents } });

      expect(response.statusCode).toBe(413);
      expect(response.json().code).toBe("too_many_rows");
      expect(prismaMock.watchEvent.createMany).not.toHaveBeenCalled();
    });

    it("writes ratings in one batch rather than one round trip each", async () => {
      const app = await buildApp();
      prismaMock.rating.findMany.mockResolvedValue([
        { type: "movie", imdbId: "tt2", season: 0, episode: 0 },
      ]);

      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 1,
          ratings: [
            { imdbId: "tt1", type: "movie", rating: 8, ratedAt: "2024-01-01T00:00:00Z" },
            { imdbId: "tt2", type: "movie", rating: 9, ratedAt: "2024-01-01T00:00:00Z" },
          ],
        },
      });

      expect(response.statusCode).toBe(200);
      // One insert for the new rating, one update for the one that existed.
      expect(prismaMock.rating.createMany).toHaveBeenCalledTimes(1);
      expect(prismaMock.rating.createMany).toHaveBeenCalledWith(
        expect.objectContaining({ data: [expect.objectContaining({ imdbId: "tt1" })] })
      );
      expect(prismaMock.rating.updateMany).toHaveBeenCalledTimes(1);
      expect(prismaMock.rating.updateMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: expect.objectContaining({ imdbId: "tt2" }), data: expect.objectContaining({ rating: 9 }) })
      );
    });
  });

  describe("POST /import — resume points", () => {
    const point = (over: Record<string, unknown> = {}) => ({
      type: "movie",
      imdbId: "tt0111161",
      season: null,
      episode: null,
      progress: 40,
      positionSeconds: 3_400,
      durationSeconds: 8_520,
      pausedAt: "2026-10-20T20:15:00.000Z",
      ...over,
    });
    const importPlayback = async (playback: unknown[]) => {
      const app = await buildApp();
      return app.inject({ method: "POST", url: "/import", payload: { version: 1, playback } });
    };
    const passedRows = () => playbackLibMock.importPlaybackProgress.mock.calls[0]?.[1] as unknown[];

    it("hands valid points to the forward-only restore and reports what it wrote", async () => {
      playbackLibMock.importPlaybackProgress.mockResolvedValueOnce(1);
      const response = await importPlayback([
        point(),
        point({ type: "episode", imdbId: "tt0141842", season: 2, episode: 7, progress: 12.5 }),
      ]);

      expect(response.statusCode).toBe(200);
      // What was written, not what was read: the restore skips points that are
      // behind the profile, and the count says so.
      expect(response.json().summary.playback).toBe(1);
      expect(playbackLibMock.importPlaybackProgress).toHaveBeenCalledWith(PROFILE_ID, [
        {
          target: { type: "movie", imdbId: "tt0111161", season: null, episode: null },
          progress: 40,
          positionSeconds: 3_400,
          durationSeconds: 8_520,
          pausedAt: new Date("2026-10-20T20:15:00.000Z"),
        },
        expect.objectContaining({
          target: { type: "episode", imdbId: "tt0141842", season: 2, episode: 7 },
          progress: 12.5,
        }),
      ], prismaMock);
    });

    it.each([
      ["a non-IMDb id", point({ imdbId: "../etc" })],
      ["an unknown type", point({ type: "series" })],
      ["progress over 100", point({ progress: 150 })],
      ["no progress", point({ progress: undefined })],
      ["an unparseable pause time", point({ pausedAt: "yesterday-ish" })],
      ["an episode without numbers", point({ type: "episode", season: 2, episode: null })],
      ["an episode past the 32-bit column", point({ type: "episode", season: 2, episode: 2 ** 40 })],
    ])("drops a point with %s", async (_label, row) => {
      await importPlayback([row]);
      expect(passedRows()).toEqual([]);
    });

    it("keeps a point whose seconds are unusable, without the seconds", async () => {
      await importPlayback([
        point({ positionSeconds: 9_000, durationSeconds: 100 }),
        point({ imdbId: "tt0068646", positionSeconds: -5 }),
      ]);

      expect(passedRows()).toEqual([
        expect.objectContaining({ positionSeconds: null, durationSeconds: null, progress: 40 }),
        expect.objectContaining({ positionSeconds: null, durationSeconds: 8_520 }),
      ]);
    });

    it("ignores season and episode on a film", async () => {
      await importPlayback([point({ season: 3, episode: 4 })]);
      expect(passedRows()).toEqual([expect.objectContaining({ target: expect.objectContaining({ season: null, episode: null }) })]);
    });

    it("caps the collection like every other, before any of it is read", async () => {
      const app = await buildApp(512 * 1024 * 1024);
      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: { version: 1, playback: new Array(MAX_IMPORT_ROWS + 1).fill(0) },
      });

      expect(response.statusCode).toBe(413);
      expect(response.json().error).toMatch(/resume points/);
      expect(playbackLibMock.importPlaybackProgress).not.toHaveBeenCalled();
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
      const [head, ...rows] = parseCsv(exported);
      const header = head!.map((h) => h.trim().toLowerCase());

      expect(rows[0]![2]).toBe('Crouching Tiger, "Hidden" Dragon');
      expect(parseImdbList(rows.filter((row) => row.some((cell) => cell.trim())), (name) => header.indexOf(name))).toEqual([
        { type: "movie", imdbId: "tt0190332" },
        { type: "series", imdbId: "tt0903747" },
      ]);
    });
  });

  describe("version 2: descriptions, order, tags, dropped shows, TV documents", () => {
    const OLD_LIST = "77777777-7777-4777-8777-777777777777";
    const NEW_LIST = "88888888-8888-4888-8888-888888888888";

    it("exports list descriptions and positions, tags, dropped shows and the TV documents, without credentials", async () => {
      prismaMock.list.findMany.mockResolvedValue([
        {
          id: OLD_LIST,
          name: "Comfort films",
          description: "Rainy Sundays",
          kind: "custom",
          items: [
            { type: "movie", imdbId: "tt0111161", addedAt: new Date("2026-04-01T00:00:00Z"), position: 1 },
            { type: "movie", imdbId: "tt0068646", addedAt: new Date("2026-04-02T00:00:00Z"), position: null },
          ],
        },
      ]);
      prismaMock.tag.findMany.mockResolvedValue([
        {
          id: "t1",
          name: "cosy",
          createdAt: new Date("2026-03-01T00:00:00Z"),
          items: [{ type: "movie", imdbId: "tt0111161", createdAt: new Date("2026-03-02T00:00:00Z") }],
        },
      ]);
      prismaMock.kV.findMany.mockResolvedValue([
        { key: `dropped:series:${PROFILE_ID}:tt0141842`, updatedAt: new Date("2026-02-01T00:00:00Z") },
      ]);
      prismaMock.profileDocument.findMany.mockResolvedValue([
        {
          kind: "tv-settings",
          document: {
            version: 1,
            features: {
              player_settings: { autoplay: { type: "boolean", value: true } },
              mdblist_settings: {
                mdblist_api_key: { type: "string", value: "secret" },
                mdblist_enabled: { type: "boolean", value: true },
              },
            },
          },
        },
        { kind: "home-layout", document: { rows: [{ key: `list:${OLD_LIST}`, hidden: true }, { key: "bogus" }] } },
      ]);
      const app = await buildApp();

      const body = (await app.inject({ method: "GET", url: "/export" })).json();

      expect(body.version).toBe(2);
      expect(body.lists[0]).toMatchObject({
        description: "Rainy Sundays",
        items: [
          { imdbId: "tt0111161", position: 1 },
          { imdbId: "tt0068646", position: null },
        ],
      });
      expect(body.tags).toEqual([
        {
          name: "cosy",
          createdAt: "2026-03-01T00:00:00.000Z",
          items: [{ type: "movie", imdbId: "tt0111161", createdAt: "2026-03-02T00:00:00.000Z" }],
        },
      ]);
      expect(body.droppedShows).toEqual([{ imdbId: "tt0141842", droppedAt: "2026-02-01T00:00:00.000Z" }]);
      expect(body.tvSettings.features.player_settings).toEqual({ autoplay: { type: "boolean", value: true } });
      expect(body.tvSettings.features.mdblist_settings).toEqual({ mdblist_enabled: { type: "boolean", value: true } });
      expect(body.homeLayout).toEqual({ rows: [{ key: `list:${OLD_LIST}`, hidden: true }] });
      expect(body).not.toHaveProperty("addons");
    });

    it("exports a TV feature named after an Object prototype member as it is", async () => {
      prismaMock.profileDocument.findMany.mockResolvedValue([
        { kind: "tv-settings", document: { version: 1, features: { constructor: { enabled: { type: "boolean", value: true } } } } },
      ]);
      const app = await buildApp();

      const response = await app.inject({ method: "GET", url: "/export" });

      expect(response.statusCode).toBe(200);
      expect(response.json().tvSettings.features.constructor).toEqual({ enabled: { type: "boolean", value: true } });
    });

    it("exports no TV documents for a profile that has none", async () => {
      const app = await buildApp();
      const body = (await app.inject({ method: "GET", url: "/export" })).json();
      expect(body).toMatchObject({ tags: [], droppedShows: [], tvSettings: null, homeLayout: null });
    });

    it("restores a new list with its description and order, and the rest of a version 2 file", async () => {
      prismaMock.list.findFirst.mockResolvedValue(null);
      prismaMock.list.create.mockResolvedValue({ id: NEW_LIST, description: "Rainy Sundays" });
      prismaMock.listItem.createMany.mockImplementation(({ data }: { data: unknown[] }) => ({ count: data.length }));
      prismaMock.tag.findMany.mockResolvedValue([{ id: "t-new", name: "cosy" }]);
      const tvSettings = { version: 1, features: { player_settings: { autoplay: { type: "boolean", value: true } } } };
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 2,
          lists: [
            {
              id: OLD_LIST,
              name: "Comfort films",
              description: "  Rainy Sundays  ",
              kind: "custom",
              items: [
                { type: "movie", imdbId: "tt0111161", addedAt: "2026-04-01T00:00:00Z", position: 1 },
                { type: "movie", imdbId: "tt0068646", addedAt: "2026-04-02T00:00:00Z", position: 0 },
                { type: "movie", imdbId: "tt0110912", addedAt: "2026-04-03T00:00:00Z", position: null },
              ],
            },
          ],
          tags: [
            { name: "cosy", createdAt: "2026-03-01T00:00:00Z", items: [{ type: "movie", imdbId: "tt0111161" }, { type: "nope", imdbId: "x" }] },
            { name: "x".repeat(51), items: [] },
          ],
          droppedShows: [{ imdbId: "tt0141842", droppedAt: "2026-02-01T00:00:00Z" }, { imdbId: "../etc" }],
          tvSettings,
          homeLayout: {
            rows: [
              { key: `list:${OLD_LIST}`, hidden: true },
              { key: "list:99999999-9999-4999-8999-999999999999", hidden: false },
              { key: "addon:com.example:movie:top", hidden: false },
              { key: "builtin:continue_watching", hidden: false },
            ],
          },
        },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json().summary).toMatchObject({
        lists: 1,
        listItems: 3,
        tags: 1,
        taggedItems: 1,
        droppedShows: 1,
        tvSettings: true,
        homeLayout: true,
      });
      expect(prismaMock.list.create).toHaveBeenCalledWith({
        data: { profileId: PROFILE_ID, kind: "custom", name: "Comfort films", description: "Rainy Sundays" },
      });
      expect(prismaMock.listItem.createMany.mock.calls[0]![0].data.map((item: { imdbId: string; position: number | null }) => [item.imdbId, item.position])).toEqual([
        ["tt0111161", 1],
        ["tt0068646", 0],
        ["tt0110912", null],
      ]);
      expect(prismaMock.tag.createMany).toHaveBeenCalledWith({
        data: [{ profileId: PROFILE_ID, name: "cosy", createdAt: new Date("2026-03-01T00:00:00Z") }],
        skipDuplicates: true,
      });
      expect(prismaMock.itemTag.createMany).toHaveBeenCalledWith({
        data: [expect.objectContaining({ tagId: "t-new", type: "movie", imdbId: "tt0111161" })],
        skipDuplicates: true,
      });
      expect(prismaMock.kV.createMany).toHaveBeenCalledWith({
        data: [{ key: `dropped:series:${PROFILE_ID}:tt0141842`, value: "true", updatedAt: new Date("2026-02-01T00:00:00Z") }],
        skipDuplicates: true,
      });
      const documents = prismaMock.profileDocument.createMany.mock.calls.map((call) => call[0].data[0]);
      expect(documents).toEqual([
        expect.objectContaining({ kind: "tv-settings", document: tvSettings, version: 1 }),
        expect.objectContaining({
          kind: "home-layout",
          version: 1,
          // The list row follows its list; the row for a list not in the file goes.
          document: {
            rows: [
              { key: `list:${NEW_LIST}`, hidden: true },
              { key: "addon:com.example:movie:top", hidden: false },
              { key: "builtin:continue_watching", hidden: false },
            ],
          },
        }),
      ]);
      expect(transactionLog).toEqual({ committed: 1, rolledBack: 0 });
    });

    it("leaves an arranged list's order and an existing description alone", async () => {
      prismaMock.list.findFirst.mockResolvedValue({ id: NEW_LIST, description: "Mine" });
      prismaMock.listItem.count.mockResolvedValue(4);
      const app = await buildApp();

      await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 2,
          lists: [
            {
              name: "Comfort films",
              description: "From the file",
              kind: "custom",
              items: [{ type: "movie", imdbId: "tt0111161", addedAt: "2026-04-01T00:00:00Z", position: 0 }],
            },
          ],
        },
      });

      expect(prismaMock.list.update).not.toHaveBeenCalled();
      expect(prismaMock.listItem.createMany.mock.calls[0]![0].data[0].position).toBeNull();
    });

    it("puts titles an unarranged list already holds into the file's order", async () => {
      prismaMock.list.findFirst.mockResolvedValue({ id: NEW_LIST, description: null });
      prismaMock.listItem.count.mockResolvedValue(0);
      const app = await buildApp();

      await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 2,
          lists: [
            {
              name: "Comfort films",
              kind: "custom",
              items: [
                { type: "movie", imdbId: "tt0111161", addedAt: "2026-04-01T00:00:00Z", position: 0 },
                { type: "movie", imdbId: "tt0068646", addedAt: "2026-04-02T00:00:00Z", position: 1 },
              ],
            },
          ],
        },
      });

      expect(prismaMock.listItem.updateMany).toHaveBeenCalledWith({
        where: { listId: NEW_LIST, type: "movie", imdbId: "tt0111161", position: null },
        data: { position: 0 },
      });
      expect(prismaMock.listItem.updateMany).toHaveBeenCalledTimes(2);
    });

    it("leaves an arranged list's existing titles where they are", async () => {
      prismaMock.list.findFirst.mockResolvedValue({ id: NEW_LIST, description: "Mine" });
      prismaMock.listItem.count.mockResolvedValue(4);
      const app = await buildApp();

      await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 2,
          lists: [{ name: "Comfort films", kind: "custom", items: [{ type: "movie", imdbId: "tt0111161", addedAt: "2026-04-01T00:00:00Z", position: 0 }] }],
        },
      });

      expect(prismaMock.listItem.updateMany).not.toHaveBeenCalled();
    });

    it("fills in a description an existing list doesn't have", async () => {
      prismaMock.list.findFirst.mockResolvedValue({ id: NEW_LIST, description: null });
      const app = await buildApp();

      await app.inject({
        method: "POST",
        url: "/import",
        payload: { version: 2, lists: [{ name: "Comfort films", description: "From the file", kind: "custom", items: [] }] },
      });

      expect(prismaMock.list.update).toHaveBeenCalledWith({ where: { id: NEW_LIST }, data: { description: "From the file" } });
    });

    it("keeps the TV documents a profile already has", async () => {
      prismaMock.profileDocument.createMany.mockResolvedValue({ count: 0 });
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: { version: 2, tvSettings: { version: 1 }, homeLayout: { rows: [{ key: "builtin:continue_watching" }] } },
      });

      expect(response.json().summary).toMatchObject({ tvSettings: false, homeLayout: false });
      expect(prismaMock.profileDocument.createMany).toHaveBeenCalledWith(expect.objectContaining({ skipDuplicates: true }));
    });

    it("skips TV settings that aren't an object", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/import", payload: { version: 2, tvSettings: ["no"] } });
      expect(response.json().summary.tvSettings).toBe(false);
      expect(prismaMock.profileDocument.createMany).not.toHaveBeenCalled();
    });

    it("reads a version 1 file without any of the version 2 fields", async () => {
      prismaMock.list.findFirst.mockResolvedValue(null);
      prismaMock.list.create.mockResolvedValue({ id: NEW_LIST, description: null });
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 1,
          lists: [{ name: "Old", kind: "custom", items: [{ type: "movie", imdbId: "tt0111161", addedAt: "2026-04-01T00:00:00Z" }] }],
        },
      });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.list.create).toHaveBeenCalledWith({
        data: { profileId: PROFILE_ID, kind: "custom", name: "Old", description: null },
      });
      expect(prismaMock.listItem.createMany.mock.calls[0]![0].data[0].position).toBeNull();
      expect(prismaMock.tag.createMany).not.toHaveBeenCalled();
      expect(prismaMock.kV.createMany).not.toHaveBeenCalled();
      expect(prismaMock.profileDocument.createMany).not.toHaveBeenCalled();
    });

    it("caps tagged titles across tags like list items", async () => {
      const app = await buildApp(512 * 1024 * 1024);
      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: { version: 2, tags: [{ name: "a", items: new Array(MAX_IMPORT_ROWS + 1).fill(0) }] },
      });
      expect(response.statusCode).toBe(413);
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });
  });

  describe("POST /import — one transaction", () => {
    it("runs every write in the transaction it opens", async () => {
      const app = await buildApp();
      await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 2,
          watchEvents: [{ type: "movie", imdbId: "tt1", watchedAt: "2024-01-01T00:00:00Z" }],
          seriesProgress: [{ seriesImdbId: "tt2", lastSeason: 1, lastEpisode: 1, lastWatchedAt: "2024-01-01T00:00:00Z" }],
        },
      });

      expect(prismaMock.$transaction).toHaveBeenCalledTimes(1);
      expect(seriesProgressLibMock.batchUpsertSeriesProgressIfNewer).toHaveBeenCalledWith(
        PROFILE_ID,
        [expect.objectContaining({ seriesImdbId: "tt2" })],
        prismaMock
      );
      expect(playbackLibMock.importPlaybackProgress).toHaveBeenCalledWith(PROFILE_ID, [], prismaMock);
    });

    it("writes nothing through the global client while the transaction is open", async () => {
      // A transaction client of its own, with the same answers as the global
      // mock: a helper that stopped forwarding `tx` would write through the
      // global one, which this test would then see.
      type MockModel = Record<string, ReturnType<typeof vi.fn>>;
      const models = prismaMock as unknown as Record<string, MockModel | ReturnType<typeof vi.fn>>;
      const txMock: Record<string, MockModel> = {};
      for (const [model, methods] of Object.entries(models)) {
        if (typeof methods === "function") continue;
        txMock[model] = Object.fromEntries(
          Object.entries(methods).map(([name, spy]) => [name, vi.fn(spy.getMockImplementation())])
        );
      }
      txMock.list!.findFirst!.mockResolvedValue(null);
      txMock.list!.create!.mockResolvedValue({ id: "88888888-8888-4888-8888-888888888888", description: null });
      prismaMock.$transaction.mockImplementationOnce(async (work: (tx: unknown) => Promise<unknown>) => work(txMock));
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 2,
          profile: { name: "Kid", settings: { avatarId: "fetch:panda" } },
          lists: [
            { name: "Comfort films", kind: "custom", items: [{ type: "movie", imdbId: "tt0111161", addedAt: "2026-04-01T00:00:00Z", position: 0 }] },
          ],
          watchEvents: [{ type: "movie", imdbId: "tt1", watchedAt: "2024-01-01T00:00:00Z" }],
          ratings: [{ imdbId: "tt0111161", type: "movie", rating: 9, ratedAt: "2026-05-01T00:00:00Z" }],
          tags: [{ name: "cosy", items: [{ type: "movie", imdbId: "tt0111161" }] }],
          droppedShows: [{ imdbId: "tt0141842" }],
          tvSettings: { version: 1 },
        },
      });

      expect(response.statusCode).toBe(200);
      const isWrite = (name: string) => /^(create|update|upsert|delete)/.test(name);
      for (const [model, methods] of Object.entries(models)) {
        if (typeof methods === "function") continue;
        for (const [name, spy] of Object.entries(methods)) {
          if (isWrite(name)) expect(spy, `${model}.${name} on the global client`).not.toHaveBeenCalled();
        }
      }
      expect(txMock.list!.create).toHaveBeenCalled();
      expect(txMock.listItem!.createMany).toHaveBeenCalled();
      expect(txMock.watchEvent!.createMany).toHaveBeenCalled();
      expect(txMock.kV!.createMany).toHaveBeenCalled();
      expect(txMock.profile!.update).toHaveBeenCalled();
    });

    it("rolls everything back when a write fails partway, and says nothing was saved", async () => {
      prismaMock.list.findFirst.mockResolvedValue(null);
      prismaMock.list.create.mockResolvedValue({ id: "88888888-8888-4888-8888-888888888888", description: null });
      prismaMock.rating.createMany.mockRejectedValueOnce(new Error("connection reset"));
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/import",
        payload: {
          version: 2,
          profile: { name: "Kid", settings: { avatarId: "fetch:panda" } },
          lists: [{ name: "Comfort films", kind: "custom", items: [] }],
          ratings: [{ imdbId: "tt0111161", type: "movie", rating: 9, ratedAt: "2026-05-01T00:00:00Z" }],
          droppedShows: [{ imdbId: "tt0141842" }],
        },
      });

      expect(response.statusCode).toBe(500);
      expect(response.json()).toMatchObject({ code: "import_failed" });
      expect(transactionLog).toEqual({ committed: 0, rolledBack: 1 });
      // The list was written before the failure, inside the transaction that
      // was then abandoned; nothing after it ran, and no cache was cleared for
      // settings that never landed.
      expect(prismaMock.list.create).toHaveBeenCalled();
      expect(prismaMock.kV.createMany).not.toHaveBeenCalled();
      expect(prismaMock.profile.update).not.toHaveBeenCalled();
      expect(profileLibMock.invalidateProfileCache).not.toHaveBeenCalled();
    });

    it("clears the profile cache only after the transaction commits", async () => {
      const order: string[] = [];
      prismaMock.$transaction.mockImplementationOnce(async (work: (tx: typeof prismaMock) => Promise<unknown>) => {
        const result = await work(prismaMock);
        order.push("commit");
        return result;
      });
      profileLibMock.invalidateProfileCache.mockImplementationOnce(() => order.push("invalidate"));
      prismaMock.profile.findUnique.mockResolvedValue({ isKidsProfile: false, maxRating: null, allowUnrated: true });
      prismaMock.profile.update.mockResolvedValue({ id: PROFILE_ID });
      const app = await buildApp();

      await app.inject({
        method: "POST",
        url: "/import",
        payload: { version: 2, profile: { name: "A", settings: { avatarId: "fetch:panda" } } },
      });

      expect(order).toEqual(["commit", "invalidate"]);
    });
  });

  describe("GET /export", () => {
    it("returns export payload with the current version", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/export" });
      expect(response.statusCode).toBe(200);
      expect(response.json().version).toBe(2);
    });

    it("carries the profile's resume points", async () => {
      prismaMock.playbackProgress.findMany.mockResolvedValue([
        {
          id: "p1",
          key: "episode:tt0141842:2:7",
          type: "episode",
          imdbId: "tt0141842",
          season: 2,
          episode: 7,
          progress: 40,
          positionSeconds: 1_130,
          durationSeconds: 2_832,
          pausedAt: new Date("2026-10-20T20:15:00.000Z"),
          profileId: PROFILE_ID,
        },
      ]);
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/export" });

      // No row id, key or profile: those are this database's, and an import
      // derives its own.
      expect(response.json().playback).toEqual([
        {
          type: "episode",
          imdbId: "tt0141842",
          season: 2,
          episode: 7,
          progress: 40,
          positionSeconds: 1_130,
          durationSeconds: 2_832,
          pausedAt: "2026-10-20T20:15:00.000Z",
        },
      ]);
    });
  });

  describe("account export and import", () => {
    const ALEX = { id: "22222222-2222-4222-8222-222222222222", name: "Alex", pinHash: null, isKidsProfile: false };
    const KID = { id: "33333333-3333-4333-8333-333333333333", name: "Kid", pinHash: null, isKidsProfile: true };
    const LOCKED = { id: "44444444-4444-4444-8444-444444444444", name: "Sam", pinHash: "scrypt$x", isKidsProfile: false };

    const entry = (name: string, settings: Record<string, unknown> = {}) => ({
      version: 2,
      exportedAt: "2026-12-01T00:00:00.000Z",
      profile: { name, settings },
      lists: [
        {
          name: "Comfort films",
          kind: "custom",
          items: [{ type: "movie", imdbId: "tt0111161", addedAt: "2026-04-01T00:00:00.000Z" }],
        },
      ],
      watchEvents: [],
      seriesProgress: [],
      ratings: [],
      playback: [],
    });
    const accountFile = (...profiles: unknown[]) => ({
      kind: "account",
      version: 2,
      exportedAt: "2026-12-01T00:00:00.000Z",
      profiles,
      skipped: [],
    });

    beforeEach(() => {
      prismaMock.profile.findMany.mockResolvedValue([ALEX, KID, LOCKED]);
      // Each entry's transaction reads its target again.
      prismaMock.profile.findUnique.mockImplementation(
        ({ where }: { where: { id: string } }) => [ALEX, KID, LOCKED].find((profile) => profile.id === where.id) ?? null
      );
      prismaMock.list.findFirst.mockResolvedValue(null);
      prismaMock.list.create.mockImplementation(({ data }: { data: { profileId: string } }) => ({
        id: `list-of-${data.profileId}`,
        ...data,
      }));
    });

    it("exports every profile the request can open and lists a locked PIN profile as skipped", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "GET", url: "/export/account" });

      expect(response.statusCode).toBe(200);
      const body = response.json();
      expect(body).toEqual(expect.objectContaining({ kind: "account", version: 2, skipped: [{ name: "Sam" }] }));
      expect(body.profiles.map((profile: { profile: { name: string } }) => profile.profile.name)).toEqual(["Alex", "Kid"]);
      // Nothing of the locked profile's was even read.
      const readFor = prismaMock.list.findMany.mock.calls.map(
        ([args]) => (args as { where: { profileId: string } }).where.profileId
      );
      expect(readFor).toEqual([ALEX.id, KID.id]);
    });

    it("previews entries matched by name, ignoring case, and marks missing ones as new", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account/preview",
        payload: accountFile(entry("alex"), entry("Robin")),
      });

      expect(response.statusCode).toBe(200);
      const body = response.json();
      expect(body.kind).toBe("account");
      expect(body.entries).toEqual([
        { index: 0, name: "alex", isKidsProfile: false, match: { id: ALEX.id, name: "Alex" }, blocked: null },
        { index: 1, name: "Robin", isKidsProfile: false, match: null, blocked: null },
      ]);
      expect(body.profiles).toEqual(
        expect.arrayContaining([
          expect.objectContaining({ id: LOCKED.id, locked: true }),
          expect.objectContaining({ id: KID.id, isKidsProfile: true, locked: false }),
        ])
      );
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });

    it("blocks a kids profile receiving a grown-up's entry, and a PIN profile not unlocked here", async () => {
      const app = await buildApp();
      const blockedFor = async (...entries: unknown[]) => {
        const response = await app.inject({
          method: "POST",
          url: "/import/account/preview",
          payload: accountFile(...entries),
        });
        return response.json().entries.map((row: { blocked: string | null }) => row.blocked);
      };

      expect(await blockedFor(entry("Kid"), entry("Sam"))).toEqual(["kids_target", "pin_locked"]);
      expect(await blockedFor(entry("Kid", { isKidsProfile: true }))).toEqual([null]);
    });

    it("says a new profile can't be made without parental authority", async () => {
      profileLibMock.hasParentalAuthority.mockResolvedValue(false);
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account/preview",
        payload: accountFile(entry("Robin")),
      });
      expect(response.json().entries[0].blocked).toBe("parental_authority");
    });

    it("reads a single-profile export as one entry", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/import/account/preview", payload: entry("Alex") });

      expect(response.statusCode).toBe(200);
      expect(response.json()).toEqual(
        expect.objectContaining({
          kind: "profile",
          entries: [expect.objectContaining({ index: 0, match: { id: ALEX.id, name: "Alex" } })],
        })
      );
    });

    it("refuses a file that is neither kind of export", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/import/account/preview", payload: { hello: "world" } });
      expect(response.statusCode).toBe(400);
    });

    it("refuses to put a grown-up's entry into a kids profile, before writing anything", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: {
          file: accountFile(entry("Alex"), entry("Grown-up")),
          mapping: [
            { entryIndex: 0, targetProfileId: ALEX.id },
            { entryIndex: 1, targetProfileId: KID.id },
          ],
        },
      });

      expect(response.statusCode).toBe(409);
      expect(response.json()).toEqual(expect.objectContaining({ code: "kids_target", entryIndex: 1 }));
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });

    it("refuses a PIN profile whose PIN wasn't entered", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: { file: accountFile(entry("Sam")), mapping: [{ entryIndex: 0, targetProfileId: LOCKED.id }] },
      });

      expect(response.statusCode).toBe(403);
      expect(response.json().code).toBe("pin_locked");
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });

    it("refuses a profile outside the account as not found", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: {
          file: accountFile(entry("Alex")),
          mapping: [{ entryIndex: 0, targetProfileId: "55555555-5555-4555-8555-555555555555" }],
        },
      });
      expect(response.statusCode).toBe(404);
    });

    it("refuses an oversized entry before any entry is written", async () => {
      const big = { ...entry("Robin"), ratings: Array.from({ length: MAX_IMPORT_ROWS + 1 }, () => ({})) };
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: {
          file: accountFile(entry("Alex"), big),
          mapping: [
            { entryIndex: 0, targetProfileId: ALEX.id },
            { entryIndex: 1, targetProfileId: "new" },
          ],
        },
      });

      expect(response.statusCode).toBe(413);
      expect(response.json().entryIndex).toBe(1);
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });

    it("merges into an existing profile without touching its settings", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: {
          file: accountFile(entry("Alex", { avatarId: "fetch:panda", maxRating: "OLDER_KIDS" })),
          mapping: [{ entryIndex: 0, targetProfileId: ALEX.id }],
        },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json().profiles).toEqual([
        expect.objectContaining({ entryIndex: 0, status: "imported", profileId: ALEX.id, created: false }),
      ]);
      expect(prismaMock.list.create).toHaveBeenCalledWith({
        data: expect.objectContaining({ profileId: ALEX.id, name: "Comfort films" }),
      });
      expect(prismaMock.profile.update).not.toHaveBeenCalled();
      expect(profileCreateMock.createProfileForRequest).not.toHaveBeenCalled();
    });

    it("creates a missing profile with the source's kids flag and limits, in the entry's transaction", async () => {
      const NEW_ID = "66666666-6666-4666-8666-666666666666";
      profileCreateMock.createProfileForRequest.mockResolvedValue({ ok: true, profile: { id: NEW_ID, name: "Robin" } });
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: {
          file: accountFile(entry("Robin", { isKidsProfile: true, maxRating: "OLDER_KIDS", avatarId: "fetch:panda" })),
          mapping: [{ entryIndex: 0, targetProfileId: "new" }],
        },
      });

      expect(response.statusCode).toBe(200);
      expect(profileCreateMock.createProfileForRequest).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({ name: "Robin", isKidsProfile: true, maxRating: "OLDER_KIDS", avatarId: "fetch:panda" }),
        prismaMock
      );
      expect(prismaMock.list.create).toHaveBeenCalledWith({ data: expect.objectContaining({ profileId: NEW_ID }) });
      expect(response.json().profiles[0]).toEqual(expect.objectContaining({ profileId: NEW_ID, created: true }));
      expect(profileLibMock.invalidateProfileCache).toHaveBeenCalled();
    });

    it("reports a profile that couldn't be created, and still imports the others", async () => {
      profileCreateMock.createProfileForRequest.mockResolvedValue({
        ok: false,
        status: 409,
        body: { error: "needs a grown-up", code: "last_grown_up_profile" },
      });
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: {
          file: accountFile(entry("Robin", { isKidsProfile: true }), entry("Alex")),
          mapping: [
            { entryIndex: 0, targetProfileId: "new" },
            { entryIndex: 1, targetProfileId: ALEX.id },
          ],
        },
      });

      expect(response.json().profiles).toEqual([
        expect.objectContaining({ entryIndex: 0, status: "failed", code: "last_grown_up_profile" }),
        expect.objectContaining({ entryIndex: 1, status: "imported" }),
      ]);
    });

    it("needs parental authority to create a profile", async () => {
      profileLibMock.hasParentalAuthority.mockResolvedValue(false);
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: { file: accountFile(entry("Robin")), mapping: [{ entryIndex: 0, targetProfileId: "new" }] },
      });
      expect(response.statusCode).toBe(403);
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });

    it("takes a single-profile export as one entry", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: { file: entry("Alex"), mapping: [{ entryIndex: 0, targetProfileId: ALEX.id }] },
      });
      expect(response.statusCode).toBe(200);
      expect(response.json().profiles).toEqual([expect.objectContaining({ status: "imported", profileId: ALEX.id })]);
    });

    it("refuses a mapping that names no entry of the file", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: { file: accountFile(entry("Alex")), mapping: [{ entryIndex: 3, targetProfileId: ALEX.id }] },
      });
      expect(response.statusCode).toBe(400);
    });

    it("puts a kids profile's rules in the account export only", async () => {
      const rules = { approvedTitlesOnly: true, dailyMinutes: 60 };
      const kidsRow = {
        ...KID,
        avatarColorHex: null,
        avatarId: null,
        profileBackgroundId: null,
        webTheme: null,
        usesPrimaryAddons: false,
        usesPrimaryPlugins: false,
        maxRating: "OLDER_KIDS",
        allowUnrated: false,
        kidsRules: rules,
        kidsRulesUpdatedAt: new Date("2026-11-01T00:00:00.000Z"),
      };
      prismaMock.profile.findMany.mockResolvedValue([KID]);
      prismaMock.profile.findUnique.mockResolvedValue(kidsRow);
      const app = await buildApp();

      const account = (await app.inject({ method: "GET", url: "/export/account" })).json();
      expect(account.profiles[0].profile.settings.kidsRules).toEqual(
        expect.objectContaining({ approvedTitlesOnly: true, dailyMinutes: 60, updatedAt: "2026-11-01T00:00:00.000Z" })
      );
      // GET /export is unchanged.
      const single = (await app.inject({ method: "GET", url: "/export" })).json();
      expect(single.profile.settings).not.toHaveProperty("kidsRules");
    });

    it("reads each profile's PIN and backup in one repeatable-read snapshot", async () => {
      // Listed open, but a PIN was set before its backup was read.
      prismaMock.profile.findMany.mockResolvedValue([ALEX, KID]);
      prismaMock.profile.findUnique.mockImplementation(({ where }: { where: { id: string } }) =>
        where.id === ALEX.id ? { ...ALEX, pinHash: "scrypt$new" } : KID
      );
      const app = await buildApp();
      const body = (await app.inject({ method: "GET", url: "/export/account" })).json();

      expect(body.skipped).toEqual([{ name: "Alex" }]);
      expect(body.profiles.map((profile: { profile: { name: string } }) => profile.profile.name)).toEqual(["Kid"]);
      const readFor = prismaMock.list.findMany.mock.calls.map(
        ([args]) => (args as { where: { profileId: string } }).where.profileId
      );
      expect(readFor).toEqual([KID.id]);
      expect(prismaMock.$transaction).toHaveBeenCalledWith(
        expect.any(Function),
        expect.objectContaining({ isolationLevel: "RepeatableRead" })
      );
    });

    it("leaves a name two profiles share, or two entries share, for the person to place", async () => {
      const LOWER_ALEX = { id: "77777777-7777-4777-8777-777777777777", name: "alex", pinHash: null, isKidsProfile: false };
      prismaMock.profile.findMany.mockResolvedValue([ALEX, LOWER_ALEX, KID]);
      const app = await buildApp();
      const twoProfiles = await app.inject({
        method: "POST",
        url: "/import/account/preview",
        payload: accountFile(entry("Alex"), entry("Kid", { isKidsProfile: true })),
      });
      expect(twoProfiles.json().entries).toEqual([
        expect.objectContaining({ name: "Alex", match: null, blocked: "ambiguous" }),
        expect.objectContaining({ name: "Kid", match: { id: KID.id, name: "Kid" }, blocked: null }),
      ]);

      prismaMock.profile.findMany.mockResolvedValue([ALEX]);
      const twoEntries = await app.inject({
        method: "POST",
        url: "/import/account/preview",
        payload: accountFile(entry("Alex"), entry("ALEX")),
      });
      expect(twoEntries.json().entries.map((row: { blocked: string | null }) => row.blocked)).toEqual([
        "ambiguous",
        "ambiguous",
      ]);
    });

    it("reads an entry's settings once for the preview and the profile it creates", async () => {
      profileCreateMock.createProfileForRequest.mockResolvedValue({ ok: true, profile: { id: "n", name: "Robin" } });
      const app = await buildApp();
      // Nested `parental`, as the API answers with it: a kids profile either way.
      const nested = entry("Robin", { parental: { isKidsProfile: true, maxRating: "ALL_AGES" } });
      const preview = await app.inject({ method: "POST", url: "/import/account/preview", payload: accountFile(nested) });
      expect(preview.json().entries[0]).toEqual(expect.objectContaining({ isKidsProfile: true, blocked: null }));

      await app.inject({
        method: "POST",
        url: "/import/account",
        payload: { file: accountFile(nested), mapping: [{ entryIndex: 0, targetProfileId: "new" }] },
      });
      expect(profileCreateMock.createProfileForRequest).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({ name: "Robin", isKidsProfile: true, maxRating: "ALL_AGES" }),
        prismaMock
      );
    });

    it("refuses an entry whose settings can't be read, rather than making a grown-up's profile of it", async () => {
      const broken = entry("Robin", { isKidsProfile: true, avatarId: "not an avatar id!" });
      const app = await buildApp();
      const preview = await app.inject({ method: "POST", url: "/import/account/preview", payload: accountFile(broken) });
      expect(preview.json().entries[0]).toEqual(
        expect.objectContaining({ isKidsProfile: false, blocked: "unreadable", error: expect.stringContaining("avatarId") })
      );

      const response = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: { file: accountFile(broken), mapping: [{ entryIndex: 0, targetProfileId: "new" }] },
      });
      expect(response.statusCode).toBe(400);
      expect(response.json()).toEqual(expect.objectContaining({ code: "invalid_settings", entryIndex: 0 }));
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });

    it("gives a created profile the file's kids rules, and leaves an existing one's alone", async () => {
      profileCreateMock.createProfileForRequest.mockResolvedValue({ ok: true, profile: { id: "n", name: "Robin" } });
      const kidsRules = { approvedTitlesOnly: true, dailyMinutes: 45, updatedAt: "2026-11-01T00:00:00.000Z" };
      const app = await buildApp();
      await app.inject({
        method: "POST",
        url: "/import/account",
        payload: {
          file: accountFile(entry("Robin", { isKidsProfile: true, kidsRules }), entry("Kid", { isKidsProfile: true, kidsRules })),
          mapping: [
            { entryIndex: 0, targetProfileId: "new" },
            { entryIndex: 1, targetProfileId: KID.id },
          ],
        },
      });

      expect(profileCreateMock.createProfileForRequest).toHaveBeenCalledTimes(1);
      expect(profileCreateMock.createProfileForRequest).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({ name: "Robin", kidsRules }),
        prismaMock
      );
      expect(prismaMock.profile.update).not.toHaveBeenCalled();
    });

    it("reviews a file of any size, and takes at most 50 entries a request", async () => {
      const many = Array.from({ length: 60 }, (_, i) => entry(`Profile ${i}`));
      const app = await buildApp();
      const preview = await app.inject({ method: "POST", url: "/import/account/preview", payload: accountFile(...many) });
      expect(preview.statusCode).toBe(200);
      expect(preview.json()).toEqual(expect.objectContaining({ maxEntriesPerImport: 50 }));
      expect(preview.json().entries).toHaveLength(60);

      const tooMany = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: {
          file: accountFile(...many),
          mapping: many.slice(0, 51).map((_, i) => ({ entryIndex: i, targetProfileId: "new" })),
        },
      });
      expect(tooMany.statusCode).toBe(413);
      expect(tooMany.json().code).toBe("too_many_entries");

      profileCreateMock.createProfileForRequest.mockResolvedValue({ ok: true, profile: { id: "n", name: "x" } });
      const secondBatch = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: {
          file: accountFile(...many),
          mapping: many.slice(50).map((_, i) => ({ entryIndex: 50 + i, targetProfileId: "new" })),
        },
      });
      expect(secondBatch.statusCode).toBe(200);
      expect(secondBatch.json().profiles).toHaveLength(10);
      expect(secondBatch.json().profiles[0]).toEqual(expect.objectContaining({ entryIndex: 50, name: "Profile 50" }));
    });

    it("checks an existing target again, locked, in its entry's transaction", async () => {
      // Open when the request was checked; a PIN arrived before its turn.
      prismaMock.profile.findUnique.mockResolvedValue({ ...ALEX, pinHash: "scrypt$new" });
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: { file: accountFile(entry("Alex")), mapping: [{ entryIndex: 0, targetProfileId: ALEX.id }] },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json().profiles).toEqual([
        expect.objectContaining({ entryIndex: 0, status: "failed", code: "pin_locked" }),
      ]);
      expect(prismaMock.$executeRaw).toHaveBeenCalled();
      expect(prismaMock.list.create).not.toHaveBeenCalled();
      expect(transactionLog.rolledBack).toBe(1);

      // Turned into a kids profile instead.
      prismaMock.profile.findUnique.mockResolvedValue({ ...ALEX, isKidsProfile: true });
      const kids = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: { file: accountFile(entry("Alex")), mapping: [{ entryIndex: 0, targetProfileId: ALEX.id }] },
      });
      expect(kids.json().profiles[0]).toEqual(expect.objectContaining({ status: "failed", code: "kids_target" }));
    });

    it("records an entry's outcome under its import key, and answers a retry with it", async () => {
      const NEW_ID = "66666666-6666-4666-8666-666666666666";
      profileCreateMock.createProfileForRequest.mockResolvedValue({ ok: true, profile: { id: NEW_ID, name: "Robin" } });
      const app = await buildApp();
      const payload = {
        file: accountFile(entry("Robin")),
        mapping: [{ entryIndex: 0, targetProfileId: "new", importKey: "key-robin-0001" }],
      };

      const first = await app.inject({ method: "POST", url: "/import/account", payload });
      expect(first.json().profiles[0]).toEqual(expect.objectContaining({ status: "imported", profileId: NEW_ID, created: true }));
      expect(first.json().profiles[0]).not.toHaveProperty("alreadyImported");
      expect(prismaMock.kV.createMany).toHaveBeenCalledWith({
        data: [expect.objectContaining({ key: "account-import:operator:key-robin-0001", value: "" })],
        skipDuplicates: true,
      });
      const [{ data: stored }] = prismaMock.kV.update.mock.calls[0] as [{ data: { value: string } }];
      expect(JSON.parse(stored.value)).toEqual(expect.objectContaining({ profileId: NEW_ID, profileName: "Robin", created: true }));

      // The retry: the key is already claimed, by the import that committed.
      vi.clearAllMocks();
      prismaMock.kV.createMany.mockResolvedValue({ count: 0 });
      prismaMock.kV.findUnique.mockResolvedValue({ key: "account-import:operator:key-robin-0001", value: stored.value });
      // The profile it made is still there.
      prismaMock.profile.findUnique.mockResolvedValue({ id: NEW_ID, accountId: null });
      const retry = await app.inject({ method: "POST", url: "/import/account", payload });

      expect(retry.json().profiles[0]).toEqual(
        expect.objectContaining({ status: "imported", profileId: NEW_ID, created: true, alreadyImported: true })
      );
      expect(profileCreateMock.createProfileForRequest).not.toHaveBeenCalled();
      expect(prismaMock.list.create).not.toHaveBeenCalled();
    });

    it("refuses a malformed or repeated import key", async () => {
      const app = await buildApp();
      const bad = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: { file: accountFile(entry("Alex")), mapping: [{ entryIndex: 0, targetProfileId: ALEX.id, importKey: "x" }] },
      });
      expect(bad.statusCode).toBe(400);

      const repeated = await app.inject({
        method: "POST",
        url: "/import/account",
        payload: {
          file: accountFile(entry("Alex"), entry("Robin")),
          mapping: [
            { entryIndex: 0, targetProfileId: ALEX.id, importKey: "same-key-0001" },
            { entryIndex: 1, targetProfileId: "new", importKey: "same-key-0001" },
          ],
        },
      });
      expect(repeated.statusCode).toBe(400);
      expect(prismaMock.$transaction).not.toHaveBeenCalled();
    });
  });
});
