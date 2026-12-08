import { beforeAll, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { prisma } from "../lib/prisma.js";
import { buildIntApp, createProfile } from "../lib/test-fixtures/int-db.js";

// The backup path, end to end: what `GET /export` produces, `POST /import` has
// to be able to read back into an empty database and arrive at the same library.
//
// This is the test that cannot be written against a mock at all. A round trip is
// a claim about what the database ends up holding — the batch upserts, the
// `skipDuplicates` on list items, the "only if newer" rule on series progress,
// the dedup index folding two rows into one — and every one of those is Postgres
// deciding, not the code.

let profileId = "";

vi.mock("../lib/profile.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/profile.js")>()),
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = profileId;
  },
}));

const SHAWSHANK = "tt0111161";
const GODFATHER = "tt0068646";
const SOPRANOS = "tt0141842";

// Lets a test make the ratings write fail partway through an import, after
// the lists and watch events before it have been written in the same
// transaction, to see that Postgres takes them back too.
const failure = { ratings: false };
vi.mock("../lib/batch-ratings.js", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../lib/batch-ratings.js")>();
  return {
    ...actual,
    batchUpsertRatings: async (...args: Parameters<typeof actual.batchUpsertRatings>) => {
      if (failure.ratings) throw new Error("ratings write failed");
      return actual.batchUpsertRatings(...args);
    },
  };
});

let app: FastifyInstance;

beforeAll(async () => {
  app = await buildIntApp((await import("./export.js")).default);
});

type ExportPayload = {
  version: number;
  profile: { name: string };
  lists: { id?: string; name: string; kind: string; items: { type: string; imdbId: string; addedAt: string }[] }[];
  watchEvents: {
    type: string;
    imdbId: string;
    seriesImdbId: string | null;
    season: number | null;
    episode: number | null;
    watchedAt: string;
    plays: number;
    note?: string | null;
  }[];
  seriesProgress: { seriesImdbId: string; lastSeason: number; lastEpisode: number; lastWatchedAt: string }[];
  ratings: { imdbId: string; type: string; season?: number; episode?: number; rating: number; ratedAt: string }[];
  playback: {
    type: string;
    imdbId: string;
    season: number | null;
    episode: number | null;
    progress: number;
    positionSeconds: number | null;
    durationSeconds: number | null;
    pausedAt: string;
  }[];
};

const exportFor = async (id: string): Promise<ExportPayload> => {
  profileId = id;
  const response = await app.inject({ method: "GET", url: "/export" });
  expect(response.statusCode).toBe(200);
  return response.json();
};

const importInto = async (id: string, payload: unknown) => {
  profileId = id;
  const response = await app.inject({ method: "POST", url: "/import", payload: payload as object });
  expect(response.statusCode).toBe(200);
  return response.json();
};

/** A library with one of everything an export carries. */
const seedLibrary = async (name: string) => {
  const profile = await createProfile(name);

  await prisma.list.create({
    data: {
      profileId: profile.id,
      kind: "watchlist",
      name: "Watchlist",
      items: {
        create: [
          { type: "movie", imdbId: GODFATHER, addedAt: new Date("2026-04-01T10:00:00Z") },
          { type: "series", imdbId: SOPRANOS, addedAt: new Date("2026-04-02T10:00:00Z") },
        ],
      },
    },
  });
  await prisma.list.create({
    data: {
      profileId: profile.id,
      kind: "custom",
      name: "Comfort films",
      items: { create: [{ type: "movie", imdbId: SHAWSHANK, addedAt: new Date("2026-04-03T10:00:00Z") }] },
    },
  });

  await prisma.watchEvent.create({
    data: {
      profileId: profile.id,
      type: "movie",
      imdbId: SHAWSHANK,
      watchedAt: new Date("2026-05-01T20:00:00Z"),
      plays: 3,
      note: "still holds up",
    },
  });
  await prisma.watchEvent.create({
    data: {
      profileId: profile.id,
      type: "episode",
      imdbId: SOPRANOS,
      seriesImdbId: SOPRANOS,
      season: 2,
      episode: 7,
      watchedAt: new Date("2026-05-02T20:00:00Z"),
    },
  });

  await prisma.seriesProgress.create({
    data: {
      profileId: profile.id,
      seriesImdbId: SOPRANOS,
      lastSeason: 2,
      lastEpisode: 7,
      lastWatchedAt: new Date("2026-05-02T20:00:00Z"),
      updatedAt: new Date("2026-05-02T20:00:00Z"),
    },
  });

  await prisma.rating.create({
    data: {
      profileId: profile.id,
      imdbId: SHAWSHANK,
      type: "movie",
      rating: 9.5,
      ratedAt: new Date("2026-05-01T21:00:00Z"),
      note: "yes",
    },
  });
  await prisma.rating.create({
    data: {
      profileId: profile.id,
      imdbId: SOPRANOS,
      type: "episode",
      season: 2,
      episode: 7,
      rating: 8,
      ratedAt: new Date("2026-05-02T21:00:00Z"),
    },
  });

  // Paused after the last watch of each title, so the import keeps both.
  await prisma.playbackProgress.create({
    data: {
      profileId: profile.id,
      key: `movie:${GODFATHER}`,
      type: "movie",
      imdbId: GODFATHER,
      progress: 35,
      positionSeconds: 3_660,
      durationSeconds: 10_500,
      pausedAt: new Date("2026-05-03T20:00:00Z"),
    },
  });
  await prisma.playbackProgress.create({
    data: {
      profileId: profile.id,
      key: `episode:${SOPRANOS}:2:8`,
      type: "episode",
      imdbId: SOPRANOS,
      season: 2,
      episode: 8,
      progress: 50,
      pausedAt: new Date("2026-05-04T20:00:00Z"),
    },
  });

  return profile;
};

/**
 * Compares two exports on everything but the moment they were taken and the
 * lists' ids, which a restore mints afresh.
 */
const comparable = (payload: ExportPayload) => ({
  version: payload.version,
  lists: [...payload.lists]
    .map((list) => ({
      name: list.name,
      kind: list.kind,
      items: [...list.items].sort((a, b) => a.imdbId.localeCompare(b.imdbId)),
    }))
    .sort((a, b) => a.name.localeCompare(b.name)),
  watchEvents: [...payload.watchEvents].sort((a, b) => a.watchedAt.localeCompare(b.watchedAt)),
  seriesProgress: [...payload.seriesProgress].sort((a, b) => a.seriesImdbId.localeCompare(b.seriesImdbId)),
  ratings: [...payload.ratings].sort((a, b) => `${a.imdbId}${a.type}`.localeCompare(`${b.imdbId}${b.type}`)),
  playback: [...payload.playback].sort((a, b) => a.pausedAt.localeCompare(b.pausedAt)),
});

describe("GET /export then POST /import", () => {
  it("restores the same library into an empty profile", async () => {
    const source = await seedLibrary("Ada");
    const exported = await exportFor(source.id);

    const restored = await createProfile("Restored");
    const summary = await importInto(restored.id, exported);

    expect(summary).toMatchObject({
      status: "imported",
      summary: { lists: 1, listItems: 3, watchEvents: 2, seriesProgress: 1, ratings: 2, playback: 2 },
    });
    expect(comparable(await exportFor(restored.id))).toEqual(comparable(exported));
  });

  it("carries every field of a watch event, not just its identity", async () => {
    const source = await seedLibrary("Ada");
    const exported = await exportFor(source.id);

    const restored = await createProfile("Restored");
    await importInto(restored.id, exported);

    const movie = await prisma.watchEvent.findFirst({
      where: { profileId: restored.id, type: "movie", imdbId: SHAWSHANK },
    });
    expect(movie).toMatchObject({ plays: 3, note: "still holds up" });
    expect(movie?.watchedAt.toISOString()).toBe("2026-05-01T20:00:00.000Z");
  });

  it("puts the watchlist back into the profile's own watchlist, not a second one", async () => {
    // Watchlist rows import into `getDefaultWatchlist`, which the restored
    // profile may already have; a custom list is matched by name. Either way
    // there is exactly one watchlist afterwards — the singleton index would
    // reject a second, so this is also a check that nothing tries.
    const source = await seedLibrary("Ada");
    const exported = await exportFor(source.id);

    const restored = await createProfile("Restored");
    await importInto(restored.id, exported);

    const lists = await prisma.list.findMany({ where: { profileId: restored.id } });
    expect(lists.filter((list) => list.kind === "watchlist")).toHaveLength(1);
    expect(lists.map((list) => list.name).sort()).toEqual(["Comfort films", "Watchlist"]);
  });

  it("creates no duplicate rows when the same file is imported twice", async () => {
    const source = await seedLibrary("Ada");
    const exported = await exportFor(source.id);

    const restored = await createProfile("Restored");
    await importInto(restored.id, exported);
    await importInto(restored.id, exported);

    // The dedup key and `skipDuplicates` are what make the second pass fold into
    // the first rather than doubling the library.
    expect(await prisma.watchEvent.count({ where: { profileId: restored.id } })).toBe(2);
    expect(await prisma.listItem.count({ where: { list: { profileId: restored.id } } })).toBe(3);
    expect(await prisma.list.count({ where: { profileId: restored.id } })).toBe(2);
    expect(await prisma.rating.count({ where: { profileId: restored.id } })).toBe(2);
    expect(await prisma.seriesProgress.count({ where: { profileId: restored.id } })).toBe(1);
    expect(await prisma.playbackProgress.count({ where: { profileId: restored.id } })).toBe(2);
  });

  it("leaves the play counts alone on a second import of the same file", async () => {
    // A row the profile already has is the same watch arriving again, so a
    // repeated import keeps the larger count rather than adding the file's on
    // top: three plays stay three, not six.
    const source = await seedLibrary("Ada");
    const exported = await exportFor(source.id);

    const restored = await createProfile("Restored");
    await importInto(restored.id, exported);
    await importInto(restored.id, exported);

    const movie = await prisma.watchEvent.findFirst({
      where: { profileId: restored.id, type: "movie", imdbId: SHAWSHANK },
    });
    expect(movie?.plays).toBe(3);
  });

  it("raises a stored play count when the file carries more plays for that day", async () => {
    const source = await seedLibrary("Ada");
    const exported = await exportFor(source.id);

    const restored = await createProfile("Restored");
    await prisma.watchEvent.create({
      data: {
        profileId: restored.id,
        type: "movie",
        imdbId: SHAWSHANK,
        watchedAt: new Date("2026-05-01T08:00:00.000Z"),
        plays: 1,
      },
    });
    await importInto(restored.id, exported);

    const movies = await prisma.watchEvent.findMany({
      where: { profileId: restored.id, type: "movie", imdbId: SHAWSHANK },
    });
    expect(movies).toHaveLength(1);
    expect(movies[0]?.plays).toBe(3);
  });

  it("compares a day's plays with every stored row of that day, Trakt rows included", async () => {
    // Two Trakt history rows on one day sit outside the dedup index. Re-importing
    // an export that carries the day as two plays must not raise either row.
    const restored = await createProfile("Restored");
    for (const [hour, id] of [["18", 1n], ["21", 2n]] as const) {
      await prisma.watchEvent.create({
        data: {
          profileId: restored.id,
          type: "movie",
          imdbId: GODFATHER,
          watchedAt: new Date(`2026-06-01T${hour}:00:00.000Z`),
          plays: 1,
          traktHistoryId: id,
        },
      });
    }
    const exported = await exportFor(restored.id);
    await importInto(restored.id, exported);

    const rows = await prisma.watchEvent.findMany({ where: { profileId: restored.id, imdbId: GODFATHER } });
    expect(rows.reduce((total, row) => total + row.plays, 0)).toBe(2);
  });

  it("imports into the requesting profile and leaves the source alone", async () => {
    const source = await seedLibrary("Ada");
    const exported = await exportFor(source.id);

    const restored = await createProfile("Restored");
    await importInto(restored.id, exported);

    expect(comparable(await exportFor(source.id))).toEqual(comparable(exported));
    expect(await prisma.watchEvent.count({ where: { profileId: source.id } })).toBe(2);
  });

  it("exports an empty profile as empty collections, and imports that as a no-op", async () => {
    const empty = await createProfile("Empty");
    const exported = await exportFor(empty.id);

    expect(exported).toMatchObject({ watchEvents: [], seriesProgress: [], ratings: [], playback: [] });

    const target = await createProfile("Target");
    await importInto(target.id, exported);

    expect(await prisma.watchEvent.count({ where: { profileId: target.id } })).toBe(0);
  });

  it("refuses a payload from a version it does not understand", async () => {
    const profile = await createProfile();
    profileId = profile.id;

    const response = await app.inject({
      method: "POST",
      url: "/import",
      payload: { version: 99, lists: [], watchEvents: [], seriesProgress: [], ratings: [] },
    });

    expect(response.statusCode).toBe(400);
    expect(await prisma.watchEvent.count()).toBe(0);
  });

  it("keeps series progress that is already ahead of the file", async () => {
    // Import moves progress forward only. Restoring an old backup over a live
    // profile must not rewind what has been watched since.
    const source = await seedLibrary("Ada");
    const exported = await exportFor(source.id);

    const target = await createProfile("Target");
    await prisma.seriesProgress.create({
      data: {
        profileId: target.id,
        seriesImdbId: SOPRANOS,
        lastSeason: 4,
        lastEpisode: 1,
        lastWatchedAt: new Date("2026-06-01T20:00:00Z"),
        updatedAt: new Date("2026-06-01T20:00:00Z"),
      },
    });

    await importInto(target.id, exported);

    const progress = await prisma.seriesProgress.findUnique({
      where: { profileId_seriesImdbId: { profileId: target.id, seriesImdbId: SOPRANOS } },
    });
    expect(progress).toMatchObject({ lastSeason: 4, lastEpisode: 1 });
  });

  it("round-trips a season rating's season and an episode rating's episode", async () => {
    // Season and episode are how a rating is located; losing one files it against
    // the wrong thing rather than losing it visibly.
    const source = await createProfile("Ada");
    await prisma.rating.create({
      data: {
        profileId: source.id,
        imdbId: SOPRANOS,
        type: "season",
        season: 3,
        rating: 9,
        ratedAt: new Date("2026-05-02T21:00:00Z"),
      },
    });

    const exported = await exportFor(source.id);
    expect(exported.ratings[0]).toMatchObject({ type: "season", season: 3 });

    const restored = await createProfile("Restored");
    await importInto(restored.id, exported);

    const rating = await prisma.rating.findFirst({ where: { profileId: restored.id } });
    expect(rating).toMatchObject({ type: "season", season: 3, episode: 0, rating: 9 });
  });
});

describe("collections and profile settings in a backup", () => {
  it("come back on another profile, with website-list sources pointing at the restored list", async () => {
    // A grown-up beside them, so the target may become a kids profile: an
    // account always keeps one grown-up profile (#980).
    await createProfile("Parent");
    const source = await createProfile();
    const target = await createProfile();
    await prisma.profile.update({
      where: { id: source.id },
      data: { avatarId: "fetch:fox", isKidsProfile: true, maxRating: "PARENTAL_GUIDANCE", allowUnrated: false },
    });
    const list = await prisma.list.create({ data: { profileId: source.id, kind: "custom", name: "Family night" } });
    await prisma.profileCollections.create({
      data: {
        profileId: source.id,
        updatedAt: new Date(),
        collections: [
          {
            id: "c1",
            title: "Family",
            folders: [{ id: "f1", title: "Films", sources: [{ provider: "fetch", listId: list.id, title: "Family night" }] }],
          },
        ],
      },
    });

    const response = await importInto(target.id, await exportFor(source.id));
    expect(response.summary).toMatchObject({ collections: 1, profileSettings: true });

    const restoredList = await prisma.list.findFirstOrThrow({ where: { profileId: target.id, name: "Family night" } });
    const restored = await prisma.profileCollections.findUniqueOrThrow({ where: { profileId: target.id } });
    const sources = (restored.collections as { folders: { sources: { listId: string }[] }[] }[])[0]!.folders[0]!.sources;
    expect(sources[0]!.listId).toBe(restoredList.id);

    const profile = await prisma.profile.findUniqueOrThrow({ where: { id: target.id } });
    expect(profile).toMatchObject({ avatarId: "fetch:fox", isKidsProfile: true, maxRating: "PARENTAL_GUIDANCE", allowUnrated: false });
  });

  it("never make the account's last grown-up a kids profile, and still restore the rest (#980)", async () => {
    const source = await createProfile();
    const target = await createProfile();
    await prisma.profile.update({
      where: { id: source.id },
      data: { avatarId: "fetch:fox", isKidsProfile: true, maxRating: "PARENTAL_GUIDANCE", allowUnrated: false },
    });

    const response = await importInto(target.id, await exportFor(source.id));
    expect(response.summary).toMatchObject({ profileSettings: true });

    // Kids mode on the only grown-up would leave no one able to open
    // Settings; the tighter rating and the picture still come across.
    const profile = await prisma.profile.findUniqueOrThrow({ where: { id: target.id } });
    expect(profile).toMatchObject({ avatarId: "fetch:fox", isKidsProfile: false, maxRating: "PARENTAL_GUIDANCE", allowUnrated: false });
  });
});

describe("version 2 of the backup", () => {
  it("round-trips list descriptions and order, tags, dropped shows and the TV documents", async () => {
    const source = await seedLibrary("Ada");
    const comfort = await prisma.list.findFirstOrThrow({ where: { profileId: source.id, name: "Comfort films" } });
    await prisma.list.update({ where: { id: comfort.id }, data: { description: "Rainy Sundays" } });
    await prisma.listItem.create({ data: { listId: comfort.id, type: "movie", imdbId: GODFATHER, position: 0 } });
    await prisma.listItem.update({
      where: { listId_type_imdbId: { listId: comfort.id, type: "movie", imdbId: SHAWSHANK } },
      data: { position: 1 },
    });
    const tag = await prisma.tag.create({ data: { profileId: source.id, name: "cosy" } });
    await prisma.itemTag.create({ data: { tagId: tag.id, type: "movie", imdbId: SHAWSHANK } });
    await prisma.kV.create({
      data: { key: `dropped:series:${source.id}:${SOPRANOS}`, value: "true", updatedAt: new Date("2026-02-01T00:00:00Z") },
    });
    const tvSettings = { version: 1, features: { player_settings: { autoplay: { type: "boolean", value: false } } } };
    const now = new Date();
    await prisma.profileDocument.createMany({
      data: [
        { profileId: source.id, kind: "tv-settings", document: tvSettings, version: 4, updatedAt: now },
        {
          profileId: source.id,
          kind: "home-layout",
          document: { rows: [{ key: `list:${comfort.id}`, hidden: false }, { key: "builtin:continue_watching", hidden: true }] },
          version: 2,
          updatedAt: now,
        },
      ],
    });

    const exported = await exportFor(source.id);
    expect(exported.version).toBe(2);

    const target = await createProfile("Target");
    const { summary } = await importInto(target.id, exported);
    expect(summary).toMatchObject({ tags: 1, taggedItems: 1, droppedShows: 1, tvSettings: true, homeLayout: true });

    const restored = await prisma.list.findFirstOrThrow({
      where: { profileId: target.id, name: "Comfort films" },
      include: { items: { orderBy: { position: "asc" } } },
    });
    expect(restored.description).toBe("Rainy Sundays");
    expect(restored.items.map((item) => [item.imdbId, item.position])).toEqual([
      [GODFATHER, 0],
      [SHAWSHANK, 1],
    ]);

    const tags = await prisma.tag.findMany({ where: { profileId: target.id }, include: { items: true } });
    expect(tags.map((t) => [t.name, t.items.map((item) => item.imdbId)])).toEqual([["cosy", [SHAWSHANK]]]);

    const dropped = await prisma.kV.findUniqueOrThrow({ where: { key: `dropped:series:${target.id}:${SOPRANOS}` } });
    expect(dropped.updatedAt.toISOString()).toBe("2026-02-01T00:00:00.000Z");

    const documents = await prisma.profileDocument.findMany({ where: { profileId: target.id }, orderBy: { kind: "asc" } });
    expect(documents.map((doc) => [doc.kind, doc.version])).toEqual([
      ["home-layout", 1],
      ["tv-settings", 1],
    ]);
    expect(documents[1]!.document).toEqual(tvSettings);
    expect(documents[0]!.document).toEqual({
      rows: [{ key: `list:${restored.id}`, hidden: false }, { key: "builtin:continue_watching", hidden: true }],
    });

    // A second import changes nothing it already restored.
    const again = await importInto(target.id, exported);
    expect(again.summary).toMatchObject({ tags: 0, taggedItems: 0, droppedShows: 0, tvSettings: false, homeLayout: false, listItems: 0 });
  });

  it("still imports a version 1 file", async () => {
    const source = await seedLibrary("Ada");
    const exported = await exportFor(source.id);
    const v1 = {
      ...exported,
      version: 1,
      lists: exported.lists.map(({ id, name, kind, items }) => ({
        id,
        name,
        kind,
        items: items.map(({ type, imdbId, addedAt }) => ({ type, imdbId, addedAt })),
      })),
      tags: undefined,
      droppedShows: undefined,
      tvSettings: undefined,
      homeLayout: undefined,
    };

    const target = await createProfile("Target");
    await importInto(target.id, v1);

    expect(comparable(await exportFor(target.id))).toEqual(comparable(exported));
  });

  it("writes nothing when the import fails partway", async () => {
    const source = await seedLibrary("Ada");
    const exported = await exportFor(source.id);
    const target = await createProfile("Target");

    failure.ratings = true;
    try {
      profileId = target.id;
      const response = await app.inject({ method: "POST", url: "/import", payload: exported as object });
      expect(response.statusCode).toBe(500);
      expect(response.json()).toMatchObject({ code: "import_failed" });
    } finally {
      failure.ratings = false;
    }

    // Lists, their items and the watch events were all written before the
    // ratings, in the transaction that was rolled back.
    expect(await prisma.list.count({ where: { profileId: target.id, kind: "custom" } })).toBe(0);
    expect(await prisma.listItem.count({ where: { list: { profileId: target.id } } })).toBe(0);
    expect(await prisma.watchEvent.count({ where: { profileId: target.id } })).toBe(0);
    expect(await prisma.playbackProgress.count({ where: { profileId: target.id } })).toBe(0);
  });
});

describe("the account export and import (#1324)", () => {
  // The account routes work on the signed-in account's profiles, so these
  // requests carry a session for it, as the website's do.
  let accountApp: FastifyInstance;
  const session = { accountId: "" };

  beforeAll(async () => {
    const routes = (await import("./export.js")).default;
    accountApp = await buildIntApp(async (instance) => {
      instance.addHook("onRequest", async (request) => {
        request.auth = { kind: "session", sessionId: "s", accountId: session.accountId, isAdmin: false };
      });
      await instance.register(routes);
    });
  });

  const createAccount = (username: string) => prisma.account.create({ data: { username, passwordHash: "x" } });
  const profileIn = (accountId: string, name: string, data: { isKidsProfile?: boolean; pinHash?: string } = {}) =>
    prisma.profile.create({ data: { name, accountId, ...data } });
  const moveTo = (id: string, accountId: string) => prisma.profile.update({ where: { id }, data: { accountId } });

  /** A request as `actingId` within `accountId`, the way the website sends one. */
  const asAccount = (accountId: string, actingId: string) => {
    session.accountId = accountId;
    profileId = actingId;
    return { "x-profile-id": actingId };
  };

  type AccountFile = { kind: string; profiles: ExportPayload[]; skipped: { name: string }[] };

  const exportAccount = async (accountId: string, actingId: string): Promise<AccountFile> => {
    const response = await accountApp.inject({
      method: "GET",
      url: "/export/account",
      headers: asAccount(accountId, actingId),
    });
    expect(response.statusCode).toBe(200);
    return response.json();
  };

  it("exports every profile it can open and lists a locked PIN profile as skipped", async () => {
    const home = await createAccount("home");
    const elsewhere = await createAccount("elsewhere");
    const ada = await seedLibrary("Ada");
    await moveTo(ada.id, home.id);
    await profileIn(home.id, "Locked", { pinHash: "scrypt$not-entered" });
    await profileIn(elsewhere.id, "Not ours");

    const file = await exportAccount(home.id, ada.id);

    expect(file.kind).toBe("account");
    expect(file.profiles.map((entry) => entry.profile.name)).toEqual(["Ada"]);
    expect(file.skipped).toEqual([{ name: "Locked" }]);
    expect(comparable(file.profiles[0]!)).toEqual(comparable(await exportFor(ada.id)));
  });

  it("restores every profile into a fresh account through the review step", async () => {
    const home = await createAccount("home");
    const ada = await seedLibrary("Ada");
    await moveTo(ada.id, home.id);
    const kiddo = await profileIn(home.id, "Kiddo", { isKidsProfile: true });
    await prisma.rating.create({
      data: { profileId: kiddo.id, imdbId: GODFATHER, type: "movie", rating: 7, ratedAt: new Date("2026-06-01T00:00:00Z") },
    });
    const file = await exportAccount(home.id, ada.id);

    const fresh = await createAccount("fresh");
    const owner = await profileIn(fresh.id, "Owner");
    const headers = asAccount(fresh.id, owner.id);
    const preview = await accountApp.inject({ method: "POST", url: "/import/account/preview", headers, payload: file });
    expect(preview.statusCode).toBe(200);
    const { entries } = preview.json();
    expect(entries).toEqual([
      expect.objectContaining({ index: 0, name: "Ada", isKidsProfile: false, match: null, blocked: null }),
      expect.objectContaining({ index: 1, name: "Kiddo", isKidsProfile: true, match: null, blocked: null }),
    ]);

    const response = await accountApp.inject({
      method: "POST",
      url: "/import/account",
      headers,
      payload: {
        file,
        mapping: entries.map((entry: { index: number }) => ({ entryIndex: entry.index, targetProfileId: "new" })),
      },
    });
    expect(response.statusCode).toBe(200);
    const results = response.json().profiles;
    expect(results).toEqual([
      expect.objectContaining({ status: "imported", created: true, profileName: "Ada" }),
      expect.objectContaining({ status: "imported", created: true, profileName: "Kiddo" }),
    ]);

    const restoredAda = await prisma.profile.findUniqueOrThrow({ where: { id: results[0].profileId } });
    const restoredKiddo = await prisma.profile.findUniqueOrThrow({ where: { id: results[1].profileId } });
    expect(restoredAda).toMatchObject({ accountId: fresh.id, name: "Ada", isKidsProfile: false });
    // The kids flag travels with the profile it was made for.
    expect(restoredKiddo).toMatchObject({ accountId: fresh.id, name: "Kiddo", isKidsProfile: true });
    expect(comparable(await exportFor(restoredAda.id))).toEqual(comparable(file.profiles[0]!));
    expect(comparable(await exportFor(restoredKiddo.id))).toEqual(comparable(file.profiles[1]!));
  });

  it("merges into a profile of the same name and deletes nothing that was there", async () => {
    const home = await createAccount("home");
    const ada = await seedLibrary("Ada");
    await moveTo(ada.id, home.id);
    const file = await exportAccount(home.id, ada.id);

    const other = await createAccount("other");
    // Same name in another case: still a match.
    const existing = await profileIn(other.id, "ada");
    await prisma.rating.create({
      data: { profileId: existing.id, imdbId: "tt0050083", type: "movie", rating: 6, ratedAt: new Date("2026-06-01T00:00:00Z") },
    });
    await prisma.list.create({
      data: {
        profileId: existing.id,
        kind: "custom",
        name: "Mine",
        items: { create: [{ type: "movie", imdbId: "tt0050083", addedAt: new Date("2026-06-01T00:00:00Z") }] },
      },
    });
    const headers = asAccount(other.id, existing.id);

    const preview = await accountApp.inject({ method: "POST", url: "/import/account/preview", headers, payload: file });
    expect(preview.json().entries[0].match).toEqual({ id: existing.id, name: "ada" });

    const response = await accountApp.inject({
      method: "POST",
      url: "/import/account",
      headers,
      payload: { file, mapping: [{ entryIndex: 0, targetProfileId: existing.id }] },
    });
    expect(response.json().profiles[0]).toMatchObject({ status: "imported", created: false, profileId: existing.id });

    // What was there stays...
    expect(await prisma.rating.count({ where: { profileId: existing.id, imdbId: "tt0050083" } })).toBe(1);
    expect(await prisma.listItem.count({ where: { list: { profileId: existing.id, name: "Mine" } } })).toBe(1);
    // ...and the file's rows join it.
    expect(await prisma.rating.count({ where: { profileId: existing.id } })).toBe(3);
    expect(await prisma.watchEvent.count({ where: { profileId: existing.id } })).toBe(2);
    expect(await prisma.profile.count({ where: { accountId: other.id } })).toBe(1);
  });

  it("refuses to put a grown-up's entry into a kids profile, and writes nothing", async () => {
    const home = await createAccount("home");
    const ada = await seedLibrary("Ada");
    await moveTo(ada.id, home.id);
    const file = await exportAccount(home.id, ada.id);

    const other = await createAccount("other");
    const owner = await profileIn(other.id, "Owner");
    const kid = await profileIn(other.id, "Kid", { isKidsProfile: true });

    const response = await accountApp.inject({
      method: "POST",
      url: "/import/account",
      headers: asAccount(other.id, owner.id),
      payload: { file, mapping: [{ entryIndex: 0, targetProfileId: kid.id }] },
    });
    expect(response.statusCode).toBe(409);
    expect(response.json()).toMatchObject({ code: "kids_target" });
    expect(await prisma.watchEvent.count({ where: { profileId: kid.id } })).toBe(0);
    expect(await prisma.list.count({ where: { profileId: kid.id } })).toBe(0);
  });

  it("refuses a PIN profile that wasn't unlocked", async () => {
    const home = await createAccount("home");
    const owner = await profileIn(home.id, "Owner");
    const locked = await profileIn(home.id, "Locked", { pinHash: "scrypt$not-entered" });
    const file = await exportFor(owner.id);

    const response = await accountApp.inject({
      method: "POST",
      url: "/import/account",
      headers: asAccount(home.id, owner.id),
      payload: { file, mapping: [{ entryIndex: 0, targetProfileId: locked.id }] },
    });
    expect(response.statusCode).toBe(403);
    expect(response.json()).toMatchObject({ code: "pin_locked" });
  });

  it("takes a single-profile export as one entry", async () => {
    const source = await seedLibrary("Ada");
    const single = await exportFor(source.id);

    const home = await createAccount("home");
    const owner = await profileIn(home.id, "Owner");
    const headers = asAccount(home.id, owner.id);
    const preview = await accountApp.inject({ method: "POST", url: "/import/account/preview", headers, payload: single });
    expect(preview.json()).toMatchObject({ kind: "profile", entries: [{ index: 0, name: "Ada", match: null }] });

    const response = await accountApp.inject({
      method: "POST",
      url: "/import/account",
      headers,
      payload: { file: single, mapping: [{ entryIndex: 0, targetProfileId: owner.id }] },
    });
    expect(response.statusCode).toBe(200);
    expect(comparable(await exportFor(owner.id))).toEqual(comparable(single));
  });

  it("restores a kids profile's rules onto the profile it creates", async () => {
    const home = await createAccount("home");
    const owner = await profileIn(home.id, "Owner");
    const kiddo = await profileIn(home.id, "Kiddo", { isKidsProfile: true });
    await prisma.profile.update({
      where: { id: kiddo.id },
      data: {
        kidsRules: { approvedTitlesOnly: true, dailyMinutes: 60, approvedTitles: [{ ids: [GODFATHER], type: "movie", name: "The Godfather", poster: null, background: null }] },
        kidsRulesUpdatedAt: new Date("2026-11-01T00:00:00Z"),
      },
    });
    const file = await exportAccount(home.id, owner.id);

    const fresh = await createAccount("fresh");
    const freshOwner = await profileIn(fresh.id, "Owner");
    const response = await accountApp.inject({
      method: "POST",
      url: "/import/account",
      headers: asAccount(fresh.id, freshOwner.id),
      payload: { file, mapping: [{ entryIndex: 1, targetProfileId: "new" }] },
    });
    const [result] = response.json().profiles;
    expect(result).toMatchObject({ status: "imported", created: true, profileName: "Kiddo" });

    const restored = await prisma.profile.findUniqueOrThrow({ where: { id: result.profileId } });
    expect(restored.isKidsProfile).toBe(true);
    expect(restored.kidsRules).toMatchObject({
      approvedTitlesOnly: true,
      dailyMinutes: 60,
      approvedTitles: [expect.objectContaining({ ids: [GODFATHER], name: "The Godfather" })],
    });
  });

  it("leaves a name two profiles share unmatched", async () => {
    const home = await createAccount("home");
    const ada = await seedLibrary("Ada");
    await moveTo(ada.id, home.id);
    const file = await exportAccount(home.id, ada.id);

    const other = await createAccount("other");
    const upper = await profileIn(other.id, "Ada");
    await profileIn(other.id, "ada");
    const preview = await accountApp.inject({
      method: "POST",
      url: "/import/account/preview",
      headers: asAccount(other.id, upper.id),
      payload: file,
    });
    expect(preview.json().entries).toEqual([expect.objectContaining({ name: "Ada", match: null, blocked: "ambiguous" })]);
  });

  it("answers a retried entry with its first import instead of creating the profile again", async () => {
    const home = await createAccount("home");
    const ada = await seedLibrary("Ada");
    await moveTo(ada.id, home.id);
    const file = await exportAccount(home.id, ada.id);

    const fresh = await createAccount("fresh");
    const owner = await profileIn(fresh.id, "Owner");
    const headers = asAccount(fresh.id, owner.id);
    const payload = { file, mapping: [{ entryIndex: 0, targetProfileId: "new", importKey: "review-1-entry-0" }] };

    // Two at once, as a retry sent while the first is still running would be.
    const [first, second] = await Promise.all([
      accountApp.inject({ method: "POST", url: "/import/account", headers, payload }),
      accountApp.inject({ method: "POST", url: "/import/account", headers, payload }),
    ]);
    const results = [first.json().profiles[0], second.json().profiles[0]];
    expect(results.filter((row) => row.alreadyImported)).toHaveLength(1);
    expect(results[0].profileId).toBe(results[1].profileId);
    expect(results[0].summary).toEqual(results[1].summary);

    // And once more, after both have finished.
    const third = await accountApp.inject({ method: "POST", url: "/import/account", headers, payload });
    expect(third.json().profiles[0]).toMatchObject({ alreadyImported: true, profileId: results[0].profileId, created: true });

    expect(await prisma.profile.count({ where: { accountId: fresh.id, name: "Ada" } })).toBe(1);
    expect(await prisma.watchEvent.count({ where: { profileId: results[0].profileId } })).toBe(2);

    // Its profile deleted, the same key imports afresh rather than answering
    // with a profile that is gone.
    await prisma.profile.delete({ where: { id: results[0].profileId } });
    const again = await accountApp.inject({ method: "POST", url: "/import/account", headers, payload });
    expect(again.json().profiles[0]).toMatchObject({ status: "imported", created: true });
    expect(again.json().profiles[0]).not.toHaveProperty("alreadyImported");
    expect(again.json().profiles[0].profileId).not.toBe(results[0].profileId);
    expect(await prisma.profile.count({ where: { accountId: fresh.id, name: "Ada" } })).toBe(1);
    const replay = await accountApp.inject({ method: "POST", url: "/import/account", headers, payload });
    expect(replay.json().profiles[0]).toMatchObject({ alreadyImported: true, profileId: again.json().profiles[0].profileId });

    // A key is the account's own: another account's import with it starts afresh.
    const stranger = await createAccount("stranger");
    const strangerOwner = await profileIn(stranger.id, "Owner");
    const theirs = await accountApp.inject({
      method: "POST",
      url: "/import/account",
      headers: asAccount(stranger.id, strangerOwner.id),
      payload,
    });
    expect(theirs.json().profiles[0]).toMatchObject({ status: "imported", created: true });
    expect(theirs.json().profiles[0]).not.toHaveProperty("alreadyImported");
  });

  it("reviews a file of more than 50 profiles and restores it in batches", async () => {
    const entryFor = (name: string) => ({ version: 2, exportedAt: "2026-12-01T00:00:00.000Z", profile: { name }, lists: [] });
    const file = {
      kind: "account",
      version: 2,
      exportedAt: "2026-12-01T00:00:00.000Z",
      profiles: Array.from({ length: 55 }, (_, i) => entryFor(`Profile ${i}`)),
      skipped: [],
    };
    const home = await createAccount("home");
    const owner = await profileIn(home.id, "Owner");
    const headers = asAccount(home.id, owner.id);

    const preview = await accountApp.inject({ method: "POST", url: "/import/account/preview", headers, payload: file });
    expect(preview.statusCode).toBe(200);
    expect(preview.json()).toMatchObject({ maxEntriesPerImport: 50 });
    expect(preview.json().entries).toHaveLength(55);

    const mapping = file.profiles.map((_, i) => ({ entryIndex: i, targetProfileId: "new" }));
    for (const batch of [mapping.slice(0, 50), mapping.slice(50)]) {
      const response = await accountApp.inject({ method: "POST", url: "/import/account", headers, payload: { file, mapping: batch } });
      expect(response.statusCode).toBe(200);
    }
    expect(await prisma.profile.count({ where: { accountId: home.id } })).toBe(56);
  });

  it("creates a profile for the operator's API_TOKEN in the admin's account", async () => {
    const admin = await prisma.account.create({ data: { username: "admin", passwordHash: "x", isAdmin: true } });
    await profileIn(admin.id, "Owner");
    const routes = (await import("./export.js")).default;
    const operatorApp = await buildIntApp(async (instance) => {
      instance.addHook("onRequest", async (request) => {
        request.auth = { kind: "token" };
      });
      await instance.register(routes);
    });
    const response = await operatorApp.inject({
      method: "POST",
      url: "/import/account",
      payload: {
        file: { version: 2, exportedAt: "2026-12-01T00:00:00.000Z", profile: { name: "Robin" }, lists: [] },
        mapping: [{ entryIndex: 0, targetProfileId: "new" }],
      },
    });
    expect(response.json().profiles[0]).toMatchObject({ status: "imported", created: true });
    expect(await prisma.profile.count({ where: { accountId: admin.id, name: "Robin" } })).toBe(1);
  });
});
