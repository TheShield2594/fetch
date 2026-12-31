import type { FastifyPluginAsync, FastifyReply, FastifyRequest } from "fastify";
import {
  accountForIdentity,
  consumeOidcFlow,
  finishOidcFlow,
  linkedIdentity,
  linkIdentity,
  OIDC_CALLBACK_PATH,
  OIDC_FLOW_TTL_MS,
  OidcCallbackError,
  oidcSettings,
  startOidcFlow,
  unlinkIdentity,
  type OidcSettings,
} from "../lib/oidc.js";
import { prisma } from "../lib/prisma.js";
import { recordAccountEvent, requestOrigin } from "../lib/account-events.js";
import { refuseWithoutPassword, verifyOwnPassword } from "../lib/own-password.js";
import { createSession, SESSION_COOKIE_MAX_AGE_SEC } from "../lib/sessions.js";
import { callbackCookie, clearAuthCookies, PROFILE_COOKIE, readCallbackCookie, setSessionCookie } from "../lib/session-cookie.js";
import { mintTotpChallenge } from "../lib/totp.js";
import { parsedFields } from "../lib/request-schema.js";

// Single sign-on with an OpenID Connect provider (lib/oidc.ts). Signing in
// starts on the website's sign-in screen; linking starts in Settings, from a
// signed-in browser, with the account's password. Both come back through one
// callback, which the provider redirects the browser to and which therefore
// carries no credential of ours: it is public (lib/auth-gate.ts), and what
// stands in for one is the flow's single-use `state` and the cookie that binds
// it to the browser that started it.
//
// The callback answers with a redirect to the website, never with a page of
// its own: the outcome rides in the address's fragment (`#sso=…`), which the
// browser never sends to a server, so a TOTP challenge passed that way stays
// out of every proxy's access log.

// The same budget as signing in with a password: each start writes a row and
// each callback spends one.
const SSO_RATE_LIMIT = { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } };

const SSO_OFF = { error: "Single sign-on is not set up on this server", code: "sso_off" } as const;

// Ties the callback to the browser that started the flow. Set on the start
// response, which the website fetches with credentials; `SameSite=Lax` lets it
// ride on the provider's top-level redirect back.
const FLOW_COOKIE = "fetch_oidc";

/** Adds to `Set-Cookie` rather than replacing what the session cookie already put there. */
const appendCookie = (reply: FastifyReply, cookie: string) => {
  const existing = reply.getHeader("set-cookie");
  const current = Array.isArray(existing) ? existing.map(String) : existing === undefined ? [] : [String(existing)];
  reply.header("set-cookie", [...current, cookie]);
};

const signedInAccount = (request: FastifyRequest, reply: FastifyReply, action: string): string | null => {
  // Signed in with a password, in a browser. Not a personal access token, a TV
  // or API_TOKEN: linking adds a way into the account, which is the account
  // owner's to do (see `AuthPrincipal` in lib/request-auth.ts).
  if (request.auth?.kind === "session") return request.auth.accountId;
  void reply.code(400).send({ error: `Sign in to the website to ${action}` });
  return null;
};

/** Where the website shows the outcome of a link. */
const SETTINGS_SECTION = "/settings?section=single-sign-on";

export type SsoOutcome =
  | "signed-in"
  | "linked"
  | "not_linked"
  | "taken"
  | "denied"
  | "failed"
  | "expired"
  | "account_gone"
  | "password_reset";

const oidcRoutes: FastifyPluginAsync = async (app) => {
  // Whether single sign-on is on, and whether this account has linked it.
  app.get("/auth/oidc", async (request, reply) => {
    const accountId = signedInAccount(request, reply, "see single sign-on");
    if (!accountId) return reply;
    const settings = oidcSettings();
    if (!settings) return { enabled: false, providerName: null, linked: null };
    return { enabled: true, providerName: settings.providerName, linked: await linkedIdentity(accountId) };
  });

  // Public: the website's "Sign in with …" button. Answers with the provider's
  // address for the browser to go to.
  app.post("/auth/oidc/login", SSO_RATE_LIMIT, async (request, reply) => {
    const settings = oidcSettings();
    if (!settings) return reply.code(404).send(SSO_OFF);
    return startFlow(request, reply, settings, "login", null);
  });

  // No body schema: whatever arrives as the password is checked as one, so a
  // missing or malformed one counts as a wrong attempt towards the lockout.
  app.post<{ Body: { currentPassword?: unknown } | null }>("/auth/oidc/link", SSO_RATE_LIMIT, async (request, reply) => {
    const accountId = signedInAccount(request, reply, "link single sign-on");
    if (!accountId) return reply;
    const settings = oidcSettings();
    if (!settings) return reply.code(404).send(SSO_OFF);
    const account = await prisma.account.findUnique({ where: { id: accountId } });
    if (!account) return reply.code(404).send({ error: "Account not found" });
    // Linking adds a way to sign in to this account, so it takes the password,
    // like any other change to how the account signs in. A stolen session
    // alone can't give its thief a door that outlives it.
    const check = await verifyOwnPassword(request, account, request.body?.currentPassword);
    if (!check.ok) return reply.code(check.status).send(check.body);
    const sessionId = request.auth?.kind === "session" ? request.auth.sessionId : "";
    return startFlow(request, reply, settings, "link", { accountId, sessionId });
  });

  // Unlinking takes the password too, and signs out the browsers it signed in.
  app.delete<{ Body: { currentPassword?: unknown } | null }>("/auth/oidc/link", SSO_RATE_LIMIT, async (request, reply) => {
    const accountId = signedInAccount(request, reply, "unlink single sign-on");
    if (!accountId) return reply;
    const refused = await refuseWithoutPassword(request, request.body?.currentPassword);
    if (refused) return reply.code(refused.status).send(refused.body);
    const sessionId = request.auth?.kind === "session" ? request.auth.sessionId : "";
    if (!(await unlinkIdentity(accountId, sessionId))) return reply.code(404).send({ error: "No single sign-on is linked" });
    await recordAccountEvent(accountId, "sso_unlinked", { request });
    return reply.code(204).send();
  });

  // Registered at its own path; a proxy in front may add a prefix (`/api`),
  // which is why the configured redirect URI, not this, is what the provider is told.
  // Its query is declared without rules: a callback this can't use goes back to
  // the website with a message, not a JSON 400 the person would be left looking at.
  const callbackOptions = { ...SSO_RATE_LIMIT, schema: { querystring: parsedFields("state") } };
  app.get<{ Querystring: { state?: unknown } }>(OIDC_CALLBACK_PATH, callbackOptions, async (request, reply) => {
    const settings = oidcSettings();
    if (!settings) return reply.code(404).send(SSO_OFF);
    const query = request.query;
    const callbackQuery = request.url.includes("?") ? request.url.slice(request.url.indexOf("?") + 1) : "";

    const flow = await consumeOidcFlow(query.state, readCallbackCookie(request, FLOW_COOKIE, settings.redirectUri));
    if (!flow) {
      request.log.warn("Rejected a single sign-on callback with a missing, unknown or expired state");
      return toWebsite(reply, settings, "/", "expired");
    }
    appendCookie(reply, callbackCookie(FLOW_COOKIE, settings.redirectUri, "", 0));
    const back = flow.purpose === "link" ? SETTINGS_SECTION : "/";

    let identity;
    try {
      identity = await finishOidcFlow(settings, flow, query.state as string, callbackQuery);
    } catch (error) {
      const code = error instanceof OidcCallbackError ? error.code : "failed";
      request.log.warn({ err: error instanceof Error ? error.message : String(error) }, "Single sign-on did not finish");
      return toWebsite(reply, settings, back, code);
    }

    if (flow.purpose === "link") {
      const accountId = flow.accountId!;
      if (!(await prisma.account.findUnique({ where: { id: accountId }, select: { id: true } }))) {
        return toWebsite(reply, settings, back, "account_gone");
      }
      const linked = await linkIdentity({ accountId, sessionId: flow.sessionId! }, identity);
      if (!linked.ok) return toWebsite(reply, settings, back, linked.reason === "taken" ? "taken" : "expired");
      await recordAccountEvent(accountId, "sso_linked", { request, detail: identity.label });
      return toWebsite(reply, settings, back, "linked");
    }

    const linkedTo = await accountForIdentity(identity);
    const account = linkedTo ? await prisma.account.findUnique({ where: { id: linkedTo.accountId } }) : null;
    if (!linkedTo || !account) return toWebsite(reply, settings, back, "not_linked");
    // A reset unlinks the identity (`setTemporaryPassword`), but one from
    // before it did can still be linked. The new password is chosen by whoever
    // was given the temporary one, not by whoever holds the provider account.
    if (account.mustChangePassword) return toWebsite(reply, settings, back, "password_reset");

    // Two-factor on: the provider stood in for the password, and the code is
    // still asked for, on the website, with the same challenge a right
    // password earns.
    if (account.totpSecret) {
      return toWebsite(reply, settings, back, null, `sso-totp=${encodeURIComponent(mintTotpChallenge(account, Date.now(), linkedTo.identityId))}`);
    }

    const session = await createSession(account, requestOrigin(request), linkedTo.identityId);
    if (!session) return toWebsite(reply, settings, back, "expired");
    const { token } = session;
    await recordAccountEvent(account.id, "sign_in", { request, detail: "Single sign-on" });
    // The profile unlocked in this browser was whoever was signed in before.
    clearAuthCookies(request, reply, [PROFILE_COOKIE]);
    // A page the provider sent the browser to says less about how it got here
    // than the website's own requests do, so the address it was sent to does.
    const secure = new URL(settings.redirectUri).protocol === "https:";
    setSessionCookie(request, reply, token, SESSION_COOKIE_MAX_AGE_SEC, secure);
    return toWebsite(reply, settings, back, "signed-in");
  });
};

const startFlow = async (
  request: FastifyRequest,
  reply: FastifyReply,
  settings: OidcSettings,
  purpose: "login" | "link",
  linking: { accountId: string; sessionId: string } | null
) => {
  let started;
  try {
    started = await startOidcFlow(settings, purpose, linking);
  } catch (error) {
    request.log.error({ err: error instanceof Error ? error.message : String(error) }, "Could not reach the single sign-on provider");
    return reply.code(502).send({
      error: "Couldn't reach the single sign-on provider. Try again, or sign in with your password.",
      code: "sso_unreachable",
    });
  }
  appendCookie(reply, callbackCookie(FLOW_COOKIE, settings.redirectUri, started.browserNonce, Math.floor(OIDC_FLOW_TTL_MS / 1000)));
  reply.header("Cache-Control", "no-store");
  return { url: started.url };
};

/**
 * Sends the browser back to the website. `outcome` is one of `SsoOutcome`:
 * `sso=…` on success, `sso-error=…` otherwise; `fragment` replaces it for the
 * two-factor challenge.
 */
const toWebsite = (
  reply: FastifyReply,
  settings: OidcSettings,
  path: string,
  outcome: SsoOutcome | null,
  fragment?: string
) => {
  const success = outcome === "signed-in" || outcome === "linked";
  const hash = fragment ?? (success ? `sso=${outcome}` : `sso-error=${outcome}`);
  reply.header("Cache-Control", "no-store");
  // Not a page that could be framed or cached: a bare redirect, with no
  // referrer, so the provider's code and state in this address go no further.
  reply.header("Referrer-Policy", "no-referrer");
  return reply.redirect(`${settings.webBase}${path}#${hash}`, 302);
};

export default oidcRoutes;
