import { createHash } from "node:crypto";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import { first } from "../lib/test-fixtures/present.js";

// The profile these requests act as, whose Trakt connection they manage.
const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

const prismaMock = {
  kV: { create: vi.fn(), deleteMany: vi.fn(), findFirst: vi.fn() },
  traktToken: { findUnique: vi.fn(), upsert: vi.fn(), deleteMany: vi.fn() },
  profile: { findUnique: vi.fn() },
  session: { count: vi.fn() },
};

vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

const traktClientMock = {
  getTraktClient: vi.fn(),
  resetTraktClient: vi.fn(),
  pollTraktHistory: vi.fn(),
  syncTraktWatchlist: vi.fn(),
  syncTraktPlayback: vi.fn(),
  computeTokenExpiresAt: () => new Date("2026-01-01T00:00:00Z"),
  isTraktConfigured: () => !!process.env.TRAKT_CLIENT_ID?.trim(),
  traktNeedsReconnect: vi.fn(() => false),
};
vi.mock("../lib/trakt-client.js", () => traktClientMock);

vi.mock("../lib/tmdb-client.js", () => ({ getTmdb: async () => ({}) }));
vi.mock("../lib/metadata.js", () => ({ upsertMetadata: vi.fn() }));
vi.mock("../lib/series-progress.js", () => ({ upsertSeriesProgressIfNewer: vi.fn() }));
vi.mock("../lib/watchlist.js", () => ({ getDefaultWatchlist: vi.fn() }));
vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
}));

const buildApp = (): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./trakt.js"));

const STATE = "a".repeat(64);
const VERIFIER = "v".repeat(43);
const NONCE = "n".repeat(43);
const FLOW = JSON.stringify({
  owner: PROFILE_ID,
  codeVerifier: VERIFIER,
  browserNonceHash: createHash("sha256").update(NONCE).digest("hex"),
});
/** The cookie the authorize route gave the browser that started the flow. */
const STARTING_BROWSER = { cookie: `other=1; fetch_trakt_oauth=${NONCE}` };
const originalEnv = { ...process.env };

describe("trakt OAuth — the callback is bound to the flow that started it", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    process.env.TRAKT_CLIENT_ID = "client-id";
    prismaMock.kV.create.mockResolvedValue({});
    prismaMock.kV.deleteMany.mockResolvedValue({ count: 0 });
    prismaMock.traktToken.upsert.mockResolvedValue({});
    prismaMock.kV.findFirst.mockResolvedValue({ value: FLOW });
    prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID });
    vi.spyOn(globalThis, "fetch");
  });

  afterEach(() => {
    process.env = { ...originalEnv };
    vi.restoreAllMocks();
  });

  it("puts a state in the authorize URL and persists it", async () => {
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: "/trakt/oauth/authorize" });

    const state = new URL(response.json().url).searchParams.get("state");
    expect(state).toMatch(/^[0-9a-f]{64}$/);
    const { data } = first(prismaMock.kV.create.mock.calls, "prismaMock.kV.create call")[0];
    expect(data.key).toBe(`trakt:oauth:state:${state}`);
    expect(JSON.parse(data.value).owner).toBe(PROFILE_ID);
  });

  it("won't start connecting an account for a read-only access token", async () => {
    const app = await buildRouteApp(() => import("./trakt.js"), {}, {
      kind: "pat",
      tokenId: "t1",
      accountId: "a1",
      readOnly: true,
    });

    const response = await app.inject({ method: "GET", url: "/trakt/oauth/authorize" });

    expect(response.statusCode).toBe(403);
    expect(response.json().code).toBe("read_only_token");
    expect(prismaMock.kV.create).not.toHaveBeenCalled();
  });

  it("signs in on auth.trakt.tv with a PKCE S256 challenge of the stored verifier", async () => {
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: "/trakt/oauth/authorize" });

    const url = new URL(response.json().url);
    expect(`${url.origin}${url.pathname}`).toBe("https://auth.trakt.tv/oauth/authorize");
    expect(url.searchParams.get("response_type")).toBe("code");
    expect(url.searchParams.get("client_id")).toBe("client-id");
    expect(url.searchParams.get("code_challenge_method")).toBe("S256");
    const { codeVerifier } = JSON.parse(first(prismaMock.kV.create.mock.calls, "prismaMock.kV.create call")[0].data.value);
    expect(codeVerifier).toMatch(/^[A-Za-z0-9\-._~]{43,128}$/);
    expect(url.searchParams.get("code_challenge")).toBe(
      createHash("sha256").update(codeVerifier).digest("base64url")
    );
    // The verifier is what makes the code useless to anyone else: it stays here.
    expect(url.toString()).not.toContain(codeVerifier);
  });

  it("works with only TRAKT_CLIENT_ID set", async () => {
    prismaMock.traktToken.findUnique.mockResolvedValue(null);
    const app = await buildApp();

    const status = await app.inject({ method: "GET", url: "/trakt/status" });
    const authorize = await app.inject({ method: "GET", url: "/trakt/oauth/authorize" });

    expect(status.json().configured).toBe(true);
    expect(authorize.statusCode).toBe(200);
  });

  it("says a sign-in needs renewing only once Trakt refused its refresh, not when it is past its expiry", async () => {
    prismaMock.traktToken.findUnique.mockResolvedValue({ id: PROFILE_ID, expiresAt: new Date("2020-01-01T00:00:00Z") });
    const app = await buildApp();

    traktClientMock.traktNeedsReconnect.mockReturnValueOnce(false);
    const renewable = await app.inject({ method: "GET", url: "/trakt/status" });
    traktClientMock.traktNeedsReconnect.mockReturnValueOnce(true);
    const refused = await app.inject({ method: "GET", url: "/trakt/status" });

    expect(renewable.json()).toMatchObject({ connected: true, needsReconnect: false });
    expect(refused.json()).toMatchObject({ connected: true, needsReconnect: true });
    expect(traktClientMock.traktNeedsReconnect).toHaveBeenCalledWith(PROFILE_ID);
  });

  it("refuses a state minted before PKCE, which has no verifier to exchange with", async () => {
    prismaMock.kV.findFirst.mockResolvedValue({ value: PROFILE_ID });
    prismaMock.kV.deleteMany.mockResolvedValue({ count: 1 });
    const app = await buildApp();

    const response = await app.inject({
      method: "GET",
      url: `/trakt/oauth/callback?code=real-code&state=${STATE}`,
      headers: STARTING_BROWSER,
    });

    expect(response.statusCode).toBe(403);
    expect(globalThis.fetch).not.toHaveBeenCalled();
  });

  it("answers a callback with a repeated state with its page, not a JSON 400", async () => {
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: "/trakt/oauth/callback?code=c&state=a&state=b" });

    expect(response.statusCode).toBe(403);
    expect(response.headers["content-type"]).toMatch(/^text\/html/);
    expect(globalThis.fetch).not.toHaveBeenCalled();
  });

  it("rejects a callback with no state at all, without exchanging the code", async () => {
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: "/trakt/oauth/callback?code=attacker-code" });

    expect(response.statusCode).toBe(403);
    expect(globalThis.fetch).not.toHaveBeenCalled();
    expect(prismaMock.traktToken.upsert).not.toHaveBeenCalled();
  });

  it("rejects a callback whose state this install never issued (or already used)", async () => {
    prismaMock.kV.findFirst.mockResolvedValue(null);
    prismaMock.kV.deleteMany.mockResolvedValue({ count: 0 });
    const app = await buildApp();

    const response = await app.inject({
      method: "GET",
      url: `/trakt/oauth/callback?code=attacker-code&state=${STATE}`,
    });

    expect(response.statusCode).toBe(403);
    expect(globalThis.fetch).not.toHaveBeenCalled();
    expect(prismaMock.traktToken.upsert).not.toHaveBeenCalled();
  });

  it("exchanges the code and stores the tokens when the state matches", async () => {
    prismaMock.kV.deleteMany.mockResolvedValue({ count: 1 });
    vi.mocked(globalThis.fetch).mockResolvedValue(
      new Response(JSON.stringify({ access_token: "access", refresh_token: "refresh", expires_in: 7200 }), {
        status: 200,
        headers: { "content-type": "application/json" },
      })
    );
    const app = await buildApp();

    const response = await app.inject({
      method: "GET",
      url: `/trakt/oauth/callback?code=real-code&state=${STATE}`,
      headers: STARTING_BROWSER,
    });

    expect(response.statusCode).toBe(200);
    // The cookie has done its job.
    expect(response.headers["set-cookie"]).toMatch(/^fetch_trakt_oauth=; Max-Age=0;/);
    const [tokenUrl, init] = first(vi.mocked(globalThis.fetch).mock.calls, "token exchange call");
    expect(tokenUrl).toEqual(new URL("https://auth.trakt.tv/oauth/token"));
    // The verifier stands in for the client secret, which is never sent.
    expect(JSON.parse(init!.body as string)).toEqual({
      code: "real-code",
      client_id: "client-id",
      code_verifier: VERIFIER,
      redirect_uri: expect.stringContaining("/trakt/oauth/callback"),
      grant_type: "authorization_code",
    });
    // Under the profile that started the flow, named by its state.
    expect(prismaMock.traktToken.upsert).toHaveBeenCalledWith(
      expect.objectContaining({ where: { id: PROFILE_ID }, update: expect.objectContaining({ accessToken: "access" }) })
    );
  });

  it("drops the tokens of a profile deleted while it was on trakt.tv", async () => {
    prismaMock.kV.deleteMany.mockResolvedValue({ count: 1 });
    prismaMock.profile.findUnique.mockResolvedValue(null);
    const app = await buildApp();

    const response = await app.inject({
      method: "GET",
      url: `/trakt/oauth/callback?code=real-code&state=${STATE}`,
      headers: STARTING_BROWSER,
    });

    expect(response.statusCode).toBe(403);
    expect(globalThis.fetch).not.toHaveBeenCalled();
    expect(prismaMock.traktToken.upsert).not.toHaveBeenCalled();
  });

  it("stores both tokens encrypted when API_TOKEN is set", async () => {
    process.env.API_TOKEN = "trakt-route-token";
    prismaMock.kV.deleteMany.mockResolvedValue({ count: 1 });
    vi.mocked(globalThis.fetch).mockResolvedValue(
      new Response(JSON.stringify({ access_token: "access", refresh_token: "refresh", expires_in: 7200 }), {
        status: 200,
        headers: { "content-type": "application/json" },
      })
    );
    const { SECRET_CONTEXT, decryptSecret } = await import("../lib/secret-box.js");
    const app = await buildApp();

    await app.inject({
      method: "GET",
      url: `/trakt/oauth/callback?code=real-code&state=${STATE}`,
      headers: STARTING_BROWSER,
    });

    const { accessToken, refreshToken } = first(prismaMock.traktToken.upsert.mock.calls, "prismaMock.traktToken.upsert call")[0].update;
    expect(accessToken).not.toBe("access");
    expect(refreshToken).not.toBe("refresh");
    // Each half is bound to its own column, so the pair can't be swapped.
    expect(decryptSecret(SECRET_CONTEXT.traktAccessToken, accessToken)).toBe("access");
    expect(decryptSecret(SECRET_CONTEXT.traktRefreshToken, refreshToken)).toBe("refresh");
    expect(decryptSecret(SECRET_CONTEXT.traktAccessToken, refreshToken)).toBeNull();
  });

  it("hands the starting browser an httpOnly cookie scoped to the callback", async () => {
    process.env.FETCH_API_PUBLIC = "https://fetch.example.com/api";
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: "/trakt/oauth/authorize" });

    const cookie = String(response.headers["set-cookie"]);
    expect(cookie).toMatch(/^__Host-fetch_trakt_oauth=[A-Za-z0-9_-]{43}; Max-Age=600; /);
    expect(cookie).toContain("Path=/; HttpOnly");
    expect(cookie).toContain("HttpOnly");
    expect(cookie).toContain("SameSite=Lax");
    expect(cookie).toContain("Secure");
  });

  // One account starts the flow and sends the authorize link to another: the
  // state is genuine, but the browser finishing it is not the one that started.
  it("refuses a genuine state finished in another browser, without exchanging the code", async () => {
    prismaMock.kV.deleteMany.mockResolvedValue({ count: 1 });
    const app = await buildApp();

    for (const headers of [{}, { cookie: `fetch_trakt_oauth=${"m".repeat(43)}` }]) {
      const response = await app.inject({
        method: "GET",
        url: `/trakt/oauth/callback?code=victim-code&state=${STATE}`,
        headers,
      });
      expect(response.statusCode).toBe(403);
    }
    expect(globalThis.fetch).not.toHaveBeenCalled();
    expect(prismaMock.traktToken.upsert).not.toHaveBeenCalled();
  });

  it("refuses a flow whose browser was signed out while it was on trakt.tv", async () => {
    prismaMock.kV.findFirst.mockResolvedValue({
      value: JSON.stringify({ ...JSON.parse(FLOW), startedBy: { kind: "session", id: "s1" } }),
    });
    prismaMock.kV.deleteMany.mockResolvedValue({ count: 1 });
    prismaMock.session.count.mockResolvedValueOnce(0);
    const app = await buildApp();

    const response = await app.inject({
      method: "GET",
      url: `/trakt/oauth/callback?code=real-code&state=${STATE}`,
      headers: STARTING_BROWSER,
    });

    expect(response.statusCode).toBe(403);
    expect(prismaMock.session.count).toHaveBeenCalledWith({ where: { id: "s1" } });
    expect(globalThis.fetch).not.toHaveBeenCalled();
    expect(prismaMock.traktToken.upsert).not.toHaveBeenCalled();
  });

  it("still reports a denial from Trakt rather than a state failure", async () => {
    const app = await buildApp();

    const response = await app.inject({
      method: "GET",
      url: "/trakt/oauth/callback?error=access_denied&error_description=User+said+no",
    });

    expect(response.statusCode).toBe(403);
    expect(response.body).toContain("User said no");
  });
});

describe("POST /trakt/poll", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    traktClientMock.pollTraktHistory.mockResolvedValue({ importedWatchEvents: { movies: 1, episodes: 2 } });
    traktClientMock.syncTraktWatchlist.mockResolvedValue({ added: 0 });
  });

  it("refuses a second sync while the profile's first is running", async () => {
    let finish = () => {};
    traktClientMock.syncTraktPlayback.mockResolvedValue({ fetched: 0, resumePoints: 0, removedFromTrakt: 0 });
    traktClientMock.pollTraktHistory.mockReturnValueOnce(new Promise((resolve) => (finish = () => resolve({}))));
    const app = await buildApp();
    const poll = () => app.inject({ method: "POST", url: "/trakt/poll", payload: { full: true } });

    const running = poll();
    await vi.waitFor(() => expect(traktClientMock.pollTraktHistory).toHaveBeenCalledTimes(1));
    void running.then(() => undefined);
    expect((await poll()).statusCode).toBe(409);
    finish();
    expect((await running).statusCode).toBe(200);
    expect((await poll()).statusCode).toBe(200);
  });

  it("reports resume points beside the history and watchlist", async () => {
    traktClientMock.syncTraktPlayback.mockResolvedValue({ fetched: 3, resumePoints: 2, removedFromTrakt: 1 });
    const app = await buildApp();

    const response = await app.inject({ method: "POST", url: "/trakt/poll", payload: {} });

    expect(response.statusCode).toBe(200);
    expect(response.json()).toMatchObject({
      importedWatchEvents: { movies: 1, episodes: 2 },
      playback: { fetched: 3, resumePoints: 2, removedFromTrakt: 1 },
    });
  });

  it("takes a poll with no body, and passes full through when it is given", async () => {
    traktClientMock.syncTraktPlayback.mockResolvedValue({ fetched: 0, resumePoints: 0, removedFromTrakt: 0 });
    const app = await buildApp();

    expect((await app.inject({ method: "POST", url: "/trakt/poll" })).statusCode).toBe(200);
    expect(traktClientMock.pollTraktHistory).toHaveBeenLastCalledWith(expect.anything(), expect.anything(), { full: false });

    expect((await app.inject({ method: "POST", url: "/trakt/poll", payload: { full: true } })).statusCode).toBe(200);
    expect(traktClientMock.pollTraktHistory).toHaveBeenLastCalledWith(expect.anything(), expect.anything(), { full: true });
  });

  it("refuses a full that isn't a boolean", async () => {
    const app = await buildApp();

    const response = await app.inject({ method: "POST", url: "/trakt/poll", payload: { full: "yes" } });

    expect(response.statusCode).toBe(400);
    expect(response.json()).toEqual({ error: "full must be a boolean" });
    expect(traktClientMock.pollTraktHistory).not.toHaveBeenCalled();
  });

  it("keeps a poll whose history landed a success when only the resume points fail", async () => {
    traktClientMock.syncTraktPlayback.mockRejectedValue(new Error("Trakt request failed (502)"));
    const app = await buildApp();

    const response = await app.inject({ method: "POST", url: "/trakt/poll", payload: {} });

    expect(response.statusCode).toBe(200);
    expect(response.json()).toMatchObject({
      importedWatchEvents: { movies: 1, episodes: 2 },
      playback: { resumePoints: 0, error: "Trakt playback sync failed" },
    });
  });
});
