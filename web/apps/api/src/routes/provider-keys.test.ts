import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import type { AuthPrincipal } from "../lib/request-auth.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const UPDATED_AT = new Date("2026-11-29T12:00:00Z");
const KEYS = { tmdb_api_key: "tmdb-key-value", mdblist_api_key: "mdblist-key-value" };

const prismaMock = {
  profileDocument: { findUnique: vi.fn(), create: vi.fn(), updateMany: vi.fn() },
};

vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

vi.mock("../lib/profile.js", () => ({
  resolveProfileParam: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
  refuseHelpGrant: async () => undefined,
}));

const DEVICE: AuthPrincipal = { kind: "device", deviceId: "d1", accountId: "a1" };

const buildApp = (auth: AuthPrincipal = DEVICE): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./profile-documents.js"), {}, auth);

const url = `/profiles/${PROFILE_ID}/provider-keys`;

describe("provider keys", () => {
  const originalKey = process.env.FETCH_SECRET_KEY;

  beforeEach(() => {
    vi.clearAllMocks();
    process.env.FETCH_SECRET_KEY = "k".repeat(64);
    prismaMock.profileDocument.findUnique.mockResolvedValue(null);
    prismaMock.profileDocument.create.mockImplementation(async ({ data }: { data: { document: unknown } }) => ({
      document: data.document,
      version: 1,
      updatedAt: UPDATED_AT,
    }));
  });

  afterEach(() => {
    if (originalKey === undefined) delete process.env.FETCH_SECRET_KEY;
    else process.env.FETCH_SECRET_KEY = originalKey;
  });

  it("reads version 0 and no keys when nothing is stored", async () => {
    const app = await buildApp();
    const response = await app.inject({ method: "GET", url });
    expect(response.statusCode).toBe(200);
    expect(response.headers.etag).toBe('"0"');
    expect(response.headers["cache-control"]).toBe("no-store");
    expect(response.json()).toEqual({ keys: {}, readable: true, version: 0, updatedAt: null });
  });

  it("stores the keys encrypted and gives them back to a device", async () => {
    const app = await buildApp();
    const saved = await app.inject({ method: "PUT", url, headers: { "if-match": '"0"' }, payload: { keys: KEYS } });
    expect(saved.statusCode).toBe(200);
    expect(saved.json()).toEqual({ keys: KEYS, readable: true, version: 1, updatedAt: UPDATED_AT.toISOString() });

    const stored = prismaMock.profileDocument.create.mock.calls[0]![0].data;
    expect(stored.kind).toBe("provider-keys");
    expect(Object.keys(stored.document)).toEqual(["sealed"]);
    expect(stored.document.sealed).toMatch(/^cgy1\./);
    expect(JSON.stringify(stored.document)).not.toContain("tmdb-key-value");
    expect(JSON.stringify(stored.document)).not.toContain("tmdb_api_key");

    prismaMock.profileDocument.findUnique.mockResolvedValue({ document: stored.document, version: 1, updatedAt: UPDATED_AT });
    const read = await app.inject({ method: "GET", url });
    expect(read.json()).toEqual({ keys: KEYS, readable: true, version: 1, updatedAt: UPDATED_AT.toISOString() });
  });

  it("says the keys are unreadable, rather than gone, after the encryption key changed", async () => {
    const app = await buildApp();
    await app.inject({ method: "PUT", url, headers: { "if-match": '"0"' }, payload: { keys: KEYS } });
    const stored = prismaMock.profileDocument.create.mock.calls[0]![0].data;
    prismaMock.profileDocument.findUnique.mockResolvedValue({ document: stored.document, version: 1, updatedAt: UPDATED_AT });

    process.env.FETCH_SECRET_KEY = "x".repeat(64);
    const read = await app.inject({ method: "GET", url });
    expect(read.statusCode).toBe(200);
    expect(read.json()).toMatchObject({ keys: {}, readable: false, version: 1 });
  });

  it("answers a stale version with 412 and the current one", async () => {
    prismaMock.profileDocument.updateMany.mockResolvedValue({ count: 0 });
    prismaMock.profileDocument.findUnique.mockResolvedValue({ document: { sealed: "x" }, version: 4, updatedAt: UPDATED_AT });
    const app = await buildApp();
    const response = await app.inject({ method: "PUT", url, headers: { "if-match": '"3"' }, payload: { keys: KEYS } });
    expect(response.statusCode).toBe(412);
    expect(response.json()).toMatchObject({ code: "version_conflict", version: 4 });
  });

  it("requires If-Match", async () => {
    const app = await buildApp();
    const response = await app.inject({ method: "PUT", url, payload: { keys: KEYS } });
    expect(response.statusCode).toBe(428);
  });

  it.each([
    ["a name with capitals", { TMDB: "k" }],
    ["an empty key", { tmdb_api_key: "" }],
    ["a key of spaces", { tmdb_api_key: "   " }],
    ["a key that isn't a string", { tmdb_api_key: 5 }],
    ["a key that is too long", { tmdb_api_key: "k".repeat(4097) }],
    ["too many keys", Object.fromEntries(Array.from({ length: 33 }, (_, i) => [`key_${i}`, "k"]))],
  ])("refuses %s", async (_label, keys) => {
    const app = await buildApp();
    const response = await app.inject({ method: "PUT", url, headers: { "if-match": '"0"' }, payload: { keys } });
    expect(response.statusCode).toBe(400);
    expect(prismaMock.profileDocument.create).not.toHaveBeenCalled();
  });

  it.each<[string, AuthPrincipal]>([
    ["a browser session", { kind: "session", sessionId: "s1", accountId: "a1", isAdmin: true }],
    ["a personal access token", { kind: "pat", tokenId: "t1", accountId: "a1", readOnly: false }],
    ["API_TOKEN", { kind: "token" }],
  ])("is closed to %s", async (_label, auth) => {
    const app = await buildApp(auth);
    const read = await app.inject({ method: "GET", url });
    expect(read.statusCode).toBe(403);
    expect(read.json().code).toBe("device_required");
    const write = await app.inject({ method: "PUT", url, headers: { "if-match": '"0"' }, payload: { keys: KEYS } });
    expect(write.statusCode).toBe(403);
    expect(prismaMock.profileDocument.findUnique).not.toHaveBeenCalled();
    expect(prismaMock.profileDocument.create).not.toHaveBeenCalled();
  });
});

// #1045: the website puts a key in for the profile's devices, and only ever
// learns which names are set.
describe("provider keys from the website", () => {
  const originalKey = process.env.FETCH_SECRET_KEY;
  const SESSION: AuthPrincipal = { kind: "session", sessionId: "s1", accountId: "a1", isAdmin: true };

  beforeEach(() => {
    vi.clearAllMocks();
    process.env.FETCH_SECRET_KEY = "k".repeat(64);
    prismaMock.profileDocument.findUnique.mockResolvedValue(null);
    prismaMock.profileDocument.create.mockImplementation(async ({ data }: { data: { document: unknown } }) => ({
      document: data.document,
      version: 1,
      updatedAt: UPDATED_AT,
    }));
    prismaMock.profileDocument.updateMany.mockResolvedValue({ count: 1 });
  });

  afterEach(() => {
    if (originalKey === undefined) delete process.env.FETCH_SECRET_KEY;
    else process.env.FETCH_SECRET_KEY = originalKey;
  });

  /** The sealed document a device's save of `keys` leaves. */
  const storedFor = async (keys: Record<string, string>): Promise<unknown> => {
    const app = await buildApp();
    await app.inject({ method: "PUT", url, headers: { "if-match": '"0"' }, payload: { keys } });
    const document: unknown = prismaMock.profileDocument.create.mock.calls.at(-1)![0].data.document;
    prismaMock.profileDocument.create.mockClear();
    return document;
  };

  it("adds a key to the ones a device saved, and answers with names only", async () => {
    const document = await storedFor({ mdblist_api_key: "mdblist-key-value" });
    prismaMock.profileDocument.findUnique.mockResolvedValue({ document, version: 2, updatedAt: UPDATED_AT });

    const app = await buildApp(SESSION);
    const response = await app.inject({ method: "PATCH", url, payload: { set: { tmdb_api_key: " tmdb-key-value " } } });

    expect(response.statusCode).toBe(200);
    expect(response.json()).toMatchObject({ names: ["mdblist_api_key", "tmdb_api_key"], readable: true, version: 3 });
    expect(response.body).not.toContain("key-value");
    const call = prismaMock.profileDocument.updateMany.mock.calls[0]![0];
    expect(call.where).toMatchObject({ kind: "provider-keys", version: 2 });

    // A device reads both back, the website's trimmed.
    prismaMock.profileDocument.findUnique.mockResolvedValue({ document: call.data.document, version: 3, updatedAt: UPDATED_AT });
    const read = await (await buildApp()).inject({ method: "GET", url });
    expect(read.json().keys).toEqual({ mdblist_api_key: "mdblist-key-value", tmdb_api_key: "tmdb-key-value" });
  });

  it("removes a key by name", async () => {
    const document = await storedFor({ tmdb_api_key: "a", mdblist_api_key: "b" });
    prismaMock.profileDocument.findUnique.mockResolvedValue({ document, version: 1, updatedAt: UPDATED_AT });
    const app = await buildApp(SESSION);
    const response = await app.inject({ method: "PATCH", url, payload: { remove: ["tmdb_api_key"] } });
    expect(response.statusCode).toBe(200);
    expect(response.json().names).toEqual(["mdblist_api_key"]);
  });

  it("creates the document when the profile has none", async () => {
    const app = await buildApp(SESSION);
    const response = await app.inject({ method: "PATCH", url, payload: { set: { introdb_api_key: "i" } } });
    expect(response.statusCode).toBe(200);
    expect(response.json()).toMatchObject({ names: ["introdb_api_key"], version: 1 });
    expect(prismaMock.profileDocument.create).toHaveBeenCalledTimes(1);
  });

  it("applies itself again to what a device saved in between", async () => {
    const first = await storedFor({ tmdb_api_key: "old" });
    const second = await storedFor({ tmdb_api_key: "old", animeskip_client_id: "anime" });
    prismaMock.profileDocument.findUnique
      .mockResolvedValueOnce({ document: first, version: 1, updatedAt: UPDATED_AT })
      .mockResolvedValue({ document: second, version: 2, updatedAt: UPDATED_AT });
    prismaMock.profileDocument.updateMany.mockResolvedValueOnce({ count: 0 }).mockResolvedValue({ count: 1 });

    const app = await buildApp(SESSION);
    const response = await app.inject({ method: "PATCH", url, payload: { set: { tmdb_api_key: "new" } } });
    expect(response.statusCode).toBe(200);
    expect(response.json()).toMatchObject({ names: ["animeskip_client_id", "tmdb_api_key"], version: 3 });
  });

  it("refuses to write over keys it can't read", async () => {
    const document = await storedFor({ tmdb_api_key: "a" });
    process.env.FETCH_SECRET_KEY = "x".repeat(64);
    prismaMock.profileDocument.findUnique.mockResolvedValue({ document, version: 1, updatedAt: UPDATED_AT });
    const app = await buildApp(SESSION);
    const response = await app.inject({ method: "PATCH", url, payload: { set: { tmdb_api_key: "b" } } });
    expect(response.statusCode).toBe(409);
    expect(response.json().code).toBe("provider_keys_unreadable");
    expect(prismaMock.profileDocument.updateMany).not.toHaveBeenCalled();
  });

  it.each([
    ["nothing to do", {}],
    ["a blank key", { set: { tmdb_api_key: "  " } }],
    ["a bad name", { set: { "TMDB KEY": "k" } }],
  ])("refuses %s", async (_label, payload) => {
    const app = await buildApp(SESSION);
    const response = await app.inject({ method: "PATCH", url, payload });
    expect(response.statusCode).toBe(400);
    expect(prismaMock.profileDocument.create).not.toHaveBeenCalled();
  });

  it("lists the names set, never the keys", async () => {
    const document = await storedFor({ tmdb_api_key: "tmdb-key-value" });
    prismaMock.profileDocument.findUnique.mockResolvedValue({ document, version: 1, updatedAt: UPDATED_AT });
    const app = await buildApp(SESSION);
    const response = await app.inject({ method: "GET", url: `${url}/names` });
    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual({ names: ["tmdb_api_key"], readable: true, version: 1, updatedAt: UPDATED_AT.toISOString() });
    expect(response.body).not.toContain("tmdb-key-value");
  });

  it.each<[string, AuthPrincipal]>([
    ["a personal access token", { kind: "pat", tokenId: "t1", accountId: "a1", readOnly: false }],
    ["API_TOKEN", { kind: "token" }],
  ])("is closed to %s", async (_label, auth) => {
    const app = await buildApp(auth);
    const names = await app.inject({ method: "GET", url: `${url}/names` });
    expect(names.statusCode).toBe(403);
    const write = await app.inject({ method: "PATCH", url, payload: { set: { tmdb_api_key: "k" } } });
    expect(write.statusCode).toBe(403);
    expect(write.json().code).toBe("session_required");
  });
});
