/**
 * The mocks the export route tests share (export.test.ts, export-csv.test.ts,
 * export-account.test.ts): a Prisma stand-in whose transaction client is the
 * mock itself, and the profile, playback and series-progress libraries.
 * vi.mock is hoisted per file, so each test file loads this module once
 * through vi.hoisted and wires the mocks in itself:
 *
 *     const { prismaMock } = await vi.hoisted(() => import("../lib/test-fixtures/export-route-mocks.js"));
 *     vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));
 */
import { vi } from "vitest";

export const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

export const prismaMock = {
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
export const transactionLog: { committed: number; rolledBack: number } = { committed: 0, rolledBack: 0 };

export const profileLibMock = { hasParentalAuthority: vi.fn(), invalidateProfileCache: vi.fn(), mayEditProfile: vi.fn() };

export const profileCreateMock = { createProfileForRequest: vi.fn() };

export const watchlistMock = { getDefaultWatchlist: vi.fn() };

export const seriesProgressLibMock = {
  upsertSeriesProgressIfNewer: vi.fn(),
  batchUpsertSeriesProgressIfNewer: vi.fn(),
};

export const playbackLibMock = { importPlaybackProgress: vi.fn() };

export const resetMocks = () => {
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

export const EMPTY_SUMMARY = {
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

/** lib/profile.js as the export routes see it: every request on PROFILE_ID. */
export const profileModuleMock = (actual: typeof import("../profile.js")) => ({
  invalidateProfileCache: profileLibMock.invalidateProfileCache,
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
  loosensParentalLimits: actual.loosensParentalLimits,
  withoutLoosenedLimits: actual.withoutLoosenedLimits,
  hasParentalAuthority: profileLibMock.hasParentalAuthority,
  mayEditProfile: profileLibMock.mayEditProfile,
  PARENTAL_AUTHORITY_RESPONSE: actual.PARENTAL_AUTHORITY_RESPONSE,
});
