import { beforeEach, describe, expect, it, vi } from "vitest";
import type { Attempt } from "../lib/attempt-lockout.js";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import type { AuthPrincipal } from "../lib/request-auth.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const SHARE_ID = "55555555-5555-4555-8555-555555555555";
const SHARER: AuthPrincipal = { kind: "session", sessionId: "s1", accountId: "sharer", isAdmin: false };
const FRIEND: AuthPrincipal = { kind: "session", sessionId: "s2", accountId: "friend", isAdmin: false };

const prismaMock = {
  $executeRaw: vi.fn(async () => 0),
  $transaction: vi.fn(),
  setupShare: {
    create: vi.fn(),
    count: vi.fn(),
    findMany: vi.fn(),
    findUnique: vi.fn(),
    updateMany: vi.fn(),
  },
  profile: { findUnique: vi.fn(), findFirst: vi.fn() },
  profileAddon: { findMany: vi.fn() },
  profileDocument: { findUnique: vi.fn() },
  profileCollections: { findUnique: vi.fn() },
  accountEvent: { create: vi.fn() },
};
prismaMock.$transaction.mockImplementation(async (run: (tx: typeof prismaMock) => Promise<unknown>) => run(prismaMock));
vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

let helpGrantOnly = false;
const ownedProfile = vi.fn<() => Promise<{ id: string } | null>>(async () => ({ id: PROFILE_ID }));
vi.mock("../lib/profile.js", () => ({
  resolveProfileParam: async (request: { profileId?: string; viaHelpGrantOnly?: boolean }) => {
    request.profileId = PROFILE_ID;
    request.viaHelpGrantOnly = helpGrantOnly;
  },
  findOwnedProfile: () => ownedProfile(),
  canUnlockProfile: (_request: unknown, profileId: string) => canUnlock(profileId),
}));
const canUnlock = vi.fn<(profileId: string) => Promise<boolean>>(async () => true);

const guardedFetch = vi.fn();
vi.mock("../lib/ssrf.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/ssrf.js")>()),
  guardedFetch: (...args: unknown[]) => guardedFetch(...args),
}));
vi.mock("../lib/integration-owner.js", () => ({ outboundScopeForOwner: async () => ({ allowPrivateNetwork: false }) }));

const STARTED: Attempt = { locked: false, countBefore: 0, startedLock: null };
const lockoutMock = {
  beginAttempt: vi.fn<(key: string) => Promise<Attempt>>(async () => STARTED),
  releaseAttempt: vi.fn(async () => undefined),
};
vi.mock("../lib/attempt-lockout.js", () => lockoutMock);

const buildApp = (auth?: AuthPrincipal): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./setup-shares.js"), {}, auth);

const KEYED = "https://torrents.example/realdebrid=SECRETKEY/manifest.json";
const PLAIN = "https://v3-cinemeta.strem.io/manifest.json";
const FETCH_OWN = "https://fetch.example/api/addon/stremio/abc/manifest.json";
const LIST_ID = "33333333-3333-4333-8333-333333333333";

/** A profile's Home folders: one row to share, one only the sharer's own list fills. */
const HOME_FOLDERS = [
  {
    id: "studios",
    title: "Studios",
    folders: [
      { id: "pixar", title: "Pixar", sources: [{ provider: "tmdb", tmdbSourceType: "COMPANY", tmdbId: 3 }] },
      { id: "anime", title: "Anime", sources: [{ provider: "addon", addonId: "x", type: "anime", catalogId: "top", addonUrl: KEYED }] },
      { id: "mine", title: "Watchlist", sources: [{ provider: "fetch", listId: LIST_ID }] },
    ],
  },
  { id: "lists", title: "My lists", folders: [{ id: "wl", title: "Watchlist", sources: [{ provider: "fetch", listId: LIST_ID }] }] },
];

/** A stored share for `snapshot`, encrypted the way the route stores it. */
const storedShare = async (snapshot: unknown, overrides: Record<string, unknown> = {}) => {
  const { SECRET_CONTEXT, encryptSecret } = await import("../lib/secret-box.js");
  return {
    id: SHARE_ID,
    codeHash: "hash",
    code: encryptSecret(SECRET_CONTEXT.setupShareCode, "ABCDEFGHJKMN"),
    accountId: "sharer",
    profileId: PROFILE_ID,
    label: "Sam",
    snapshot: encryptSecret(SECRET_CONTEXT.setupShareSnapshot, JSON.stringify(snapshot)),
    addonCount: 1,
    hasSettings: true,
    homeFolderCount: 0,
    createdAt: new Date("2026-12-09T12:00:00Z"),
    expiresAt: new Date(Date.now() + 86_400_000),
    revokedAt: null,
    ...overrides,
  };
};

beforeEach(() => {
  vi.clearAllMocks();
  ownedProfile.mockResolvedValue({ id: PROFILE_ID });
  prismaMock.profile.findUnique.mockResolvedValue({ name: "Sam", isKidsProfile: false, usesPrimaryAddons: false });
  prismaMock.profileAddon.findMany.mockResolvedValue([
    { id: "a-plain", name: "Cinemeta", manifestUrl: PLAIN, enabled: true },
    { id: "a-keyed", name: "Torrents", manifestUrl: KEYED, enabled: true },
    { id: "a-fetch", name: "Fetch", manifestUrl: FETCH_OWN, enabled: true },
  ]);
  prismaMock.profileDocument.findUnique.mockResolvedValue({ document: { version: 1 }, version: 3, updatedAt: new Date() });
  prismaMock.setupShare.count.mockResolvedValue(0);
  prismaMock.profileCollections.findUnique.mockResolvedValue({ collections: HOME_FOLDERS });
  canUnlock.mockResolvedValue(true);
});

describe("setup shares: the sharer", () => {
  it("offers the addons the TV runs, never Fetch's own", async () => {
    const app = await buildApp(SHARER);
    const response = await app.inject({ method: "GET", url: `/profiles/${PROFILE_ID}/setup-shares/candidates` });
    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual({
      addons: [
        { id: "a-plain", name: "Cinemeta", manifestUrl: PLAIN, enabled: true },
        { id: "a-keyed", name: "Torrents", manifestUrl: KEYED, enabled: true },
      ],
      addonsLocked: false,
      hasSettings: true,
      homeFolders: expect.any(Array),
    });
  });

  it("leaves out the main profile's addons while its PIN hasn't been passed", async () => {
    const PRIMARY = "22222222-2222-4222-8222-222222222222";
    prismaMock.profile.findUnique.mockResolvedValue({ accountId: "sharer", usesPrimaryAddons: true });
    prismaMock.profile.findFirst.mockResolvedValue({ id: PRIMARY });
    canUnlock.mockImplementation(async (profileId: string) => profileId !== PRIMARY);
    const app = await buildApp(SHARER);
    const response = await app.inject({ method: "GET", url: `/profiles/${PROFILE_ID}/setup-shares/candidates` });
    expect(response.json()).toEqual({ addons: [], addonsLocked: true, hasSettings: true, homeFolders: expect.any(Array) });
    expect(prismaMock.profileAddon.findMany).not.toHaveBeenCalled();
  });

  it("lists a locked profile's link without its code, so it can still be turned off", async () => {
    prismaMock.setupShare.findMany.mockResolvedValue([await storedShare({ addons: [], settings: { version: 1 } })]);
    canUnlock.mockResolvedValue(false);
    const app = await buildApp(SHARER);
    const response = await app.inject({ method: "GET", url: "/setup-shares" });
    const { shares } = response.json<{ shares: Record<string, unknown>[] }>();
    expect(shares).toHaveLength(1);
    expect(shares[0]).toMatchObject({ id: SHARE_ID, code: null, link: null });
  });

  it("stops at the open-link limit, counted with the new link", async () => {
    prismaMock.setupShare.count.mockResolvedValue(20);
    const app = await buildApp(SHARER);
    const response = await app.inject({
      method: "POST",
      url: `/profiles/${PROFILE_ID}/setup-shares`,
      payload: { addonIds: ["a-plain"], includeSettings: false },
    });
    expect(response.statusCode).toBe(409);
    expect(prismaMock.$executeRaw).toHaveBeenCalled();
    expect(prismaMock.setupShare.create).not.toHaveBeenCalled();
  });

  it("makes a link holding only the ticked addons, encrypted", async () => {
    prismaMock.setupShare.create.mockImplementation(async ({ data }: { data: Record<string, unknown> }) => ({
      id: SHARE_ID,
      createdAt: new Date(),
      revokedAt: null,
      ...data,
    }));
    const app = await buildApp(SHARER);

    const response = await app.inject({
      method: "POST",
      url: `/profiles/${PROFILE_ID}/setup-shares`,
      payload: { addonIds: ["a-plain", "a-fetch"], includeSettings: true },
    });

    expect(response.statusCode).toBe(201);
    const { share } = response.json<{ share: Record<string, unknown> }>();
    expect(share).toMatchObject({ label: "Sam", addonCount: 1, hasSettings: true });
    expect(share.code).toMatch(/^[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}$/);
    const [{ data }] = prismaMock.setupShare.create.mock.calls[0] as [{ data: Record<string, string> }];
    const { SECRET_CONTEXT, decryptSecret } = await import("../lib/secret-box.js");
    expect(JSON.parse(decryptSecret(SECRET_CONTEXT.setupShareSnapshot, data.snapshot!)!)).toEqual({
      addons: [{ name: "Cinemeta", manifestUrl: PLAIN }],
      settings: { version: 1 },
    });
    expect(prismaMock.accountEvent.create).toHaveBeenCalled();
  });

  it("shares settings without the ones that hold an address, which an unticked addon's key is in", async () => {
    prismaMock.setupShare.create.mockImplementation(async ({ data }: { data: Record<string, unknown> }) => ({
      id: SHARE_ID,
      createdAt: new Date(),
      revokedAt: null,
      ...data,
    }));
    const favourites = { type: "string_set", value: ["addon:https://addon.example/KEY123:tv:all|bbc1"] };
    const enabled = { type: "boolean", value: true };
    prismaMock.profileDocument.findUnique.mockResolvedValue({
      document: { version: 1, features: { live_tv_settings: { live_tv_enabled: enabled, live_tv_favourites: favourites } } },
      version: 2,
      updatedAt: new Date(),
    });
    const app = await buildApp(SHARER);
    const response = await app.inject({
      method: "POST",
      url: `/profiles/${PROFILE_ID}/setup-shares`,
      payload: { addonIds: [], includeSettings: true },
    });
    expect(response.statusCode).toBe(201);
    const [{ data }] = prismaMock.setupShare.create.mock.calls[0] as [{ data: Record<string, string> }];
    const { SECRET_CONTEXT, decryptSecret } = await import("../lib/secret-box.js");
    expect(JSON.parse(decryptSecret(SECRET_CONTEXT.setupShareSnapshot, data.snapshot!)!)).toEqual({
      addons: [],
      settings: { version: 1, features: { live_tv_settings: { live_tv_enabled: enabled } } },
    });
  });

  it("offers the Home folder rows that would still hold something", async () => {
    const app = await buildApp(SHARER);
    const response = await app.inject({ method: "GET", url: `/profiles/${PROFILE_ID}/setup-shares/candidates` });
    expect(response.json<{ homeFolders: unknown }>().homeFolders).toEqual([{ id: "studios", title: "Studios", folderCount: 2 }]);
  });

  it("makes a link of Home folders alone, without the sharer's lists or addon keys", async () => {
    prismaMock.setupShare.create.mockImplementation(async ({ data }: { data: Record<string, unknown> }) => ({
      id: SHARE_ID,
      createdAt: new Date(),
      revokedAt: null,
      ...data,
    }));
    const app = await buildApp(SHARER);
    const response = await app.inject({
      method: "POST",
      url: `/profiles/${PROFILE_ID}/setup-shares`,
      payload: { addonIds: [], includeSettings: false, homeFolderIds: ["studios", "lists"] },
    });
    expect(response.statusCode).toBe(201);
    expect(response.json<{ share: Record<string, unknown> }>().share).toMatchObject({ addonCount: 0, hasSettings: false, homeFolderCount: 1 });
    const [{ data }] = prismaMock.setupShare.create.mock.calls[0] as [{ data: Record<string, string> }];
    const { SECRET_CONTEXT, decryptSecret } = await import("../lib/secret-box.js");
    const snapshot = JSON.parse(decryptSecret(SECRET_CONTEXT.setupShareSnapshot, data.snapshot!)!);
    expect(snapshot.homeFolders).toEqual([
      {
        id: "studios",
        title: "Studios",
        folders: [
          { id: "pixar", title: "Pixar", sources: [{ provider: "tmdb", tmdbSourceType: "COMPANY", tmdbId: 3 }] },
          { id: "anime", title: "Anime", sources: [{ provider: "addon", addonId: "x", type: "anime", catalogId: "top" }] },
        ],
      },
    ]);
    expect(JSON.stringify(snapshot)).not.toContain("SECRETKEY");
  });

  it("keeps addon addresses in shared Home folders only when asked", async () => {
    prismaMock.setupShare.create.mockImplementation(async ({ data }: { data: Record<string, unknown> }) => ({
      id: SHARE_ID,
      createdAt: new Date(),
      revokedAt: null,
      ...data,
    }));
    const app = await buildApp(SHARER);
    await app.inject({
      method: "POST",
      url: `/profiles/${PROFILE_ID}/setup-shares`,
      payload: { addonIds: [], includeSettings: false, homeFolderIds: ["studios"], keepAddonUrls: true },
    });
    const [{ data }] = prismaMock.setupShare.create.mock.calls[0] as [{ data: Record<string, string> }];
    const { SECRET_CONTEXT, decryptSecret } = await import("../lib/secret-box.js");
    expect(decryptSecret(SECRET_CONTEXT.setupShareSnapshot, data.snapshot!)).toContain("SECRETKEY");
  });

  it("refuses a link of Home folder rows that would all be empty", async () => {
    const app = await buildApp(SHARER);
    const response = await app.inject({
      method: "POST",
      url: `/profiles/${PROFILE_ID}/setup-shares`,
      payload: { addonIds: [], includeSettings: false, homeFolderIds: ["lists"] },
    });
    expect(response.statusCode).toBe(400);
  });

  it("won't share a profile it was only let into to help, or a kids profile", async () => {
    ownedProfile.mockResolvedValue(null);
    let app = await buildApp(SHARER);
    let response = await app.inject({
      method: "POST",
      url: `/profiles/${PROFILE_ID}/setup-shares`,
      payload: { addonIds: ["a-plain"], includeSettings: false },
    });
    expect(response.statusCode).toBe(404);

    ownedProfile.mockResolvedValue({ id: PROFILE_ID });
    prismaMock.profile.findUnique.mockResolvedValue({ name: "Kid", isKidsProfile: true, usesPrimaryAddons: false });
    app = await buildApp(SHARER);
    response = await app.inject({
      method: "POST",
      url: `/profiles/${PROFILE_ID}/setup-shares`,
      payload: { addonIds: ["a-plain"], includeSettings: false },
    });
    expect(response.statusCode).toBe(403);
    expect(prismaMock.setupShare.create).not.toHaveBeenCalled();
  });

  it("won't show or share this account's locked profile when only a help session opened it", async () => {
    helpGrantOnly = true;
    try {
      const app = await buildApp({ kind: "session", sessionId: "s", accountId: "a", isAdmin: false });
      const response = await app.inject({ method: "GET", url: `/profiles/${PROFILE_ID}/setup-shares/candidates` });
      expect(response.statusCode).toBe(404);
      expect(prismaMock.profileAddon.findMany).not.toHaveBeenCalled();
    } finally {
      helpGrantOnly = false;
    }
  });

  it("refuses an empty link, and a TV or access token", async () => {
    let app = await buildApp(SHARER);
    let response = await app.inject({
      method: "POST",
      url: `/profiles/${PROFILE_ID}/setup-shares`,
      payload: { addonIds: [], includeSettings: false },
    });
    expect(response.statusCode).toBe(400);

    app = await buildApp({ kind: "device", deviceId: "d", accountId: "sharer" });
    response = await app.inject({ method: "GET", url: "/setup-shares" });
    expect(response.statusCode).toBe(403);
  });

  it("says what a malformed request is missing (#1434)", async () => {
    const app = await buildApp(SHARER);
    const create = await app.inject({
      method: "POST",
      url: `/profiles/${PROFILE_ID}/setup-shares`,
      payload: { addonIds: "all", includeSettings: true },
    });
    expect(create.statusCode).toBe(400);
    expect(create.json()).toEqual({ error: "addonIds must be an array" });

    const long = await app.inject({ method: "POST", url: "/setup-shares/open", payload: { link: "/".repeat(4_097) } });
    expect(long.statusCode).toBe(400);
    expect(long.json()).toEqual({ error: "link must be at most 4096 characters" });
    const open = await app.inject({ method: "POST", url: "/setup-shares/open", payload: {} });
    expect(open.statusCode).toBe(400);
    expect(open.json()).toEqual({ error: "link is required" });
  });

  it("turns a link off for its own account only", async () => {
    const app = await buildApp(SHARER);
    const response = await app.inject({ method: "DELETE", url: `/setup-shares/${SHARE_ID}` });
    expect(response.statusCode).toBe(204);
    expect(prismaMock.setupShare.updateMany).toHaveBeenCalledWith({
      where: { id: SHARE_ID, accountId: "sharer", revokedAt: null },
      data: { revokedAt: expect.any(Date) },
    });
  });
});

describe("setup shares: the friend", () => {
  it("answers the public route with the snapshot, and 404 for anything wrong", async () => {
    prismaMock.setupShare.findUnique.mockResolvedValueOnce(
      await storedShare({ addons: [{ name: "Cinemeta", manifestUrl: PLAIN }], settings: null })
    );
    const app = await buildApp(undefined);
    let response = await app.inject({ method: "GET", url: "/shared/setups/ABCD-EFGH-JKMN" });
    expect(response.statusCode).toBe(200);
    expect(response.json()).toMatchObject({ label: "Sam", addons: [{ name: "Cinemeta" }], settings: null });
    expect(response.headers["cache-control"]).toBe("no-store");

    prismaMock.setupShare.findUnique.mockResolvedValueOnce(
      await storedShare({ addons: [], settings: null }, { revokedAt: new Date() })
    );
    response = await app.inject({ method: "GET", url: "/shared/setups/ABCD-EFGH-JKMN" });
    expect(response.statusCode).toBe(404);
  });

  it("opens a code made on this website without asking anywhere else", async () => {
    prismaMock.setupShare.findUnique.mockResolvedValue(
      await storedShare({ addons: [{ name: "Cinemeta", manifestUrl: PLAIN }], settings: { version: 1 } })
    );
    const app = await buildApp(FRIEND);
    const response = await app.inject({ method: "POST", url: "/setup-shares/open", payload: { link: "abcd efgh jkmn" } });
    expect(response.statusCode).toBe(200);
    expect(response.json()).toMatchObject({
      share: { label: "Sam", fromThisWebsite: true, addons: [{ name: "Cinemeta", manifestUrl: PLAIN }], settings: { version: 1 } },
    });
    expect(guardedFetch).not.toHaveBeenCalled();
  });

  it("asks the other website's API for a link made there", async () => {
    guardedFetch.mockResolvedValue(
      new Response(
        JSON.stringify({
          label: "Sam",
          expiresAt: "2026-12-16T00:00:00.000Z",
          addons: [{ name: "Cinemeta", manifestUrl: PLAIN }],
          settings: null,
        }),
        { status: 200 }
      )
    );
    const app = await buildApp(FRIEND);
    const response = await app.inject({
      method: "POST",
      url: "/setup-shares/open",
      payload: { link: "https://sam.example/shared/setup/ABCD-EFGH-JKMN?api=https%3A%2F%2Fapi.sam.example" },
    });
    expect(response.statusCode).toBe(200);
    expect(guardedFetch).toHaveBeenCalledWith(
      "https://api.sam.example/shared/setups/ABCD-EFGH-JKMN",
      { allowPrivateNetwork: false },
      expect.anything()
    );
    expect(response.json()).toMatchObject({ share: { fromThisWebsite: false, addons: [{ name: "Cinemeta" }] } });
  });

  it("serves a link's Home folders as the bare array a TV imports", async () => {
    const rows = [{ id: "studios", title: "Studios", folders: [{ id: "pixar", title: "Pixar", sources: [{ provider: "tmdb", tmdbSourceType: "COMPANY", tmdbId: 3 }] }] }];
    prismaMock.setupShare.findUnique.mockResolvedValueOnce(await storedShare({ addons: [], settings: null, homeFolders: rows }));
    const app = await buildApp(undefined);
    let response = await app.inject({ method: "GET", url: "/shared/setups/ABCD-EFGH-JKMN/home-folders.json" });
    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual(rows);

    // A link of addons only has none to give.
    prismaMock.setupShare.findUnique.mockResolvedValueOnce(await storedShare({ addons: [], settings: { version: 1 } }));
    response = await app.inject({ method: "GET", url: "/shared/setups/ABCD-EFGH-JKMN/home-folders.json" });
    expect(response.statusCode).toBe(404);
  });

  it("passes Home folders on when a link is opened, and none for an older one", async () => {
    const rows = [{ id: "studios", title: "Studios", folders: [{ id: "pixar", title: "Pixar", sources: [{ provider: "tmdb", tmdbSourceType: "COMPANY", tmdbId: 3 }] }] }];
    prismaMock.setupShare.findUnique.mockResolvedValueOnce(await storedShare({ addons: [], settings: null, homeFolders: rows }));
    const app = await buildApp(FRIEND);
    let response = await app.inject({ method: "POST", url: "/setup-shares/open", payload: { link: "ABCD-EFGH-JKMN" } });
    expect(response.json()).toMatchObject({ share: { homeFolders: rows } });

    prismaMock.setupShare.findUnique.mockResolvedValueOnce(await storedShare({ addons: [], settings: { version: 1 } }));
    response = await app.inject({ method: "POST", url: "/setup-shares/open", payload: { link: "ABCD-EFGH-JKMN" } });
    expect(response.json()).toMatchObject({ share: { homeFolders: [] } });
  });

  it("drops another website's lists from the Home folders it sends", async () => {
    guardedFetch.mockResolvedValue(
      new Response(
        JSON.stringify({ label: "Sam", expiresAt: "2026-12-16T00:00:00.000Z", addons: [], settings: null, homeFolders: HOME_FOLDERS }),
        { status: 200 }
      )
    );
    const app = await buildApp(FRIEND);
    const response = await app.inject({
      method: "POST",
      url: "/setup-shares/open",
      payload: { link: "https://sam.example/shared/setup/ABCD-EFGH-JKMN" },
    });
    const { share } = response.json<{ share: { homeFolders: { id: string; folders: { id: string }[] }[] } }>();
    expect(share.homeFolders.map((row) => row.id)).toEqual(["studios"]);
    expect(share.homeFolders[0]!.folders.map((folder) => folder.id)).toEqual(["pixar", "anime"]);
  });

  it("counts a wrong code toward the lockout", async () => {
    prismaMock.setupShare.findUnique.mockResolvedValue(null);
    const app = await buildApp(FRIEND);
    const response = await app.inject({ method: "POST", url: "/setup-shares/open", payload: { link: "ABCD-EFGH-JKMN" } });
    expect(response.statusCode).toBe(404);
    expect(lockoutMock.beginAttempt).toHaveBeenCalledWith("setupcodeattempts:friend");
    expect(lockoutMock.releaseAttempt).not.toHaveBeenCalled();
  });

  it("says plainly when the other website doesn't answer", async () => {
    guardedFetch.mockRejectedValue(new Error("ECONNREFUSED"));
    const app = await buildApp(FRIEND);
    const response = await app.inject({
      method: "POST",
      url: "/setup-shares/open",
      payload: { link: "https://sam.example/shared/setup/ABCD-EFGH-JKMN" },
    });
    expect(response.statusCode).toBe(502);
  });
});
