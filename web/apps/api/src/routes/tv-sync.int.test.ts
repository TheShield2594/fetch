import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance, FastifyPluginAsync } from "fastify";
import { prisma } from "../lib/prisma.js";
import { SECRET_CONTEXT, decryptSecret, encryptSecret, secretLookupKey } from "../lib/secret-box.js";
import { buildIntApp, createProfile } from "../lib/test-fixtures/int-db.js";
import profileAddonsRoutes from "./profile-addons.js";
import profileDocumentsRoutes from "./profile-documents.js";
import syncOverviewRoutes from "./sync-overview.js";

// What the mocked route tests can't see: the new tables as the migration
// creates them, the conditional write racing itself for real, and the cascade
// from a deleted profile.

// IP literals, so no DNS is consulted; every fetch fails, so the manifest the
// caller supplies is what gets stored.
const ADDON_A = "http://10.0.0.5:7000/secret-config/manifest.json";
const ADDON_B = "http://10.0.0.6:7000/manifest.json";

const MANIFEST_A = {
  id: "com.example.a",
  name: "Addon A",
  version: "1.0.0",
  resources: ["catalog"],
  catalogs: [{ type: "movie", id: "top", name: "Top movies" }],
};

const bothRoutes: FastifyPluginAsync = async (app) => {
  await app.register(profileAddonsRoutes);
  await app.register(profileDocumentsRoutes);
  await app.register(syncOverviewRoutes);
};

let app: FastifyInstance;

beforeAll(async () => {
  app = await buildIntApp(bothRoutes);
});

beforeEach(() => {
  vi.stubGlobal("fetch", vi.fn(async () => {
    throw new TypeError("fetch failed");
  }));
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("versioned profile documents", () => {
  it("lets exactly one of two racing first writes win", async () => {
    const { id } = await createProfile();
    const put = (value: string) =>
      app.inject({
        method: "PUT",
        url: `/profiles/${id}/settings/tv`,
        headers: { "if-match": '"0"' },
        payload: { settings: { version: 1, features: { player_settings: { k: { type: "string", value } } } } },
      });

    const results = await Promise.all([put("first"), put("second")]);
    expect(results.map((r) => r.statusCode).sort()).toEqual([200, 412]);

    const stored = await prisma.profileDocument.findUnique({ where: { profileId_kind: { profileId: id, kind: "tv-settings" } } });
    expect(stored?.version).toBe(1);
  });

  it("moves forward only from the current version", async () => {
    const { id } = await createProfile();
    const put = (ifMatch: string) =>
      app.inject({
        method: "PUT",
        url: `/profiles/${id}/settings/tv`,
        headers: { "if-match": ifMatch },
        payload: { settings: { version: 1 } },
      });

    expect((await put('"0"')).json().version).toBe(1);
    expect((await put('"1"')).json().version).toBe(2);
    const stale = await put('"1"');
    expect(stale.statusCode).toBe(412);
    expect(stale.json().version).toBe(2);
  });
});

describe("addons and the Home layout", () => {
  it("keeps the TV's list in order, even addons this server can't reach", async () => {
    const { id } = await createProfile();
    const response = await app.inject({
      method: "PUT",
      url: `/profiles/${id}/addons`,
      payload: {
        addons: [
          { manifestUrl: ADDON_B, name: "Addon B", enabled: false },
          { manifestUrl: ADDON_A, manifest: MANIFEST_A },
        ],
      },
    });
    expect(response.statusCode).toBe(200);
    expect(response.json().addons.map((a: { name: string; reachable: boolean; enabled: boolean }) => [a.name, a.reachable, a.enabled])).toEqual([
      ["Addon B", false, false],
      ["Addon A", true, true],
    ]);
  });

  it("drops a removed addon's rows from the stored layout and keeps the rest of the order", async () => {
    const { id } = await createProfile();
    const list = await prisma.list.create({ data: { profileId: id, kind: "custom", name: "Friday films" } });
    const add = await app.inject({
      method: "POST",
      url: `/profiles/${id}/addons`,
      payload: { manifestUrl: ADDON_A, manifest: MANIFEST_A },
    });
    expect(add.statusCode).toBe(201);
    const addonId = add.json().addon.id as string;

    const layout = await app.inject({ method: "GET", url: `/profiles/${id}/home-layout` });
    const keys = layout.json().rows.map((row: { key: string }) => row.key);
    expect(keys).toEqual([
      "builtin:continue_watching",
      "builtin:live_now",
      "builtin:watchlist",
      "builtin:new_episodes",
      "addon:com.example.a:movie:top",
      `list:${list.id}`,
    ]);

    const saved = await app.inject({
      method: "PUT",
      url: `/profiles/${id}/home-layout`,
      headers: { "if-match": '"0"' },
      payload: {
        rows: [
          { key: `list:${list.id}`, hidden: false },
          { key: "addon:com.example.a:movie:top", hidden: false },
          { key: "builtin:continue_watching", hidden: true },
        ],
      },
    });
    expect(saved.statusCode).toBe(200);

    expect((await app.inject({ method: "DELETE", url: `/profiles/${id}/addons/${addonId}` })).statusCode).toBe(204);

    const stored = await prisma.profileDocument.findUnique({ where: { profileId_kind: { profileId: id, kind: "home-layout" } } });
    expect(stored?.version).toBe(2);
    expect(stored?.document).toEqual({
      rows: [
        { key: `list:${list.id}`, hidden: false },
        { key: "builtin:continue_watching", hidden: true },
      ],
    });
  });

  it("goes with the profile when it is deleted", async () => {
    const { id } = await createProfile();
    await app.inject({ method: "POST", url: `/profiles/${id}/addons`, payload: { manifestUrl: ADDON_A, manifest: MANIFEST_A } });
    await app.inject({
      method: "PUT",
      url: `/profiles/${id}/settings/tv`,
      headers: { "if-match": '"0"' },
      payload: { settings: { version: 1 } },
    });

    await prisma.profile.delete({ where: { id } });

    expect(await prisma.profileAddon.count({ where: { profileId: id } })).toBe(0);
    expect(await prisma.profileDocument.count({ where: { profileId: id } })).toBe(0);
  });

  it("refuses the same addon twice through the database's own constraint", async () => {
    // The URL column holds ciphertext that differs on every write, so the
    // constraint is on the URL's lookup key.
    const { id } = await createProfile();
    const stored = () => ({
      manifestUrl: encryptSecret(SECRET_CONTEXT.profileAddonManifestUrl, ADDON_A),
      manifestUrlKey: secretLookupKey(SECRET_CONTEXT.profileAddonManifestUrl, ADDON_A),
    });
    await prisma.profileAddon.create({ data: { profileId: id, ...stored(), position: 0, name: "A" } });
    await expect(
      prisma.profileAddon.create({ data: { profileId: id, ...stored(), position: 1, name: "A again" } })
    ).rejects.toMatchObject({ code: "P2002" });
  });

  it("keeps the manifest URL out of the database in the clear", async () => {
    const original = process.env.API_TOKEN;
    process.env.API_TOKEN = "tv-sync-int-token-".padEnd(48, "k");
    try {
      const { id } = await createProfile();
      const add = await app.inject({
        method: "POST",
        url: `/profiles/${id}/addons`,
        payload: { manifestUrl: ADDON_A, manifest: MANIFEST_A },
      });
      expect(add.json().addon.manifestUrl).toBe(ADDON_A);

      const [row] = await prisma.profileAddon.findMany({ where: { profileId: id } });
      expect(row?.manifestUrl).not.toBe(ADDON_A);
      expect(decryptSecret(SECRET_CONTEXT.profileAddonManifestUrl, row!.manifestUrl)).toBe(ADDON_A);
    } finally {
      if (original === undefined) delete process.env.API_TOKEN;
      else process.env.API_TOKEN = original;
    }
  });
});

// A device's whole-list replace names the version it last read, so one that hasn't pulled can't
// drop an addon added somewhere else since (#1522).
describe("a whole-list addon replace at a version", () => {
  const replace = (id: string, ifMatch: string, addons: { manifestUrl: string; manifest?: unknown }[]) =>
    app.inject({ method: "PUT", url: `/profiles/${id}/addons`, headers: { "if-match": ifMatch }, payload: { addons } });

  it("is refused once the list has moved on, and the addon added meanwhile stays", async () => {
    const { id } = await createProfile();
    const first = await replace(id, '"0"', [{ manifestUrl: ADDON_A, manifest: MANIFEST_A }]);
    expect(first.statusCode).toBe(200);
    expect(first.json().version).toBe(1);

    // The website adds an addon: the version moves on.
    const added = await app.inject({
      method: "POST",
      url: `/profiles/${id}/addons`,
      payload: { manifestUrl: ADDON_B, manifest: { ...MANIFEST_A, id: "com.example.b", name: "Addon B" } },
    });
    expect(added.statusCode).toBeLessThan(300);

    const stale = await replace(id, '"1"', []);
    expect(stale.statusCode).toBe(412);
    expect(stale.json().version).toBe(2);
    expect(stale.json().addons).toHaveLength(2);
    expect(await prisma.profileAddon.count({ where: { profileId: id } })).toBe(2);
  });

  it("lets exactly one of two devices that read the same version replace the list", async () => {
    const { id } = await createProfile();
    await replace(id, '"0"', [{ manifestUrl: ADDON_A, manifest: MANIFEST_A }]);

    const results = await Promise.all([replace(id, '"1"', []), replace(id, '"1"', [{ manifestUrl: ADDON_A }])]);

    expect(results.map((r) => r.statusCode).sort()).toEqual([200, 412]);
    const marker = await prisma.profileDocument.findUnique({ where: { profileId_kind: { profileId: id, kind: "addon-list" } } });
    expect(marker?.version).toBe(2);
  });
});

describe("the device sync report", () => {
  it("is stored on the device and shown in the overview", async () => {
    const device = await prisma.device.create({ data: { name: "Living room", tokenHash: "hash-for-test" } });
    // The real gate sets this from the device's token; an onRequest hook can't be
    // added to the shared app after it started, so the route is called on a
    // dedicated instance carrying the same plugin.
    const deviceApp = await buildIntApp(async (instance) => {
      instance.addHook("onRequest", async (request) => {
        request.deviceId = device.id;
      });
      await instance.register(syncOverviewRoutes);
    });

    const failed = await deviceApp.inject({
      method: "PUT",
      url: "/devices/me/report",
      payload: { appVersion: "1.4.0", flavor: "full", ok: false, error: "Couldn't reach the website" },
    });
    expect(failed.statusCode).toBe(204);

    const overview = await app.inject({ method: "GET", url: "/sync/overview" });
    expect(overview.json().devices).toEqual([
      expect.objectContaining({
        name: "Living room",
        appVersion: "1.4.0",
        flavor: "full",
        lastSyncOk: false,
        lastSyncError: "Couldn't reach the website",
      }),
    ]);

    await deviceApp.inject({ method: "PUT", url: "/devices/me/report", payload: { ok: true } });
    const stored = await prisma.device.findUniqueOrThrow({ where: { id: device.id } });
    expect(stored).toMatchObject({ lastSyncOk: true, lastSyncError: null, appVersion: "1.4.0" });
  });
});
