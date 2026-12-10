// First: fills the public URLs from FETCH_PUBLIC_URL before anything reads them.
import "./lib/public-url-env.js";
import { Sentry } from "./lib/sentry.js";
import Fastify from "fastify";
import rateLimit from "@fastify/rate-limit";
import compress from "@fastify/compress";
import {
  parseProxyPathPrefixes,
  normalizeProxyPath,
  parseTrustProxy,
  redactUrl,
  redactedRequestSerializer,
} from "@fetch/shared";
import { attachDatabaseLogging, prisma } from "./lib/prisma.js";
import { applyCorsHeaders } from "./lib/cors.js";
import { parseLogLevel, registerRequestLogging } from "./lib/request-logging.js";
import { registerOpenApi } from "./lib/openapi.js";
import { registerHttpCaching } from "./lib/http-cache.js";
import { registerAuthGate } from "./lib/auth-gate.js";
import { registerAppVersionGate } from "./lib/app-version-gate.js";
import { verifySchemaMatchesImage } from "./lib/schema-check.js";
import { getAiRecommendations, isAiConfigured, listAiOwners } from "./lib/ai.js";
import { aiRecsCacheClear } from "./lib/cache.js";
import { listTraktProfiles, pollTraktHistory, syncTraktPlayback, syncTraktWatchlist } from "./lib/trakt-client.js";
import { listSimklProfiles, syncSimkl } from "./lib/simkl.js";
import { listMdbListProfiles, syncMdbList } from "./lib/mdblist.js";
import { listOtherLinkedProfiles, syncProfileListLinks } from "./lib/list-links.js";
import { listAllMediaServerConnections, syncMediaServer } from "./lib/media-servers.js";
import { accountOfOwner, adoptLegacyAiConfig } from "./lib/integration-owner.js";
import { ensureDefaultWatchlist } from "./lib/watchlist.js";
import { ensureDefaultCollection } from "./lib/collection.js";
import { getDefaultProfileId } from "./lib/profile.js";
import { encryptStoredSecrets } from "./lib/secret-migration.js";
import { credentialsUnreadableAlert, sendAdminAlert } from "./lib/admin-alerts.js";
import { checkUpcomingEpisodesAndNotify } from "./lib/notify-episodes.js";
import { cleanupStaleSessions, SCROBBLE_CLEANUP_INTERVAL_MS } from "./routes/scrobble.js";
import { sweepStaleAttempts } from "./lib/attempt-lockout.js";
import { sweepExpiredSessions } from "./lib/sessions.js";
import { sweepExpiredAccessTokens } from "./lib/access-tokens.js";
import { sweepOldAccountEvents } from "./lib/account-events.js";
import { everyInterval, parseIntervalSec } from "./lib/scheduler.js";
import { registerSchedule } from "./lib/job-registry.js";
import { bodyTooLargeMessage, isBodyTooLargeError, mbToBytes, parseMaxBodySizeMb } from "./lib/body-limit.js";
import { isTmdbNotConfiguredError } from "./lib/tmdb-errors.js";
import { isServiceRequest } from "./lib/service-request.js";
import { browserRateLimitKey, isCredentialKey } from "./lib/rate-limit-key.js";
import { isMdnsEnabled, mdnsConfigFromEnv, startMdnsAdvertiser, type MdnsAdvertiser } from "./lib/mdns.js";
import { instrumentUpstreamFetch, recordRequest } from "./lib/metrics.js";
import {
  isSchemaValidationError,
  registerRequestSchemas,
  requestSchemaOptions,
} from "./lib/request-schema.js";

// Route modules
import healthRoutes from "./routes/health.js";
import authRoutes from "./routes/auth.js";
import webhookKeyRoutes from "./routes/webhook-key.js";
import accessTokenRoutes from "./routes/access-tokens.js";
import oidcRoutes from "./routes/oidc.js";
import metricsRoutes from "./routes/metrics.js";
import profilesRoutes from "./routes/profiles.js";
import devicesRoutes from "./routes/devices.js";
import helpRoutes from "./routes/help.js";
import { markHelpChangedReliably } from "./lib/help-session.js";
import setupShareRoutes from "./routes/setup-shares.js";
import pairingHubRoutes from "./routes/pairing-hub.js";
import { servesPairingHub } from "./lib/pairing-hub.js";
import collectionsRoutes, { profileCollectionsRoutes } from "./routes/collections.js";
import searchRoutes from "./routes/search.js";
import metadataRoutes from "./routes/metadata.js";
import watchRoutes from "./routes/watch.js";
import ratingsRoutes from "./routes/ratings.js";
import tagsRoutes from "./routes/tags.js";
import listsRoutes from "./routes/lists.js";
import sharedListRoutes from "./routes/shared-lists.js";
import listMembersRoutes from "./routes/list-members.js";
import seriesRoutes from "./routes/series.js";
import calendarRoutes from "./routes/calendar.js";
import calendarFeedRoutes from "./routes/calendar-feed.js";
import streamingRoutes from "./routes/streaming.js";
import personRoutes from "./routes/person.js";
import settingsRoutes from "./routes/settings.js";
import aiRoutes from "./routes/ai.js";
import stremioRoutes from "./routes/stremio.js";
import traktRoutes from "./routes/trakt.js";
import simklRoutes from "./routes/simkl.js";
import stremioAccountRoutes from "./routes/stremio-account.js";
import mdbListRoutes from "./routes/mdblist.js";
import mediaServerRoutes from "./routes/media-servers.js";
import scrobbleRoutes from "./routes/scrobble.js";
import playbackRoutes from "./routes/playback.js";
import pushRoutes from "./routes/push.js";
import notificationRoutes from "./routes/notifications.js";
import exportRoutes from "./routes/export.js";
import importRoutes from "./routes/import.js";
import plexWebhookRoutes from "./routes/webhooks/plex.js";
import jellyfinWebhookRoutes from "./routes/webhooks/jellyfin.js";
import embyWebhookRoutes from "./routes/webhooks/emby.js";
import profileAddonsRoutes from "./routes/profile-addons.js";
import profileDocumentsRoutes from "./routes/profile-documents.js";
import syncOverviewRoutes from "./routes/sync-overview.js";
import { productionConfigIssues } from "./lib/startup-config.js";
import { oidcConfigProblems, oidcSettings } from "./lib/oidc.js";

// Every interval goes through the same validator: reading one as `Number(raw ??
// fallback)` turns a typo into NaN, and `NaN > 0` is false, so a mistyped value
// used to disable its job silently while the startup log said it had been "set
// to 0".
const TRAKT_POLL_INTERVAL_SEC = parseIntervalSec("TRAKT_POLL_INTERVAL_SEC", process.env.TRAKT_POLL_INTERVAL_SEC, 300);
// Each pass asks Simkl only for what changed since the last one.
const SIMKL_POLL_INTERVAL_SEC = parseIntervalSec("SIMKL_POLL_INTERVAL_SEC", process.env.SIMKL_POLL_INTERVAL_SEC, 900);
// A pass with nothing new on MDBList costs one last-activities request.
const MDBLIST_POLL_INTERVAL_SEC = parseIntervalSec("MDBLIST_POLL_INTERVAL_SEC", process.env.MDBLIST_POLL_INTERVAL_SEC, 1800);
// A pass reads each signed-in server's whole movie and show libraries, so it
// runs hourly by default; the webhooks cover plays as they happen.
const MEDIA_SERVER_SYNC_INTERVAL_SEC = parseIntervalSec(
  "MEDIA_SERVER_SYNC_INTERVAL_SEC",
  process.env.MEDIA_SERVER_SYNC_INTERVAL_SEC,
  3600
);

const AI_REFRESH_INTERVAL_SEC = parseIntervalSec("AI_REFRESH_INTERVAL_SEC", process.env.AI_REFRESH_INTERVAL_SEC, 86400);
const NOTIFICATION_CHECK_INTERVAL_SEC = parseIntervalSec(
  "NOTIFICATION_CHECK_INTERVAL_SEC",
  process.env.NOTIFICATION_CHECK_INTERVAL_SEC,
  3600
);

// The jobs that would otherwise hammer a cold start wait this long before
// their first run, then settle onto their interval.
const DEFERRED_FIRST_RUN_MS = 2 * 60 * 1000;
/** How often stale sign-in attempt records and expired sessions are removed. */
const AUTH_CLEANUP_INTERVAL_MS = 60 * 60 * 1000;

const PROXY_PATH_PREFIXES = parseProxyPathPrefixes(process.env.PROXY_PATH_PREFIXES, ["/api"] as const);

const MAX_BODY_SIZE_MB = parseMaxBodySizeMb(process.env.MAX_BODY_SIZE_MB);

// Omitted rather than passed as `undefined` when `TRUST_PROXY` is unset:
// Fastify's `trustProxy?:` means "the key may be missing", and handing it an
// explicit undefined under `exactOptionalPropertyTypes` drops `fastify()` to
// its HTTP/2 overload — which typed every route registration below against the
// wrong server and the wrong request.
const trustProxy = parseTrustProxy(process.env.TRUST_PROXY);

const app = Fastify({
  // Replaced by `registerRequestLogging` below, which says why.
  disableRequestLogging: true,
  logger: {
    level: parseLogLevel(process.env.LOG_LEVEL),
    // Fastify's default `req` serializer logs the URL verbatim, so a secret sent
    // as a query parameter — `?token=` on the Plex/Jellyfin webhooks, which Plex
    // has no other way to send — is written to the log in plaintext and kept for
    // as long as the log is. This mirrors that serializer with the value masked.
    serializers: { req: redactedRequestSerializer },
  },
  bodyLimit: mbToBytes(MAX_BODY_SIZE_MB),
  ...(trustProxy !== undefined ? { trustProxy } : {}),
  rewriteUrl: (request) => normalizeProxyPath(request.url ?? "/", PROXY_PATH_PREFIXES),
  ...requestSchemaOptions,
});

// Schema-validated routes phrase their 400s like the hand-written checks do.
registerRequestSchemas(app);
registerRequestLogging(app);

// Here rather than in `start()` because `ensureDefaultWatchlist` and the
// startup credential sweep both query before the server listens, and a warning
// Prisma raises during those is exactly the kind worth having.
attachDatabaseLogging(app.log);

// ─── Rate limiting ───
//
// The store is in-memory and per-process, so this limiter assumes the documented
// single-container deployment: run more than one API replica and each replica
// enforces its own independent budget.
//
// Keying purely on `request.ip` also lumps all Stremio traffic into one bucket.
// The addon is a single container on the internal Docker network, so a phone, an
// Apple TV and a desktop all reach the API from the same address — and a Stremio
// home screen fans out to one request per enabled catalog, so a few clients
// refreshing at once is a burst against a single key. Service-to-service calls
// therefore get their own key and a larger budget.
//
// Identification is a token derived from API_TOKEN rather than API_TOKEN itself
// (`lib/service-request.ts`). The addon authenticates with `API_TOKEN`, which
// other callers can hold too (the operator's scripts, a browser that stored it
// before accounts existed), so the raw token can't single it out — only
// something the addon can compute and a browser is never given. That also means
// a leaked `API_TOKEN` or session token can't be used to drain the addon's
// budget, and it needs no extra configuration on either side.

//
// Browsers are keyed on their own verified credential where they have one, so
// a household behind one address is not one bucket (#976, lib/rate-limit-key.ts).
// The address is the fallback — a first request, anything unauthenticated, and
// every route with a limit of its own (sign-in, PINs, pairing), whose limits
// bound guessing and stay keyed on the address.
//
// A page load is a few dozen requests, so the per-browser budget leaves room for
// touring every page in a minute and still writing something. The address
// budget is lower but no longer the old 200: several browsers' first requests
// and any API_TOKEN script still share it.

const BROWSER_RATE_LIMIT_MAX = 600;
const ADDRESS_RATE_LIMIT_MAX = 300;
const SERVICE_RATE_LIMIT_MAX = 1000;
const SERVICE_RATE_LIMIT_KEY = "service:addon";

app.register(rateLimit, {
  global: true,
  max: (request, key) =>
    isServiceRequest(request)
      ? SERVICE_RATE_LIMIT_MAX
      : isCredentialKey(key)
        ? BROWSER_RATE_LIMIT_MAX
        : ADDRESS_RATE_LIMIT_MAX,
  timeWindow: "1 minute",
  keyGenerator: (request) => (isServiceRequest(request) ? SERVICE_RATE_LIMIT_KEY : browserRateLimitKey(request)),
});

// ─── Response caching and compression ───
//
// Order matters and is load-bearing. The caching hook runs first so the ETag is
// computed over the JSON itself, not over whichever content-encoding this
// particular client negotiated — a tag that varied by encoding would never match
// on revalidation. Compression then runs on whatever survived, which is nothing
// at all on a 304.
//
// JSON from this API compresses to roughly a fifth of its size, and the payloads
// that matter most are the big ones: a full watchlist, a long watch history, a
// month of calendar entries.
registerHttpCaching(app);

app.register(compress, {
  global: true,
  // Below about a packet's worth there is nothing to win, and the CPU spent
  // plus the header overhead can leave the response larger than it started.
  threshold: 1024,
  encodings: ["br", "gzip", "deflate"],
});

// ─── Global hooks ───

app.addHook("onRequest", async (request, reply) => {
  applyCorsHeaders(request, reply);
  reply.header("X-Content-Type-Options", "nosniff");
  reply.header("X-Frame-Options", "DENY");
  reply.header("Referrer-Policy", "same-origin");
  // The API answers with JSON almost everywhere; the only HTML it serves is the
  // Trakt OAuth landing page, which needs nothing but its own inline `style`
  // attributes. So nothing may load, run, frame it or be submitted from it.
  reply.header(
    "Content-Security-Policy",
    "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
  );
  if (request.method === "OPTIONS") return reply.code(204).send();
});

// Counts every response for `/metrics`. `onResponse` fires after the reply is
// sent, so the timing includes what the client actually waited for, and the
// route *template* (`/meta/:type/:id`) is what gets counted rather than the
// URL — one key per route, not one per title anybody looked up.
app.addHook("onResponse", async (request, reply) => {
  recordRequest({
    method: request.method,
    route: request.routeOptions.url,
    statusCode: reply.statusCode,
    durationMs: reply.elapsedTime,
  });
});

// Ask a helper: a helper's change tells the TV to pull only once it has been
// made, so the TV can't pull the list from before it (lib/profile.ts).
app.addHook("onResponse", async (request, reply) => {
  if (!request.helpChangeSessionId || reply.statusCode >= 400) return;
  await markHelpChangedReliably(request.helpChangeSessionId).catch((error: unknown) => {
    request.log.warn({ err: error }, "couldn't mark the help session changed");
  });
});

// Gates everything that is not public on `API_TOKEN`. The allowlist and the
// lifecycle phase it hooks — `preParsing`, so the rate limiter counts a bad
// token before it is rejected — both live in `lib/auth-gate.ts`, which explains
// why at length.
registerAuthGate(app);

// A TV app older than this server supports gets one clear 426 instead of
// whatever a changed route would break (#639). `onRequest`, so it answers
// before the auth gate spends a token check on a request it will refuse.
registerAppVersionGate(app);

// ─── Error handling ───

// Every route's error responses are shaped `{ error: "<human-readable>" }`, and
// the web client reads that field. Fastify's built-in 413 isn't — it says
// "Payload Too Large" and leaves someone restoring their own backup with no
// idea that the fix is a single env var — so it's re-shaped here.
app.setErrorHandler((error, request, reply) => {
  // A schema rejection is a 400 the caller can act on, and its message is
  // already written for a person — but Fastify's default body would drop it
  // into `message` and put "Bad Request" in `error`, which is the field the web
  // client shows.
  if (isSchemaValidationError(error)) {
    return reply.code(400).send({ error: error.message });
  }
  // No TMDB key is an expected state on an install that skipped that step,
  // not a fault: answer it the same way everywhere, with a code the website
  // and the TV turn into an "Add a TMDB key in Settings" prompt, and keep it
  // out of the error log and Sentry.
  if (isTmdbNotConfiguredError(error)) {
    return reply.code(503).send({ error: error.message, code: error.code });
  }
  if (isBodyTooLargeError(error)) {
    // The webhook routes set their own, smaller limit that `MAX_BODY_SIZE_MB`
    // doesn't move, so the advice to raise it would be wrong there.
    if (request.routeOptions.bodyLimit !== mbToBytes(MAX_BODY_SIZE_MB)) {
      return reply.code(413).send({ error: "Request body is too large", code: "body_too_large" });
    }
    request.log.warn(
      { url: redactUrl(request.url), limitMb: MAX_BODY_SIZE_MB },
      "Rejected a request body larger than MAX_BODY_SIZE_MB"
    );
    return reply.code(413).send({ error: bodyTooLargeMessage(MAX_BODY_SIZE_MB), code: "body_too_large" });
  }
  // Everything else keeps Fastify's default handling (status code, logging and
  // serialization), which is what re-sending the error delegates to.
  return reply.send(error);
});

// ─── Error tracking (opt-in via SENTRY_DSN) ───

Sentry.setupFastifyErrorHandler(app);

// ─── Route registration ───

// First, because it learns of the routes as they are added.
registerOpenApi(app);

app.register(healthRoutes);
app.register(authRoutes);
app.register(webhookKeyRoutes);
app.register(accessTokenRoutes);
app.register(oidcRoutes);
app.register(metricsRoutes);
app.register(profilesRoutes);
app.register(devicesRoutes);
app.register(helpRoutes);
app.register(setupShareRoutes);
// Only the install at watchfetch.tv (or whichever one is configured as the hub)
// answers these; everywhere else they don't exist.
if (servesPairingHub()) app.register(pairingHubRoutes);
app.register(collectionsRoutes);
app.register(profileCollectionsRoutes);
app.register(searchRoutes);
app.register(metadataRoutes);
app.register(watchRoutes);
app.register(ratingsRoutes);
app.register(tagsRoutes);
app.register(listsRoutes);
app.register(sharedListRoutes);
app.register(listMembersRoutes);
app.register(seriesRoutes);
app.register(calendarRoutes);
app.register(calendarFeedRoutes);
app.register(streamingRoutes);
app.register(personRoutes);
app.register(settingsRoutes);
app.register(aiRoutes);
app.register(stremioRoutes);
app.register(traktRoutes);
app.register(simklRoutes);
app.register(stremioAccountRoutes);
app.register(mdbListRoutes);
app.register(mediaServerRoutes);
app.register(scrobbleRoutes);
app.register(playbackRoutes);
app.register(pushRoutes);
app.register(notificationRoutes);
app.register(exportRoutes);
app.register(importRoutes);
app.register(plexWebhookRoutes);
app.register(jellyfinWebhookRoutes);
app.register(embyWebhookRoutes);
app.register(profileAddonsRoutes);
app.register(profileDocumentsRoutes);
app.register(syncOverviewRoutes);

// ─── Startup ───

// Recording the failure against the job is the scheduler's business — it is the
// half that knows how long the run took and what it was scheduled against.
const reportBackgroundError = (error: unknown, message: string) => {
  app.log.error(error, message);
  Sentry.captureException(error);
};

const scheduler = { log: app.log, onError: reportBackgroundError };

const start = async () => {
  const port = Number(process.env.PORT ?? 7000);

  // Before the first scheduled job or request can make an upstream call, so
  // `/metrics` has timings for all of them.
  instrumentUpstreamFetch();

  if (process.env.NODE_ENV === "production") {
    const startupConfigIssues = productionConfigIssues(process.env);

    if (startupConfigIssues.length > 0) {
      app.log.error(
        `Refusing to start in production due to configuration problems: ${startupConfigIssues.join("; ")}. Set real values via your .env file (see README.md).`,
      );
      process.exit(1);
    }
  }

  if (!process.env.WEBHOOK_SECRET?.trim()) {
    app.log.warn("WEBHOOK_SECRET not set — webhook endpoints will reject all requests");
  }

  // A half-set-up single sign-on stays off rather than failing at the first
  // sign-in, and says why here, where the operator looks.
  const oidcProblems = oidcConfigProblems();
  if (oidcProblems.length > 0) {
    app.log.warn(`Single sign-on is off: ${oidcProblems.join("; ")}`);
  } else {
    const settings = oidcSettings();
    if (settings) app.log.info(`Single sign-on is on with ${settings.issuer.href}; callback ${settings.redirectUri}`);
  }

  // First thing that touches the database: an image rolled back onto a database
  // a newer image migrated would otherwise run against a schema it doesn't
  // know, and fail in ways that look like unrelated bugs (#639).
  if (!(await verifySchemaMatchesImage(app.log))) {
    await prisma.$disconnect();
    process.exit(1);
  }

  await ensureDefaultWatchlist();
  await ensureDefaultCollection();
  // Before anything reads a credential, so an API_TOKEN that no longer matches
  // what the database was written under is one startup error rather than a
  // week of integrations failing separately.
  const secretSweep = await encryptStoredSecrets(app.log);
  // The log line above is for whoever reads logs; this is for whoever doesn't.
  if (secretSweep.unreadable.length > 0) {
    void sendAdminAlert(credentialsUnreadableAlert(secretSweep.unreadable), app.log);
  }
  // An install whose admin was created before AI configs were per account.
  await adoptLegacyAiConfig();

  // Each schedule is registered with the jobs its tick runs, so Settings → Sync
  // status can start one now (lib/job-registry.ts).
  if (TRAKT_POLL_INTERVAL_SEC > 0) {
    registerSchedule(["trakt-history-poll", "trakt-watchlist-sync", "trakt-playback-sync", "trakt-list-sync"], everyInterval({
      ...scheduler,
      label: "Trakt poll",
      intervalMs: TRAKT_POLL_INTERVAL_SEC * 1000,
      // Every profile that connected Trakt, into that profile. runJob contains
      // each failure, so one profile's expired token doesn't stop the others
      // syncing.
      tick: async ({ runJob }) => {
        const traktProfiles = await listTraktProfiles();
        for (const profileId of traktProfiles) {
          await runJob("trakt-history-poll", () => pollTraktHistory(app.log, profileId));
          await runJob("trakt-watchlist-sync", () => syncTraktWatchlist(app.log, profileId));
          // After the history poll, so a title finished elsewhere is already
          // recorded and its stale pause is skipped rather than resurrected.
          await runJob("trakt-playback-sync", () => syncTraktPlayback(app.log, profileId));
          await runJob("trakt-list-sync", () => syncProfileListLinks(profileId, "trakt", app.log));
        }
        for (const profileId of await listOtherLinkedProfiles("trakt", traktProfiles)) {
          await runJob("trakt-list-sync", () => syncProfileListLinks(profileId, "trakt", app.log));
        }
      },
    }));
  } else {
    app.log.info("Scheduled Trakt poll disabled because TRAKT_POLL_INTERVAL_SEC is set to 0");
  }

  if (SIMKL_POLL_INTERVAL_SEC > 0) {
    registerSchedule(["simkl-sync"], everyInterval({
      ...scheduler,
      label: "Simkl sync",
      intervalMs: SIMKL_POLL_INTERVAL_SEC * 1000,
      // Every profile that connected Simkl, into that profile.
      tick: async ({ runJob }) => {
        for (const profileId of await listSimklProfiles()) {
          await runJob("simkl-sync", () => syncSimkl(profileId, app.log));
        }
      },
    }));
  } else {
    app.log.info("Scheduled Simkl sync disabled because SIMKL_POLL_INTERVAL_SEC is set to 0");
  }

  if (MDBLIST_POLL_INTERVAL_SEC > 0) {
    registerSchedule(["mdblist-sync", "mdblist-list-sync"], everyInterval({
      ...scheduler,
      label: "MDBList sync",
      intervalMs: MDBLIST_POLL_INTERVAL_SEC * 1000,
      tick: async ({ runJob }) => {
        const mdbListProfiles = await listMdbListProfiles();
        for (const profileId of mdbListProfiles) {
          await runJob("mdblist-sync", () => syncMdbList(profileId, app.log));
          await runJob("mdblist-list-sync", () => syncProfileListLinks(profileId, "mdblist", app.log));
        }
        for (const profileId of await listOtherLinkedProfiles("mdblist", mdbListProfiles)) {
          await runJob("mdblist-list-sync", () => syncProfileListLinks(profileId, "mdblist", app.log));
        }
      },
    }));
  } else {
    app.log.info("Scheduled MDBList sync disabled because MDBLIST_POLL_INTERVAL_SEC is set to 0");
  }

  // Lists linked to a public TMDB list (#1279), pulled on the MDBList interval:
  // the server's own TMDB key reads them, so every profile with such a link.
  if (MDBLIST_POLL_INTERVAL_SEC > 0) {
    registerSchedule(["tmdb-list-sync"], everyInterval({
      ...scheduler,
      label: "TMDB list sync",
      intervalMs: MDBLIST_POLL_INTERVAL_SEC * 1000,
      // One job for the whole tick, recorded once: a profile that fails is
      // still a failure when a later one succeeds. Each profile is tried.
      tick: ({ runJob }) =>
        runJob("tmdb-list-sync", async () => {
          const failures: string[] = [];
          for (const profileId of await listOtherLinkedProfiles("tmdb", [])) {
            try {
              await syncProfileListLinks(profileId, "tmdb", app.log);
            } catch (error) {
              failures.push(error instanceof Error ? error.message : String(error));
            }
          }
          if (failures.length > 0) {
            throw new Error(`TMDB list sync failed for ${failures.length} profile(s): ${failures.join("; ")}`);
          }
        }),
    }));
  }

  if (MEDIA_SERVER_SYNC_INTERVAL_SEC > 0) {
    registerSchedule(["media-server-sync"], everyInterval({
      ...scheduler,
      label: "Media server sync",
      intervalMs: MEDIA_SERVER_SYNC_INTERVAL_SEC * 1000,
      startAfterMs: DEFERRED_FIRST_RUN_MS,
      tick: async ({ runJob }) => {
        for (const connection of await listAllMediaServerConnections()) {
          await runJob("media-server-sync", () => syncMediaServer(connection, app.log));
        }
      },
    }));
  } else {
    app.log.info("Scheduled media server sync disabled because MEDIA_SERVER_SYNC_INTERVAL_SEC is set to 0");
  }

  registerSchedule(["scrobble-cleanup"], everyInterval({
    ...scheduler,
    label: "scrobble session cleanup",
    intervalMs: SCROBBLE_CLEANUP_INTERVAL_MS,
    tick: ({ runJob }) => runJob("scrobble-cleanup", () => cleanupStaleSessions(app.log)),
  }));

  // Sign-in and PIN attempt records past their decay window, sessions past
  // their expiry, and account activity past its 90 days. Neither is removed by anything a visitor does, so without
  // this the usernames and addresses of failed sign-ins were kept for good.
  registerSchedule(["auth-cleanup"], everyInterval({
    ...scheduler,
    label: "sign-in record cleanup",
    intervalMs: AUTH_CLEANUP_INTERVAL_MS,
    startAfterMs: DEFERRED_FIRST_RUN_MS,
    tick: ({ runJob }) =>
      runJob("auth-cleanup", async () => {
        const [attempts, sessions, events] = [
          await sweepStaleAttempts(),
          (await sweepExpiredSessions()) + (await sweepExpiredAccessTokens()),
          await sweepOldAccountEvents(),
        ];
        if (attempts + sessions + events > 0) {
          app.log.info(
            `Removed ${attempts} stale sign-in attempt records, ${sessions} expired sessions and ${events} old account events`
          );
        }
      }),
  }));

  if (NOTIFICATION_CHECK_INTERVAL_SEC > 0) {
    registerSchedule(["episode-notifications"], everyInterval({
      ...scheduler,
      label: "upcoming-episode notification check",
      intervalMs: NOTIFICATION_CHECK_INTERVAL_SEC * 1000,
      tick: ({ runJob }) => runJob("episode-notifications", () => checkUpcomingEpisodesAndNotify(app.log)),
    }));
  } else {
    app.log.info(
      "Scheduled episode notification check disabled because NOTIFICATION_CHECK_INTERVAL_SEC is set to 0"
    );
  }

  // Every account with its own AI provider, for its first profile.
  const refreshAiRecommendations = async () => {
    const owners = await listAiOwners();
    if (owners.length === 0) return;
    aiRecsCacheClear();
    for (const owner of owners) {
      if (!(await isAiConfigured(owner))) continue;
      const profileId = await getDefaultProfileId(accountOfOwner(owner));
      await Promise.allSettled([
        getAiRecommendations("movie", 15, profileId),
        getAiRecommendations("series", 15, profileId),
      ]);
    }
  };

  if (AI_REFRESH_INTERVAL_SEC > 0) {
    registerSchedule(["ai-recommendations"], everyInterval({
      ...scheduler,
      label: "AI recommendations refresh",
      intervalMs: AI_REFRESH_INTERVAL_SEC * 1000,
      startAfterMs: DEFERRED_FIRST_RUN_MS,
      tick: ({ runJob }) => runJob("ai-recommendations", refreshAiRecommendations),
    }));
  } else {
    app.log.info(
      "Scheduled AI recommendations refresh disabled because AI_REFRESH_INTERVAL_SEC is set to 0"
    );
  }

  await app.listen({ port, host: "0.0.0.0" });

  // Only when the API itself sits on the LAN (no Docker, or host networking);
  // the compose file runs the separate `mdns` service instead.
  if (isMdnsEnabled(process.env)) {
    mdnsAdvertiser = await startMdnsAdvertiser(mdnsConfigFromEnv(process.env), app.log);
  }
};

let mdnsAdvertiser: MdnsAdvertiser | undefined;

// ─── Graceful shutdown ───

let shuttingDown = false;
const shutdown = async (signal: string) => {
  if (shuttingDown) return;
  shuttingDown = true;
  app.log.info({ signal }, "Shutting down API service");

  try {
    await mdnsAdvertiser?.stop();
    await app.close();
    await prisma.$disconnect();
    app.log.info("API service shutdown complete");
    process.exit(0);
  } catch (error) {
    app.log.error(error, "Error during API shutdown");
    process.exit(1);
  }
};

process.on("SIGINT", () => void shutdown("SIGINT"));
process.on("SIGTERM", () => void shutdown("SIGTERM"));

start().catch(async (error) => {
  app.log.error(error);
  Sentry.captureException(error);
  await prisma.$disconnect();
  process.exit(1);
});
