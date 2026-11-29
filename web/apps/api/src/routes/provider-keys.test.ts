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
