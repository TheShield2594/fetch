import { STREAMING_PROVIDERS } from "../tmdb.js";
import type { FastifyPluginAsync } from "fastify";
import { isAdminRequest, requireAdmin } from "../lib/request-auth.js";
import { ownerForRequest } from "../lib/integration-owner.js";
import type { IntegrationOwner } from "../lib/owner-keys.js";
import {
  MAX_DISCOVER_PROVIDERS,
  getLanguageSetting,
  getRegionSetting,
  getSpoilerProtection,
  getStreamingProvidersSetting,
  setLanguageSetting,
  setRegionSetting,
  setSpoilerProtection,
  setStreamingProvidersSetting,
} from "../lib/settings.js";
import { OMDB_API_KEY_KV, getOmdbApiKey } from "../lib/omdb.js";
import { TMDB_API_KEY_KV, getTmdbApiKey } from "../lib/tmdb-client.js";
import { RPDB_API_KEY_KV, getRpdbApiKey } from "../lib/rpdb.js";
import { aiRecsCacheClear, trendingCache } from "../lib/cache.js";
import { deleteSecretKv, writeSecretKv } from "../lib/secret-store.js";
import { isServiceRequest } from "../lib/service-request.js";
import { failuresFrom, getJobRuns } from "../lib/job-status.js";
import { isJobRunnable, runJobNow } from "../lib/job-registry.js";
import { nullable, stringParams } from "../lib/request-schema.js";

// Every field is optional, as the form may post any of them; a blank or null
// one is left as it is. Whether a code is a real language or region, and
// whether a streaming service is one Discover knows, is checked by hand below,
// after normalising, with messages that name the expected format.
const preferencesBodySchema = {
  type: "object",
  properties: {
    language: nullable({}, "string"),
    region: nullable({}, "string"),
    spoilerProtection: nullable({}, "boolean"),
    streamingProviders: { type: "array", items: { type: "string" } },
  },
} as const;

type PreferencesBody = {
  language?: string | null;
  region?: string | null;
  spoilerProtection?: boolean | null;
  streamingProviders?: string[];
};

// An API key. TMDB's must not be blank, which is checked after trimming;
// for OMDB and RPDB a blank key clears the saved one.
const apiKeyBodySchema = {
  type: "object",
  required: ["apiKey"],
  properties: { apiKey: { type: "string" } },
} as const;

// OMDB's form clears the key by sending nothing at all.
const optionalApiKeyBodySchema = {
  type: "object",
  properties: { apiKey: nullable({}, "string") },
} as const;
/**
 * The account's preferences as both routes answer with them. Discover's
 * streaming services are read back through the catalog, so a key dropped from
 * `STREAMING_PROVIDERS` since it was saved is simply not there.
 */
const readPreferences = async (owner: IntegrationOwner) => {
  const [language, region, spoilerProtection, streamingProviders] = await Promise.all([
    getLanguageSetting(),
    getRegionSetting(owner),
    getSpoilerProtection(owner),
    getStreamingProvidersSetting(owner),
  ]);
  return {
    language,
    region,
    spoilerProtection,
    streamingProviders: streamingProviders.filter((key) => Object.hasOwn(STREAMING_PROVIDERS, key)),
  };
};

const settingsRoutes: FastifyPluginAsync = async (app) => {
  // Region, spoiler protection and Discover's streaming services (#1298) are
  // the caller's account's, shared by its profiles; the metadata language is
  // the install's, so only the admin changes it (lib/settings.ts).
  app.get("/settings/preferences", async (request) => ({
    ...(await readPreferences(await ownerForRequest(request))),
    availableProviders: Object.entries(STREAMING_PROVIDERS).map(([key, val]) => ({ key, ...val })),
  }));

  const preferencesOptions = { schema: { body: preferencesBodySchema } };
  app.post<{ Body: PreferencesBody }>("/settings/preferences", preferencesOptions, async (request, reply) => {
    const owner = await ownerForRequest(request);
    const body = request.body;

    // Checked before anything is written, so a bad list fails the whole post
    // rather than landing after the fields beside it were saved.
    let streamingProviders: string[] | undefined;
    if (body.streamingProviders !== undefined) {
      const raw = body.streamingProviders;
      if (!raw.every((key) => Object.hasOwn(STREAMING_PROVIDERS, key))) {
        return reply.code(400).send({
          error: `streamingProviders must be a list of: ${Object.keys(STREAMING_PROVIDERS).join(", ")}`,
        });
      }
      streamingProviders = [...new Set(raw)];
      if (streamingProviders.length > MAX_DISCOVER_PROVIDERS) {
        return reply.code(400).send({ error: `Choose at most ${MAX_DISCOVER_PROVIDERS} streaming services` });
      }
    }

    const LANGUAGE_PATTERN = /^[a-z]{2}(-[A-Z]{2})?$/;
    const REGION_PATTERN = /^[A-Z]{2}$/;

    if (typeof body.language === "string" && body.language.trim()) {
      const [lang = "", region, ...rest] = body.language.trim().split("-");
      // Two parts is `fr-FR`, one is `fr`; anything else fails the pattern
      // below, which is what it did before too.
      const normalizedLang =
        region !== undefined && rest.length === 0
          ? `${lang.toLowerCase()}-${region.toUpperCase()}`
          : lang.toLowerCase();
      if (!LANGUAGE_PATTERN.test(normalizedLang)) {
        return reply.code(400).send({
          error: "language must be a valid language code (e.g., 'en-US', 'fr')",
        });
      }
      // Sending the current language back unchanged is fine from anyone: the
      // form posts every field.
      if (normalizedLang !== (await getLanguageSetting())) {
        if (!isAdminRequest(request)) {
          return reply.code(403).send({ error: "Only the admin can change the metadata language", code: "admin_required" });
        }
        await setLanguageSetting(normalizedLang);
        // Every cached catalog and recommendation is in the old language. Only
        // the admin gets here; the account settings below change nothing that
        // is cached (the region is part of the streaming catalog's key), so they
        // no longer throw away every account's cache.
        trendingCache.clear();
        aiRecsCacheClear();
      }
    }

    if (typeof body.region === "string" && body.region.trim()) {
      const reg = body.region.trim().toUpperCase();
      if (!REGION_PATTERN.test(reg)) {
        return reply.code(400).send({
          error: "region must be a valid two-letter country code (e.g., 'US', 'GB')",
        });
      }
      await setRegionSetting(reg, owner);
    }

    if (typeof body.spoilerProtection === "boolean") {
      await setSpoilerProtection(body.spoilerProtection, owner);
    }

    if (streamingProviders) await setStreamingProvidersSetting(streamingProviders, owner);

    return readPreferences(owner);
  });

  // ─── TMDB ───

  app.get("/tmdb/status", async () => {
    const { apiKey, source } = await getTmdbApiKey();
    return { configured: !!apiKey, source };
  });

  const keyOptions = { preHandler: requireAdmin, schema: { body: apiKeyBodySchema } };
  app.post<{ Body: { apiKey: string } }>("/tmdb/key", keyOptions, async (request, reply) => {
    const apiKey = request.body.apiKey.trim();
    if (!apiKey) {
      return reply.code(400).send({ error: "apiKey is required" });
    }

    // TMDB is what makes the rest of the app work, so a typo here is worth
    // catching before it is saved over a key that was fine.
    try {
      const testRes = await fetch(
        `https://api.themoviedb.org/3/configuration?api_key=${encodeURIComponent(apiKey)}`,
        { headers: { Accept: "application/json" }, signal: AbortSignal.timeout(8000) }
      );
      if (testRes.status === 401) {
        return reply.code(400).send({ error: "TMDB rejected that API key" });
      }
      if (!testRes.ok) {
        return reply.code(400).send({ error: `TMDB could not validate the key (${testRes.status})` });
      }
    } catch {
      return reply.code(400).send({ error: "Could not reach TMDB to validate key" });
    }

    await writeSecretKv(TMDB_API_KEY_KV, apiKey);
    return { configured: true, source: "db" as const };
  });

  // Removing the saved key falls back to TMDB_API_KEY when the deployment
  // sets one, so the response says what is left rather than assuming nothing.
  app.delete("/tmdb/key", { preHandler: requireAdmin }, async () => {
    await deleteSecretKv(TMDB_API_KEY_KV);
    const { apiKey, source } = await getTmdbApiKey();
    return { configured: !!apiKey, source };
  });

  // ─── OMDB ───

  app.get("/omdb/status", async () => {
    const apiKey = await getOmdbApiKey();
    return { configured: !!apiKey };
  });

  const omdbKeyOptions = { preHandler: requireAdmin, schema: { body: optionalApiKeyBodySchema } };
  app.post<{ Body: { apiKey?: string | null } }>("/omdb/key", omdbKeyOptions, async (request, reply) => {
    const apiKey = request.body.apiKey?.trim() ?? "";
    if (!apiKey) {
      await deleteSecretKv(OMDB_API_KEY_KV);
      return { configured: false };
    }

    try {
      const testUrl = `https://www.omdbapi.com/?i=tt0111161&apikey=${encodeURIComponent(apiKey)}`;
      const testRes = await fetch(testUrl, { signal: AbortSignal.timeout(8000) });
      const testData = await testRes.json() as { Response?: string; Error?: string };
      if (testData.Response === "False") {
        return reply.code(400).send({ error: testData.Error ?? "Invalid OMDB API key" });
      }
    } catch {
      return reply.code(400).send({ error: "Could not reach OMDB API to validate key" });
    }

    await writeSecretKv(OMDB_API_KEY_KV, apiKey);
    return { configured: true };
  });

  app.delete("/omdb/key", { preHandler: requireAdmin }, async () => {
    await deleteSecretKv(OMDB_API_KEY_KV);
    return { configured: false };
  });

  // ─── RPDB ───

  app.get("/rpdb/status", async () => {
    const apiKey = await getRpdbApiKey();
    return { configured: !!apiKey, hasKey: !!apiKey };
  });

  app.post<{ Body: { apiKey: string } }>("/rpdb/key", keyOptions, async (request) => {
    const apiKey = request.body.apiKey.trim();
    if (!apiKey) {
      await deleteSecretKv(RPDB_API_KEY_KV);
      return { configured: false };
    }

    await writeSecretKv(RPDB_API_KEY_KV, apiKey);
    return { configured: true };
  });

  app.delete("/rpdb/key", { preHandler: requireAdmin }, async () => {
    await deleteSecretKv(RPDB_API_KEY_KV);
    return { configured: false };
  });

  // No per-title poster endpoint: RPDB posters reach a client without one. The
  // API swaps them in server-side (`withRpdbPoster` / `applyRpdbToMetaList`),
  // and the add-on reads the key once from `/rpdb/config` and builds its own
  // URLs — which is what this route is for.
  //
  // It is the one place a stored third-party key is handed back out, so it is
  // restricted to the add-on service rather than to `API_TOKEN`: anything else
  // holding that token (the operator's scripts, a browser still carrying the
  // one it stored before accounts) has no use for the key, and neither does a
  // signed-in session. `/rpdb/status` is what Settings reads, and says only
  // whether one is configured.
  //
  // 404 rather than 401 — to anything that isn't the add-on, this route does
  // not exist.
  app.get("/rpdb/config", async (request, reply) => {
    if (!isServiceRequest(request)) return reply.code(404).send({ error: "Not found" });
    const apiKey = await getRpdbApiKey();
    return { enabled: !!apiKey, apiKey: apiKey ?? null };
  });

  // ─── Background job status ───
  // Surfaces scheduled-job failures (Trakt poll, Simkl sync, episode
  // notifications, AI recs) that would otherwise only be visible in server
  // logs or Sentry (opt-in, off by default) — see lib/job-status.ts.
  //
  // `runs` carries the last run of every job, failed or not, with how long it
  // took: a job that outlasts its own interval has its next tick dropped by the
  // scheduler, which is invisible from a list of failures because nothing
  // failed.
  //
  // `runnable` says the job is scheduled on this server, so "Run now" can start it.
  app.get("/settings/job-status", { preHandler: requireAdmin }, async () => {
    const runs = (await getJobRuns()).map((run) => ({ ...run, runnable: isJobRunnable(run.job) }));
    return { failures: failuresFrom(runs), runs };
  });

  // Starts a job's scheduled tick now. The whole tick runs — the jobs that
  // share it run too — and under the scheduler's no-overlap rule, so a press
  // while that tick is already running starts nothing (409).
  app.post<{ Params: { name: string } }>(
    "/settings/jobs/:name/run",
    {
      preHandler: requireAdmin,
      schema: { params: stringParams("name") },
      config: { rateLimit: { max: 10, timeWindow: "1 minute" } },
    },
    async (request, reply) => {
      const status = runJobNow(request.params.name);
      if (status === "unknown") {
        return reply.code(404).send({ error: "That job isn't scheduled on this server" });
      }
      return reply.code(status === "started" ? 202 : 409).send({ status });
    }
  );
};

export default settingsRoutes;
