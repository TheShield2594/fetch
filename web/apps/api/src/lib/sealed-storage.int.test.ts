import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance, FastifyPluginAsync } from "fastify";
import { Prisma } from "@prisma/client";
import { profileCollectionsRoutes } from "../routes/collections.js";
import profileDocumentsRoutes from "../routes/profile-documents.js";
import { buildProfileExport } from "./export/profile-export.js";
import { prisma } from "./prisma.js";
import { encryptStoredSecrets, forgetUnreadableDocuments } from "./secret-migration.js";
import { rotateStoredSecrets } from "./secret-rotation.js";
import { SECRET_CONTEXT, encryptSecretUnder } from "./secret-box.js";
import { buildIntApp, createProfile } from "./test-fixtures/int-db.js";

// TV settings and Home folders as they sit in the database, where every other
// credential is encrypted: what is written, what an older row becomes, and
// what happens when the key they were sealed with is gone.

const KEY = "GUIDEKEY99";
const SETTINGS = {
  version: 1,
  features: {
    live_tv_settings: { epg: { type: "string", value: `http://guide.example/xmltv.php?username=me&password=${KEY}` } },
    layout_settings: { selected_layout: { type: "string", value: "MODERN" } },
  },
};
const COLLECTIONS = [
  {
    id: "c1",
    title: "Mine",
    folders: [
      { id: "f1", title: "Films", sources: [{ provider: "addon", addonId: "a", addonUrl: `https://addon.example/${KEY}/manifest.json`, type: "movie", catalogId: "top" }] },
    ],
  },
];

const routes: FastifyPluginAsync = async (scope) => {
  await scope.register(profileDocumentsRoutes);
  await scope.register(profileCollectionsRoutes);
};
let app: FastifyInstance;
beforeAll(async () => {
  app = await buildIntApp(routes);
});
beforeEach(() => vi.stubEnv("API_TOKEN", "t".repeat(64)));
afterEach(() => vi.unstubAllEnvs());

const logger = { info: vi.fn(), warn: vi.fn(), error: vi.fn() } as never;
const settingsUrl = (id: string) => `/profiles/${id}/settings/tv`;
const collectionsUrl = (id: string) => `/profiles/${id}/collections`;
const get = (url: string) => app.inject({ method: "GET", url });

/** Everything the two tables hold, as a copy of the database would show it. */
const stored = async (): Promise<string> =>
  JSON.stringify([await prisma.profileDocument.findMany(), await prisma.profileCollections.findMany()]);

const save = async (id: string) => {
  const settings = await app.inject({ method: "PUT", url: settingsUrl(id), headers: { "if-match": '"0"' }, payload: { settings: SETTINGS } });
  expect(settings.statusCode).toBe(200);
  const collections = await app.inject({ method: "PUT", url: collectionsUrl(id), headers: { "if-match": '"0"' }, payload: { collections: COLLECTIONS } });
  expect(collections.statusCode).toBe(200);
};

/** Rows as they were stored before they were sealed. */
const saveInTheClear = async (profileId: string) => {
  await prisma.profileDocument.create({ data: { profileId, kind: "tv-settings", document: SETTINGS, version: 7, updatedAt: new Date() } });
  await prisma.profileCollections.create({ data: { profileId, collections: COLLECTIONS, version: 4, updatedAt: new Date() } });
};

/** Rows sealed with a key this server doesn't have. */
const saveUnderALostKey = async (profileId: string) => {
  const lost = (context: string, document: unknown) => ({ sealed: encryptSecretUnder("x".repeat(64), context, JSON.stringify(document)) });
  await prisma.profileDocument.create({
    data: { profileId, kind: "tv-settings", document: lost(SECRET_CONTEXT.profileTvSettings, SETTINGS), version: 7, updatedAt: new Date() },
  });
  await prisma.profileCollections.create({ data: { profileId, collections: lost(SECRET_CONTEXT.profileCollections, COLLECTIONS), version: 4, updatedAt: new Date() } });
};

describe("TV settings and Home folders at rest", () => {
  it("are stored encrypted and read back as saved", async () => {
    const { id } = await createProfile();
    await save(id);

    const inDatabase = await stored();
    expect(inDatabase).not.toContain(KEY);
    expect(inDatabase).not.toContain("MODERN");
    expect((await get(settingsUrl(id))).json()).toMatchObject({ settings: SETTINGS, version: 1 });
    expect(JSON.stringify((await get(collectionsUrl(id))).json().collections)).toContain(KEY);
  });

  it("are encrypted at startup when they were saved in the clear, without moving their versions", async () => {
    const { id } = await createProfile();
    await saveInTheClear(id);
    // Readable before the pass has run, too.
    expect((await get(settingsUrl(id))).json()).toMatchObject({ settings: SETTINGS, version: 7 });

    expect(await encryptStoredSecrets(logger)).toEqual({ encrypted: 2, unreadable: [] });

    expect(await stored()).not.toContain(KEY);
    expect((await get(settingsUrl(id))).json()).toMatchObject({ settings: SETTINGS, version: 7 });
    expect((await get(collectionsUrl(id))).json()).toMatchObject({ version: 4 });
    expect((await encryptStoredSecrets(logger)).encrypted).toBe(0);
  });

  it("move to a new key with the rest", async () => {
    const { id } = await createProfile();
    await save(id);
    const next = "n".repeat(64);

    await rotateStoredSecrets(process.env.API_TOKEN!, next);
    expect((await get(settingsUrl(id))).statusCode).toBe(503);

    vi.stubEnv("API_TOKEN", next);
    expect((await get(settingsUrl(id))).json()).toMatchObject({ settings: SETTINGS, version: 1 });
    expect(JSON.stringify((await get(collectionsUrl(id))).json().collections)).toContain(KEY);
  });
});

describe("when the key they were sealed with is gone", () => {
  it("says so rather than answering that there are none, and won't be saved over", async () => {
    const { id } = await createProfile();
    await saveUnderALostKey(id);

    for (const url of [settingsUrl(id), collectionsUrl(id)]) {
      const response = await get(url);
      expect(response.statusCode).toBe(503);
      expect(response.json().code).toBe("document_unreadable");
    }
    const before = await stored();
    const overwrite = await app.inject({ method: "PUT", url: settingsUrl(id), headers: { "if-match": '"0"' }, payload: { settings: { version: 1 } } });
    expect(overwrite.statusCode).toBe(412);
    expect(await stored()).toBe(before);
    expect((await encryptStoredSecrets(logger)).unreadable).toEqual(["A profile's TV settings", "A profile's Home folders"]);
  });

  it("leaves them out of a backup and says which", async () => {
    const { id } = await createProfile();
    await saveUnderALostKey(id);
    const backup = await buildProfileExport(id);
    expect(backup).toMatchObject({ tvSettings: null, collections: [], unreadable: ["tvSettings", "collections"] });
  });

  it("forget-unreadable clears those and only those, so a TV can save its own again", async () => {
    const lost = await createProfile();
    const kept = await createProfile();
    await saveUnderALostKey(lost.id);
    await save(kept.id);

    expect(await forgetUnreadableDocuments()).toEqual({ settings: 1, collections: 1 });

    expect((await get(settingsUrl(lost.id))).json()).toMatchObject({ version: 0, updatedAt: null });
    expect((await get(settingsUrl(kept.id))).json()).toMatchObject({ settings: SETTINGS, version: 1 });
    await save(lost.id);
  });
});

describe("a backup file", () => {
  it("holds no address from the TV settings or the Home folders", async () => {
    const { id } = await createProfile();
    await save(id);
    const backup = await buildProfileExport(id);
    const text = JSON.stringify(backup);
    expect(text).not.toContain(KEY);
    expect(text).toContain("MODERN");
    expect(text).toContain('"catalogId":"top"');
  });
});

describe("pictures kept with approved titles", () => {
  it("lose an address that isn't a public artwork host's at startup, and nothing else", async () => {
    const { id } = await createProfile();
    const poster = "https://image.tmdb.org/t/p/w500/a.jpg";
    const title = (extra: object) => ({ ids: ["tt0111161"], type: "movie", name: "A film", ...extra });
    await prisma.profile.update({
      where: { id },
      data: { kidsRules: { hardStop: true, approvedTitles: [title({ poster: `https://posters.example/${KEY}/a.jpg`, background: poster }), title({ poster })] } },
    });

    await encryptStoredSecrets(logger);

    const row = await prisma.profile.findUniqueOrThrow({ where: { id } });
    expect(row.kidsRules).toEqual({
      hardStop: true,
      approvedTitles: [title({ poster: null, background: poster }), title({ poster })],
    });
    expect(await prisma.profile.count({ where: { kidsRules: { equals: Prisma.DbNull } } })).toBe(0);
  });
});
