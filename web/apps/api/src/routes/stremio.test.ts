import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const OTHER_PROFILE_ID = "22222222-2222-4222-8222-222222222222";
const OWN_LIST_ID = "33333333-3333-4333-8333-333333333333";
const OTHER_LIST_ID = "44444444-4444-4444-8444-444444444444";

const prismaMock = {
  profile: { findUnique: vi.fn(), findFirst: vi.fn(), findMany: vi.fn() },
  list: { findMany: vi.fn(), findUnique: vi.fn(), findFirst: vi.fn() },
  kV: { findUnique: vi.fn(), upsert: vi.fn() },
};

// Every caller is the account "owner-1" (lib/test-fixtures/integration-owner-mock.ts).
vi.mock("../lib/integration-owner.js", async () =>
  (await import("../lib/test-fixtures/integration-owner-mock.js")).integrationOwnerMock
);
vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

const { getCustomListMetas } = vi.hoisted(() => ({
  getCustomListMetas: vi.fn<(...args: unknown[]) => Promise<{ id: string }[]>>(async () => [{ id: "tt0000002" }]),
}));

vi.mock("../lib/stremio-helpers.js", () => ({
  getWatchlistMetas: async () => [{ id: "tt0000001" }],
  getRecentMetas: async () => [],
  getContinueMetas: async () => [],
  getCustomListMetas,
}));

// Profiles the fake `isProfileLocked` treats as PIN-protected. A request clears
// the lock by carrying that profile's access token, the way the real one does.
const { lockedProfileIds } = vi.hoisted(() => ({ lockedProfileIds: new Set<string>() }));
const tokenFor = (profileId: string) => `verified-${profileId}`;

// Only the profile *resolution* is faked; PROFILE_LOCKED_RESPONSE stays the
// real constant, so a change to the error code these routes send has to be a
// deliberate one rather than something a duplicated literal here hides.
vi.mock("../lib/profile.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/profile.js")>()),
  resolveProfile: async (request: { headers: Record<string, string | undefined>; profileId?: string }) => {
    request.profileId = request.headers["x-profile-id"] ?? PROFILE_ID;
  },
  getDefaultProfileId: async () => PROFILE_ID,
  isProfileLocked: async (
    request: { headers: Record<string, string | undefined> },
    profileId: string
  ) =>
    lockedProfileIds.has(profileId) &&
    request.headers["x-profile-token"] !== tokenFor(profileId),
}));

const { aiConfigured, aiPicks } = vi.hoisted(() => ({
  aiConfigured: { value: false },
  aiPicks: vi.fn(async (): Promise<{ metas: Array<{ id: string }> } | null> => null),
}));

vi.mock("../lib/ai.js", () => ({
  isAiConfiguredForProfile: async () => aiConfigured.value,
  getAiRecommendations: aiPicks,
}));

vi.mock("../lib/tmdb-client.js", () => ({ getTmdb: async () => ({}) }));

const { ensureFresh } = vi.hoisted(() => ({ ensureFresh: vi.fn(async () => undefined) }));
vi.mock("../lib/smart-lists.js", () => ({ ensureFresh }));

const resetMocks = () => {
  vi.clearAllMocks();
  lockedProfileIds.clear();
  aiConfigured.value = false;
  prismaMock.list.findMany.mockResolvedValue([]);
  prismaMock.list.findFirst.mockResolvedValue(null);
  prismaMock.kV.findUnique.mockResolvedValue(null);
  prismaMock.kV.upsert.mockResolvedValue({});
  prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID });
  prismaMock.profile.findMany.mockResolvedValue([{ id: PROFILE_ID }, { id: OTHER_PROFILE_ID }]);
};

const buildApp = (): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./stremio.js"));

describe("stremio routes — addon config is per profile", () => {
  beforeEach(() => {
    resetMocks();
  });

  it("keeps each catalog once, and drops repeats a saved row still holds", async () => {
    prismaMock.list.findMany.mockResolvedValue([{ id: OWN_LIST_ID, name: "Weekend" }]);
    const app = await buildApp();
    const list = `list:${OWN_LIST_ID}`;
    const repeated = Array.from({ length: 500 }, () => ["fetch-trending-movie", list]).flat();

    const saved = await app.inject({ method: "POST", url: "/addon/config", payload: { enabledCatalogs: repeated } });
    expect(saved.json().config.enabledCatalogs).toEqual(["fetch-trending-movie", list]);

    prismaMock.kV.findUnique.mockResolvedValueOnce({ value: JSON.stringify({ enabledCatalogs: repeated }) });
    const read = await app.inject({ method: "GET", url: "/addon/config" });
    expect(read.json().config.enabledCatalogs).toEqual(["fetch-trending-movie", list]);
  });

  describe("GET /addon/config", () => {
    it("only offers the requesting profile's custom lists", async () => {
      prismaMock.list.findMany.mockResolvedValue([{ id: OWN_LIST_ID, name: "Weekend" }]);
      const app = await buildApp();

      const response = await app.inject({ method: "GET", url: "/addon/config" });

      expect(response.statusCode).toBe(200);
      expect(response.json().availableLists).toEqual([{ id: OWN_LIST_ID, name: "Weekend" }]);
      expect(prismaMock.list.findMany).toHaveBeenCalledWith(
        expect.objectContaining({ where: expect.objectContaining({ profileId: PROFILE_ID }) })
      );
    });

    it("reads the config row belonging to the requesting profile", async () => {
      const app = await buildApp();

      await app.inject({ method: "GET", url: "/addon/config" });

      expect(prismaMock.kV.findUnique).toHaveBeenCalledWith({
        where: { key: `addon:config:${PROFILE_ID}` },
      });
    });

    it("falls back to the default catalogs when the profile has no config row", async () => {
      const app = await buildApp();

      const response = await app.inject({ method: "GET", url: "/addon/config" });

      expect(response.json().config.enabledCatalogs).toContain("fetch-trending-movie");
    });

    // The picker, this API's manifest and the addon service's manifest all used
    // to keep their own copy of the catalog list, and they disagreed. The names
    // now come from the shared registry with the response, so the picker has no
    // copy left to drift.
    it("labels every catalog it offers, and flags the ones needing an AI provider", async () => {
      const app = await buildApp();

      const catalogs = (await app.inject({ method: "GET", url: "/addon/config" })).json()
        .availableCatalogs as { id: string; label: string; requiresAi: boolean }[];

      expect(catalogs).toContainEqual({
        id: "fetch-trending-movie",
        label: "Trending Movies",
        requiresAi: false,
      });
      expect(catalogs).toContainEqual({
        id: "fetch-ai-movie",
        label: "AI Picks — Movies",
        requiresAi: true,
      });
      expect(catalogs.every((c) => c.label.trim().length > 0)).toBe(true);
    });

    // The addon service builds its manifest from this response and has to make
    // the same call about the AI catalogs that the manifest below makes.
    it("tells the caller whether an AI provider is configured", async () => {
      const withoutAi = await buildApp();
      expect((await withoutAi.inject({ method: "GET", url: "/addon/config" })).json().aiConfigured).toBe(false);
      await withoutAi.close();

      aiConfigured.value = true;
      const withAi = await buildApp();
      expect((await withAi.inject({ method: "GET", url: "/addon/config" })).json().aiConfigured).toBe(true);
    });
  });

  describe("POST /addon/config", () => {
    it("writes to the requesting profile's own config row", async () => {
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/addon/config",
        payload: { enabledCatalogs: ["fetch-anime-series"] },
      });

      expect(response.statusCode).toBe(200);
      expect(prismaMock.kV.upsert).toHaveBeenCalledWith(
        expect.objectContaining({ where: { key: `addon:config:${PROFILE_ID}` } })
      );
    });

    it("drops a list catalog that belongs to another profile", async () => {
      // The scoped lookup returns only the caller's list, so the other
      // profile's id fails validation and never reaches the stored config.
      prismaMock.list.findMany.mockResolvedValue([{ id: OWN_LIST_ID }]);
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/addon/config",
        payload: { enabledCatalogs: [`list:${OWN_LIST_ID}`, `list:${OTHER_LIST_ID}`] },
      });

      expect(response.json().config.enabledCatalogs).toEqual([`list:${OWN_LIST_ID}`]);
    });

    it("rejects a body without an enabledCatalogs array", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/addon/config", payload: {} });
      expect(response.statusCode).toBe(400);
      expect(response.json()).toEqual({ error: "enabledCatalogs must be an array of strings" });
      expect(prismaMock.kV.upsert).not.toHaveBeenCalled();
    });

    it("gives the same sentence when there is no body at all", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/addon/config" });
      expect(response.statusCode).toBe(400);
      expect(response.json()).toEqual({ error: "enabledCatalogs must be an array of strings" });
    });
  });

  describe("GET /addon/stremio/:secret/manifest.json", () => {
    const originalToken = process.env.API_TOKEN;
    let manifestUrl: string;

    beforeEach(async () => {
      process.env.API_TOKEN = "test-api-token";
      const { deriveStremioSecret } = await import("../lib/stremio-secret.js");
      manifestUrl = `/addon/stremio/${deriveStremioSecret(PROFILE_ID, 0)}/manifest.json`;
    });

    afterEach(() => {
      if (originalToken === undefined) delete process.env.API_TOKEN;
      else process.env.API_TOKEN = originalToken;
    });

    it("offers the app icon as the addon's logo once the web UI has a public address", async () => {
      const unconfigured = await buildApp();
      const before = await unconfigured.inject({ method: "GET", url: manifestUrl });
      // Stremio fetches the logo itself, so a relative path would be useless.
      expect(before.json().logo).toBe("");
      await unconfigured.close();

      process.env.FETCH_WEB_PUBLIC = "https://fetch.example/";
      try {
        const app = await buildApp();
        const response = await app.inject({ method: "GET", url: manifestUrl });
        expect(response.json().logo).toBe("https://fetch.example/icons/icon-192.png");
      } finally {
        delete process.env.FETCH_WEB_PUBLIC;
      }
    });

    it("names discovery catalogs from the shared registry", async () => {
      prismaMock.kV.findUnique.mockResolvedValue({
        value: JSON.stringify({ enabledCatalogs: ["fetch-netflix-series"] }),
      });
      const app = await buildApp();

      const response = await app.inject({ method: "GET", url: manifestUrl });

      expect(response.json().catalogs).toContainEqual({
        id: "fetch-netflix-series",
        type: "series",
        name: "Netflix Series",
      });
    });

    it("withholds an enabled AI catalog until a provider is configured", async () => {
      prismaMock.kV.findUnique.mockResolvedValue({
        value: JSON.stringify({ enabledCatalogs: ["fetch-ai-movie"] }),
      });

      const withoutAi = await buildApp();
      const before = (await withoutAi.inject({ method: "GET", url: manifestUrl })).json();
      expect((before.catalogs as { id: string }[]).map((c) => c.id)).not.toContain("fetch-ai-movie");
      await withoutAi.close();

      aiConfigured.value = true;
      const withAi = await buildApp();
      const after = (await withAi.inject({ method: "GET", url: manifestUrl })).json();
      expect(after.catalogs).toContainEqual({
        id: "fetch-ai-movie",
        type: "movie",
        name: "AI Picks — Movies",
      });
    });

    it("does not advertise a list catalog owned by another profile", async () => {
      prismaMock.kV.findUnique.mockResolvedValue({
        value: JSON.stringify({ enabledCatalogs: [`list:${OTHER_LIST_ID}`] }),
      });
      // Both the config validation and the manifest's name lookup are scoped to
      // the profile, so a foreign list id resolves to nothing.
      prismaMock.list.findMany.mockResolvedValue([]);
      const app = await buildApp();

      const response = await app.inject({ method: "GET", url: manifestUrl });

      const catalogIds = (response.json().catalogs as { id: string }[]).map((c) => c.id);
      expect(catalogIds).not.toContain(`list:${OTHER_LIST_ID}`);
    });
  });
});

describe("stremio routes — the list route is profile-scoped", () => {
  beforeEach(() => {
    resetMocks();
  });

  it("pages into the list from `skip`, and starts at the top without one", async () => {
    const app = await buildApp();
    prismaMock.list.findFirst.mockResolvedValue({ id: OWN_LIST_ID, kind: "custom", sortMode: "year" });

    const first = await app.inject({ method: "GET", url: `/stremio/list/${OWN_LIST_ID}?type=movie&limit=100` });
    const later = await app.inject({ method: "GET", url: `/stremio/list/${OWN_LIST_ID}?type=movie&limit=100&skip=200` });

    expect(first.statusCode).toBe(200);
    expect(later.statusCode).toBe(200);
    expect(getCustomListMetas.mock.calls).toEqual([
      // In the list's own sort (#1190).
      [OWN_LIST_ID, "movie", 100, 0, "year"],
      [OWN_LIST_ID, "movie", 100, 200, "year"],
    ]);
  });

  it.each(["-1", "1.5", "abc", ""])("rejects skip=%j", async (skip) => {
    const app = await buildApp();
    prismaMock.list.findFirst.mockResolvedValue({ id: OWN_LIST_ID, kind: "custom" });

    const response = await app.inject({ method: "GET", url: `/stremio/list/${OWN_LIST_ID}?type=movie&skip=${skip}` });

    expect(response.statusCode).toBe(400);
    expect(getCustomListMetas).not.toHaveBeenCalled();
  });

  it("looks the list up under the default profile when no profileId is given", async () => {
    const app = await buildApp();
    prismaMock.list.findFirst.mockResolvedValue({ id: OWN_LIST_ID, kind: "custom" });

    const response = await app.inject({
      method: "GET",
      url: `/stremio/list/${OWN_LIST_ID}?type=movie`,
    });

    expect(response.statusCode).toBe(200);
    expect(prismaMock.list.findFirst).toHaveBeenCalledWith({
      where: { id: OWN_LIST_ID, profileId: PROFILE_ID },
      select: { id: true, kind: true, sortMode: true, rulesResolvedAt: true },
    });
  });

  it("looks the list up under the profile named in the query string", async () => {
    const app = await buildApp();
    prismaMock.profile.findUnique.mockResolvedValue({ id: OTHER_PROFILE_ID });
    prismaMock.list.findFirst.mockResolvedValue({ id: OTHER_LIST_ID, kind: "custom" });

    const response = await app.inject({
      method: "GET",
      url: `/stremio/list/${OTHER_LIST_ID}?type=movie&profileId=${OTHER_PROFILE_ID}`,
    });

    expect(response.statusCode).toBe(200);
    expect(prismaMock.list.findFirst).toHaveBeenCalledWith({
      where: { id: OTHER_LIST_ID, profileId: OTHER_PROFILE_ID },
      select: { id: true, kind: true, sortMode: true, rulesResolvedAt: true },
    });
  });

  it("looks the list up under the x-profile-id profile when no profileId is given", async () => {
    const app = await buildApp();
    prismaMock.list.findFirst.mockResolvedValue({ id: OTHER_LIST_ID, kind: "custom" });

    const response = await app.inject({
      method: "GET",
      url: `/stremio/list/${OTHER_LIST_ID}?type=movie`,
      headers: { "x-profile-id": OTHER_PROFILE_ID },
    });

    expect(response.statusCode).toBe(200);
    expect(prismaMock.list.findFirst).toHaveBeenCalledWith({
      where: { id: OTHER_LIST_ID, profileId: OTHER_PROFILE_ID },
      select: { id: true, kind: true, sortMode: true, rulesResolvedAt: true },
    });
  });

  // #1013: the watchlist can be a Home-folder source.
  it("serves the profile's own watchlist", async () => {
    const app = await buildApp();
    prismaMock.list.findFirst.mockResolvedValue({ id: OWN_LIST_ID, kind: "watchlist", sortMode: "added" });

    const response = await app.inject({ method: "GET", url: `/stremio/list/${OWN_LIST_ID}?type=movie&limit=20` });

    expect(response.statusCode).toBe(200);
    expect(prismaMock.list.findFirst).toHaveBeenCalledWith({
      where: { id: OWN_LIST_ID, profileId: PROFILE_ID },
      select: { id: true, kind: true, sortMode: true, rulesResolvedAt: true },
    });
    expect(getCustomListMetas).toHaveBeenCalledWith(OWN_LIST_ID, "movie", 20, 0, "added");
  });

  it("still 404s the collection", async () => {
    const app = await buildApp();
    prismaMock.list.findFirst.mockResolvedValue({ id: OWN_LIST_ID, kind: "collection", sortMode: "manual" });

    const response = await app.inject({ method: "GET", url: `/stremio/list/${OWN_LIST_ID}?type=movie` });

    expect(response.statusCode).toBe(404);
    expect(response.json()).toEqual({ error: "List not found" });
    expect(getCustomListMetas).not.toHaveBeenCalled();
  });

  it("404s a list belonging to a profile other than the resolved one", async () => {
    const app = await buildApp();
    // Out of scope, so the scoped lookup misses — the same answer a genuinely
    // nonexistent list gets, which is what keeps the UUID from being an oracle.
    prismaMock.list.findFirst.mockResolvedValue(null);

    const response = await app.inject({
      method: "GET",
      url: `/stremio/list/${OTHER_LIST_ID}?type=movie`,
    });

    expect(response.statusCode).toBe(404);
    expect(prismaMock.list.findUnique).not.toHaveBeenCalled();
  });
});

describe("stremio routes — ?profileId names a profile, it does not unlock one", () => {
  beforeEach(() => {
    resetMocks();
  });

  it("401s a list naming a PIN-protected profile", async () => {
    const app = await buildApp();
    lockedProfileIds.add(OTHER_PROFILE_ID);
    prismaMock.profile.findUnique.mockResolvedValue({ id: OTHER_PROFILE_ID });

    const response = await app.inject({
      method: "GET",
      url: `/stremio/list/${OTHER_LIST_ID}?type=movie&profileId=${OTHER_PROFILE_ID}`,
    });

    expect(response.statusCode).toBe(401);
    expect(response.json().code).toBe("profile_verification_required");
  });

  it("serves that same list once the PIN has been verified", async () => {
    const app = await buildApp();
    lockedProfileIds.add(OTHER_PROFILE_ID);
    prismaMock.profile.findUnique.mockResolvedValue({ id: OTHER_PROFILE_ID });
    prismaMock.list.findFirst.mockResolvedValue({ id: OTHER_LIST_ID, kind: "custom" });

    const response = await app.inject({
      method: "GET",
      url: `/stremio/list/${OTHER_LIST_ID}?type=movie&profileId=${OTHER_PROFILE_ID}`,
      headers: { "x-profile-token": tokenFor(OTHER_PROFILE_ID) },
    });

    expect(response.statusCode).toBe(200);
    expect(response.json().metas).toEqual([{ id: "tt0000002" }]);
  });

  it("does not accept another profile's token as verification for this one", async () => {
    const app = await buildApp();
    lockedProfileIds.add(OTHER_PROFILE_ID);
    prismaMock.profile.findUnique.mockResolvedValue({ id: OTHER_PROFILE_ID });

    const response = await app.inject({
      method: "GET",
      url: `/stremio/list/${OTHER_LIST_ID}?type=movie&profileId=${OTHER_PROFILE_ID}`,
      // A token minted for the profile the caller *can* open, aimed at one it
      // cannot — the check has to be bound to the profile being served.
      headers: { "x-profile-token": tokenFor(PROFILE_ID) },
    });

    expect(response.statusCode).toBe(401);
  });

  it("401s the default-profile fallback when that profile is locked, before it looks the list up", async () => {
    const app = await buildApp();
    // No ?profileId at all: omitting the selector must not be a way around the
    // PIN either, since it resolves to a real profile just the same.
    lockedProfileIds.add(PROFILE_ID);

    const response = await app.inject({
      method: "GET",
      url: `/stremio/list/${OWN_LIST_ID}?type=movie`,
    });

    expect(response.statusCode).toBe(401);
    expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
  });

  it("leaves the secret addon URL alone, which is the credential Stremio can actually send", async () => {
    const app = await buildApp();
    lockedProfileIds.add(PROFILE_ID);
    const { deriveStremioSecret } = await import("../lib/stremio-secret.js");
    const originalToken = process.env.API_TOKEN;
    process.env.API_TOKEN = "test-api-token";

    try {
      const response = await app.inject({
        method: "GET",
        url: `/addon/stremio/${deriveStremioSecret(PROFILE_ID, 0)}/manifest.json`,
      });

      expect(response.statusCode).toBe(200);
    } finally {
      if (originalToken === undefined) delete process.env.API_TOKEN;
      else process.env.API_TOKEN = originalToken;
    }
  });
});

describe("stremio routes — the addon URL is gated by a per-profile secret", () => {
  const originalToken = process.env.API_TOKEN;

  beforeEach(() => {
    resetMocks();
    process.env.API_TOKEN = "test-api-token";
  });

  afterEach(() => {
    if (originalToken === undefined) delete process.env.API_TOKEN;
    else process.env.API_TOKEN = originalToken;
  });

  const secretFor = async (profileId: string): Promise<string> => {
    const { deriveStremioSecret } = await import("../lib/stremio-secret.js");
    return deriveStremioSecret(profileId, 0) as string;
  };

  it("serves the manifest of the profile the secret was minted for", async () => {
    const app = await buildApp();

    const response = await app.inject({
      method: "GET",
      url: `/addon/stremio/${await secretFor(OTHER_PROFILE_ID)}/manifest.json`,
    });

    expect(response.statusCode).toBe(200);
    expect(prismaMock.kV.findUnique).toHaveBeenCalledWith({
      where: { key: `addon:config:${OTHER_PROFILE_ID}` },
    });
  });

  it("ignores ?profileId — the secret, not the query string, picks the profile", async () => {
    const app = await buildApp();

    const response = await app.inject({
      method: "GET",
      url: `/addon/stremio/${await secretFor(PROFILE_ID)}/manifest.json?profileId=${OTHER_PROFILE_ID}`,
    });

    expect(response.statusCode).toBe(200);
    expect(prismaMock.kV.findUnique).toHaveBeenCalledWith({
      where: { key: `addon:config:${PROFILE_ID}` },
    });
    expect(prismaMock.kV.findUnique).not.toHaveBeenCalledWith({
      where: { key: `addon:config:${OTHER_PROFILE_ID}` },
    });
  });

  it("404s a manifest request carrying an unknown secret", async () => {
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: `/addon/stremio/${"f".repeat(64)}/manifest.json` });

    expect(response.statusCode).toBe(404);
    expect(prismaMock.kV.findUnique).not.toHaveBeenCalled();
  });

  it("404s a configure request carrying an unknown secret", async () => {
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: `/addon/stremio/${"f".repeat(64)}/configure` });

    // The message distinguishes this from the 404 the redirect itself returns
    // when FETCH_WEB_PUBLIC is unset — the status code alone cannot.
    expect(response.statusCode).toBe(404);
    expect(response.json().error).toBe("Unknown addon URL");
  });

  it("serves a catalog for a valid secret and 404s the same catalog without one", async () => {
    const app = await buildApp();
    const secret = await secretFor(PROFILE_ID);

    const ok = await app.inject({
      method: "GET",
      url: `/addon/stremio/${secret}/catalog/movie/my_watchlist_movies.json`,
    });
    expect(ok.statusCode).toBe(200);
    expect(ok.json().metas).toEqual([{ id: "tt0000001" }]);

    const rejected = await app.inject({
      method: "GET",
      url: `/addon/stremio/${"0".repeat(64)}/catalog/movie/my_watchlist_movies.json`,
    });
    expect(rejected.statusCode).toBe(404);
    expect(rejected.json().metas).toEqual([]);
  });

  it("doesn't go on serving AI picks once the profile gets none", async () => {
    const app = await buildApp();
    const url = `/addon/stremio/${await secretFor(PROFILE_ID)}/catalog/movie/fetch-recommended-movie.json`;
    aiConfigured.value = true;
    aiPicks.mockResolvedValue({ metas: [{ id: "tt0113277" }] });
    expect((await app.inject({ method: "GET", url })).json().metas).toEqual([{ id: "tt0113277" }]);

    // It became a kids profile.
    aiConfigured.value = false;
    aiPicks.mockResolvedValue(null);
    expect((await app.inject({ method: "GET", url })).json().metas).not.toContainEqual({ id: "tt0113277" });
  });

  it("doesn't serve, or pay to make, a catalog the profile has turned off", async () => {
    const app = await buildApp();
    const url = `/addon/stremio/${await secretFor(PROFILE_ID)}/catalog/movie/fetch-ai-movie.json`;
    aiConfigured.value = true;
    aiPicks.mockClear();
    aiPicks.mockResolvedValue({ metas: [{ id: "tt0113277" }] });
    expect((await app.inject({ method: "GET", url })).statusCode).toBe(404);
    expect(aiPicks).not.toHaveBeenCalled();

    prismaMock.kV.findUnique.mockResolvedValue({ value: JSON.stringify({ enabledCatalogs: ["fetch-ai-movie"] }) });
    expect((await app.inject({ method: "GET", url })).json().metas).toMatchObject([{ id: "tt0113277" }]);
    aiConfigured.value = false;
  });

  it("only serves a custom list catalog to the profile that owns the list", async () => {
    const app = await buildApp();
    const secret = await secretFor(PROFILE_ID);

    prismaMock.kV.findUnique.mockResolvedValue({
      value: JSON.stringify({ enabledCatalogs: [`list:${OWN_LIST_ID}`, `list:${OTHER_LIST_ID}`] }),
    });
    // `getAddonConfig` drops list entries the profile doesn't own, so both ids
    // have to look owned for the enabled-catalog check to be the thing under test.
    prismaMock.list.findMany.mockResolvedValue([{ id: OWN_LIST_ID }, { id: OTHER_LIST_ID }]);
    prismaMock.list.findFirst.mockResolvedValue({ id: OWN_LIST_ID });
    const own = await app.inject({
      method: "GET",
      url: `/addon/stremio/${secret}/catalog/movie/list:${OWN_LIST_ID}.json`,
    });
    expect(own.statusCode).toBe(200);
    expect(prismaMock.list.findFirst).toHaveBeenCalledWith({
      where: { id: OWN_LIST_ID, profileId: PROFILE_ID },
      select: { id: true, kind: true, sortMode: true, rulesResolvedAt: true },
    });

    // A list belonging to someone else is not found under this profile's scope.
    prismaMock.list.findFirst.mockResolvedValue(null);
    const foreign = await app.inject({
      method: "GET",
      url: `/addon/stremio/${secret}/catalog/movie/list:${OTHER_LIST_ID}.json`,
    });
    expect(foreign.statusCode).toBe(404);
  });

  it("404s a list catalog the profile owns but has not enabled", async () => {
    const app = await buildApp();
    const secret = await secretFor(PROFILE_ID);

    // No config row: the profile falls back to the default catalogs, which
    // never include a list. The list is the profile's own — enablement, not
    // ownership, is what is missing.
    prismaMock.list.findFirst.mockResolvedValue({ id: OWN_LIST_ID });

    const response = await app.inject({
      method: "GET",
      url: `/addon/stremio/${secret}/catalog/movie/list:${OWN_LIST_ID}.json`,
    });

    expect(response.statusCode).toBe(404);
    expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
  });

  it("404s a list catalog whose id is not a UUID rather than failing the uuid cast", async () => {
    const app = await buildApp();
    const secret = await secretFor(PROFILE_ID);

    const response = await app.inject({
      method: "GET",
      url: `/addon/stremio/${secret}/catalog/movie/list:not-a-uuid.json`,
    });

    expect(response.statusCode).toBe(404);
    expect(prismaMock.list.findFirst).not.toHaveBeenCalled();
  });

  it("hands the install URL for the requesting profile back from /addon/config", async () => {
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: "/addon/config" });

    expect(response.json().stremioManifestPath).toBe(
      `/addon/stremio/${await secretFor(PROFILE_ID)}/manifest.json`
    );
  });

  it("hands the requesting profile's key back for the addon service's signed URL", async () => {
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: "/addon/config" });

    expect(response.json().stremioProfileKey).toBe(await secretFor(PROFILE_ID));
  });
});

describe("stremio routes — smart lists (#1276)", () => {
  const originalToken = process.env.API_TOKEN;

  beforeEach(() => {
    resetMocks();
    process.env.API_TOKEN = "test-api-token";
  });

  afterEach(() => {
    if (originalToken === undefined) delete process.env.API_TOKEN;
    else process.env.API_TOKEN = originalToken;
  });

  it("offers smart lists in the catalog picker alongside custom ones", async () => {
    const app = await buildApp();

    await app.inject({ method: "GET", url: "/addon/config" });

    expect(prismaMock.list.findMany).toHaveBeenCalledWith(
      expect.objectContaining({ where: { kind: { in: ["custom", "smart"] }, profileId: PROFILE_ID } })
    );
  });

  it("serves a smart list's titles on the TV's list route, refreshing a stale one first", async () => {
    const app = await buildApp();
    const list = { id: OWN_LIST_ID, kind: "smart", sortMode: "manual", rulesResolvedAt: null };
    prismaMock.list.findFirst.mockResolvedValue(list);

    const response = await app.inject({ method: "GET", url: `/stremio/list/${OWN_LIST_ID}?type=movie` });

    expect(response.statusCode).toBe(200);
    expect(response.json().metas).toEqual([{ id: "tt0000002" }]);
    expect(ensureFresh).toHaveBeenCalledWith(list, expect.anything());
    expect(ensureFresh.mock.invocationCallOrder[0]).toBeLessThan(getCustomListMetas.mock.invocationCallOrder[0]!);
  });

  it("serves an enabled smart list as a Stremio catalog", async () => {
    const app = await buildApp();
    const { deriveStremioSecret } = await import("../lib/stremio-secret.js");
    const secret = deriveStremioSecret(PROFILE_ID, 0) as string;
    prismaMock.kV.findUnique.mockResolvedValue({ value: JSON.stringify({ enabledCatalogs: [`list:${OWN_LIST_ID}`] }) });
    prismaMock.list.findMany.mockResolvedValue([{ id: OWN_LIST_ID }]);
    const list = { id: OWN_LIST_ID, kind: "smart", sortMode: "manual", rulesResolvedAt: new Date() };
    prismaMock.list.findFirst.mockResolvedValue(list);

    const response = await app.inject({ method: "GET", url: `/addon/stremio/${secret}/catalog/movie/list:${OWN_LIST_ID}.json` });

    expect(response.statusCode).toBe(200);
    expect(response.json().metas).toEqual([{ id: "tt0000002" }]);
    expect(ensureFresh).toHaveBeenCalledWith(list, expect.anything());
    // getAddonConfig keeps an enabled smart list's catalog: it counts smart lists as the profile's.
    expect(prismaMock.list.findMany).toHaveBeenCalledWith(
      expect.objectContaining({ where: { kind: { in: ["custom", "smart"] }, profileId: PROFILE_ID } })
    );
  });
});
