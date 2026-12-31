import { createHash } from "node:crypto";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import { at } from "../lib/test-fixtures/present.js";
import { recordNotFound } from "../lib/test-fixtures/prisma-errors.js";
import { mintProfileToken } from "../lib/profile-token.js";
import type { AuthPrincipal } from "../lib/request-auth.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const OTHER_PROFILE_ID = "22222222-2222-4222-8222-222222222222";
/**
 * Headers of a caller acting as `PROFILE_ID`, the way the web client sends
 * them: the id, and the token switching to it handed out.
 */
const ownProfile = () => ({ "x-profile-id": PROFILE_ID, "x-profile-token": mintProfileToken(PROFILE_ID, null) });
/**
 * How PINs were stored before the salted KDF. Fixtures still use it, because
 * an existing install's PINs are in exactly this shape and have to keep
 * working — see the legacy-hash tests below.
 */
const hashPin = (pin: string) => createHash("sha256").update(pin).digest("hex");
/** What a PIN written today looks like: `scrypt$N$r$p$salt$key`. */
const SCRYPT_HASH = expect.stringMatching(/^scrypt\$\d+\$\d+\$\d+\$[0-9a-f]+\$[0-9a-f]+$/);

/** A row as the routes select it: the columns a fixture doesn't care about at their defaults. */
const profileRow = (overrides: { id: string; name: string; pinHash: string | null }) => ({
  avatarColorHex: null,
  avatarId: null,
  profileBackgroundId: null,
  usesPrimaryAddons: false,
  usesPrimaryPlugins: false,
  isKidsProfile: false,
  maxRating: null,
  allowUnrated: true,
  createdAt: new Date("2026-01-01T00:00:00.000Z"),
  updatedAt: new Date("2026-01-01T00:00:00.000Z"),
  ...overrides,
});

const prismaMock = {
  profile: { findMany: vi.fn(), create: vi.fn(), findUnique: vi.fn(), count: vi.fn(), delete: vi.fn(), update: vi.fn(), updateMany: vi.fn() },
  helpSession: { updateMany: vi.fn() },
  // A profile created with API_TOKEN goes to the admin account; none exists here.
  account: { findFirst: vi.fn() },
  kV: { findUnique: vi.fn(), upsert: vi.fn(), deleteMany: vi.fn() },
  $transaction: vi.fn(),
  $executeRaw: vi.fn(),
  // The delete's re-read of the profile under its row lock.
  $queryRaw: vi.fn(),
};

vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

const resetMocks = () => {
  vi.clearAllMocks();
  prismaMock.kV.findUnique.mockResolvedValue(null);
  prismaMock.kV.upsert.mockResolvedValue({});
  prismaMock.kV.deleteMany.mockResolvedValue({});
  prismaMock.profile.updateMany.mockResolvedValue({ count: 0 });
  prismaMock.$transaction.mockImplementation(async (callback: (tx: typeof prismaMock) => unknown) =>
    callback({ ...prismaMock, $executeRaw: vi.fn() })
  );
  // The delete's re-read under its row lock: a grown-up profile unless a test
  // says otherwise.
  prismaMock.$queryRaw.mockResolvedValue([{ isKidsProfile: false }]);
};

const buildApp = (auth?: AuthPrincipal): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./profiles.js"), {}, auth);

/** A household member signed in to the website: not the operator's `API_TOKEN`. */
const ACCOUNT_ID = "acc-1";
const SESSION: AuthPrincipal = { kind: "session", sessionId: "s1", accountId: ACCOUNT_ID, isAdmin: false };

describe("profiles routes", () => {
  beforeEach(() => {
    resetMocks();
  });

  describe("profile resolution / listing", () => {
    it("reports hasPin true/false based on pinHash presence", async () => {
      prismaMock.profile.findMany.mockResolvedValue([
        profileRow({ id: "p1", name: "Alice", pinHash: "abc" }),
        profileRow({ id: "p2", name: "Bob", pinHash: null }),
      ]);
      const app = await buildApp();

      const response = await app.inject({ method: "GET", url: "/profiles" });

      expect(response.statusCode).toBe(200);
      expect(response.json().profiles).toMatchObject([
        { id: "p1", name: "Alice", hasPin: true },
        { id: "p2", name: "Bob", hasPin: false },
      ]);
    });
  });

  describe("POST /profiles", () => {
    it("keeps its sentence for a bodyless create", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/profiles" });
      expect(response.statusCode).toBe(400);
      expect(response.json()).toEqual({ error: "name is required" });
    });

    it("rejects a missing name", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/profiles", payload: {} });
      expect(response.statusCode).toBe(400);
    });

    it("rejects a blank pin when explicitly provided", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/profiles", payload: { name: "Alice", pin: "  " } });
      expect(response.statusCode).toBe(400);
    });

    it("creates a profile without a pin", async () => {
      prismaMock.profile.create.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alice", pinHash: null }));
      const app = await buildApp();

      const response = await app.inject({ method: "POST", url: "/profiles", payload: { name: "Alice" } });

      expect(response.statusCode).toBe(201);
      expect(response.json().profile).toMatchObject({ id: PROFILE_ID, name: "Alice", hasPin: false });
    });

    it("rejects a PIN shorter than the minimum length", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/profiles", payload: { name: "Alice", pin: "12" } });

      expect(response.statusCode).toBe(400);
      expect(response.json().error).toBe("PIN must be 4 to 8 digits");
      expect(prismaMock.profile.create).not.toHaveBeenCalled();
    });

    it.each(["abcd", "12a4", "123456789", "１２３４"])("rejects %j, which isn't 4 to 8 digits", async (pin) => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/profiles", payload: { name: "Alice", pin } });

      expect(response.statusCode).toBe(400);
      expect(response.json().error).toBe("PIN must be 4 to 8 digits");
      expect(prismaMock.profile.create).not.toHaveBeenCalled();
    });

    it("accepts an 8-digit PIN", async () => {
      prismaMock.profile.create.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alice", pinHash: null }));
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/profiles", payload: { name: "Alice", pin: "12345678" } });

      expect(response.statusCode).toBe(201);
      expect(prismaMock.profile.create).toHaveBeenCalledWith(
        expect.objectContaining({ data: expect.objectContaining({ pinHash: SCRYPT_HASH }) })
      );
    });

    it("creates a profile with a hashed pin", async () => {
      prismaMock.profile.create.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("1234") }));
      const app = await buildApp();

      await app.inject({ method: "POST", url: "/profiles", payload: { name: "Alice", pin: "1234" } });

      expect(prismaMock.profile.create).toHaveBeenCalledWith(
        expect.objectContaining({ data: expect.objectContaining({ pinHash: SCRYPT_HASH }) })
      );
    });
  });

  describe("POST /profiles/lock", () => {
    it("expires the website's profile cookie, so the PIN is asked again", async () => {
      const app = await buildApp();

      const response = await app.inject({ method: "POST", url: "/profiles/lock", headers: { "x-fetch-client": "web" } });

      expect(response.statusCode).toBe(204);
      expect(String(response.headers["set-cookie"])).toMatch(/^fetch_profile=; Path=\/; Max-Age=0; /);
    });
  });

  it.each([
    ["POST", "/verify"],
    ["PATCH", ""],
    ["POST", "/clear-pin"],
    ["POST", "/addon-url/rotate"],
    ["GET", "/summary"],
    ["DELETE", ""],
  ] as const)("refuses a malformed id on %s /profiles/:id%s before looking the profile up", async (method, suffix) => {
    const app = await buildApp();
    const response = await app.inject({ method, url: `/profiles/not-a-uuid${suffix}` });
    expect(response.statusCode).toBe(400);
    expect(response.json()).toEqual({ error: "id must be a valid UUID" });
    expect(prismaMock.profile.findUnique).not.toHaveBeenCalled();
  });

  describe("POST /profiles/:id/verify — PIN lockout behavior", () => {
    it("rejects a non-UUID id", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/profiles/not-a-uuid/verify", payload: {} });
      expect(response.statusCode).toBe(400);
    });

    it("returns 404 for an unknown profile", async () => {
      prismaMock.profile.findUnique.mockResolvedValue(null);
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: `/profiles/${PROFILE_ID}/verify`, payload: {} });
      expect(response.statusCode).toBe(404);
    });

    it("allows verification immediately when the profile has no PIN set", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: `/profiles/${PROFILE_ID}/verify`, payload: {} });
      expect(response.statusCode).toBe(200);
    });

    it("accepts the correct PIN and clears prior attempts", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("4321") });
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: `/profiles/${PROFILE_ID}/verify`,
        payload: { pin: "4321" },
      });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.kV.deleteMany).toHaveBeenCalled();
    });

    it("hands a TV the profile token in the body, and sets no cookie", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("4321") });
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: `/profiles/${PROFILE_ID}/verify`,
        payload: { pin: "4321" },
      });

      expect(response.json().profileToken).toMatch(/^v2\./);
      expect(response.headers["set-cookie"]).toBeUndefined();
    });

    it("hands the website the profile token as an HttpOnly cookie, not in the body", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("4321") });
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: `/profiles/${PROFILE_ID}/verify`,
        headers: { "x-fetch-client": "web" },
        payload: { pin: "4321" },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json()).toEqual({ id: PROFILE_ID, name: "Alice" });
      const cookie = String(response.headers["set-cookie"]);
      expect(cookie).toMatch(/^fetch_profile=v2\.[^;]+; Path=\/; Max-Age=43200; HttpOnly; SameSite=Lax$/);

      // And that cookie is what opens the locked profile afterwards.
      const { hasValidProfileToken } = await import("../lib/profile.js");
      const token = cookie.split(";")[0]?.split("=")[1] ?? "";
      const cookieOnly = { headers: { cookie: `fetch_profile=${token}` } } as never;
      // Bound to the PIN as stored after verifying (a legacy hash is upgraded).
      const updated = prismaMock.profile.update.mock.calls.at(-1)?.[0] as { data: { pinHash: string } } | undefined;
      const pinHash = updated?.data.pinHash ?? hashPin("4321");
      expect(hasValidProfileToken(cookieOnly, { id: PROFILE_ID, pinHash })).toBe(true);
      expect(hasValidProfileToken(cookieOnly, { id: OTHER_PROFILE_ID, pinHash })).toBe(false);
      // And a PIN change retires it.
      expect(hasValidProfileToken(cookieOnly, { id: PROFILE_ID, pinHash: "something-else" })).toBe(false);
    });

    it("rejects an incorrect PIN and records a failed attempt", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("4321") });
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: `/profiles/${PROFILE_ID}/verify`,
        payload: { pin: "0000" },
      });

      expect(response.statusCode).toBe(401);
      expect(prismaMock.$transaction).toHaveBeenCalled();
    });

    it("verifies a PIN stored under the pre-scrypt hash and rewrites it in the new format", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("4321") });
      prismaMock.profile.updateMany.mockResolvedValue({ count: 1 });
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: `/profiles/${PROFILE_ID}/verify`,
        payload: { pin: "4321" },
      });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.profile.updateMany).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { id: PROFILE_ID, pinHash: hashPin("4321") },
          data: { pinHash: SCRYPT_HASH },
        })
      );
    });

    it("still verifies when rewriting the legacy hash fails", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("4321") });
      prismaMock.profile.updateMany.mockRejectedValue(new Error("database is read-only"));
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: `/profiles/${PROFILE_ID}/verify`,
        payload: { pin: "4321" },
      });

      expect(response.statusCode).toBe(200);
    });

    it("leaves an already-scrypt hash alone on a successful verify", async () => {
      const { hashPin: scryptHashPin } = await import("../lib/pin-hash.js");
      prismaMock.profile.findUnique.mockResolvedValue({
        id: PROFILE_ID,
        name: "Alice",
        pinHash: await scryptHashPin("4321"),
      });
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: `/profiles/${PROFILE_ID}/verify`,
        payload: { pin: "4321" },
      });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.profile.update).not.toHaveBeenCalled();
    });

    it("locks out after MAX_PIN_ATTEMPTS (5) failures and returns 429 on the next attempt", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("4321") });

      // Simulate the KV row state machine across repeated failures.
      const kv = new Map<string, { count: number; lockedUntil: string; lockouts?: number }>();
      const rowFor = async ({ where }: { where: { key: string } }) =>
        kv.has(where.key) ? { value: JSON.stringify(kv.get(where.key)), updatedAt: new Date() } : null;
      const txObj = {
        $executeRaw: vi.fn(),
        kV: {
          findUnique: vi.fn(rowFor),
          upsert: vi.fn(async ({ where, update }: { where: { key: string }; update: { value: string } }) => {
            kv.set(where.key, JSON.parse(update.value));
            return {};
          }),
        },
      };
      prismaMock.$transaction.mockImplementation(async (callback: (tx: typeof txObj) => unknown) => callback(txObj));
      prismaMock.kV.findUnique.mockImplementation(rowFor);

      const app = await buildApp();

      for (let i = 0; i < 5; i++) {
        const response = await app.inject({
          method: "POST",
          url: `/profiles/${PROFILE_ID}/verify`,
          payload: { pin: "wrong" },
        });
        expect(response.statusCode).toBe(401);
      }

      // Five from this caller lock it; the profile itself has more to go.
      const callerKey = [...kv.keys()].find((key) => key.startsWith(`pinattempts:${PROFILE_ID}:`));
      expect(kv.get(callerKey!)!.lockedUntil).not.toBe("");
      expect(kv.get(`pinattempts:${PROFILE_ID}`)).toMatchObject({ count: 5, lockedUntil: "" });

      const lockedResponse = await app.inject({
        method: "POST",
        url: `/profiles/${PROFILE_ID}/verify`,
        payload: { pin: "4321" },
      });

      expect(lockedResponse.statusCode).toBe(429);
      expect(lockedResponse.json()).toEqual(
        expect.objectContaining({ error: expect.stringContaining("Too many incorrect attempts") })
      );
    });

    it("makes each successive lockout longer instead of re-locking for the same five minutes", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("4321") });

      let kvState: { count: number; lockedUntil: string; lockouts?: number } | null = null;
      const txObj = {
        $executeRaw: vi.fn(),
        kV: {
          findUnique: vi.fn(async () => (kvState ? { value: JSON.stringify(kvState), updatedAt: new Date() } : null)),
          upsert: vi.fn(async ({ create, update }: { create?: { value: string }; update?: { value: string } }) => {
            const value = update?.value ?? create?.value;
            if (value) kvState = JSON.parse(value);
            return {};
          }),
        },
      };
      prismaMock.$transaction.mockImplementation(async (callback: (tx: typeof txObj) => unknown) => callback(txObj));
      // getPinLockout reads the same row, but this test drives failures
      // directly, so report "not locked" and let each lockout land.
      prismaMock.kV.findUnique.mockResolvedValue(null);

      const app = await buildApp();

      const lockoutDurations: number[] = [];
      for (let round = 0; round < 3; round++) {
        for (let attempt = 0; attempt < 5; attempt++) {
          await app.inject({ method: "POST", url: `/profiles/${PROFILE_ID}/verify`, payload: { pin: "wrong" } });
        }
        lockoutDurations.push(new Date(kvState!.lockedUntil).getTime() - Date.now());
        // Wait the lockout out, as a griefer with the shared token would.
        kvState = { ...kvState!, lockedUntil: new Date(Date.now() - 1000).toISOString() };
      }

      const lockout = (n: number) => at(lockoutDurations, n, "recorded lockout");
      expect(lockout(1)).toBeGreaterThan(lockout(0) * 1.5);
      expect(lockout(2)).toBeGreaterThan(lockout(1) * 1.5);
      expect(kvState!.lockouts).toBe(3);
    });
  });

  describe("PATCH /profiles/:id", () => {
    it("rejects a non-UUID id", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: "/profiles/not-a-uuid", payload: { name: "Alice" } });
      expect(response.statusCode).toBe(400);
    });

    it("404s for an unknown profile", async () => {
      prismaMock.profile.findUnique.mockResolvedValue(null);
      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: `/profiles/${PROFILE_ID}`, payload: { name: "Alice" } });
      expect(response.statusCode).toBe(404);
    });

    it("rejects an empty body (nothing to update)", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: `/profiles/${PROFILE_ID}`, payload: {} });
      expect(response.statusCode).toBe(400);
      expect(prismaMock.profile.update).not.toHaveBeenCalled();
    });

    it("rejects a blank name", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: `/profiles/${PROFILE_ID}`, payload: { name: "  " } });
      expect(response.statusCode).toBe(400);
    });

    it("renames a profile", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
      prismaMock.profile.update.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alicia", pinHash: null }));
      const app = await buildApp();

      const response = await app.inject({ method: "PATCH", url: `/profiles/${PROFILE_ID}`, payload: { name: "Alicia" } });

      expect(response.statusCode).toBe(200);
      expect(response.json().profile).toMatchObject({ id: PROFILE_ID, name: "Alicia", hasPin: false });
      expect(prismaMock.profile.update).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { id: PROFILE_ID },
          data: { name: "Alicia" },
        })
      );
    });

    it("sets a PIN and clears any prior lockout attempts", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
      prismaMock.profile.update.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("9999") }));
      const app = await buildApp();

      const response = await app.inject({
        method: "PATCH",
        url: `/profiles/${PROFILE_ID}`,
        headers: ownProfile(),
        payload: { pin: "9999" },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json().profile.hasPin).toBe(true);
      expect(prismaMock.profile.update).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { id: PROFILE_ID, pinHash: null },
          data: { pinHash: SCRYPT_HASH },
        })
      );
      expect(prismaMock.kV.deleteMany).toHaveBeenCalled();
      // The addon address it had before the PIN stops.
      expect(prismaMock.profile.updateMany).toHaveBeenCalledWith({
        where: { id: PROFILE_ID },
        data: { stremioKeyGeneration: { increment: 1 } },
      });
    });

    it("removes a PIN when pin is explicitly null and the correct currentPin is given", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("1234") });
      prismaMock.profile.update.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alice", pinHash: null }));
      const app = await buildApp();

      const response = await app.inject({
        method: "PATCH",
        url: `/profiles/${PROFILE_ID}`,
        payload: { pin: null, currentPin: "1234" },
      });

      expect(response.statusCode).toBe(200);
      expect(response.json().profile.hasPin).toBe(false);
      expect(prismaMock.profile.update).toHaveBeenCalledWith(
        expect.objectContaining({
          where: { id: PROFILE_ID, pinHash: hashPin("1234") },
          data: { pinHash: null },
        })
      );
      expect(prismaMock.kV.deleteMany).toHaveBeenCalled();
    });

    it("rejects a new PIN shorter than the minimum length", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: `/profiles/${PROFILE_ID}`, payload: { pin: "1" } });

      expect(response.statusCode).toBe(400);
      expect(prismaMock.profile.update).not.toHaveBeenCalled();
    });

    it.each(["abcd", "12 34", "123456789"])("rejects a new PIN of %j, which isn't 4 to 8 digits", async (pin) => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
      const app = await buildApp();
      const response = await app.inject({
        method: "PATCH",
        url: `/profiles/${PROFILE_ID}`,
        headers: ownProfile(),
        payload: { pin },
      });

      expect(response.statusCode).toBe(400);
      expect(response.json().error).toBe("PIN must be 4 to 8 digits");
      expect(prismaMock.profile.update).not.toHaveBeenCalled();
    });

    it("still accepts an existing PIN set before the digits-only rule as the current PIN", async () => {
      const legacy = "correct horse battery staple";
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin(legacy) });
      prismaMock.profile.update.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alice", pinHash: null }));
      const app = await buildApp();
      const response = await app.inject({
        method: "PATCH",
        url: `/profiles/${PROFILE_ID}`,
        payload: { pin: "24680", currentPin: legacy },
      });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.profile.update).toHaveBeenCalledWith(
        expect.objectContaining({ data: expect.objectContaining({ pinHash: SCRYPT_HASH }) })
      );
    });

    it("rejects a blank pin string (use null to remove)", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
      const app = await buildApp();
      const response = await app.inject({ method: "PATCH", url: `/profiles/${PROFILE_ID}`, payload: { pin: "  " } });
      expect(response.statusCode).toBe(400);
      expect(prismaMock.profile.update).not.toHaveBeenCalled();
    });

    describe("changing/removing an existing PIN requires the current PIN", () => {
      it("rejects a PIN change with no currentPin provided", async () => {
        prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("1234") });
        const app = await buildApp();

        const response = await app.inject({ method: "PATCH", url: `/profiles/${PROFILE_ID}`, payload: { pin: "9999" } });

        expect(response.statusCode).toBe(401);
        expect(prismaMock.profile.update).not.toHaveBeenCalled();
      });

      it("rejects an incorrect currentPin and records a failed attempt", async () => {
        prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("1234") });
        const app = await buildApp();

        const response = await app.inject({
          method: "PATCH",
          url: `/profiles/${PROFILE_ID}`,
          payload: { pin: "9999", currentPin: "0000" },
        });

        expect(response.statusCode).toBe(401);
        expect(prismaMock.profile.update).not.toHaveBeenCalled();
        expect(prismaMock.$transaction).toHaveBeenCalled();
      });

      it("does not derive a hash for the new PIN when the currentPin is wrong", async () => {
        prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("1234") });

        // scrypt is deliberately expensive, so a rejected request must not buy
        // a derivation for a PIN that is never going to be stored.
        const actual = await vi.importActual<typeof import("../lib/pin-hash.js")>("../lib/pin-hash.js");
        const hashSpy = vi.fn(actual.hashPin);
        vi.doMock("../lib/pin-hash.js", () => ({ ...actual, hashPin: hashSpy }));

        try {
          const app = await buildApp();
          const response = await app.inject({
            method: "PATCH",
            url: `/profiles/${PROFILE_ID}`,
            payload: { pin: "9999", currentPin: "0000" },
          });

          expect(response.statusCode).toBe(401);
          expect(hashSpy).not.toHaveBeenCalled();
          expect(prismaMock.profile.update).not.toHaveBeenCalled();
        } finally {
          vi.doUnmock("../lib/pin-hash.js");
          vi.resetModules();
        }
      });

      it("changes the PIN when the correct currentPin is given", async () => {
        prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("1234") });
        prismaMock.profile.update.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("9999") }));
        const app = await buildApp();

        const response = await app.inject({
          method: "PATCH",
          url: `/profiles/${PROFILE_ID}`,
          payload: { pin: "9999", currentPin: "1234" },
        });

        expect(response.statusCode).toBe(200);
        expect(prismaMock.profile.update).toHaveBeenCalledWith(
          expect.objectContaining({
            where: { id: PROFILE_ID, pinHash: hashPin("1234") },
            data: { pinHash: SCRYPT_HASH },
          })
        );
      });

      it("does not require currentPin when setting a PIN for the first time", async () => {
        prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
        prismaMock.profile.update.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("9999") }));
        const app = await buildApp();

        const response = await app.inject({
          method: "PATCH",
          url: `/profiles/${PROFILE_ID}`,
          headers: ownProfile(),
          payload: { pin: "9999" },
        });

        expect(response.statusCode).toBe(200);
      });
    });

    // A first PIN takes no proof — there is nothing yet to prove — so it is the
    // one PIN change that has to be scoped to the caller's own profile.
    // Otherwise any holder of the shared token could PIN-lock a household
    // member out of their profile, and removing it would then need the PIN they
    // never chose.
    describe("setting a first PIN is scoped to the calling profile", () => {
      it("refuses a first PIN on a profile the caller isn't acting as", async () => {
        prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
        const app = await buildApp();

        const response = await app.inject({
          method: "PATCH",
          url: `/profiles/${PROFILE_ID}`,
          headers: { "x-profile-id": OTHER_PROFILE_ID },
          payload: { pin: "9999" },
        });

        expect(response.statusCode).toBe(403);
        expect(response.json().code).toBe("profile_not_active");
        expect(prismaMock.profile.update).not.toHaveBeenCalled();
      });

      // Typing a profile's id into a header is not switching to it.
      it("refuses a first PIN when the header names the profile but carries no token for it", async () => {
        prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
        const app = await buildApp();

        const response = await app.inject({
          method: "PATCH",
          url: `/profiles/${PROFILE_ID}`,
          headers: { "x-profile-id": PROFILE_ID, "x-profile-token": mintProfileToken(OTHER_PROFILE_ID, null) },
          payload: { pin: "9999" },
        });

        expect(response.statusCode).toBe(403);
        expect(response.json().code).toBe("profile_not_active");
        expect(prismaMock.profile.update).not.toHaveBeenCalled();
      });

      // The header is optional on a single-profile install, where the only
      // profile there is is the one the caller is in.
      it("allows a first PIN with no header when only one profile exists", async () => {
        prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
        prismaMock.profile.findMany.mockResolvedValue([{ id: PROFILE_ID, pinHash: null }]);
        prismaMock.profile.update.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("9999") }));
        const app = await buildApp();

        const response = await app.inject({ method: "PATCH", url: `/profiles/${PROFILE_ID}`, payload: { pin: "9999" } });

        expect(response.statusCode).toBe(200);
      });

      it("refuses a first PIN with no header once a second profile exists", async () => {
        prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: null });
        prismaMock.profile.findMany.mockResolvedValue([
          { id: PROFILE_ID, pinHash: null },
          { id: OTHER_PROFILE_ID, pinHash: null },
        ]);
        const app = await buildApp();

        const response = await app.inject({ method: "PATCH", url: `/profiles/${PROFILE_ID}`, payload: { pin: "9999" } });

        expect(response.statusCode).toBe(403);
        expect(prismaMock.profile.update).not.toHaveBeenCalled();
      });

      // Changing one carries its own proof, so it stays available from anywhere
      // — including the household's shared "manage profiles" screen.
      it("still lets another profile change an existing PIN with the current one", async () => {
        prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("1234") });
        prismaMock.profile.update.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("9999") }));
        const app = await buildApp();

        const response = await app.inject({
          method: "PATCH",
          url: `/profiles/${PROFILE_ID}`,
          headers: { "x-profile-id": OTHER_PROFILE_ID },
          payload: { pin: "9999", currentPin: "1234" },
        });

        expect(response.statusCode).toBe(200);
      });
    });

    describe("kids rules", () => {
      const KIDS_ID = "33333333-3333-4333-8333-333333333333";
      const storedAt = new Date("2026-11-12T09:00:00.000Z");
      const kidsRow = (extra: Record<string, unknown> = {}) => ({
        ...profileRow({ id: KIDS_ID, name: "Kid", pinHash: null }),
        isKidsProfile: true,
        kidsRules: { dailyMinutes: 60 },
        kidsRulesUpdatedAt: storedAt,
        ...extra,
      });

      it("saves rules sent from the website editor, stamped now, and answers with them", async () => {
        prismaMock.profile.findUnique.mockResolvedValue(kidsRow());
        prismaMock.profile.update.mockImplementation(async ({ data }: { data: Record<string, unknown> }) =>
          profileRow({ id: KIDS_ID, name: "Kid", pinHash: null, ...data })
        );
        const app = await buildApp();

        const response = await app.inject({
          method: "PATCH",
          url: `/profiles/${KIDS_ID}`,
          payload: {
            parental: {
              kidsRules: {
                dailyMinutes: 90,
                bedtimeStartMinute: 1200,
                bedtimeEndMinute: 420,
                approvedTitlesOnly: true,
                approvedTitles: [{ ids: ["tmdb:603"], type: "movie", name: "A film" }],
              },
            },
          },
        });

        expect(response.statusCode).toBe(200);
        const data = prismaMock.profile.update.mock.calls[0]![0].data;
        expect(data.kidsRules).toMatchObject({
          autoplayEpisodeCap: 3,
          dailyMinutes: 90,
          bedtimeStartMinute: 1200,
          bedtimeEndMinute: 420,
          approvedTitlesOnly: true,
          approvedTitles: [{ ids: ["tmdb:603"], type: "movie", name: "A film", poster: null, background: null }],
        });
        expect(data.kidsRulesUpdatedAt.getTime()).toBeGreaterThan(storedAt.getTime());
        expect(response.json().profile.parental.kidsRules).toMatchObject({ dailyMinutes: 90, approvedTitlesOnly: true });
      });

      it("keeps the stored rules when the write changed them earlier, and answers with what is kept", async () => {
        prismaMock.profile.findUnique.mockResolvedValue(kidsRow());
        const app = await buildApp();

        const response = await app.inject({
          method: "PATCH",
          url: `/profiles/${KIDS_ID}`,
          payload: { parental: { kidsRules: { dailyMinutes: null, updatedAt: "2026-11-12T08:00:00.000Z" } } },
        });

        expect(response.statusCode).toBe(200);
        expect(prismaMock.profile.update).not.toHaveBeenCalled();
        expect(response.json().profile.parental.kidsRules).toMatchObject({
          dailyMinutes: 60,
          updatedAt: storedAt.toISOString(),
        });
      });

      it("rejects invalid rules", async () => {
        prismaMock.profile.findUnique.mockResolvedValue(kidsRow());
        const app = await buildApp();

        const response = await app.inject({
          method: "PATCH",
          url: `/profiles/${KIDS_ID}`,
          payload: { parental: { kidsRules: { dailyMinutes: -5 } } },
        });

        expect(response.statusCode).toBe(400);
        expect(response.json().error).toMatch(/dailyMinutes/);
        expect(prismaMock.profile.update).not.toHaveBeenCalled();
      });

      it("keeps YouTube Kids off until a parent turns it on, and off again with approved titles only", async () => {
        prismaMock.profile.findUnique.mockResolvedValue(kidsRow());
        prismaMock.profile.update.mockImplementation(async ({ data }: { data: Record<string, unknown> }) =>
          profileRow({ id: KIDS_ID, name: "Kid", pinHash: null, ...data })
        );
        const app = await buildApp();

        // Rules stored before the switch existed read as off.
        const other = await app.inject({
          method: "PATCH",
          url: `/profiles/${KIDS_ID}`,
          payload: { parental: { kidsRules: { hardStop: true } } },
        });
        expect(other.json().profile.parental.kidsRules).toMatchObject({ hardStop: true, youTubeKids: false });

        const on = await app.inject({
          method: "PATCH",
          url: `/profiles/${KIDS_ID}`,
          payload: { parental: { kidsRules: { youTubeKids: true } } },
        });
        expect(on.statusCode).toBe(200);
        expect(on.json().profile.parental.kidsRules).toMatchObject({ youTubeKids: true });

        prismaMock.profile.findUnique.mockResolvedValue(kidsRow({ kidsRules: { dailyMinutes: 60, youTubeKids: true } }));
        const approvedOnly = await app.inject({
          method: "PATCH",
          url: `/profiles/${KIDS_ID}`,
          payload: { parental: { kidsRules: { approvedTitlesOnly: true } } },
        });
        expect(approvedOnly.statusCode).toBe(200);
        expect(approvedOnly.json().profile.parental.kidsRules).toMatchObject({ approvedTitlesOnly: true, youTubeKids: false });
      });

      it("rejects a YouTube Kids switch that isn't a boolean", async () => {
        prismaMock.profile.findUnique.mockResolvedValue(kidsRow());
        const app = await buildApp();

        const response = await app.inject({
          method: "PATCH",
          url: `/profiles/${KIDS_ID}`,
          payload: { parental: { kidsRules: { youTubeKids: "on" } } },
        });

        expect(response.statusCode).toBe(400);
        expect(response.json().error).toMatch(/youTubeKids/);
        expect(prismaMock.profile.update).not.toHaveBeenCalled();
      });

      it("rejects half a bedtime once merged with what is stored", async () => {
        prismaMock.profile.findUnique.mockResolvedValue(kidsRow());
        const app = await buildApp();

        const response = await app.inject({
          method: "PATCH",
          url: `/profiles/${KIDS_ID}`,
          payload: { parental: { kidsRules: { bedtimeStartMinute: 1200 } } },
        });

        expect(response.statusCode).toBe(400);
        expect(prismaMock.profile.update).not.toHaveBeenCalled();
      });

      it("refuses kids rules from a caller acting as a kids profile, tighter or looser", async () => {
        prismaMock.profile.findUnique.mockResolvedValue({ ...kidsRow(), accountId: ACCOUNT_ID });
        const app = await buildApp(SESSION);

        const asKid = { "x-profile-id": KIDS_ID, "x-profile-token": mintProfileToken(KIDS_ID, null) };
        for (const kidsRules of [{ dailyMinutes: null }, { dailyMinutes: 15 }]) {
          const response = await app.inject({
            method: "PATCH",
            url: `/profiles/${KIDS_ID}`,
            headers: asKid,
            payload: { parental: { kidsRules } },
          });
          expect(response.statusCode).toBe(403);
          expect(response.json().code).toBe("parental_authority_required");
        }
        expect(prismaMock.profile.update).not.toHaveBeenCalled();
      });
    });
  });

  // The PIN guards the whole profile, not only the PIN itself.
  describe("PATCH of a PIN-protected profile needs proof", () => {
    const locked = () =>
      prismaMock.profile.findUnique.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alice", pinHash: hashPin("1234") }));

    it("refuses a rename with neither the profile's token nor its PIN", async () => {
      locked();
      const app = await buildApp();

      const response = await app.inject({ method: "PATCH", url: `/profiles/${PROFILE_ID}`, payload: { name: "Mallory" } });

      expect(response.statusCode).toBe(401);
      // Not profile_verification_required, which the web client treats as its
      // own active profile having locked.
      expect(response.json().code).toBe("profile_pin_required");
      expect(prismaMock.profile.update).not.toHaveBeenCalled();
    });

    it("renames with the profile's own token", async () => {
      locked();
      prismaMock.profile.update.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alicia", pinHash: hashPin("1234") }));
      const app = await buildApp();

      const response = await app.inject({
        method: "PATCH",
        url: `/profiles/${PROFILE_ID}`,
        headers: { "x-profile-token": mintProfileToken(PROFILE_ID, hashPin("1234")) },
        payload: { name: "Alicia" },
      });

      expect(response.statusCode).toBe(200);
    });

    it("renames with the correct currentPin, and counts a wrong one", async () => {
      locked();
      prismaMock.profile.update.mockResolvedValue(profileRow({ id: PROFILE_ID, name: "Alicia", pinHash: hashPin("1234") }));
      const app = await buildApp();

      const wrong = await app.inject({
        method: "PATCH",
        url: `/profiles/${PROFILE_ID}`,
        payload: { name: "Alicia", currentPin: "0000" },
      });
      expect(wrong.statusCode).toBe(401);
      expect(prismaMock.kV.upsert).toHaveBeenCalled();
      expect(prismaMock.profile.update).not.toHaveBeenCalled();

      const right = await app.inject({
        method: "PATCH",
        url: `/profiles/${PROFILE_ID}`,
        payload: { name: "Alicia", currentPin: "1234" },
      });
      expect(right.statusCode).toBe(200);
    });

    it("refuses a token minted for another profile", async () => {
      locked();
      const app = await buildApp();

      const response = await app.inject({
        method: "PATCH",
        url: `/profiles/${PROFILE_ID}`,
        headers: { "x-profile-token": mintProfileToken(OTHER_PROFILE_ID, hashPin("1234")) },
        payload: { avatarColorHex: "#112233" },
      });

      expect(response.statusCode).toBe(401);
    });
  });

  describe("GET /profiles/:id/summary", () => {
    it("401s a PIN-protected profile without its token", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: hashPin("1234"), accountId: null });
      const app = await buildApp();

      const response = await app.inject({ method: "GET", url: `/profiles/${PROFILE_ID}/summary` });

      expect(response.statusCode).toBe(401);
      expect(response.json().code).toBe("profile_pin_required");
    });
  });

  // A kids profile may make itself stricter, never lift its own limits.
  describe("parental limits", () => {
    const KIDS_ID = PROFILE_ID;
    const PARENT_ID = OTHER_PROFILE_ID;
    const kids = profileRow({ id: KIDS_ID, name: "Kid", pinHash: null });
    Object.assign(kids, { accountId: ACCOUNT_ID, isKidsProfile: true, maxRating: "PARENTAL_GUIDANCE", allowUnrated: false });

    /** The account's two profiles: the kid's, and a parent's with or without a PIN. */
    const household = (parentPin: string | null) => {
      const parent = { ...profileRow({ id: PARENT_ID, name: "Parent", pinHash: parentPin }), accountId: ACCOUNT_ID };
      prismaMock.profile.findUnique.mockImplementation(async ({ where }: { where: { id: string } }) =>
        where.id === KIDS_ID ? kids : where.id === PARENT_ID ? parent : null
      );
      prismaMock.profile.findMany.mockResolvedValue([kids, parent]);
      prismaMock.profile.count.mockResolvedValue(1);
      prismaMock.profile.update.mockImplementation(async ({ data }: { data: object }) => ({ ...kids, ...data }));
      prismaMock.profile.create.mockImplementation(async ({ data }: { data: object }) => ({
        ...profileRow({ id: "33333333-3333-4333-8333-333333333333", name: "New", pinHash: null }),
        ...data,
      }));
    };

    const patchKids = (app: FastifyInstance, headers: Record<string, string>, parental: object) =>
      app.inject({ method: "PATCH", url: `/profiles/${KIDS_ID}`, headers, payload: { parental } });

    describe("the account's last grown-up (#980)", () => {
      /** How many grown-up profiles other than the one asked about the account has. */
      const otherGrownUps = (n: number) =>
        prismaMock.profile.count.mockImplementation(async ({ where }: { where: { isKidsProfile?: boolean } }) =>
          where.isKidsProfile === false ? n : 2
        );
      const patchParent = (app: FastifyInstance, parental: object) =>
        app.inject({
          method: "PATCH",
          url: `/profiles/${PARENT_ID}`,
          headers: { "x-profile-id": PARENT_ID },
          payload: { parental },
        });

      it("refuses making the only grown-up profile a kids profile", async () => {
        household(null);
        otherGrownUps(0);
        const app = await buildApp(SESSION);

        const response = await patchParent(app, { isKidsProfile: true });

        expect(response.statusCode).toBe(409);
        expect(response.json().code).toBe("last_grown_up_profile");
        expect(prismaMock.profile.update).not.toHaveBeenCalled();
      });

      it("lets a grown-up become a kids profile while another grown-up remains", async () => {
        household(null);
        otherGrownUps(1);
        const app = await buildApp(SESSION);

        const response = await patchParent(app, { isKidsProfile: true });

        expect(response.statusCode).toBe(200);
      });

      it("still lets the only grown-up tighten its rating without kids mode", async () => {
        household(null);
        otherGrownUps(0);
        const app = await buildApp(SESSION);

        const response = await patchParent(app, { maxRating: "TEENS" });

        expect(response.statusCode).toBe(200);
      });

      it("refuses deleting the only grown-up while kids profiles remain", async () => {
        household(null);
        otherGrownUps(0);
        const app = await buildApp(SESSION);

        const response = await app.inject({
          method: "DELETE",
          url: `/profiles/${PARENT_ID}`,
          headers: { "x-profile-id": PARENT_ID },
        });

        expect(response.statusCode).toBe(409);
        expect(response.json().code).toBe("last_grown_up_profile");
        expect(prismaMock.profile.delete).not.toHaveBeenCalled();
      });

      it("recounts under the account lock, so two grown-ups deleted at once can't both go", async () => {
        household(null);
        // Profiles in the account, then the other grown-ups as first counted,
        // then again inside the delete's transaction, after a concurrent
        // delete of the other grown-up committed.
        prismaMock.profile.count.mockResolvedValueOnce(3).mockResolvedValueOnce(1).mockResolvedValueOnce(0);
        const executeRaw = vi.fn();
        prismaMock.$transaction.mockImplementation(async (callback: (tx: typeof prismaMock) => unknown) =>
          callback({ ...prismaMock, $executeRaw: executeRaw })
        );
        const app = await buildApp(SESSION);

        const response = await app.inject({
          method: "DELETE",
          url: `/profiles/${PARENT_ID}`,
          headers: { "x-profile-id": PARENT_ID },
        });

        expect(response.statusCode).toBe(409);
        expect(executeRaw).toHaveBeenCalled();
        expect(prismaMock.profile.delete).not.toHaveBeenCalled();
      });

      it("judges a delete on the profile as it is under the lock, not as first read", async () => {
        // Read as a kids profile, so no grown-up count would be needed; by the
        // time the delete holds the account lock it was made a grown-up, and
        // the account's other grown-up was deleted meanwhile.
        household(null);
        prismaMock.profile.count.mockResolvedValueOnce(2).mockResolvedValueOnce(0);
        prismaMock.$queryRaw.mockResolvedValue([{ isKidsProfile: false }]);
        const app = await buildApp(SESSION);

        const response = await app.inject({
          method: "DELETE",
          url: `/profiles/${KIDS_ID}`,
          headers: { "x-profile-id": PARENT_ID },
        });

        expect(response.statusCode).toBe(409);
        expect(response.json().code).toBe("last_grown_up_profile");
        expect(prismaMock.profile.delete).not.toHaveBeenCalled();
      });

      it("refuses an account's first profile being a kids profile", async () => {
        household(null);
        prismaMock.profile.findMany.mockResolvedValue([]);
        prismaMock.profile.count.mockResolvedValue(0);
        const app = await buildApp(SESSION);

        const response = await app.inject({
          method: "POST",
          url: "/profiles",
          payload: { name: "Kid", parental: { isKidsProfile: true } },
        });

        expect(response.statusCode).toBe(409);
        expect(prismaMock.profile.create).not.toHaveBeenCalled();
      });
    });

    it("refuses a kids profile lifting its own limits", async () => {
      household(null);
      const app = await buildApp(SESSION);

      const asKid = { "x-profile-id": KIDS_ID, "x-profile-token": mintProfileToken(KIDS_ID, null) };
      for (const parental of [{ isKidsProfile: false }, { maxRating: "ADULTS_ONLY" }, { maxRating: null }, { allowUnrated: true }]) {
        const response = await patchKids(app, asKid, parental);
        expect(response.statusCode).toBe(403);
        expect(response.json().code).toBe("parental_authority_required");
      }
      expect(prismaMock.profile.update).not.toHaveBeenCalled();
    });

    it("lets a kids profile tighten its own limits", async () => {
      household(null);
      const app = await buildApp(SESSION);

      const response = await patchKids(app, { "x-profile-id": KIDS_ID }, { maxRating: "ALL_AGES" });

      expect(response.statusCode).toBe(200);
    });

    // #1157: the website sends only what changed, so a rename is judged as a
    // rename, and leaves the limits as they stand.
    it("lets a kids profile rename itself with a body that leaves the limits out", async () => {
      household(null);
      const app = await buildApp(SESSION);

      const asKid = { "x-profile-id": KIDS_ID, "x-profile-token": mintProfileToken(KIDS_ID, null) };
      const response = await app.inject({
        method: "PATCH",
        url: `/profiles/${KIDS_ID}`,
        headers: asKid,
        payload: { name: "Sam", avatarId: "fetch:fox" },
      });

      expect(response.statusCode).toBe(200);
      const written = prismaMock.profile.update.mock.calls[0]?.[0] as { data: Record<string, unknown> };
      expect(written.data).toEqual({ name: "Sam", avatarId: "fetch:fox" });
      expect(response.json().profile.parental).toMatchObject({ isKidsProfile: true, maxRating: "PARENTAL_GUIDANCE" });
    });

    it("lets a parent's profile lift the limits", async () => {
      household(null);
      const app = await buildApp(SESSION);

      const response = await patchKids(app, { "x-profile-id": PARENT_ID }, { isKidsProfile: false, maxRating: null });

      expect(response.statusCode).toBe(200);
    });

    it("needs a PIN-protected parent's token, not just its id", async () => {
      household(hashPin("4321"));
      const app = await buildApp(SESSION);

      const spoofed = await patchKids(app, { "x-profile-id": PARENT_ID }, { maxRating: "ADULTS_ONLY" });
      expect(spoofed.statusCode).toBe(403);

      const unlocked = await patchKids(
        app,
        { "x-profile-id": PARENT_ID, "x-profile-token": mintProfileToken(PARENT_ID, hashPin("4321")) },
        { maxRating: "ADULTS_ONLY" }
      );
      expect(unlocked.statusCode).toBe(200);
    });

    it("refuses a request naming no profile while the account has a kids profile", async () => {
      household(null);
      const app = await buildApp(SESSION);

      const response = await patchKids(app, {}, { isKidsProfile: false });

      expect(response.statusCode).toBe(403);
    });

    it("leaves the operator's API_TOKEN able to lift them", async () => {
      household(null);
      const app = await buildApp();

      const response = await patchKids(app, {}, { isKidsProfile: false });

      expect(response.statusCode).toBe(200);
    });

    // #553: the check and the write are one step, so a grown-up tightening
    // the limits between them can't be undone by a value that was fine a
    // moment earlier.
    describe("a tightening that lands mid-request", () => {
      /** The stored limits start at TEENS; the first guarded write finds a parent has just set ALL_AGES. */
      const tightenedMidRequest = () => {
        household(null);
        const stored = { ...kids, maxRating: "TEENS" };
        let tightened = false;
        prismaMock.profile.findUnique.mockImplementation(async ({ where }: { where: { id: string } }) =>
          where.id === KIDS_ID ? { ...stored } : where.id === PARENT_ID ? { ...kids, id: PARENT_ID } : null
        );
        prismaMock.profile.update.mockImplementation(
          async ({ where, data }: { where: Record<string, unknown>; data: object }) => {
            if (!tightened) {
              tightened = true;
              stored.maxRating = "ALL_AGES";
            }
            if ("maxRating" in where && where.maxRating !== stored.maxRating) throw recordNotFound();
            return Object.assign(stored, data);
          }
        );
        return stored;
      };

      it("re-checks against the tightened limits and refuses what is now a loosening", async () => {
        const stored = tightenedMidRequest();
        const app = await buildApp(SESSION);

        const response = await patchKids(app, { "x-profile-id": KIDS_ID }, { maxRating: "TEENS" });

        expect(response.statusCode).toBe(403);
        expect(response.json().code).toBe("parental_authority_required");
        expect(stored.maxRating).toBe("ALL_AGES");
        expect(prismaMock.profile.update).toHaveBeenCalledWith(
          expect.objectContaining({ where: expect.objectContaining({ id: KIDS_ID, maxRating: "TEENS" }) })
        );
      });

      it("answers 409 and writes nothing when the limits keep changing", async () => {
        household(null);
        prismaMock.profile.update.mockRejectedValue(recordNotFound());
        const app = await buildApp(SESSION);

        const response = await app.inject({
          method: "PATCH",
          url: `/profiles/${KIDS_ID}`,
          headers: { "x-profile-id": PARENT_ID },
          payload: { name: "Kiddo", parental: { maxRating: "TEENS" } },
        });

        expect(response.statusCode).toBe(409);
        expect(response.json().code).toBe("parental_limits_changed");
        expect(prismaMock.profile.update).toHaveBeenCalledTimes(3);
      });
    });

    it("refuses a kids profile adding a profile, and lets a parent add one", async () => {
      household(null);
      const app = await buildApp(SESSION);

      const asKid = await app.inject({
        method: "POST",
        url: "/profiles",
        headers: { "x-profile-id": KIDS_ID },
        payload: { name: "Totally a grown-up" },
      });
      expect(asKid.statusCode).toBe(403);
      expect(prismaMock.profile.create).not.toHaveBeenCalled();

      const asParent = await app.inject({
        method: "POST",
        url: "/profiles",
        headers: { "x-profile-id": PARENT_ID },
        payload: { name: "Grandma" },
      });
      expect(asParent.statusCode).toBe(201);
    });
  });

  describe("DELETE /profiles/:id", () => {
    it("rejects deleting the last remaining profile", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice" });
      prismaMock.profile.count.mockResolvedValue(1);
      const app = await buildApp();

      const response = await app.inject({ method: "DELETE", url: `/profiles/${PROFILE_ID}` });

      expect(response.statusCode).toBe(400);
      expect(prismaMock.profile.delete).not.toHaveBeenCalled();
    });

    it("deletes a profile when more than one exists", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, name: "Alice" });
      prismaMock.profile.count.mockResolvedValue(2);
      const app = await buildApp();

      const response = await app.inject({ method: "DELETE", url: `/profiles/${PROFILE_ID}` });

      expect(response.statusCode).toBe(204);
      expect(prismaMock.profile.delete).toHaveBeenCalledWith({ where: { id: PROFILE_ID } });
    });

    describe("a PIN-protected profile requires proof of the PIN", () => {
      const lockedProfile = { id: PROFILE_ID, name: "Alice", pinHash: hashPin("1234") };

      beforeEach(() => {
        prismaMock.profile.findUnique.mockResolvedValue(lockedProfile);
        prismaMock.profile.count.mockResolvedValue(2);
        process.env.API_TOKEN = "test-api-token";
      });

      it("refuses a delete with no currentPin and records a failed attempt", async () => {
        const app = await buildApp();

        const response = await app.inject({ method: "DELETE", url: `/profiles/${PROFILE_ID}` });

        expect(response.statusCode).toBe(401);
        expect(prismaMock.profile.delete).not.toHaveBeenCalled();
        expect(prismaMock.$transaction).toHaveBeenCalled();
      });

      it("refuses an incorrect currentPin", async () => {
        const app = await buildApp();

        const response = await app.inject({
          method: "DELETE",
          url: `/profiles/${PROFILE_ID}`,
          payload: { currentPin: "0000" },
        });

        expect(response.statusCode).toBe(401);
        expect(prismaMock.profile.delete).not.toHaveBeenCalled();
      });

      it("deletes when the correct currentPin is given", async () => {
        const app = await buildApp();

        const response = await app.inject({
          method: "DELETE",
          url: `/profiles/${PROFILE_ID}`,
          payload: { currentPin: "1234" },
        });

        expect(response.statusCode).toBe(204);
        expect(prismaMock.profile.delete).toHaveBeenCalledWith({ where: { id: PROFILE_ID } });
      });

      it("deletes without a PIN when the caller holds this profile's access token", async () => {
        const { mintProfileToken } = await import("../lib/profile-token.js");
        const app = await buildApp();

        const response = await app.inject({
          method: "DELETE",
          url: `/profiles/${PROFILE_ID}`,
          headers: { "x-profile-token": mintProfileToken(PROFILE_ID, lockedProfile.pinHash) },
        });

        expect(response.statusCode).toBe(204);
      });

      it("ignores an access token minted for a different profile", async () => {
        const { mintProfileToken } = await import("../lib/profile-token.js");
        const app = await buildApp();

        const response = await app.inject({
          method: "DELETE",
          url: `/profiles/${PROFILE_ID}`,
          headers: { "x-profile-token": mintProfileToken("22222222-2222-4222-8222-222222222222", lockedProfile.pinHash) },
        });

        expect(response.statusCode).toBe(401);
        expect(prismaMock.profile.delete).not.toHaveBeenCalled();
      });

      it("returns 429 while the profile is locked out", async () => {
        prismaMock.kV.findUnique.mockResolvedValue({
          value: JSON.stringify({ count: 0, lockedUntil: new Date(Date.now() + 60_000).toISOString() }),
        });
        const app = await buildApp();

        const response = await app.inject({
          method: "DELETE",
          url: `/profiles/${PROFILE_ID}`,
          payload: { currentPin: "1234" },
        });

        expect(response.statusCode).toBe(429);
        expect(prismaMock.profile.delete).not.toHaveBeenCalled();
      });
    });
  });

  describe("POST /profiles/:id/addon-url/rotate", () => {
    const row = (pinHash: string | null) => ({
      ...profileRow({ id: PROFILE_ID, name: "Alice", pinHash }),
      accountId: ACCOUNT_ID,
      stremioKeyGeneration: 0,
    });

    it("moves the profile to its next key generation and answers with the new URL", async () => {
      process.env.API_TOKEN = "test-api-token";
      prismaMock.profile.findUnique.mockResolvedValue(row(null));
      prismaMock.profile.update.mockResolvedValue({ id: PROFILE_ID, name: "Alice", accountId: ACCOUNT_ID, stremioKeyGeneration: 1 });
      const app = await buildApp(SESSION);

      const response = await app.inject({ method: "POST", url: `/profiles/${PROFILE_ID}/addon-url/rotate`, payload: {} });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.profile.update).toHaveBeenCalledWith(
        expect.objectContaining({ where: { id: PROFILE_ID }, data: { stremioKeyGeneration: { increment: 1 } } })
      );
      const { deriveStremioProfileKey } = await import("@fetch/shared");
      const body = response.json<{ stremioProfileKey: string; stremioManifestPath: string }>();
      expect(body.stremioProfileKey).toBe(deriveStremioProfileKey("test-api-token", PROFILE_ID, 1));
      expect(body.stremioProfileKey).not.toBe(deriveStremioProfileKey("test-api-token", PROFILE_ID, 0));
      expect(body.stremioManifestPath).toBe(`/addon/stremio/${body.stremioProfileKey}/manifest.json`);
    });

    it("asks a PIN-protected profile for its PIN", async () => {
      prismaMock.profile.findUnique.mockResolvedValue(row(hashPin("1234")));
      const app = await buildApp(SESSION);

      const missing = await app.inject({ method: "POST", url: `/profiles/${PROFILE_ID}/addon-url/rotate`, payload: {} });
      expect(missing.statusCode).toBe(401);
      expect(missing.json().code).toBe("profile_pin_required");

      const wrong = await app.inject({
        method: "POST",
        url: `/profiles/${PROFILE_ID}/addon-url/rotate`,
        payload: { currentPin: "9999" },
      });
      expect(wrong.statusCode).toBe(401);
      expect(prismaMock.profile.update).not.toHaveBeenCalled();
    });

    it("answers another account's profile as missing", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ ...row(null), accountId: "someone-else" });
      const app = await buildApp(SESSION);

      const response = await app.inject({ method: "POST", url: `/profiles/${PROFILE_ID}/addon-url/rotate`, payload: {} });
      expect(response.statusCode).toBe(404);
      expect(prismaMock.profile.update).not.toHaveBeenCalled();
    });
  });

  describe("GET /profiles/:id/addon-url/generation", () => {
    it("is there for the addon service only", async () => {
      process.env.API_TOKEN = "test-api-token";
      prismaMock.profile.findUnique.mockResolvedValue({ stremioKeyGeneration: 3 });
      const app = await buildApp();
      const { deriveServiceToken, SERVICE_TOKEN_HEADER } = await import("@fetch/shared");

      const plain = await app.inject({ method: "GET", url: `/profiles/${PROFILE_ID}/addon-url/generation` });
      expect(plain.statusCode).toBe(404);

      const service = await app.inject({
        method: "GET",
        url: `/profiles/${PROFILE_ID}/addon-url/generation`,
        headers: { [SERVICE_TOKEN_HEADER]: deriveServiceToken("test-api-token") },
      });
      expect(service.statusCode).toBe(200);
      expect(service.json()).toEqual({ generation: 3 });
    });
  });

  // The add-on service holds no API_TOKEN since #637, so it can't derive a
  // profile's key to check a signed URL against: it asks here instead.
  describe("GET /profiles/:id/addon-url/verify", () => {
    const verify = async (key: string | null, serviceToken: string | null) => {
      const app = await buildApp();
      const headers: Record<string, string> = {};
      if (serviceToken) headers["x-fetch-service-token"] = serviceToken;
      if (key) headers["x-fetch-stremio-profile-key"] = key;
      return app.inject({ method: "GET", url: `/profiles/${PROFILE_ID}/addon-url/verify`, headers });
    };

    beforeEach(() => {
      process.env.API_TOKEN = "test-api-token";
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, stremioKeyGeneration: 2 });
    });

    it("confirms the profile's current key, derived exactly as installed URLs were", async () => {
      const { deriveServiceToken, deriveStremioProfileKey } = await import("@fetch/shared");
      const response = await verify(deriveStremioProfileKey("test-api-token", PROFILE_ID, 2), deriveServiceToken("test-api-token"));
      expect(response.statusCode).toBe(200);
      expect(response.json()).toEqual({ generation: 2 });
    });

    it("answers a replaced key, another profile's, or none as not found", async () => {
      const { deriveServiceToken, deriveStremioProfileKey } = await import("@fetch/shared");
      const service = deriveServiceToken("test-api-token");
      expect((await verify(deriveStremioProfileKey("test-api-token", PROFILE_ID, 1), service)).statusCode).toBe(404);
      expect((await verify(deriveStremioProfileKey("test-api-token", OTHER_PROFILE_ID, 2), service)).statusCode).toBe(404);
      expect((await verify(null, service)).statusCode).toBe(404);
    });

    it("is not there for anything but the add-on service", async () => {
      const { deriveStremioProfileKey } = await import("@fetch/shared");
      const response = await verify(deriveStremioProfileKey("test-api-token", PROFILE_ID, 2), null);
      expect(response.statusCode).toBe(404);
    });

    it("answers a profile that doesn't exist as not found", async () => {
      prismaMock.profile.findUnique.mockResolvedValue(null);
      const { deriveServiceToken, deriveStremioProfileKey } = await import("@fetch/shared");
      const response = await verify(deriveStremioProfileKey("test-api-token", PROFILE_ID, 2), deriveServiceToken("test-api-token"));
      expect(response.statusCode).toBe(404);
    });
  });
});
