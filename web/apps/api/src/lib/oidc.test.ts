import { createHash, generateKeyPairSync, sign, type KeyObject } from "node:crypto";
import Fastify, { type FastifyInstance } from "fastify";
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";

// The whole flow against a provider running in this process: a real discovery
// document, a real JWKS and RS256-signed ID tokens, checked by the real
// `openid-client`. Only the database is a map.

const kv = new Map<string, { value: string; updatedAt: Date }>();
const prismaMock = {
  session: { count: vi.fn(async () => 1), findMany: vi.fn(async () => []), deleteMany: vi.fn(async () => ({ count: 0 })) },
  $executeRaw: vi.fn(),
  $transaction: vi.fn(async (work: (tx: unknown) => unknown): Promise<unknown> => work(prismaMock)),
  kV: {
    create: vi.fn(async ({ data }: { data: { key: string; value: string; updatedAt: Date } }) => {
      kv.set(data.key, { value: data.value, updatedAt: data.updatedAt });
    }),
    findFirst: vi.fn(async ({ where }: { where: { key: string; updatedAt: { gte: Date } } }) => {
      const row = kv.get(where.key);
      return row && row.updatedAt >= where.updatedAt.gte ? { value: row.value } : null;
    }),
    deleteMany: vi.fn(async ({ where }: { where: { key: string | { startsWith: string }; updatedAt: { gte?: Date; lt?: Date } } }) => {
      let count = 0;
      for (const [key, row] of kv) {
        const keyMatches = typeof where.key === "string" ? key === where.key : key.startsWith(where.key.startsWith);
        const timeMatches =
          (!where.updatedAt.gte || row.updatedAt >= where.updatedAt.gte) &&
          (!where.updatedAt.lt || row.updatedAt < where.updatedAt.lt);
        if (keyMatches && timeMatches) {
          kv.delete(key);
          count += 1;
        }
      }
      return { count };
    }),
  },
  oidcIdentity: {
    findUnique: vi.fn(),
    updateMany: vi.fn(async () => ({ count: 0 })),
    create: vi.fn(),
    update: vi.fn(),
    deleteMany: vi.fn(async () => ({ count: 0 })),
  },
};
vi.mock("./prisma.js", () => ({ prisma: prismaMock }));

const oidc = await import("./oidc.js");

const CLIENT_ID = "fetch";
const CLIENT_SECRET = "provider-secret";

type TokenRequest = { body: Record<string, string>; authorization: string | undefined };

/** A minimal OpenID provider. What it signs can be changed per test. */
class FakeProvider {
  app: FastifyInstance = Fastify();
  issuer = "";
  private keys = generateKeyPairSync("rsa", { modulusLength: 2048 });
  private otherKeys = generateKeyPairSync("rsa", { modulusLength: 2048 });
  authMethods = ["client_secret_basic", "client_secret_post"];
  /** The authorize request's query, as the browser would have taken it there. */
  challenges = new Map<string, { challenge: string; nonce: string }>();
  tokenRequests: TokenRequest[] = [];
  claims: Record<string, unknown> = {};
  signWithOtherKey = false;
  nonceOverride: string | null = null;

  async start() {
    this.app.removeAllContentTypeParsers();
    this.app.addContentTypeParser("application/x-www-form-urlencoded", { parseAs: "string" }, (_req, body, done) =>
      done(null, Object.fromEntries(new URLSearchParams(body as string)))
    );
    this.app.get("/.well-known/openid-configuration", async () => ({
      issuer: this.issuer,
      authorization_endpoint: `${this.issuer}/authorize`,
      token_endpoint: `${this.issuer}/token`,
      jwks_uri: `${this.issuer}/jwks`,
      response_types_supported: ["code"],
      subject_types_supported: ["public"],
      id_token_signing_alg_values_supported: ["RS256"],
      token_endpoint_auth_methods_supported: this.authMethods,
      code_challenge_methods_supported: ["S256"],
    }));
    this.app.get("/jwks", async () => ({
      keys: [{ ...this.keys.publicKey.export({ format: "jwk" }), kid: "k1", alg: "RS256", use: "sig" }],
    }));
    this.app.post("/token", async (request, reply) => {
      const body = request.body as Record<string, string>;
      this.tokenRequests.push({ body, authorization: request.headers.authorization });
      const pending = this.challenges.get(body.code ?? "");
      const verifierChallenge = createHash("sha256").update(body.code_verifier ?? "").digest("base64url");
      if (!pending || pending.challenge !== verifierChallenge) {
        return reply.code(400).send({ error: "invalid_grant" });
      }
      return {
        access_token: "at",
        token_type: "Bearer",
        expires_in: 300,
        id_token: this.idToken(pending.nonce),
      };
    });
    await this.app.listen({ host: "127.0.0.1", port: 0 });
    const address = this.app.server.address();
    if (!address || typeof address === "string") throw new Error("no port");
    this.issuer = `http://127.0.0.1:${address.port}`;
  }

  private idToken(nonce: string) {
    const now = Math.floor(Date.now() / 1000);
    const encode = (value: object) => Buffer.from(JSON.stringify(value)).toString("base64url");
    const header = encode({ alg: "RS256", kid: "k1", typ: "JWT" });
    const payload = encode({
      iss: this.issuer,
      aud: CLIENT_ID,
      sub: "person-1",
      iat: now,
      exp: now + 300,
      nonce: this.nonceOverride ?? nonce,
      preferred_username: "alex",
      ...this.claims,
    });
    const key: KeyObject = this.signWithOtherKey ? this.otherKeys.privateKey : this.keys.privateKey;
    const signature = sign("sha256", Buffer.from(`${header}.${payload}`), key).toString("base64url");
    return `${header}.${payload}.${signature}`;
  }

  /** What the provider does when the person signs in: a code for this flow, back to the callback. */
  authorize(authorizeUrl: string, code = "code-1"): string {
    const url = new URL(authorizeUrl);
    this.challenges.set(code, {
      challenge: url.searchParams.get("code_challenge") ?? "",
      nonce: url.searchParams.get("nonce") ?? "",
    });
    return new URLSearchParams({ code, state: url.searchParams.get("state") ?? "" }).toString();
  }
}

const provider = new FakeProvider();

const settingsFor = (overrides: Partial<NonNullable<ReturnType<typeof oidc.oidcSettings>>> = {}) => {
  const { settings } = oidc.readOidcSettings({
    OIDC_ISSUER: provider.issuer,
    OIDC_CLIENT_ID: CLIENT_ID,
    OIDC_CLIENT_SECRET: CLIENT_SECRET,
    FETCH_API_PUBLIC: "https://fetch.example/api",
    FETCH_WEB_PUBLIC: "https://fetch.example",
  });
  if (!settings) throw new Error("expected settings");
  return { ...settings, ...overrides };
};

/** Starts a flow and walks it through the provider; returns what the callback receives. */
const walk = async (settings = settingsFor(), purpose: "login" | "link" = "login") => {
  const started = await oidc.startOidcFlow(settings, purpose, 
    purpose === "link"
      ? { accountId: "11111111-1111-4111-8111-111111111111", sessionId: "22222222-2222-4222-8222-222222222222" }
      : null
  );
  const callbackQuery = provider.authorize(started.url);
  const state = new URLSearchParams(callbackQuery).get("state")!;
  return { started, callbackQuery, state };
};

beforeAll(async () => {
  await provider.start();
});
afterAll(async () => {
  await provider.app.close();
});

beforeEach(() => {
  kv.clear();
  vi.clearAllMocks();
  oidc.resetOidcForTests();
  provider.claims = {};
  provider.signWithOtherKey = false;
  provider.nonceOverride = null;
  provider.tokenRequests = [];
  provider.authMethods = ["client_secret_basic", "client_secret_post"];
});

describe("readOidcSettings", () => {
  it("is off, and quietly so, when nothing is set", () => {
    expect(oidc.readOidcSettings({})).toEqual({ settings: null, problems: [] });
  });

  it("says why a half-done configuration stays off", () => {
    const { settings, problems } = oidc.readOidcSettings({ OIDC_ISSUER: "https://id.example" });
    expect(settings).toBeNull();
    expect(problems).toEqual([
      "OIDC_ISSUER is set but OIDC_CLIENT_ID is not",
      "the callback address is unknown: set FETCH_PUBLIC_URL (or OIDC_REDIRECT_URI)",
      "the website's address is unknown: set FETCH_PUBLIC_URL (or FETCH_WEB_PUBLIC)",
    ]);
    expect(oidc.readOidcSettings({ OIDC_ISSUER: "ftp://id.example", OIDC_CLIENT_ID: "x" }).problems).toContain(
      "OIDC_ISSUER is not an http(s) URL"
    );
  });

  it("derives the callback from the API's public address and fills in defaults", () => {
    const { settings } = oidc.readOidcSettings({
      OIDC_ISSUER: "https://id.example/application/o/fetch/",
      OIDC_CLIENT_ID: "fetch",
      FETCH_API_PUBLIC: "https://fetch.example/api/",
      FETCH_WEB_PUBLIC: "https://fetch.example/",
    });
    expect(settings).toMatchObject({
      clientSecret: null,
      providerName: "single sign-on",
      scopes: "openid profile email",
      redirectUri: "https://fetch.example/api/auth/oidc/callback",
      webBase: "https://fetch.example",
    });
  });

  it("falls back to WEB_PUBLIC_BASE when FETCH_WEB_PUBLIC is blank, as compose passes it", () => {
    const { settings, problems } = oidc.readOidcSettings({
      OIDC_ISSUER: "https://id.example",
      OIDC_CLIENT_ID: "fetch",
      FETCH_API_PUBLIC: "https://fetch.example/api",
      FETCH_WEB_PUBLIC: "",
      WEB_PUBLIC_BASE: "https://fetch.example/",
    });
    expect(problems).toEqual([]);
    expect(settings?.webBase).toBe("https://fetch.example");
  });

  it("always asks for the openid scope, and takes an explicit redirect URI and name", () => {
    const { settings } = oidc.readOidcSettings({
      OIDC_ISSUER: "https://id.example",
      OIDC_CLIENT_ID: "fetch",
      OIDC_SCOPES: "profile",
      OIDC_PROVIDER_NAME: "Authentik",
      OIDC_REDIRECT_URI: "https://other.example/cb",
      FETCH_WEB_PUBLIC: "https://fetch.example",
    });
    expect(settings).toMatchObject({ scopes: "openid profile", providerName: "Authentik", redirectUri: "https://other.example/cb" });
  });
});

describe("a single sign-on flow", () => {
  it("sends the browser to the provider with PKCE, a state and a nonce", async () => {
    const { started } = await walk();
    const url = new URL(started.url);

    expect(url.origin + url.pathname).toBe(`${provider.issuer}/authorize`);
    expect(url.searchParams.get("client_id")).toBe(CLIENT_ID);
    expect(url.searchParams.get("redirect_uri")).toBe("https://fetch.example/api/auth/oidc/callback");
    expect(url.searchParams.get("response_type")).toBe("code");
    expect(url.searchParams.get("scope")).toBe("openid profile email");
    expect(url.searchParams.get("code_challenge_method")).toBe("S256");
    expect(url.searchParams.get("state")).toMatch(/^[A-Za-z0-9_-]{43}$/);
    expect(url.searchParams.get("nonce")).toMatch(/^[A-Za-z0-9_-]{43}$/);
    expect(url.searchParams.get("prompt")).toBeNull();
    // Only a digest of the browser's cookie is stored, and no secret travels in the URL.
    expect([...kv.values()][0]!.value).not.toContain(started.browserNonce);
    expect(started.url).not.toContain(CLIENT_SECRET);
  });

  it("asks the provider to show who is signing in when linking", async () => {
    const { started } = await walk(settingsFor(), "link");
    expect(new URL(started.url).searchParams.get("prompt")).toBe("login");
  });

  it("returns who signed in, once the code, the verifier and the ID token all check out", async () => {
    const settings = settingsFor();
    const { started, callbackQuery, state } = await walk(settings);

    const flow = await oidc.consumeOidcFlow(state, started.browserNonce);
    expect(flow).toMatchObject({ purpose: "login", accountId: null });
    const identity = await oidc.finishOidcFlow(settings, flow!, state, callbackQuery);

    expect(identity).toEqual({ issuer: provider.issuer, subject: "person-1", label: "alex" });
    // The secret went in the Authorization header, the default.
    expect(provider.tokenRequests[0]!.authorization).toMatch(/^Basic /);
    expect(provider.tokenRequests[0]!.body.client_secret).toBeUndefined();
    expect(provider.tokenRequests[0]!.body.redirect_uri).toBe(settings.redirectUri);
  });

  it("sends the secret in the body to a provider that only takes it there", async () => {
    provider.authMethods = ["client_secret_post"];
    const settings = settingsFor();
    const { started, callbackQuery, state } = await walk(settings);
    const flow = await oidc.consumeOidcFlow(state, started.browserNonce);

    await oidc.finishOidcFlow(settings, flow!, state, callbackQuery);

    expect(provider.tokenRequests[0]!.authorization).toBeUndefined();
    expect(provider.tokenRequests[0]!.body.client_secret).toBe(CLIENT_SECRET);
  });

  it("is refused in a browser other than the one that started it, without spending the flow", async () => {
    const { started, state } = await walk();

    expect(await oidc.consumeOidcFlow(state, "x".repeat(43))).toBeNull();
    expect(await oidc.consumeOidcFlow(state, undefined)).toBeNull();
    expect(await oidc.consumeOidcFlow(state, started.browserNonce)).not.toBeNull();
  });

  it("can be finished once", async () => {
    const { started, state } = await walk();

    expect(await oidc.consumeOidcFlow(state, started.browserNonce)).not.toBeNull();
    expect(await oidc.consumeOidcFlow(state, started.browserNonce)).toBeNull();
  });

  it("is refused once it has expired", async () => {
    const { started, state } = await walk();
    for (const row of kv.values()) row.updatedAt = new Date(Date.now() - oidc.OIDC_FLOW_TTL_MS - 1000);

    expect(await oidc.consumeOidcFlow(state, started.browserNonce)).toBeNull();
  });

  it.each([
    ["signed with a key the provider doesn't publish", () => (provider.signWithOtherKey = true)],
    ["carrying another flow's nonce", () => (provider.nonceOverride = "n".repeat(43))],
    ["for another client", () => (provider.claims = { aud: "someone-else" })],
    ["from another issuer", () => (provider.claims = { iss: "https://evil.example" })],
    ["that has expired", () => (provider.claims = { exp: Math.floor(Date.now() / 1000) - 3600 })],
  ])("refuses an ID token %s", async (_label, tamper) => {
    tamper();
    const settings = settingsFor();
    const { started, callbackQuery, state } = await walk(settings);
    const flow = await oidc.consumeOidcFlow(state, started.browserNonce);

    await expect(oidc.finishOidcFlow(settings, flow!, state, callbackQuery)).rejects.toMatchObject({ code: "failed" });
  });

  it("refuses a code exchanged without the flow's own verifier", async () => {
    const settings = settingsFor();
    const { started, callbackQuery, state } = await walk(settings);
    const flow = await oidc.consumeOidcFlow(state, started.browserNonce);

    await expect(
      oidc.finishOidcFlow(settings, { ...flow!, codeVerifier: "v".repeat(43) }, state, callbackQuery)
    ).rejects.toMatchObject({ code: "failed" });
  });

  it("says the person declined when the provider sends an error back", async () => {
    const settings = settingsFor();
    const { started, state } = await walk(settings);
    const flow = await oidc.consumeOidcFlow(state, started.browserNonce);

    await expect(
      oidc.finishOidcFlow(settings, flow!, state, new URLSearchParams({ error: "access_denied", state }).toString())
    ).rejects.toMatchObject({ code: "denied" });
  });
});

describe("linked identities", () => {
  const identity = { issuer: "https://id.example", subject: "person-1", label: "alex" };
  const ACCOUNT = "11111111-1111-4111-8111-111111111111";

  it("finds the account an identity is linked to and notes the sign-in", async () => {
    prismaMock.oidcIdentity.findUnique.mockResolvedValue({ id: "i1", accountId: ACCOUNT });
    prismaMock.oidcIdentity.update.mockResolvedValue({});

    expect(await oidc.accountForIdentity(identity)).toEqual({ accountId: ACCOUNT, identityId: "i1" });
    expect(prismaMock.oidcIdentity.findUnique).toHaveBeenCalledWith(
      expect.objectContaining({ where: { issuer_subject: { issuer: identity.issuer, subject: identity.subject } } })
    );
    expect(prismaMock.oidcIdentity.update).toHaveBeenCalledWith(
      expect.objectContaining({ where: { id: "i1" }, data: expect.objectContaining({ lastUsedAt: expect.any(Date) }) })
    );
  });

  it("finds no account for an identity nobody linked", async () => {
    prismaMock.oidcIdentity.findUnique.mockResolvedValue(null);
    expect(await oidc.accountForIdentity(identity)).toBeNull();
  });

  it("won't link an identity another account already has", async () => {
    prismaMock.oidcIdentity.findUnique.mockResolvedValue({ accountId: "someone-else" });

    expect(await oidc.linkIdentity({ accountId: ACCOUNT, sessionId: "s1" }, identity)).toEqual({ ok: false, reason: "taken" });
    expect(prismaMock.oidcIdentity.create).not.toHaveBeenCalled();
  });

  it("links, replacing whatever the account had linked", async () => {
    prismaMock.oidcIdentity.findUnique.mockResolvedValue(null);

    expect(await oidc.linkIdentity({ accountId: ACCOUNT, sessionId: "s1" }, identity)).toEqual({ ok: true });
    expect(prismaMock.oidcIdentity.deleteMany).toHaveBeenCalledWith({ where: { accountId: ACCOUNT } });
    expect(prismaMock.oidcIdentity.create).toHaveBeenCalledWith({ data: expect.objectContaining({ accountId: ACCOUNT, subject: "person-1" }) });
  });

  it("won't link for a sign-in that ended while the provider was open", async () => {
    prismaMock.oidcIdentity.findUnique.mockResolvedValue(null);
    prismaMock.session.count.mockResolvedValueOnce(0);

    expect(await oidc.linkIdentity({ accountId: ACCOUNT, sessionId: "s1" }, identity)).toEqual({
      ok: false,
      reason: "signed_out",
    });
    expect(prismaMock.oidcIdentity.create).not.toHaveBeenCalled();
  });

  it("treats losing a race to another account as taken", async () => {
    prismaMock.oidcIdentity.findUnique.mockResolvedValue(null);
    prismaMock.oidcIdentity.create.mockRejectedValueOnce(Object.assign(new Error("unique"), { code: "P2002" }));

    expect(await oidc.linkIdentity({ accountId: ACCOUNT, sessionId: "s1" }, identity)).toEqual({ ok: false, reason: "taken" });
  });
});
