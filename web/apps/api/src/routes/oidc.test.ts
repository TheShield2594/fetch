import { beforeEach, describe, expect, it, vi } from "vitest";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import type { AuthPrincipal } from "../lib/request-auth.js";

// The provider side of the flow is lib/oidc.test.ts, against a real provider.
// This is what the routes do with its outcome.

const SETTINGS = {
  issuer: new URL("https://id.example"),
  clientId: "fetch",
  clientSecret: null,
  providerName: "Authentik",
  scopes: "openid profile email",
  redirectUri: "https://fetch.example/api/auth/oidc/callback",
  webBase: "https://fetch.example",
};

const oidc = {
  oidcSettings: vi.fn(),
  startOidcFlow: vi.fn(),
  consumeOidcFlow: vi.fn(),
  finishOidcFlow: vi.fn(),
  accountForIdentity: vi.fn(),
  linkIdentity: vi.fn(),
  linkedIdentity: vi.fn(),
  unlinkIdentity: vi.fn(),
};
vi.mock("../lib/oidc.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/oidc.js")>()),
  ...oidc,
}));

const prismaMock = { account: { findUnique: vi.fn() } };
vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

const recordAccountEvent = vi.fn();
vi.mock("../lib/account-events.js", () => ({
  recordAccountEvent: (...a: unknown[]) => recordAccountEvent(...a),
  requestOrigin: () => ({ userAgent: null, ipAddress: null }),
}));

const verifyOwnPassword = vi.fn();
const refuseWithoutPassword = vi.fn();
vi.mock("../lib/own-password.js", () => ({
  verifyOwnPassword: (...a: unknown[]) => verifyOwnPassword(...a),
  refuseWithoutPassword: (...a: unknown[]) => refuseWithoutPassword(...a),
}));

const createSession = vi.fn();
vi.mock("../lib/sessions.js", () => ({
  createSession: (...a: unknown[]) => createSession(...a),
  SESSION_COOKIE_MAX_AGE_SEC: 2592000,
}));

const mintTotpChallenge = vi.fn(() => "challenge.mac");
vi.mock("../lib/totp.js", () => ({ mintTotpChallenge: (...a: unknown[]) => mintTotpChallenge(...(a as [])) }));

const ACCOUNT_ID = "11111111-1111-4111-8111-111111111111";
const ACCOUNT = { id: ACCOUNT_ID, username: "alex", passwordHash: "h", totpSecret: null };
const SESSION: AuthPrincipal = { kind: "session", sessionId: "s1", accountId: ACCOUNT_ID, isAdmin: false };
const IDENTITY = { issuer: "https://id.example", subject: "person-1", label: "alex" };
const STATE = "s".repeat(43);
const NONCE = "b".repeat(43);

const buildApp = (auth: AuthPrincipal = SESSION) => buildRouteApp(() => import("./oidc.js"), {}, auth);

const callback = async (query = `code=c&state=${STATE}`) =>
  (await buildApp({ kind: "token" })).inject({
    method: "GET",
    url: `/auth/oidc/callback?${query}`,
    headers: { cookie: `other=1; __Host-fetch_oidc=${NONCE}` },
  });

const setCookies = (response: { headers: Record<string, unknown> }) => {
  const header = response.headers["set-cookie"];
  return (Array.isArray(header) ? header : [header]).map(String);
};

describe("single sign-on routes", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    oidc.oidcSettings.mockReturnValue(SETTINGS);
    oidc.startOidcFlow.mockResolvedValue({ url: "https://id.example/authorize?x=1", browserNonce: NONCE });
    prismaMock.account.findUnique.mockResolvedValue(ACCOUNT);
    verifyOwnPassword.mockResolvedValue({ ok: true });
    refuseWithoutPassword.mockResolvedValue(null);
    createSession.mockResolvedValue({ token: "fs1_new", sessionId: "s2" });
  });

  describe("when it isn't set up", () => {
    beforeEach(() => oidc.oidcSettings.mockReturnValue(null));

    it("has nothing to start, link or call back to", async () => {
      const app = await buildApp();
      expect((await app.inject({ method: "POST", url: "/auth/oidc/login" })).json()).toMatchObject({ code: "sso_off" });
      expect((await app.inject({ method: "POST", url: "/auth/oidc/link", payload: {} })).statusCode).toBe(404);
      expect((await app.inject({ method: "GET", url: "/auth/oidc/callback?code=c" })).statusCode).toBe(404);
      expect((await app.inject({ method: "GET", url: "/auth/oidc" })).json()).toEqual({
        enabled: false,
        providerName: null,
        linked: null,
      });
      expect(oidc.startOidcFlow).not.toHaveBeenCalled();
    });
  });

  it("says whether this account has linked it", async () => {
    oidc.linkedIdentity.mockResolvedValue({ label: "alex", createdAt: "2026-12-01T00:00:00.000Z", lastUsedAt: null });

    const response = await (await buildApp()).inject({ method: "GET", url: "/auth/oidc" });

    expect(response.json()).toEqual({
      enabled: true,
      providerName: "Authentik",
      linked: { label: "alex", createdAt: "2026-12-01T00:00:00.000Z", lastUsedAt: null },
    });
    expect(oidc.linkedIdentity).toHaveBeenCalledWith(ACCOUNT_ID);
  });

  it("starts a sign-in, binding it to this browser with a cookie only the callback gets", async () => {
    const response = await (await buildApp({ kind: "token" })).inject({ method: "POST", url: "/auth/oidc/login" });

    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual({ url: "https://id.example/authorize?x=1" });
    expect(oidc.startOidcFlow).toHaveBeenCalledWith(SETTINGS, "login", null);
    expect(setCookies(response)).toEqual([
      `__Host-fetch_oidc=${NONCE}; Max-Age=600; Path=/; HttpOnly; SameSite=Lax; Secure`,
    ]);
    expect(response.headers["cache-control"]).toBe("no-store");
  });

  it("says so when the provider can't be reached", async () => {
    oidc.startOidcFlow.mockRejectedValue(new Error("ECONNREFUSED"));

    const response = await (await buildApp()).inject({ method: "POST", url: "/auth/oidc/login" });

    expect(response.statusCode).toBe(502);
    expect(response.json().code).toBe("sso_unreachable");
  });

  describe("linking", () => {
    it("takes the account's password, then starts a link flow for that account", async () => {
      const response = await (await buildApp()).inject({
        method: "POST",
        url: "/auth/oidc/link",
        payload: { currentPassword: "correct-horse" },
      });

      expect(response.statusCode).toBe(200);
      expect(verifyOwnPassword).toHaveBeenCalledWith(expect.anything(), ACCOUNT, "correct-horse");
      expect(oidc.startOidcFlow).toHaveBeenCalledWith(SETTINGS, "link", { accountId: ACCOUNT_ID, sessionId: "s1" });
    });

    it("starts nothing on a wrong password", async () => {
      verifyOwnPassword.mockResolvedValue({ ok: false, status: 401, body: { code: "password_incorrect" } });

      const response = await (await buildApp()).inject({
        method: "POST",
        url: "/auth/oidc/link",
        payload: { currentPassword: "wrong" },
      });

      expect(response.statusCode).toBe(401);
      expect(oidc.startOidcFlow).not.toHaveBeenCalled();
    });

    // A personal access token acts as the account but can't add a way into it;
    // nor can a TV or API_TOKEN, which isn't an account.
    it.each<[string, AuthPrincipal]>([
      ["a personal access token", { kind: "pat", tokenId: "t1", accountId: ACCOUNT_ID, readOnly: false }],
      ["a TV", { kind: "device", deviceId: "d1", accountId: ACCOUNT_ID }],
      ["API_TOKEN", { kind: "token" }],
    ])("is closed to %s", async (_label, auth) => {
      const app = await buildApp(auth);

      expect((await app.inject({ method: "POST", url: "/auth/oidc/link", payload: { currentPassword: "x" } })).statusCode).toBe(400);
      expect((await app.inject({ method: "DELETE", url: "/auth/oidc/link" })).statusCode).toBe(400);
      expect((await app.inject({ method: "GET", url: "/auth/oidc" })).statusCode).toBe(400);
      expect(oidc.startOidcFlow).not.toHaveBeenCalled();
      expect(oidc.unlinkIdentity).not.toHaveBeenCalled();
    });

    it("takes the password to unlink too", async () => {
      refuseWithoutPassword.mockResolvedValue({ status: 401, body: { code: "password_incorrect" } });
      const response = await (await buildApp()).inject({ method: "DELETE", url: "/auth/oidc/link", payload: { currentPassword: "wrong" } });

      expect(response.statusCode).toBe(401);
      expect(refuseWithoutPassword).toHaveBeenCalledWith(expect.anything(), "wrong");
      expect(oidc.unlinkIdentity).not.toHaveBeenCalled();
    });

    it("unlinks, keeping this browser signed in, and records it", async () => {
      oidc.unlinkIdentity.mockResolvedValueOnce(true).mockResolvedValueOnce(false);
      const app = await buildApp();

      expect((await app.inject({ method: "DELETE", url: "/auth/oidc/link" })).statusCode).toBe(204);
      expect((await app.inject({ method: "DELETE", url: "/auth/oidc/link" })).statusCode).toBe(404);
      expect(oidc.unlinkIdentity).toHaveBeenCalledWith(ACCOUNT_ID, "s1");
      expect(recordAccountEvent).toHaveBeenCalledTimes(1);
      expect(recordAccountEvent).toHaveBeenCalledWith(ACCOUNT_ID, "sso_unlinked", expect.anything());
    });
  });

  describe("the callback", () => {
    it("turns away a state this browser didn't start, before looking at the code", async () => {
      oidc.consumeOidcFlow.mockResolvedValue(null);

      const response = await callback();

      expect(oidc.consumeOidcFlow).toHaveBeenCalledWith(STATE, NONCE);
      expect(oidc.finishOidcFlow).not.toHaveBeenCalled();
      expect(response.statusCode).toBe(302);
      expect(response.headers.location).toBe("https://fetch.example/#sso-error=expired");
    });

    describe("signing in", () => {
      beforeEach(() => {
        oidc.consumeOidcFlow.mockResolvedValue({ purpose: "login", accountId: null, codeVerifier: "v", nonce: "n" });
        oidc.finishOidcFlow.mockResolvedValue(IDENTITY);
      });

      it("doesn't sign in an account waiting on a new password: that is for whoever has the temporary one", async () => {
        oidc.accountForIdentity.mockResolvedValue({ accountId: ACCOUNT_ID, identityId: "i1" });
        prismaMock.account.findUnique.mockResolvedValue({ ...ACCOUNT, mustChangePassword: true });

        const response = await callback();

        expect(response.headers.location).toBe("https://fetch.example/#sso-error=password_reset");
        expect(createSession).not.toHaveBeenCalled();
      });

      it("signs the linked account in with a session cookie", async () => {
        oidc.accountForIdentity.mockResolvedValue({ accountId: ACCOUNT_ID, identityId: "i1" });

        const response = await callback();

        expect(oidc.finishOidcFlow).toHaveBeenCalledWith(SETTINGS, expect.objectContaining({ purpose: "login" }), STATE, `code=c&state=${STATE}`);
        expect(createSession).toHaveBeenCalledWith(ACCOUNT, expect.anything(), "i1");
        expect(recordAccountEvent).toHaveBeenCalledWith(ACCOUNT_ID, "sign_in", expect.objectContaining({ detail: "Single sign-on" }));
        const cookies = setCookies(response);
        expect(cookies.some((c) => c.startsWith("__Host-fetch_session=fs1_new;"))).toBe(true);
        // The flow's cookie is spent, and the last person's profile cookie goes.
        expect(cookies.some((c) => c.startsWith("__Host-fetch_oidc=; Max-Age=0"))).toBe(true);
        expect(cookies.some((c) => c.startsWith("fetch_profile=;"))).toBe(true);
        expect(response.headers.location).toBe("https://fetch.example/#sso=signed-in");
        expect(response.headers["referrer-policy"]).toBe("no-referrer");
      });

      it("asks for the second factor when the account has one, with no session yet", async () => {
        oidc.accountForIdentity.mockResolvedValue({ accountId: ACCOUNT_ID, identityId: "i1" });
        prismaMock.account.findUnique.mockResolvedValue({ ...ACCOUNT, totpSecret: "enc" });

        const response = await callback();

        expect(createSession).not.toHaveBeenCalled();
        expect(response.headers.location).toBe("https://fetch.example/#sso-totp=challenge.mac");
        // It says which link it came through, so an unlink meanwhile ends it.
        expect(mintTotpChallenge).toHaveBeenCalledWith(expect.objectContaining({ id: ACCOUNT_ID }), expect.any(Number), "i1");
      });

      it("signs nobody in for an identity no account has linked", async () => {
        oidc.accountForIdentity.mockResolvedValue(null);

        const response = await callback();

        expect(createSession).not.toHaveBeenCalled();
        expect(response.headers.location).toBe("https://fetch.example/#sso-error=not_linked");
      });

      it("says the provider refused, or that it failed", async () => {
        const { OidcCallbackError } = await import("../lib/oidc.js");
        oidc.finishOidcFlow.mockRejectedValueOnce(new OidcCallbackError("denied", "access_denied"));
        expect((await callback()).headers.location).toBe("https://fetch.example/#sso-error=denied");

        oidc.finishOidcFlow.mockRejectedValueOnce(new Error("bad signature"));
        expect((await callback()).headers.location).toBe("https://fetch.example/#sso-error=failed");
        expect(createSession).not.toHaveBeenCalled();
      });
    });

    describe("linking", () => {
      beforeEach(() => {
        oidc.consumeOidcFlow.mockResolvedValue({ purpose: "link", accountId: ACCOUNT_ID, sessionId: "s1", codeVerifier: "v", nonce: "n" });
        oidc.finishOidcFlow.mockResolvedValue(IDENTITY);
      });

      it("links the identity to the account that started it, and signs no one in", async () => {
        oidc.linkIdentity.mockResolvedValue({ ok: true });

        const response = await callback();

        expect(oidc.linkIdentity).toHaveBeenCalledWith({ accountId: ACCOUNT_ID, sessionId: "s1" }, IDENTITY);
        expect(recordAccountEvent).toHaveBeenCalledWith(ACCOUNT_ID, "sso_linked", expect.objectContaining({ detail: "alex" }));
        expect(createSession).not.toHaveBeenCalled();
        expect(response.headers.location).toBe("https://fetch.example/settings?section=single-sign-on#sso=linked");
      });

      it("doesn't link for a sign-in that ended while the provider was open", async () => {
        oidc.linkIdentity.mockResolvedValue({ ok: false, reason: "signed_out" });

        const response = await callback();

        expect(response.headers.location).toContain("#sso-error=expired");
        expect(recordAccountEvent).not.toHaveBeenCalled();
      });

      it("won't link an identity that is another account's", async () => {
        oidc.linkIdentity.mockResolvedValue({ ok: false, reason: "taken" });

        const response = await callback();

        expect(recordAccountEvent).not.toHaveBeenCalled();
        expect(response.headers.location).toBe("https://fetch.example/settings?section=single-sign-on#sso-error=taken");
      });

      it("links nothing to an account deleted in the meantime", async () => {
        prismaMock.account.findUnique.mockResolvedValue(null);

        const response = await callback();

        expect(oidc.linkIdentity).not.toHaveBeenCalled();
        expect(response.headers.location).toBe("https://fetch.example/settings?section=single-sign-on#sso-error=account_gone");
      });
    });
  });
});
