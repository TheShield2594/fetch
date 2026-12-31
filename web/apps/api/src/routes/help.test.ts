import { beforeEach, describe, expect, it, vi } from "vitest";
import type { Attempt } from "../lib/attempt-lockout.js";
import type { FastifyInstance, FastifyPluginAsync } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import type { AuthPrincipal } from "../lib/request-auth.js";

const DEVICE_ID = "33333333-3333-4333-8333-333333333333";
const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const SESSION_ID = "44444444-4444-4444-8444-444444444444";
const HELPER: AuthPrincipal = { kind: "session", sessionId: "s1", accountId: "helper-account", isAdmin: false };

const prismaMock = {
  $executeRaw: vi.fn(async () => 0),
  $transaction: vi.fn(),
  helpSession: {
    updateMany: vi.fn(),
    create: vi.fn(),
    findFirst: vi.fn(),
    findUnique: vi.fn(),
    update: vi.fn(),
  },
  deviceProfileSlot: { findUnique: vi.fn() },
  profile: { findUnique: vi.fn(), findFirst: vi.fn() },
  profileAddon: { findMany: vi.fn() },
  accountEvent: { create: vi.fn() },
};
prismaMock.$transaction.mockImplementation(async (run: (tx: typeof prismaMock) => Promise<unknown>) => run(prismaMock));
vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

const STARTED: Attempt = { locked: false, countBefore: 0, startedLock: null };
const lockoutMock = {
  beginAttempt: vi.fn<(key: string) => Promise<Attempt>>(async () => STARTED),
  releaseAttempt: vi.fn(async () => undefined),
};
vi.mock("../lib/attempt-lockout.js", () => lockoutMock);

const session = (overrides: Record<string, unknown> = {}) => ({
  id: SESSION_ID,
  codeHash: "hash",
  deviceId: DEVICE_ID,
  profileId: PROFILE_ID,
  createdAt: new Date("2026-12-09T10:00:00Z"),
  expiresAt: new Date(Date.now() + 30 * 60 * 1000),
  endedAt: null,
  helperAccountId: null,
  joinedAt: null,
  changedAt: null,
  report: null,
  reportAt: null,
  device: { name: "Living room TV" },
  profile: { id: PROFILE_ID, name: "Gran" },
  helperAccount: null,
  ...overrides,
});

const buildApp = (auth?: AuthPrincipal): Promise<FastifyInstance> =>
  buildRouteApp(async () => {
    const { default: routes } = await import("./help.js");
    const plugin: FastifyPluginAsync = async (app) => {
      app.addHook("onRequest", async (request) => {
        const device = request.headers["x-test-device"];
        if (typeof device === "string") request.deviceId = device;
      });
      await app.register(routes);
    };
    return { default: plugin };
  }, {}, auth);

const asDevice = { "x-test-device": DEVICE_ID };

const report = {
  rows: [{ key: "sources", tone: "attention", title: "Torrentio isn't answering", detail: "Turn it off or check it" }],
  addons: [{ name: "Torrentio", enabled: true, status: "failing" }],
};

describe("help routes: the TV", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    prismaMock.deviceProfileSlot.findUnique.mockResolvedValue({ profileId: PROFILE_ID });
    prismaMock.helpSession.updateMany.mockResolvedValue({ count: 1 });
    prismaMock.profile.findUnique.mockResolvedValue({
      id: PROFILE_ID,
      pinHash: null,
      accountId: "owner",
      usesPrimaryAddons: false,
    });
  });

  it("won't hand out a code for a profile with a PIN the TV hasn't passed", async () => {
    prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: "hash", usesPrimaryAddons: false });
    const app = await buildApp({ kind: "device", deviceId: DEVICE_ID, accountId: "owner" });

    const response = await app.inject({ method: "POST", url: "/devices/me/help", headers: asDevice, payload: { profileSlot: 2 } });

    expect(response.statusCode).toBe(401);
    expect(prismaMock.helpSession.create).not.toHaveBeenCalled();
  });

  it("starts a session for the profile in the TV's slot and hands back a code", async () => {
    prismaMock.helpSession.create.mockImplementation(async ({ data }: { data: Record<string, unknown> }) => session(data));
    const app = await buildApp({ kind: "device", deviceId: DEVICE_ID, accountId: "owner" });

    const response = await app.inject({ method: "POST", url: "/devices/me/help", headers: asDevice, payload: { profileSlot: 2, report } });

    expect(response.statusCode).toBe(201);
    const body = response.json();
    expect(body.code).toMatch(/^[A-Z0-9]{3}-[A-Z0-9]{3}$/);
    expect(body.helper).toBeNull();
    expect(prismaMock.deviceProfileSlot.findUnique).toHaveBeenCalledWith({
      where: { deviceId_slot: { deviceId: DEVICE_ID, slot: 2 } },
    });
    // The last session this TV had ends, so an old code stops working.
    expect(prismaMock.helpSession.updateMany).toHaveBeenCalledWith(
      expect.objectContaining({ where: { deviceId: DEVICE_ID, endedAt: null } })
    );
    const created = prismaMock.helpSession.create.mock.calls[0]![0].data;
    expect(created.profileId).toBe(PROFILE_ID);
    expect(created.codeHash).not.toContain(body.code.replace("-", ""));
    // An hour, give or take the test's own time.
    expect((created.expiresAt as Date).getTime() - Date.now()).toBeGreaterThan(59 * 60 * 1000);
    expect(created.report.rows[0].title).toBe("Torrentio isn't answering");
  });

  it("refuses anyone but a paired TV", async () => {
    const app = await buildApp(HELPER);
    const response = await app.inject({ method: "POST", url: "/devices/me/help", payload: {} });
    expect(response.statusCode).toBe(403);
  });

  it("refuses a report that isn't one", async () => {
    const app = await buildApp({ kind: "device", deviceId: DEVICE_ID, accountId: "owner" });
    const response = await app.inject({
      method: "PUT",
      url: "/devices/me/help/report",
      headers: asDevice,
      payload: { report: { rows: [{ key: "x", tone: "red", title: "t" }] } },
    });
    expect(response.statusCode).toBe(400);
  });

  it("keeps the report's addons by the website's id, never by their address", async () => {
    const { SECRET_CONTEXT, encryptSecret } = await import("../lib/secret-box.js");
    const keyed = "https://torrents.example/realdebrid=SECRETKEY/manifest.json";
    prismaMock.helpSession.findFirst.mockResolvedValue({ id: SESSION_ID, profileId: PROFILE_ID });
    prismaMock.profile.findUnique.mockResolvedValue({ accountId: "owner", usesPrimaryAddons: false });
    prismaMock.profileAddon.findMany.mockResolvedValue([
      { id: "addon-1", manifestUrl: encryptSecret(SECRET_CONTEXT.profileAddonManifestUrl, keyed) },
    ]);
    const app = await buildApp({ kind: "device", deviceId: DEVICE_ID, accountId: "owner" });

    const response = await app.inject({
      method: "PUT",
      url: "/devices/me/help/report",
      headers: asDevice,
      payload: {
        report: {
          rows: [],
          addons: [
            { name: "Torrents", enabled: true, status: "failing", manifestUrl: keyed },
            { name: "Unknown", enabled: true, status: "ok", manifestUrl: "https://other.example/manifest.json" },
          ],
        },
      },
    });

    expect(response.statusCode).toBe(204);
    const stored = prismaMock.helpSession.update.mock.calls[0]![0] as { data: { report: unknown } };
    expect(stored.data.report).toEqual({
      rows: [],
      addons: [
        { name: "Torrents", enabled: true, status: "failing", addonId: "addon-1" },
        { name: "Unknown", enabled: true, status: "ok" },
      ],
    });
    expect(JSON.stringify(stored.data.report)).not.toContain("SECRETKEY");
  });

  it("tells the TV who is helping and when they last changed something", async () => {
    prismaMock.helpSession.findFirst.mockResolvedValue(
      session({ helperAccount: { username: "sam" }, changedAt: new Date("2026-12-09T10:05:00Z") })
    );
    const app = await buildApp({ kind: "device", deviceId: DEVICE_ID, accountId: "owner" });

    const body = (await app.inject({ method: "GET", url: "/devices/me/help", headers: asDevice })).json();

    expect(body.session.helper).toEqual({ name: "sam" });
    expect(body.session.changedAt).toBe("2026-12-09T10:05:00.000Z");
    expect(body.session.report).toBeUndefined();
  });

  it("Stop ends the session", async () => {
    const app = await buildApp({ kind: "device", deviceId: DEVICE_ID, accountId: "owner" });
    const response = await app.inject({ method: "DELETE", url: "/devices/me/help", headers: asDevice });
    expect(response.statusCode).toBe(204);
    expect(prismaMock.helpSession.updateMany).toHaveBeenCalledWith({
      where: { deviceId: DEVICE_ID, endedAt: null },
      data: { endedAt: expect.any(Date) },
    });
  });
});

describe("help routes: the helper", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    lockoutMock.beginAttempt.mockResolvedValue(STARTED);
    prismaMock.profile.findUnique.mockResolvedValue({ accountId: "owner" });
  });

  it("joins with the code and sees the TV's report", async () => {
    prismaMock.helpSession.findUnique
      .mockResolvedValueOnce(session({ report }))
      .mockResolvedValueOnce(session({ report, helperAccountId: "helper-account" }));
    prismaMock.helpSession.updateMany.mockResolvedValue({ count: 1 });
    const app = await buildApp(HELPER);

    const response = await app.inject({ method: "POST", url: "/help/join", payload: { code: "abc-def" } });

    expect(response.statusCode).toBe(200);
    const body = response.json();
    expect(body.session.deviceName).toBe("Living room TV");
    expect(body.session.profile).toEqual({ id: PROFILE_ID, name: "Gran" });
    expect(body.session.report.addons[0].status).toBe("failing");
    // Claimed only while still open and unclaimed.
    expect(prismaMock.helpSession.updateMany).toHaveBeenCalledWith({
      where: expect.objectContaining({ id: SESSION_ID, helperAccountId: null, endedAt: null }),
      data: expect.objectContaining({ helperAccountId: "helper-account" }),
    });
    expect(lockoutMock.releaseAttempt).toHaveBeenCalledWith("helpcodeattempts:helper-account", STARTED);
  });

  it("a wrong, ended or expired code counts against the account", async () => {
    const app = await buildApp(HELPER);
    for (const found of [null, session({ endedAt: new Date() }), session({ expiresAt: new Date(Date.now() - 1000) })]) {
      prismaMock.helpSession.findUnique.mockResolvedValueOnce(found);
      const response = await app.inject({ method: "POST", url: "/help/join", payload: { code: "ABCDEF" } });
      expect(response.statusCode).toBe(404);
    }
    expect(lockoutMock.beginAttempt).toHaveBeenCalledTimes(3);
    expect(lockoutMock.releaseAttempt).not.toHaveBeenCalled();
  });

  it("loses to another helper who claimed the code a moment earlier", async () => {
    prismaMock.helpSession.findUnique.mockResolvedValue(session());
    prismaMock.helpSession.updateMany.mockResolvedValue({ count: 0 });
    const app = await buildApp(HELPER);
    const response = await app.inject({ method: "POST", url: "/help/join", payload: { code: "ABCDEF" } });
    expect(response.statusCode).toBe(404);
    expect(lockoutMock.releaseAttempt).not.toHaveBeenCalled();
  });

  it("a code another helper already used is no good", async () => {
    prismaMock.helpSession.findUnique.mockResolvedValue(session({ helperAccountId: "someone-else" }));
    const app = await buildApp(HELPER);
    const response = await app.inject({ method: "POST", url: "/help/join", payload: { code: "ABCDEF" } });
    expect(response.statusCode).toBe(404);
    expect(prismaMock.helpSession.update).not.toHaveBeenCalled();
  });

  it("is turned away while locked out", async () => {
    lockoutMock.beginAttempt.mockResolvedValue({ locked: true, retryAfterSec: 120 });
    const app = await buildApp(HELPER);
    const response = await app.inject({ method: "POST", url: "/help/join", payload: { code: "ABCDEF" } });
    expect(response.statusCode).toBe(429);
    expect(response.headers["retry-after"]).toBe("120");
    expect(prismaMock.helpSession.findUnique).not.toHaveBeenCalled();
  });

  it("only someone signed in to the website can help", async () => {
    for (const auth of [
      { kind: "token" },
      { kind: "pat", tokenId: "t", accountId: "a", readOnly: false },
      { kind: "device", deviceId: DEVICE_ID, accountId: "a" },
    ] as AuthPrincipal[]) {
      const app = await buildApp(auth);
      const response = await app.inject({ method: "POST", url: "/help/join", payload: { code: "ABCDEF" } });
      expect(response.statusCode).toBe(403);
    }
  });

  it("reads only their own sessions", async () => {
    prismaMock.helpSession.findFirst.mockResolvedValue(null);
    const app = await buildApp(HELPER);
    const response = await app.inject({ method: "GET", url: `/help/sessions/${SESSION_ID}` });
    expect(response.statusCode).toBe(404);
    expect(prismaMock.helpSession.findFirst).toHaveBeenCalledWith(
      expect.objectContaining({ where: { id: SESSION_ID, helperAccountId: "helper-account" } })
    );
  });

  it("sees nothing of the TV once the session is over", async () => {
    prismaMock.helpSession.findFirst.mockResolvedValue(
      session({ report, helperAccountId: "helper-account", endedAt: new Date() })
    );
    const app = await buildApp(HELPER);
    const response = await app.inject({ method: "GET", url: `/help/sessions/${SESSION_ID}` });
    expect(response.json()).toEqual({ session: { id: SESSION_ID, open: false } });
  });
});
