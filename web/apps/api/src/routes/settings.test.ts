import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { deriveServiceToken, SERVICE_TOKEN_HEADER } from "@fetch/shared";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import { decryptSecret, kvSecretContext } from "../lib/secret-box.js";
import { first } from "../lib/test-fixtures/present.js";

const API_TOKEN = "settings-route-token";
const originalApiToken = process.env.API_TOKEN;
/** What the add-on can compute and a browser holding `API_TOKEN` cannot. */
const addonHeaders = { [SERVICE_TOKEN_HEADER]: deriveServiceToken(API_TOKEN) };

const prismaMock = {
  kV: { upsert: vi.fn(), deleteMany: vi.fn() },
};

const getLanguageSetting = vi.fn();
const getRegionSetting = vi.fn();
const getSpoilerProtection = vi.fn();
const setLanguageSetting = vi.fn();
const setRegionSetting = vi.fn();
const setSpoilerProtection = vi.fn();
const getStreamingProvidersSetting = vi.fn();
const setStreamingProvidersSetting = vi.fn();
const getOmdbApiKey = vi.fn();
const getTmdbApiKey = vi.fn();
const getRpdbApiKey = vi.fn();
const getJobRuns = vi.fn();
const trendingCacheClear = vi.fn();
const aiRecsCacheClear = vi.fn();

// Every caller is the account "owner-1" (lib/test-fixtures/integration-owner-mock.ts).
vi.mock("../lib/integration-owner.js", async () =>
  (await import("../lib/test-fixtures/integration-owner-mock.js")).integrationOwnerMock
);
vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));
vi.mock("../lib/settings.js", () => ({
  LANGUAGE_KV_KEY: "settings:language",
  REGION_KV_KEY: "settings:region",
  SPOILER_PROTECTION_KV_KEY: "settings:spoilerProtection",
  MAX_DISCOVER_PROVIDERS: 3,
  getLanguageSetting: () => getLanguageSetting(),
  getRegionSetting: (...a: unknown[]) => getRegionSetting(...a),
  getSpoilerProtection: (...a: unknown[]) => getSpoilerProtection(...a),
  setLanguageSetting: (...a: unknown[]) => setLanguageSetting(...a),
  setRegionSetting: (...a: unknown[]) => setRegionSetting(...a),
  setSpoilerProtection: (...a: unknown[]) => setSpoilerProtection(...a),
  getStreamingProvidersSetting: (...a: unknown[]) => getStreamingProvidersSetting(...a),
  setStreamingProvidersSetting: (...a: unknown[]) => setStreamingProvidersSetting(...a),
}));
vi.mock("../lib/omdb.js", () => ({
  OMDB_API_KEY_KV: "omdb:apiKey",
  getOmdbApiKey: () => getOmdbApiKey(),
}));
vi.mock("../lib/tmdb-client.js", () => ({
  TMDB_API_KEY_KV: "tmdb:apiKey",
  getTmdbApiKey: () => getTmdbApiKey(),
}));
vi.mock("../lib/rpdb.js", () => ({
  RPDB_API_KEY_KV: "rpdb:apiKey",
  getRpdbApiKey: () => getRpdbApiKey(),
}));
vi.mock("../lib/cache.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/cache.js")>()),
  trendingCache: { clear: () => trendingCacheClear() },
  aiRecsCacheClear: () => aiRecsCacheClear(),
}));
// `failuresFrom` is a pure projection over whatever `getJobRuns` returned, so
// the route is tested against the real one rather than a second copy of it.
vi.mock("../lib/job-status.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/job-status.js")>()),
  getJobRuns: () => getJobRuns(),
}));

const runJobNow = vi.fn();
const isJobRunnable = vi.fn();
vi.mock("../lib/job-registry.js", () => ({
  runJobNow: (...a: unknown[]) => runJobNow(...a),
  isJobRunnable: (...a: unknown[]) => isJobRunnable(...a),
}));

const buildApp = (): Promise<FastifyInstance> =>
  buildRouteApp(() => import("./settings.js"));

describe("settings routes", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getLanguageSetting.mockResolvedValue("en-US");
    getRegionSetting.mockResolvedValue("US");
    getSpoilerProtection.mockResolvedValue(false);
    getStreamingProvidersSetting.mockResolvedValue([]);
    setStreamingProvidersSetting.mockResolvedValue(undefined);
    getTmdbApiKey.mockResolvedValue({ apiKey: null, source: "none" });
    getOmdbApiKey.mockResolvedValue(null);
    getRpdbApiKey.mockResolvedValue(null);
    getJobRuns.mockResolvedValue([]);
    prismaMock.kV.upsert.mockResolvedValue({});
    prismaMock.kV.deleteMany.mockResolvedValue({ count: 1 });
    setLanguageSetting.mockResolvedValue(undefined);
    setRegionSetting.mockResolvedValue(undefined);
    setSpoilerProtection.mockResolvedValue(undefined);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  describe("GET /settings/preferences", () => {
    it("returns the stored preferences alongside the provider catalogue", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/settings/preferences" });

      expect(res.statusCode).toBe(200);
      const body = res.json();
      expect(body).toMatchObject({ language: "en-US", region: "US", spoilerProtection: false, streamingProviders: [] });
      expect(body.availableProviders).toEqual(
        expect.arrayContaining([expect.objectContaining({ key: "netflix", name: "Netflix" })])
      );
    });
  });

  // Discover's "On <service>" rails (#1298): up to three of the catalog's
  // keys, the account's own like the region.
  describe("streaming services for Discover", () => {
    it("answers with the account's own choice, leaving out keys no longer in the catalog", async () => {
      getStreamingProvidersSetting.mockResolvedValue(["netflix", "gone", "toString", "hulu"]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/settings/preferences" });

      expect(getStreamingProvidersSetting).toHaveBeenCalledWith("owner-1");
      expect(res.json().streamingProviders).toEqual(["netflix", "hulu"]);
    });

    it("stores up to three, deduplicated, for the caller's account", async () => {
      getStreamingProvidersSetting.mockResolvedValue(["netflix", "hulu"]);
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/settings/preferences",
        payload: { streamingProviders: ["netflix", "hulu", "netflix"] },
      });

      expect(res.statusCode).toBe(200);
      expect(setStreamingProvidersSetting).toHaveBeenCalledWith(["netflix", "hulu"], "owner-1");
      expect(res.json()).toMatchObject({ streamingProviders: ["netflix", "hulu"] });
    });

    it("stores an empty list, which turns the rails off", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/settings/preferences", payload: { streamingProviders: [] } });

      expect(res.statusCode).toBe(200);
      expect(setStreamingProvidersSetting).toHaveBeenCalledWith([], "owner-1");
    });

    it("rejects a fourth service", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/settings/preferences",
        payload: { streamingProviders: ["netflix", "hulu", "disney", "max"] },
      });

      expect(res.statusCode).toBe(400);
      expect(setStreamingProvidersSetting).not.toHaveBeenCalled();
    });

    it.each([[["netflix", "blockbuster"]], [["netflix", 8]], ["netflix"], [["constructor", "toString", "__proto__"]]])(
      "rejects %j, saving nothing else from the post",
      async (streamingProviders) => {
        const app = await buildApp();

        const res = await app.inject({
          method: "POST",
          url: "/settings/preferences",
          payload: { region: "GB", streamingProviders },
        });

        expect(res.statusCode).toBe(400);
        expect(setStreamingProvidersSetting).not.toHaveBeenCalled();
        expect(setRegionSetting).not.toHaveBeenCalled();
      }
    );

    it("leaves the choice alone when a post doesn't mention it", async () => {
      const app = await buildApp();

      await app.inject({ method: "POST", url: "/settings/preferences", payload: { region: "GB" } });

      expect(setStreamingProvidersSetting).not.toHaveBeenCalled();
    });
  });

  describe("POST /settings/preferences", () => {
    it("normalizes the casing of a language tag before storing it", async () => {
      getLanguageSetting.mockResolvedValue("fr-FR");
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/settings/preferences",
        payload: { language: "EN-us" },
      });

      expect(res.statusCode).toBe(200);
      expect(setLanguageSetting).toHaveBeenCalledWith("en-US");
    });

    it("accepts a bare language without a region subtag", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/settings/preferences",
        payload: { language: "fr" },
      });

      expect(res.statusCode).toBe(200);
      expect(setLanguageSetting).toHaveBeenCalledWith("fr");
    });

    it("rejects a malformed language tag", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/settings/preferences",
        payload: { language: "english" },
      });

      expect(res.statusCode).toBe(400);
      expect(setLanguageSetting).not.toHaveBeenCalled();
    });

    it("lets another account set its own region but not the install's language", async () => {
      const friend = { kind: "session", sessionId: "s1", accountId: "owner-1", isAdmin: false } as const;
      const app = await buildRouteApp(() => import("./settings.js"), {}, friend);

      const region = await app.inject({ method: "POST", url: "/settings/preferences", payload: { region: "fr", language: "en-US" } });
      expect(region.statusCode).toBe(200);
      expect(setRegionSetting).toHaveBeenCalledWith("FR", "owner-1");

      const language = await app.inject({ method: "POST", url: "/settings/preferences", payload: { language: "de-DE" } });
      expect(language.statusCode).toBe(403);
      expect(language.json()).toMatchObject({ code: "admin_required" });
      expect(setLanguageSetting).not.toHaveBeenCalled();
    });

    it("reads the caller's own region and spoiler setting", async () => {
      const app = await buildApp();

      await app.inject({ method: "GET", url: "/settings/preferences" });

      expect(getRegionSetting).toHaveBeenCalledWith("owner-1");
      expect(getSpoilerProtection).toHaveBeenCalledWith("owner-1");
    });

    it("uppercases a region code", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/settings/preferences",
        payload: { region: "gb" },
      });

      expect(res.statusCode).toBe(200);
      // The caller's account's region.
      expect(setRegionSetting).toHaveBeenCalledWith("GB", "owner-1");
    });

    it("rejects a region that is not two letters", async () => {
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/settings/preferences",
        payload: { region: "USA" },
      });

      expect(res.statusCode).toBe(400);
    });

    it("stores spoiler protection when it is switched off", async () => {
      // `false` is a real value here, not an absent one — a truthiness check
      // would silently drop it.
      const app = await buildApp();

      const res = await app.inject({
        method: "POST",
        url: "/settings/preferences",
        payload: { spoilerProtection: false },
      });

      expect(res.statusCode).toBe(200);
      expect(setSpoilerProtection).toHaveBeenCalledWith(false, "owner-1");
    });

    // The streaming catalogs carry the region in their cache key, so an
    // account's own preferences have nothing cached to drop — and the cache is
    // shared, so dropping it would be one account emptying everyone's.
    it("leaves the shared caches alone for an account's own preferences", async () => {
      const app = await buildApp();

      await app.inject({ method: "POST", url: "/settings/preferences", payload: { region: "GB", spoilerProtection: true } });

      expect(trendingCacheClear).not.toHaveBeenCalled();
      expect(aiRecsCacheClear).not.toHaveBeenCalled();
    });

    it("clears the caches when the admin changes the metadata language", async () => {
      getLanguageSetting.mockResolvedValue("en-US");
      const app = await buildApp();

      await app.inject({ method: "POST", url: "/settings/preferences", payload: { language: "de-DE" } });

      expect(setLanguageSetting).toHaveBeenCalledWith("de-DE");
      expect(trendingCacheClear).toHaveBeenCalled();
      expect(aiRecsCacheClear).toHaveBeenCalled();
    });
  });

  describe("TMDB key", () => {
    it("saves a key that TMDB accepts", async () => {
      vi.stubGlobal("fetch", vi.fn().mockResolvedValue({ ok: true, status: 200 }));
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/tmdb/key", payload: { apiKey: " abc123 " } });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ configured: true, source: "db" });
      expect(prismaMock.kV.upsert).toHaveBeenCalledWith(
        expect.objectContaining({ update: expect.objectContaining({ value: "abc123" }) })
      );
    });

    // The route hands the key to the secret store rather than writing it, so
    // this is the check that it actually went that way: with a token to derive
    // from, what lands in the row is ciphertext the key can be read back out of
    // — not the key itself.
    it("stores the key encrypted when API_TOKEN is set", async () => {
      const originalToken = process.env.API_TOKEN;
      process.env.API_TOKEN = "settings-route-token";
      try {
        vi.stubGlobal("fetch", vi.fn().mockResolvedValue({ ok: true, status: 200 }));
        const app = await buildApp();

        await app.inject({ method: "POST", url: "/tmdb/key", payload: { apiKey: "abc123" } });

        const stored = first(prismaMock.kV.upsert.mock.calls, "prismaMock.kV.upsert call")[0].update.value as string;
        expect(stored).not.toContain("abc123");
        expect(decryptSecret(kvSecretContext("tmdb:apiKey"), stored)).toBe("abc123");
      } finally {
        if (originalToken === undefined) delete process.env.API_TOKEN;
        else process.env.API_TOKEN = originalToken;
      }
    });

    it("refuses to overwrite a working key with one TMDB rejects", async () => {
      vi.stubGlobal("fetch", vi.fn().mockResolvedValue({ ok: false, status: 401 }));
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/tmdb/key", payload: { apiKey: "bad" } });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toMatch(/rejected/i);
      expect(prismaMock.kV.upsert).not.toHaveBeenCalled();
    });

    it("reports a validation failure when TMDB is unreachable", async () => {
      vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new Error("network down")));
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/tmdb/key", payload: { apiKey: "abc" } });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toMatch(/could not reach/i);
    });

    it("rejects an empty key", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/tmdb/key", payload: { apiKey: "   " } });

      expect(res.statusCode).toBe(400);
    });

    it("reports the env fallback that remains after the saved key is deleted", async () => {
      getTmdbApiKey.mockResolvedValue({ apiKey: "from-env", source: "env" });
      const app = await buildApp();

      const res = await app.inject({ method: "DELETE", url: "/tmdb/key" });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ configured: true, source: "env" });
    });
  });

  describe("OMDB key", () => {
    it("deletes the stored key when an empty value is posted", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/omdb/key", payload: { apiKey: "" } });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ configured: false });
      expect(prismaMock.kV.deleteMany).toHaveBeenCalledWith({ where: { key: "omdb:apiKey" } });
    });

    it("surfaces OMDB's own error message for a bad key", async () => {
      vi.stubGlobal(
        "fetch",
        vi.fn().mockResolvedValue({ json: async () => ({ Response: "False", Error: "Invalid API key!" }) })
      );
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/omdb/key", payload: { apiKey: "bad" } });

      expect(res.statusCode).toBe(400);
      expect(res.json().error).toBe("Invalid API key!");
    });

    it("saves a key OMDB accepts", async () => {
      vi.stubGlobal("fetch", vi.fn().mockResolvedValue({ json: async () => ({ Response: "True" }) }));
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/omdb/key", payload: { apiKey: "good" } });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ configured: true });
    });
  });

  describe("RPDB", () => {
    // `/rpdb/config` is gated on a token derived from `API_TOKEN`, so this
    // block needs one to derive from.
    beforeEach(() => {
      process.env.API_TOKEN = API_TOKEN;
    });

    afterEach(() => {
      if (originalApiToken === undefined) delete process.env.API_TOKEN;
      else process.env.API_TOKEN = originalApiToken;
    });

    it("stores a key without calling out to validate it", async () => {
      const fetchMock = vi.fn();
      vi.stubGlobal("fetch", fetchMock);
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/rpdb/key", payload: { apiKey: "rpdb-key" } });

      expect(res.statusCode).toBe(200);
      expect(fetchMock).not.toHaveBeenCalled();
    });

    // The per-title poster route was removed as unused; this keeps it removed.
    it("has no per-title poster route, even with a key configured", async () => {
      getRpdbApiKey.mockResolvedValue("rpdb-key");
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/rpdb/poster/tt1" });

      expect(res.statusCode).toBe(404);
    });

    it("reports the key to the add-on, which builds poster URLs itself", async () => {
      getRpdbApiKey.mockResolvedValue("rpdb-key");
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/rpdb/config", headers: addonHeaders });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ enabled: true, apiKey: "rpdb-key" });
    });

    it("reports no key rather than failing when RPDB is unconfigured", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/rpdb/config", headers: addonHeaders });

      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ enabled: false, apiKey: null });
    });

    // This is the only route that hands a stored third-party key back out, and
    // `API_TOKEN` is not the add-on's alone — the operator's scripts and a
    // browser that stored it before accounts can hold it too — so it must not
    // be enough to read it. Settings reads `/rpdb/status`, which says only whether one
    // is configured.
    it("does not exist for a caller that only holds API_TOKEN", async () => {
      getRpdbApiKey.mockResolvedValue("rpdb-key");
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/rpdb/config" });

      expect(res.statusCode).toBe(404);
      expect(res.body).not.toContain("rpdb-key");
    });

    it("does not accept API_TOKEN itself as the add-on's proof", async () => {
      getRpdbApiKey.mockResolvedValue("rpdb-key");
      const app = await buildApp();

      const res = await app.inject({
        method: "GET",
        url: "/rpdb/config",
        headers: { [SERVICE_TOKEN_HEADER]: API_TOKEN },
      });

      expect(res.statusCode).toBe(404);
    });
  });

  describe("GET /settings/job-status", () => {
    it("reports failing background jobs", async () => {
      getJobRuns.mockResolvedValue([
        {
          job: "trakt-history-poll",
          status: "failed",
          message: "Trakt API returned 503",
          durationMs: 120,
          overran: false,
          at: "2026-01-01T00:00:00.000Z",
        },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/settings/job-status" });

      expect(res.statusCode).toBe(200);
      expect(res.json().failures).toEqual([
        { job: "trakt-history-poll", message: "Trakt API returned 503", failedAt: "2026-01-01T00:00:00.000Z" },
      ]);
    });

    it("reports a job that outran its interval, which is no failure at all", async () => {
      // The scheduler drops the tick such a run collided with, so the job is
      // quietly running less often than it was configured to — invisible from
      // the failure list, since nothing failed.
      getJobRuns.mockResolvedValue([
        {
          job: "trakt-history-poll",
          status: "ok",
          message: null,
          durationMs: 900_000,
          overran: true,
          at: "2026-01-01T00:00:00.000Z",
        },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/settings/job-status" });

      expect(res.json().failures).toEqual([]);
      expect(res.json().runs).toEqual([expect.objectContaining({ job: "trakt-history-poll", overran: true })]);
    });

    it("reports an empty list when every job is healthy", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/settings/job-status" });

      expect(res.json()).toEqual({ failures: [], runs: [] });
    });
  });

  describe("POST /settings/jobs/:name/run", () => {
    // The registry (lib/job-registry.ts) as index.ts fills it: the Trakt
    // poll's tick is scheduled here, Simkl's is not.
    const runNow = vi.fn();
    beforeEach(() => {
      runJobNow.mockImplementation((name: string) => (name.startsWith("trakt-") ? runNow() : "unknown"));
      isJobRunnable.mockImplementation((name: string) => name.startsWith("trakt-"));
    });

    it("starts the job's tick and answers 202", async () => {
      runNow.mockReturnValue("started");
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/settings/jobs/trakt-watchlist-sync/run" });

      expect(res.statusCode).toBe(202);
      expect(res.json()).toEqual({ status: "started" });
      expect(runNow).toHaveBeenCalledTimes(1);
    });

    it("answers 409 when that tick is already running", async () => {
      runNow.mockReturnValue("running");
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/settings/jobs/trakt-history-poll/run" });

      expect(res.statusCode).toBe(409);
      expect(res.json()).toEqual({ status: "running" });
    });

    it("answers 404 for a job that isn't scheduled on this server", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/settings/jobs/simkl-sync/run" });

      expect(res.statusCode).toBe(404);
      expect(runNow).not.toHaveBeenCalled();
    });

    it("is admin-only", async () => {
      const friend = { kind: "session", sessionId: "s1", accountId: "owner-1", isAdmin: false } as const;
      const app = await buildRouteApp(() => import("./settings.js"), {}, friend);

      const res = await app.inject({ method: "POST", url: "/settings/jobs/trakt-history-poll/run" });

      expect(res.statusCode).toBe(403);
      expect(runNow).not.toHaveBeenCalled();
    });

    it("marks which runs can be started in the job status", async () => {
      getJobRuns.mockResolvedValue([
        { job: "trakt-history-poll", status: "ok", message: null, durationMs: 10, overran: false, at: "2026-01-01T00:00:00.000Z" },
        { job: "simkl-sync", status: "ok", message: null, durationMs: 10, overran: false, at: "2026-01-01T00:00:00.000Z" },
      ]);
      const app = await buildApp();

      const res = await app.inject({ method: "GET", url: "/settings/job-status" });

      expect(res.json().runs).toEqual([
        expect.objectContaining({ job: "trakt-history-poll", runnable: true }),
        expect.objectContaining({ job: "simkl-sync", runnable: false }),
      ]);
    });
  });

  // What a malformed request is told, now that the schemas answer it (#1434).
  describe("request checks", () => {
    it.each([
      ["/settings/preferences", { language: 42 }, "language must be a string"],
      ["/settings/preferences", { spoilerProtection: "yes" }, "spoilerProtection must be a boolean"],
      ["/settings/preferences", { streamingProviders: "netflix" }, "streamingProviders must be an array"],
      ["/tmdb/key", {}, "apiKey is required"],
      ["/tmdb/key", { apiKey: 42 }, "apiKey must be a string"],
      ["/rpdb/key", {}, "apiKey is required"],
      ["/omdb/key", { apiKey: 42 }, "apiKey must be a string"],
    ])("POST %s with %j: %s", async (url, payload, error) => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url, payload });

      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error });
      expect(setLanguageSetting).not.toHaveBeenCalled();
      expect(prismaMock.kV.upsert).not.toHaveBeenCalled();
      expect(prismaMock.kV.deleteMany).not.toHaveBeenCalled();
    });

    it("leaves a null field as it is", async () => {
      const app = await buildApp();

      const res = await app.inject({ method: "POST", url: "/settings/preferences", payload: { language: null, region: null } });

      expect(res.statusCode).toBe(200);
      expect(setLanguageSetting).not.toHaveBeenCalled();
      expect(setRegionSetting).not.toHaveBeenCalled();
    });
  });
});
