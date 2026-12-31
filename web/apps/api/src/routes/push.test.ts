import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import type { AuthPrincipal } from "../lib/request-auth.js";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const ENDPOINT = "https://fcm.googleapis.com/fcm/send/abc123";

const prismaMock = {
  pushSubscription: { upsert: vi.fn(), deleteMany: vi.fn(), findUnique: vi.fn(), findMany: vi.fn(), updateMany: vi.fn() },
};

const sendPushToSubscription = vi.fn();

const getPushPublicKey = vi.fn();
const resolvePushEndpoint = vi.fn();

vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));
vi.mock("../lib/push.js", () => ({
  getPushPublicKey: () => getPushPublicKey(),
  sendPushToSubscription: (...a: unknown[]) => sendPushToSubscription(...a),
}));
vi.mock("../lib/ssrf.js", () => ({ resolvePushEndpoint: (...a: unknown[]) => resolvePushEndpoint(...a) }));
const OWN_ACCOUNT = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
  ownsProfile: (_request: unknown, profile: { accountId: string | null }) => profile.accountId === OWN_ACCOUNT,
}));

const buildApp = (auth?: AuthPrincipal): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./push.js"), {}, auth);

const SESSION = { kind: "session", sessionId: "s1", accountId: OWN_ACCOUNT } as AuthPrincipal;

const subscribeBody = (over: Record<string, unknown> = {}) => ({
  endpoint: ENDPOINT,
  keys: { p256dh: "p256dh-value", auth: "auth-value" },
  ...over,
});

describe("push routes", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getPushPublicKey.mockResolvedValue("vapid-public-key");
    resolvePushEndpoint.mockResolvedValue(true);
    prismaMock.pushSubscription.upsert.mockResolvedValue({});
    prismaMock.pushSubscription.findMany.mockResolvedValue([]);
    prismaMock.pushSubscription.deleteMany.mockResolvedValue({ count: 1 });
  });

  describe("GET /push/public-key", () => {
    it("returns the VAPID public key", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/push/public-key" });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ publicKey: "vapid-public-key" });
    });
  });

  describe("POST /push/subscribe", () => {
    it("stores a subscription against the calling profile", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/push/subscribe", payload: subscribeBody() });

      expect(res.statusCode).toBe(201);
      expect(prismaMock.pushSubscription.upsert).toHaveBeenCalledWith({
        where: { endpoint: ENDPOINT },
        create: { endpoint: ENDPOINT, p256dh: "p256dh-value", auth: "auth-value", profileId: PROFILE_ID, sessionId: null },
        update: { p256dh: "p256dh-value", auth: "auth-value", profileId: PROFILE_ID, sessionId: null },
      });
    });

    it("notes the sign-in it was made from, which ends it", async () => {
      const app = await buildApp(SESSION);
      await app.inject({ method: "POST", url: "/push/subscribe", payload: subscribeBody() });

      expect(prismaMock.pushSubscription.upsert).toHaveBeenCalledWith(
        expect.objectContaining({
          create: expect.objectContaining({ sessionId: "s1" }),
          update: expect.objectContaining({ sessionId: "s1" }),
        })
      );
    });

    it("drops the profile's oldest past twenty", async () => {
      prismaMock.pushSubscription.findMany.mockResolvedValue([{ id: "oldest" }]);
      const app = await buildApp(SESSION);
      await app.inject({ method: "POST", url: "/push/subscribe", payload: subscribeBody() });

      expect(prismaMock.pushSubscription.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: { profileId: PROFILE_ID, endpoint: { not: ENDPOINT } }, orderBy: { createdAt: "desc" }, skip: 19 })
      );
      expect(prismaMock.pushSubscription.deleteMany).toHaveBeenCalledWith({ where: { id: { in: ["oldest"] } } });
    });

    it.each([
      { kind: "pat", tokenId: "t", accountId: OWN_ACCOUNT, readOnly: false },
      { kind: "device", deviceId: "d", accountId: OWN_ACCOUNT },
    ] as AuthPrincipal[])("is only for a browser, not a $kind", async (auth) => {
      const app = await buildApp(auth);
      const res = await app.inject({ method: "POST", url: "/push/subscribe", payload: subscribeBody() });
      expect(res.statusCode).toBe(403);
      expect(prismaMock.pushSubscription.upsert).not.toHaveBeenCalled();
    });

    it("refuses keys no browser makes", async () => {
      const app = await buildApp(SESSION);
      const res = await app.inject({
        method: "POST",
        url: "/push/subscribe",
        payload: subscribeBody({ keys: { p256dh: "x".repeat(257), auth: "a" } }),
      });
      expect(res.statusCode).toBe(400);
    });

    it("re-subscribing rotates the keys rather than creating a second row", async () => {
      const app = await buildApp();

      await app.inject({
        method: "POST",
        url: "/push/subscribe",
        payload: subscribeBody({ keys: { p256dh: "new-p256dh", auth: "new-auth" } }),
      });

      expect(prismaMock.pushSubscription.upsert).toHaveBeenCalledWith(
        expect.objectContaining({ update: expect.objectContaining({ p256dh: "new-p256dh" }) })
      );
    });

    it("rejects an endpoint that is not a real push service", async () => {
      // Otherwise a stolen API token could point the notification job at an
      // internal address and use it as an SSRF proxy.
      resolvePushEndpoint.mockResolvedValue(false);
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/push/subscribe",
        payload: subscribeBody({ endpoint: "http://169.254.169.254/latest/meta-data" }),
      });

      expect(res.statusCode).toBe(400);
      expect(prismaMock.pushSubscription.upsert).not.toHaveBeenCalled();
    });

    it("rejects a subscription missing its keys", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/push/subscribe",
        payload: { endpoint: ENDPOINT },
      });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "keys is required" });
      expect(resolvePushEndpoint).not.toHaveBeenCalled();
    });

    it("rejects an empty key", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/push/subscribe",
        payload: subscribeBody({ keys: { p256dh: "p256dh-value", auth: "" } }),
      });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "keys.auth must not be empty" });
      expect(prismaMock.pushSubscription.upsert).not.toHaveBeenCalled();
    });

    it("rejects an endpoint that isn't a string", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/push/subscribe",
        payload: subscribeBody({ endpoint: 42 }),
      });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "endpoint must be a string" });
    });

    it("stores the endpoint trimmed", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/push/subscribe",
        payload: subscribeBody({ endpoint: `  ${ENDPOINT}  ` }),
      });

      expect(res.statusCode).toBe(201);
      expect(resolvePushEndpoint).toHaveBeenCalledWith(ENDPOINT);
      expect(prismaMock.pushSubscription.upsert).toHaveBeenCalledWith(
        expect.objectContaining({ where: { endpoint: ENDPOINT } })
      );
    });

    it("rejects a blank endpoint", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/push/subscribe",
        payload: subscribeBody({ endpoint: "   " }),
      });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "endpoint must not be empty" });
    });
  });

  describe("POST /push/unsubscribe", () => {
    it("removes only the calling profile's subscription", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/push/unsubscribe",
        payload: { endpoint: ENDPOINT },
      });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ subscribed: false });
      expect(prismaMock.pushSubscription.deleteMany).toHaveBeenCalledWith({
        where: { endpoint: ENDPOINT, profileId: PROFILE_ID },
      });
    });

    it("rejects a missing endpoint", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/push/unsubscribe", payload: {} });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "endpoint is required" });
      expect(prismaMock.pushSubscription.deleteMany).not.toHaveBeenCalled();
    });
  });
  describe("POST /push/status", () => {
    const status = async (payload: unknown) => {
      const app = await buildApp();
      return app.inject({ method: "POST", url: "/push/status", payload: payload as Record<string, unknown> });
    };

    it("says when this browser's alerts go to this profile", async () => {
      prismaMock.pushSubscription.findUnique.mockResolvedValue({ profile: { id: PROFILE_ID, name: "Alex", accountId: OWN_ACCOUNT } });
      const res = await status({ endpoint: ENDPOINT });
      expect(res.json()).toEqual({ registered: true, thisProfile: true, profileName: "Alex" });
    });

    it("names the account's other profile they go to, and moves nothing (#1152)", async () => {
      prismaMock.pushSubscription.findUnique.mockResolvedValue({
        profile: { id: "22222222-2222-4222-8222-222222222222", name: "Sam", accountId: OWN_ACCOUNT },
      });
      const res = await status({ endpoint: ENDPOINT });
      expect(res.json()).toEqual({ registered: true, thisProfile: false, profileName: "Sam" });
      expect(prismaMock.pushSubscription.upsert).not.toHaveBeenCalled();
    });

    it("does not name another account's profile", async () => {
      prismaMock.pushSubscription.findUnique.mockResolvedValue({
        profile: { id: "33333333-3333-4333-8333-333333333333", name: "Stranger", accountId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb" },
      });
      const res = await status({ endpoint: ENDPOINT });
      expect(res.json()).toEqual({ registered: true, thisProfile: false, profileName: null });
    });

    it("says when the server has no subscription for this browser", async () => {
      prismaMock.pushSubscription.findUnique.mockResolvedValue(null);
      const res = await status({ endpoint: ENDPOINT });
      expect(res.json()).toEqual({ registered: false, thisProfile: false, profileName: null });
    });

    it("rejects a missing endpoint", async () => {
      const res = await status({});
      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "endpoint is required" });
    });
  });

  describe("POST /push/test", () => {
    const SUB = { id: "sub-1", endpoint: ENDPOINT, p256dh: "p", auth: "a", profileId: PROFILE_ID };
    const test = async (payload: unknown) => {
      const app = await buildApp();
      return app.inject({ method: "POST", url: "/push/test", payload: payload as Record<string, unknown> });
    };

    it("rejects a missing endpoint", async () => {
      const res = await test({});
      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: "endpoint is required" });
      expect(sendPushToSubscription).not.toHaveBeenCalled();
    });

    it("is a 404 for another profile's subscription, and sends nothing", async () => {
      prismaMock.pushSubscription.findUnique.mockResolvedValue({ ...SUB, profileId: "22222222-2222-4222-8222-222222222222" });
      const res = await test({ endpoint: ENDPOINT });
      expect(res.statusCode).toBe(404);
      expect(sendPushToSubscription).not.toHaveBeenCalled();
    });

    it("is a 404 when no subscription has that endpoint", async () => {
      prismaMock.pushSubscription.findUnique.mockResolvedValue(null);
      const res = await test({ endpoint: ENDPOINT });
      expect(res.statusCode).toBe(404);
    });

    it("sends one test notification to this browser's subscription", async () => {
      prismaMock.pushSubscription.findUnique.mockResolvedValue(SUB);
      sendPushToSubscription.mockResolvedValue("sent");
      const res = await test({ endpoint: ENDPOINT });
      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ sent: true });
      expect(sendPushToSubscription).toHaveBeenCalledTimes(1);
      expect(sendPushToSubscription).toHaveBeenCalledWith(SUB, {
        title: "Fetch",
        body: "Test notification: push works in this browser.",
        url: "/settings",
      });
    });

    it("says when the push service has dropped the subscription", async () => {
      prismaMock.pushSubscription.findUnique.mockResolvedValue(SUB);
      sendPushToSubscription.mockResolvedValue("expired");
      const res = await test({ endpoint: ENDPOINT });
      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ sent: false, expired: true });
    });

    it("is a 502 when the push service fails otherwise", async () => {
      prismaMock.pushSubscription.findUnique.mockResolvedValue(SUB);
      sendPushToSubscription.mockRejectedValue(Object.assign(new Error("boom"), { statusCode: 500 }));
      const res = await test({ endpoint: ENDPOINT });
      expect(res.statusCode).toBe(502);
      expect(res.json().error).toMatch(/push service/);
    });
  });
});
