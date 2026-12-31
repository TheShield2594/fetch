import type { FastifyInstance, FastifyReply, FastifyRequest } from "fastify";
import { verifyToken } from "./auth.js";
import { isStremioSecretPath } from "./stremio-secret.js";
import { isShareLinkPath } from "./share-keys.js";
import { rememberVerifiedCredential } from "./rate-limit-key.js";
import { isCoverImagePath } from "./cover-image-path.js";

/** The sign-in routes, which are how a browser gets a bearer token at all. */
const SIGN_IN_PATHS = new Set([
  "/auth/status",
  "/auth/login",
  "/auth/login/totp",
  "/auth/register",
  // Whether an invite link is still good, before its form is filled in (#1140).
  "/auth/invite/check",
  // Single sign-on's start: it only hands out the provider's address (lib/oidc.ts).
  "/auth/oidc/login",
]);

/**
 * Routes that cannot carry a bearer token by construction: the sign-in routes,
 * the health probes and `/version` (the TV's compatibility check, #639),
 * Stremio's addon URLs (the protocol sends no credentials — an unguessable
 * per-profile secret in the path stands in, verified by the route handler), a
 * profile's calendar feed and a shared list's page (the same idea: a derived
 * key in the path, lib/share-keys.ts), the
 * Trakt OAuth callback (a browser redirect from trakt.tv, bound to the flow that
 * started it by its `state`), the single sign-on callback (the same, from the
 * OpenID Connect provider), and the Plex/Jellyfin webhooks (their own shared
 * secret), and the two halves of device pairing a TV calls before it has any
 * credential (starting a pairing, and polling it with the secret that start
 * returned), and the pairing hub's routes, which exist only on an install that
 * serves the hub (`FETCH_PAIRING_HUB_SERVE`), and a Home folder cover kept here
 * (#1647), which the TV loads as it loads TMDB artwork, by a random id in its
 * address. Everything else needs
 * `API_TOKEN`, a signed-in session or a paired device's token.
 */
const PUBLIC_PAIRING_PATHS = new Set([
  "/devices/pair/start",
  "/devices/pair/poll",
  "/hub/pair/start",
  "/hub/pair/poll",
  "/hub/pair/claim",
]);

export const isPublicPath = (url: string): boolean =>
  SIGN_IN_PATHS.has(url) ||
  url === "/health" ||
  url === "/health/ready" ||
  url === "/version" ||
  isStremioSecretPath(url) ||
  isShareLinkPath(url) ||
  url === "/addon" ||
  isCoverImagePath(url) ||
  url.startsWith("/trakt/oauth/callback") ||
  url.split("?", 1)[0] === "/auth/oidc/callback" ||
  url.startsWith("/webhooks/") ||
  PUBLIC_PAIRING_PATHS.has(url.split("?", 1)[0] ?? url);

/** A sign-in or a pairing is a few hundred bytes. */
const PUBLIC_BODY_LIMIT = 16 * 1024;

/**
 * Gates every non-public route on `API_TOKEN`.
 *
 * The phase is load-bearing and the reason is not obvious. `@fastify/rate-limit`
 * does not install a global `onRequest` hook — it installs a *route-level* one,
 * from an `onRoute` listener (see its `index.js`). Fastify runs every
 * instance-level `onRequest` hook before any route-level one, so an auth hook
 * added here with `addHook("onRequest", …)` runs first no matter when the
 * limiter is registered: awaiting the registration first does not help, because
 * the ordering is between hook *phases*, not registration order.
 *
 * That ordering meant a request with a bad token was answered 401 and never
 * reached the limiter, so unauthenticated floods consumed no budget and were
 * effectively unlimited. `API_TOKEN` is 256 bits, so the concern was never
 * guessing — it was that the cheapest request to make was also the one nothing
 * counted.
 *
 * `preParsing` is the first phase that runs *after* route-level `onRequest`, so
 * the limiter sees the request first and a flood is bounded like any other. It
 * still runs before the body is read off the wire, so an unauthenticated caller
 * cannot make the server buffer up to `MAX_BODY_SIZE_MB` before being turned
 * away — which `preHandler`, the other phase that would fix the ordering, would
 * have allowed. It also runs before `@fastify/compress`'s request-decompression
 * hook, which is route-level and therefore later still.
 *
 * Covered by `auth-gate.test.ts`, which floods a wrong token and asserts the
 * 429s appear.
 */
export const registerAuthGate = (app: FastifyInstance): void => {
  // A public route's body is read before anyone is known, so it gets a small
  // limit unless the route sets its own.
  app.addHook("onRoute", (route) => {
    if (route.bodyLimit === undefined && isPublicPath(route.url)) route.bodyLimit = PUBLIC_BODY_LIMIT;
  });
  app.addHook("preParsing", async (request, reply) => {
    if (isPublicPath(request.url)) return;
    // Not returned: `verifyToken` answers by sending the reply, and a hook that
    // returned it would be handing Fastify a reply where it expects a payload
    // stream. Fastify stops the lifecycle on its own once the reply is sent.
    await verifyToken(request, reply);
    // Accepted: from the next request on, this credential is limited on a
    // budget of its own rather than its address's (lib/rate-limit-key.ts).
    if (!reply.sent && request.auth) rememberVerifiedCredential(request);
  });
};

const UNKNOWN_PATH_METHODS = ["GET", "POST", "PUT", "PATCH", "DELETE"];

/**
 * A route for every address there isn't one for. The rate limiter hangs on
 * routes, so without it a request to an unknown address cost a session lookup
 * and was counted by nothing. The answer is Fastify's own, but isn't logged:
 * a mistyped address can hold a secret.
 */
export const registerUnknownPaths = (app: FastifyInstance): void => {
  const notFound = (request: FastifyRequest, reply: FastifyReply) =>
    reply
      .code(404)
      .send({ message: `Route ${request.method}:${request.url} not found`, error: "Not Found", statusCode: 404 });
  app.setNotFoundHandler(notFound);
  // In a plugin, so it is added after the limiter that has to see it.
  void app.register(async (scope) => {
    scope.route({ method: UNKNOWN_PATH_METHODS, url: "/*", handler: notFound });
  });
};
