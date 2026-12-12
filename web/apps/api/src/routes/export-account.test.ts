import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import { MAX_IMPORT_ROWS } from "../lib/import-validation.js";

// The mocks the export route tests share (lib/test-fixtures/export-route-mocks.ts),
// loaded once through vi.hoisted so the factories below and the tests hold the
// same instances.
const {
  playbackLibMock,
  prismaMock,
  profileCreateMock,
  profileLibMock,
  profileModuleMock,
  resetMocks,
  seriesProgressLibMock,
  transactionLog,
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

describe("export routes: whole account", () => {
  beforeEach(() => {
    resetMocks();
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
