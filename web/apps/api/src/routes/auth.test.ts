import { beforeEach, describe, expect, it, vi } from "vitest";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

// Sign-in against a real database is auth.int.test.ts. This is only about how
// much hashing an attempt costs, which is what its timing gives away (#545).

const prismaMock = {
  account: { findUnique: vi.fn() },
  session: { create: vi.fn() },
  accountEvent: { create: vi.fn() },
  $queryRaw: vi.fn(async () => [{ passwordHash: ACCOUNT.passwordHash }]),
  kV: { findUnique: vi.fn(), upsert: vi.fn(), deleteMany: vi.fn() },
  $transaction: vi.fn(),
  $executeRaw: vi.fn(),
};
vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

const pinHashMock = { pinMatches: vi.fn() };
vi.mock("../lib/pin-hash.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/pin-hash.js")>()),
  hashPin: async (value: string) => `hash-of:${value}`,
  ...pinHashMock,
}));

const ACCOUNT = { id: "acc-1", username: "owner", isAdmin: true, passwordHash: "hash-of:correct-horse" };

const login = async (payload: object) => {
  const app = await buildRouteApp(() => import("./auth.js"));
  return app.inject({ method: "POST", url: "/auth/login", payload });
};

describe("POST /auth/login", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    prismaMock.account.findUnique.mockImplementation(async ({ where }: { where: { username: string } }) =>
      where.username === ACCOUNT.username ? ACCOUNT : null
    );
    prismaMock.kV.findUnique.mockResolvedValue(null);
    prismaMock.kV.deleteMany.mockResolvedValue({ count: 0 });
    prismaMock.session.create.mockResolvedValue({ id: "s1" });
    prismaMock.$transaction.mockImplementation(async (callback: (tx: typeof prismaMock) => unknown) => callback(prismaMock));
    pinHashMock.pinMatches.mockImplementation(async (value: string, hash: string) => hash === `hash-of:${value}`);
  });

  const attempts: Array<[string, object]> = [
    ["a known username and a wrong password", { username: "owner", password: "wrong-wrong" }],
    ["a known username and no password", { username: "owner", password: "" }],
    ["a known username and an over-long password", { username: "owner", password: "x".repeat(300) }],
    ["a known username and a password that isn't text", { username: "owner", password: 12345678 }],
    ["an unknown username and a wrong password", { username: "nobody", password: "wrong-wrong" }],
    ["an unknown username and no password", { username: "nobody", password: "" }],
    ["a username that can't exist", { username: "!!", password: "wrong-wrong" }],
  ];

  it.each(attempts)("compares exactly one hash for %s", async (_label, payload) => {
    const response = await login(payload);

    expect(response.statusCode).toBe(401);
    expect(pinHashMock.pinMatches).toHaveBeenCalledTimes(1);
  });

  it("compares a known username against its own hash, even with no password", async () => {
    await login({ username: "owner", password: "" });

    expect(pinHashMock.pinMatches).toHaveBeenCalledWith("x", ACCOUNT.passwordHash);
  });

  it("never signs in on the stand-in password an empty one is compared as", async () => {
    prismaMock.account.findUnique.mockResolvedValue({ ...ACCOUNT, passwordHash: "hash-of:x" });

    const response = await login({ username: "owner", password: "" });

    expect(response.statusCode).toBe(401);
  });

  it("signs in with the right password after one comparison", async () => {
    const response = await login({ username: "owner", password: "correct-horse" });

    expect(response.statusCode).toBe(200);
    expect(response.json().account).toMatchObject({ username: "owner" });
    expect(pinHashMock.pinMatches).toHaveBeenCalledTimes(1);
  });
});

// A personal access token acts as its account (lib/request-auth.ts), but the
// account itself — its password and name, its sign-ins, its second factor, its
// other tokens — and the admin's routes stay with a signed-in session.
describe("what a personal access token can't do", () => {
  const PAT = { kind: "pat", tokenId: "t1", accountId: "acc-1", readOnly: false } as const;
  const ID = "11111111-1111-4111-8111-111111111111";

  beforeEach(() => vi.clearAllMocks());

  it.each([
    ["POST", "/auth/password", 400],
    ["PATCH", "/auth/me", 400],
    ["DELETE", "/auth/me", 400],
    ["GET", "/auth/sessions", 400],
    ["DELETE", `/auth/sessions/${ID}`, 400],
    ["POST", "/auth/sessions/revoke-others", 400],
    ["POST", "/auth/session", 400],
    ["GET", "/auth/totp", 400],
    ["POST", "/auth/totp/setup", 400],
    ["POST", "/auth/invites", 403],
    ["GET", "/auth/accounts", 403],
    ["DELETE", `/auth/accounts/${ID}`, 403],
    ["POST", `/auth/accounts/${ID}/make-admin`, 403],
  ] as const)("%s %s", async (method, url, status) => {
    const app = await buildRouteApp(() => import("./auth.js"), {}, PAT);

    const response = await app.inject({ method, url, payload: { currentPassword: "x", newPassword: "y".repeat(12) } });

    expect(response.statusCode).toBe(status);
    expect(prismaMock.account.findUnique).not.toHaveBeenCalled();
    expect(pinHashMock.pinMatches).not.toHaveBeenCalled();
  });
});
