import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import Fastify, { type FastifyInstance } from "fastify";
import rateLimit from "@fastify/rate-limit";

// `lib/auth.ts` (for `bearerToken`) reaches Prisma through its session and
// device lookups; nothing here touches the database.
vi.mock("./prisma.js", () => ({ prisma: {} }));

const { browserRateLimitKey, isCredentialKey, rememberVerifiedCredential, resetVerifiedCredentialsForTests } =
  await import("./rate-limit-key.js");

const VALID = new Set(["fs_valid-one", "fs_valid-two"]);
const ADDRESS_MAX = 5;
const CREDENTIAL_MAX = 20;

let app: FastifyInstance;

/**
 * The limiter as `index.ts` registers it, in front of a stand-in for the auth
 * gate that accepts two session tokens — same phase as the real gate, so the
 * limiter runs before it exactly as in production.
 */
const buildApp = async () => {
  const instance = Fastify({ logger: false });
  instance.register(rateLimit, {
    global: true,
    max: (_request, key) => (isCredentialKey(key) ? CREDENTIAL_MAX : ADDRESS_MAX),
    timeWindow: "1 minute",
    keyGenerator: browserRateLimitKey,
  });
  instance.addHook("preParsing", async (request, reply) => {
    const token = request.headers.authorization?.slice("Bearer ".length);
    if (!token || !VALID.has(token)) return reply.code(401).send({ error: "Unauthorized" });
    request.auth = { kind: "device", deviceId: token, accountId: null };
    rememberVerifiedCredential(request);
  });
  instance.register(async (scope) => {
    scope.get("/lists", async () => ({ ok: true }));
    scope.post("/auth/login", { config: { rateLimit: { max: 3, timeWindow: "1 minute" } } }, async () => ({ ok: true }));
  });
  await instance.ready();
  return instance;
};

const get = (token: string, url = "/lists") =>
  app.inject({ method: "GET", url, headers: { authorization: `Bearer ${token}` } });

beforeEach(async () => {
  resetVerifiedCredentialsForTests();
  app = await buildApp();
});

afterEach(async () => {
  await app.close();
});

describe("browserRateLimitKey", () => {
  it("gives each verified browser behind one address its own budget", async () => {
    // Well past the address budget, from one browser…
    for (let i = 0; i < ADDRESS_MAX * 2; i++) expect((await get("fs_valid-one")).statusCode).toBe(200);
    // …and a second browser on the same address is untouched by it.
    expect((await get("fs_valid-two")).statusCode).toBe(200);
  });

  it("still limits a verified browser on its own budget", async () => {
    const codes: number[] = [];
    for (let i = 0; i < CREDENTIAL_MAX + 3; i++) codes.push((await get("fs_valid-one")).statusCode);
    expect(codes).toContain(429);
  });

  it("counts made-up credentials against the address, so rotating them escapes nothing", async () => {
    const codes: number[] = [];
    for (let i = 0; i < ADDRESS_MAX + 2; i++) codes.push((await get(`fs_bogus-${i}`)).statusCode);
    expect(codes.slice(0, ADDRESS_MAX).every((code) => code === 401)).toBe(true);
    expect(codes.slice(ADDRESS_MAX)).toEqual([429, 429]);
  });

  it("keeps a route's own limit keyed on the address, even for a verified browser", async () => {
    await get("fs_valid-one");
    const login = () =>
      app.inject({ method: "POST", url: "/auth/login", headers: { authorization: "Bearer fs_valid-one" } });
    const codes = [];
    for (let i = 0; i < 4; i++) codes.push((await login()).statusCode);
    expect(codes).toEqual([200, 200, 200, 429]);
  });

  it("does not give the shared API token or the add-on a per-credential bucket", () => {
    const request = {
      ip: "10.0.0.1",
      headers: { authorization: "Bearer shared-api-token" },
      routeOptions: { config: {} },
      auth: { kind: "token" },
    } as unknown as Parameters<typeof browserRateLimitKey>[0];
    rememberVerifiedCredential(request);
    expect(browserRateLimitKey(request)).toBe("10.0.0.1");
  });
});
