import { createHash } from "node:crypto";
import type { FastifyRequest } from "fastify";
import { readCookie, SESSION_COOKIE } from "./session-cookie.js";
import { addressKey } from "./address-key.js";
import { bearerToken } from "./auth.js";

/**
 * Who a request's rate-limit budget belongs to (#976).
 *
 * Keying purely on `request.ip` made every browser behind one address — a
 * household on one router, every device on a LAN install — share a single
 * bucket, and a page load is a few dozen requests. Touring the app for a minute
 * on one device was enough to 429 an "add to watchlist" on another.
 *
 * So a request that carries a credential this process has already seen
 * authenticate is keyed on that credential instead: each signed-in browser,
 * paired TV and access token gets a budget of its own.
 *
 * Only an *already verified* credential earns its own key. The limiter runs
 * before the auth gate (see `auth-gate.ts` for why that order is load-bearing),
 * so at this point a credential is just a string the caller sent. Keying on it
 * unverified would let a flood of made-up tokens give every request a fresh
 * bucket and escape the limit entirely — the exact hole the gate's phase was
 * chosen to close. A credential that is not in the set below counts against
 * the address, as before; the gate records it once it passes, so from a
 * browser's second request on it has its own bucket.
 *
 * Routes with a limit of their own — sign-in, PIN checks, pairing — are always
 * keyed on the address. Those limits exist to bound guessing, and a guesser
 * holding a valid session must not get a fresh allowance per session.
 *
 * The set is a digest of the credential, never the credential, and is bounded
 * and time-limited: it is a hint for bucketing, not an authentication cache.
 * A credential revoked while still listed costs nothing but its own bucket —
 * the gate still refuses it.
 */

const VERIFIED_TTL_MS = 15 * 60 * 1000;
const VERIFIED_MAX = 10_000;

/** digest → when it stops counting as verified. Insertion-ordered, oldest first. */
const verified = new Map<string, number>();

const digest = (credential: string) => createHash("sha256").update(credential).digest("base64url").slice(0, 32);

/** The credential a request authenticates with, if it carries one. */
const credentialOf = (request: FastifyRequest): string | null =>
  bearerToken(request) ?? readCookie(request, SESSION_COOKIE);

/**
 * Records that this request's credential authenticated. Called by the auth gate
 * after `verifyToken` accepted it.
 */
export const rememberVerifiedCredential = (request: FastifyRequest): void => {
  const auth = request.auth;
  // `API_TOKEN` is one shared secret held by the operator's scripts (and old
  // browsers); the add-on has its own bucket already. Neither is "one browser".
  if (!auth || auth.kind === "token" || auth.kind === "addon") return;
  const credential = credentialOf(request);
  if (!credential) return;
  const key = digest(credential);
  // Re-inserted so the map stays ordered by last use, and the eviction below
  // drops the credential seen longest ago.
  verified.delete(key);
  verified.set(key, Date.now() + VERIFIED_TTL_MS);
  while (verified.size > VERIFIED_MAX) {
    const oldest = verified.keys().next().value;
    if (oldest === undefined) break;
    verified.delete(oldest);
  }
};

/** The verified-credential key for this request, or null to fall back to the address. */
const verifiedCredentialKey = (request: FastifyRequest): string | null => {
  const credential = credentialOf(request);
  if (!credential) return null;
  const key = digest(credential);
  const expiresAt = verified.get(key);
  if (expiresAt === undefined) return null;
  if (expiresAt < Date.now()) {
    verified.delete(key);
    return null;
  }
  return key;
};

const hasOwnRouteLimit = (request: FastifyRequest): boolean => {
  const config = request.routeOptions?.config as { rateLimit?: unknown } | undefined;
  return typeof config?.rateLimit === "object" && config.rateLimit !== null;
};

/** The browser rate-limit key: a verified credential's own bucket, else the address. */
export const browserRateLimitKey = (request: FastifyRequest): string => {
  if (hasOwnRouteLimit(request)) return addressKey(request.ip);
  const credential = verifiedCredentialKey(request);
  return credential ? `cred:${credential}` : addressKey(request.ip);
};

/** Whether this request is being counted against its own credential's bucket. */
export const isCredentialKey = (key: string): boolean => key.startsWith("cred:");

/** Test seam. */
export const resetVerifiedCredentialsForTests = (): void => {
  verified.clear();
};
