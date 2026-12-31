import { createHash, randomBytes, timingSafeEqual } from "node:crypto";
import type { Prisma } from "@prisma/client";
import * as client from "openid-client";
import { prisma } from "./prisma.js";
import { endSessions } from "./sessions.js";

/**
 * Optional single sign-on with an OpenID Connect provider (#645): Authelia,
 * Authentik, Pocket-ID, Keycloak, Kanidm, or anything else that publishes
 * `/.well-known/openid-configuration`.
 *
 * Off unless `OIDC_ISSUER` and `OIDC_CLIENT_ID` are set. It is a second way to
 * sign in to an account that already exists, never a way to make one: accounts
 * stay invite-only, and a provider identity reaches an account only after that
 * account, signed in with its password, linked it from Settings. Nothing is
 * matched by name or email, because whoever runs the provider (or a provider
 * that lets people choose their own username) could otherwise sign in as any
 * Fetch account by calling themselves the same thing.
 *
 * The flow is the authorization code flow with PKCE, a `state` bound to the
 * browser that started it (as the Trakt flow is, lib/trakt-oauth-state.ts) and
 * a `nonce` the ID token has to carry back. The ID token's signature, issuer,
 * audience, expiry and nonce are checked by `openid-client`, a certified
 * OpenID Connect client, rather than by code written here.
 *
 * Two-factor sign-in still applies: an account with it on is asked for its code
 * after the provider, as it is after its password. The provider replaces the
 * password, not the second factor the account chose.
 */

export const OIDC_CALLBACK_PATH = "/auth/oidc/callback";
const DEFAULT_PROVIDER_NAME = "single sign-on";
const DEFAULT_SCOPES = "openid profile email";
const MAX_PROVIDER_NAME_LENGTH = 40;
const MAX_LABEL_LENGTH = 120;

export type OidcSettings = {
  issuer: URL;
  clientId: string;
  /** Null for a public client, which proves itself with PKCE alone. */
  clientSecret: string | null;
  /** What the sign-in button calls the provider: "Sign in with <name>". */
  providerName: string;
  scopes: string;
  /** Where the provider sends the browser back to: this API's callback. */
  redirectUri: string;
  /** The website, where the browser goes after the callback. */
  webBase: string;
};

const trimmed = (value: string | undefined): string => value?.trim() ?? "";

const httpUrl = (value: string): URL | null => {
  try {
    const url = new URL(value);
    return url.protocol === "http:" || url.protocol === "https:" ? url : null;
  } catch {
    return null;
  }
};

/**
 * Single sign-on as configured, or null when it is off. `problems` says why a
 * half-done configuration is off, for the startup log: setting `OIDC_ISSUER`
 * and then finding no button, with nothing said, is the failure to avoid.
 */
export const readOidcSettings = (
  env: NodeJS.ProcessEnv = process.env
): { settings: OidcSettings | null; problems: string[] } => {
  const issuerRaw = trimmed(env.OIDC_ISSUER);
  const clientId = trimmed(env.OIDC_CLIENT_ID);
  if (!issuerRaw && !clientId) return { settings: null, problems: [] };

  const problems: string[] = [];
  const issuer = httpUrl(issuerRaw);
  if (!issuerRaw) problems.push("OIDC_CLIENT_ID is set but OIDC_ISSUER is not");
  else if (!issuer) problems.push("OIDC_ISSUER is not an http(s) URL");
  if (!clientId) problems.push("OIDC_ISSUER is set but OIDC_CLIENT_ID is not");

  const apiPublic = trimmed(env.FETCH_API_PUBLIC).replace(/\/+$/, "");
  const redirectRaw = trimmed(env.OIDC_REDIRECT_URI) || (apiPublic ? `${apiPublic}${OIDC_CALLBACK_PATH}` : "");
  if (!redirectRaw) problems.push("the callback address is unknown: set FETCH_PUBLIC_URL (or OIDC_REDIRECT_URI)");
  else if (!httpUrl(redirectRaw)) problems.push("OIDC_REDIRECT_URI is not an http(s) URL");

  // Blank counts as unset, as in expandPublicUrlEnv: compose passes FETCH_WEB_PUBLIC
  // as "" when it isn't set, and `??` would never reach the older name.
  const webBase = (trimmed(env.FETCH_WEB_PUBLIC) || trimmed(env.WEB_PUBLIC_BASE)).replace(/\/+$/, "");
  if (!webBase) problems.push("the website's address is unknown: set FETCH_PUBLIC_URL (or FETCH_WEB_PUBLIC)");
  else if (!httpUrl(webBase)) problems.push("FETCH_WEB_PUBLIC is not an http(s) URL");

  if (problems.length > 0 || !issuer) return { settings: null, problems };

  const scopes = trimmed(env.OIDC_SCOPES) || DEFAULT_SCOPES;
  return {
    settings: {
      issuer,
      clientId,
      clientSecret: trimmed(env.OIDC_CLIENT_SECRET) || null,
      providerName: trimmed(env.OIDC_PROVIDER_NAME).slice(0, MAX_PROVIDER_NAME_LENGTH) || DEFAULT_PROVIDER_NAME,
      // `openid` is what makes this OpenID Connect rather than plain OAuth:
      // without it there is no ID token, and so no one to sign in.
      scopes: scopes.split(/\s+/).includes("openid") ? scopes : `openid ${scopes}`,
      redirectUri: redirectRaw,
      webBase,
    },
    problems: [],
  };
};

/** The settings for this process, read once. */
let current: ReturnType<typeof readOidcSettings> | null = null;
export const oidcSettings = (): OidcSettings | null => (current ??= readOidcSettings()).settings;
export const oidcConfigProblems = (): string[] => (current ??= readOidcSettings()).problems;

// ─── The provider's configuration ───

/**
 * A provider that lists only `client_secret_post` gets the secret that way;
 * every other gets HTTP Basic, which OpenID Connect makes the default. Decided
 * when the request is made, from the provider's own metadata, so there is no
 * setting for it to get wrong.
 */
const clientAuth = (secret: string | null): client.ClientAuth => {
  if (!secret) return client.None();
  const basic = client.ClientSecretBasic(secret);
  const post = client.ClientSecretPost(secret);
  return (as, metadata, body, headers) => {
    const methods = as.token_endpoint_auth_methods_supported;
    const postOnly =
      Array.isArray(methods) && methods.includes("client_secret_post") && !methods.includes("client_secret_basic");
    return (postOnly ? post : basic)(as, metadata, body, headers);
  };
};

/** How long the provider's discovery document is kept before it is fetched again. */
const DISCOVERY_TTL_MS = 60 * 60 * 1000;
const DISCOVERY_TIMEOUT_SEC = 10;

let discovered: { key: string; at: number; config: Promise<client.Configuration> } | null = null;

/**
 * The provider's endpoints and keys, from its discovery document. Kept for an
 * hour; a failed fetch is not kept, so the next sign-in tries again. A provider
 * on plain http (one on the LAN, say) is allowed because the operator named it.
 */
export const oidcConfiguration = (settings: OidcSettings): Promise<client.Configuration> => {
  const key = `${settings.issuer.href}\n${settings.clientId}`;
  if (discovered && discovered.key === key && Date.now() - discovered.at < DISCOVERY_TTL_MS) return discovered.config;
  const config = client.discovery(
    settings.issuer,
    settings.clientId,
    undefined,
    clientAuth(settings.clientSecret),
    {
      timeout: DISCOVERY_TIMEOUT_SEC,
      execute: [
        // The ID token's signature is checked against the provider's published
        // keys too. OpenID Connect lets a client skip that for a token it got
        // straight from the token endpoint over TLS; a provider on the LAN is
        // often reached without TLS, and the check costs one cached fetch.
        client.enableNonRepudiationChecks,
        ...(settings.issuer.protocol === "http:" ? [client.allowInsecureRequests] : []),
      ],
    }
  );
  const entry = { key, at: Date.now(), config };
  discovered = entry;
  config.catch(() => {
    if (discovered === entry) discovered = null;
  });
  return config;
};

/** For tests: forget the settings and the discovery document. */
export const resetOidcForTests = () => {
  current = null;
  discovered = null;
};

// ─── One sign-in or link, from start to callback ───

export type OidcPurpose = "login" | "link";

export type OidcFlow = {
  purpose: OidcPurpose;
  /** The account linking a provider identity; null when signing in. */
  accountId: string | null;
  /** The sign-in that asked to link; null when signing in. */
  sessionId: string | null;
  codeVerifier: string;
  nonce: string;
};

type StoredFlow = OidcFlow & { browserNonceHash: string };

const FLOW_KEY_PREFIX = "oidc:flow:";
/** Long enough to sign in at the provider, short enough that a leaked link soon stops working. */
export const OIDC_FLOW_TTL_MS = 10 * 60 * 1000;

const RANDOM_PATTERN = /^[A-Za-z0-9_-]{43}$/;
const DIGEST_PATTERN = /^[0-9a-f]{64}$/;
const UUID_PATTERN = /^[0-9a-f-]{36}$/;

const random = () => randomBytes(32).toString("base64url");
const digest = (value: string) => createHash("sha256").update(value).digest("hex");
const flowKey = (state: string) => `${FLOW_KEY_PREFIX}${state}`;
const cutoff = () => new Date(Date.now() - OIDC_FLOW_TTL_MS);

/**
 * Starts a flow: stores its PKCE verifier and nonce under a fresh `state`, and
 * returns the provider's sign-in address and the browser nonce, which goes in
 * an HttpOnly cookie on the browser that asked. Expired flows are swept here,
 * as the Trakt flow's are, so the table only grows by people clicking.
 */
export const startOidcFlow = async (
  settings: OidcSettings,
  purpose: OidcPurpose,
  linking: { accountId: string; sessionId: string } | null
): Promise<{ url: string; browserNonce: string }> => {
  const config = await oidcConfiguration(settings);
  const state = random();
  const nonce = random();
  const codeVerifier = client.randomPKCECodeVerifier();
  const browserNonce = random();
  const flow: StoredFlow = {
    purpose,
    accountId: linking?.accountId ?? null,
    sessionId: linking?.sessionId ?? null,
    codeVerifier,
    nonce,
    browserNonceHash: digest(browserNonce),
  };
  await prisma.kV.create({ data: { key: flowKey(state), value: JSON.stringify(flow), updatedAt: new Date() } });
  await prisma.kV.deleteMany({ where: { key: { startsWith: FLOW_KEY_PREFIX }, updatedAt: { lt: cutoff() } } });

  const url = client.buildAuthorizationUrl(config, {
    redirect_uri: settings.redirectUri,
    scope: settings.scopes,
    state,
    nonce,
    code_challenge: await client.calculatePKCECodeChallenge(codeVerifier),
    code_challenge_method: "S256",
    // Linking is about which provider account to trust from now on, so the
    // provider is asked to show who is signing in rather than reuse whoever
    // was signed in there last without a word.
    ...(purpose === "link" ? { prompt: "login" } : {}),
  });
  return { url: url.href, browserNonce };
};

const parseFlow = (value: string): StoredFlow | null => {
  try {
    const parsed = JSON.parse(value) as Partial<StoredFlow> | null;
    if (!parsed || (parsed.purpose !== "login" && parsed.purpose !== "link")) return null;
    const accountId = parsed.accountId ?? null;
    const sessionId = parsed.sessionId ?? null;
    const isId = (value: unknown) => typeof value === "string" && UUID_PATTERN.test(value);
    if (parsed.purpose === "link" ? !isId(accountId) || !isId(sessionId) : accountId !== null || sessionId !== null) {
      return null;
    }
    if (typeof parsed.codeVerifier !== "string" || typeof parsed.nonce !== "string") return null;
    if (typeof parsed.browserNonceHash !== "string" || !DIGEST_PATTERN.test(parsed.browserNonceHash)) return null;
    return {
      purpose: parsed.purpose,
      accountId,
      sessionId,
      codeVerifier: parsed.codeVerifier,
      nonce: parsed.nonce,
      browserNonceHash: parsed.browserNonceHash,
    };
  } catch {
    return null;
  }
};

const isStartingBrowser = (flow: StoredFlow, browserNonce: unknown): boolean => {
  if (typeof browserNonce !== "string" || !RANDOM_PATTERN.test(browserNonce)) return false;
  return timingSafeEqual(Buffer.from(digest(browserNonce)), Buffer.from(flow.browserNonceHash));
};

/**
 * The flow a callback's `state` names, used up, or null when the state is
 * unknown, expired or already used, or the browser isn't the one that started
 * it. A different browser is turned away before the delete, so a forwarded
 * link can't spend the real one's flow; the delete is the single-use check, so
 * two callbacks with one state can't both pass.
 */
export const consumeOidcFlow = async (state: unknown, browserNonce: unknown): Promise<OidcFlow | null> => {
  if (typeof state !== "string" || !RANDOM_PATTERN.test(state)) return null;
  const where = { key: flowKey(state), updatedAt: { gte: cutoff() } };
  const row = await prisma.kV.findFirst({ where, select: { value: true } });
  if (!row) return null;
  const flow = parseFlow(row.value);
  if (!flow || !isStartingBrowser(flow, browserNonce)) return null;
  const { count } = await prisma.kV.deleteMany({ where });
  if (count === 0) return null;
  return {
    purpose: flow.purpose,
    accountId: flow.accountId,
    sessionId: flow.sessionId,
    codeVerifier: flow.codeVerifier,
    nonce: flow.nonce,
  };
};

export type OidcIdentityClaims = { issuer: string; subject: string; label: string | null };

/** Why a callback couldn't be finished, in the words the website shows. */
export class OidcCallbackError extends Error {
  constructor(
    readonly code: "denied" | "failed",
    message: string
  ) {
    super(message);
  }
}

/**
 * Trades the callback's code for tokens and returns who the ID token says
 * signed in. `callbackQuery` is the query string the provider sent the browser
 * back with; it is put on the configured redirect URI rather than on whatever
 * address this request arrived at, because behind a proxy the two differ and
 * the provider requires the one it was given.
 */
export const finishOidcFlow = async (
  settings: OidcSettings,
  flow: OidcFlow,
  state: string,
  callbackQuery: string
): Promise<OidcIdentityClaims> => {
  const config = await oidcConfiguration(settings);
  const currentUrl = new URL(settings.redirectUri);
  currentUrl.search = callbackQuery;

  let tokens: Awaited<ReturnType<typeof client.authorizationCodeGrant>>;
  try {
    tokens = await client.authorizationCodeGrant(config, currentUrl, {
      pkceCodeVerifier: flow.codeVerifier,
      expectedState: state,
      expectedNonce: flow.nonce,
      idTokenExpected: true,
    });
  } catch (error) {
    if (error instanceof client.AuthorizationResponseError) {
      throw new OidcCallbackError("denied", error.error_description ?? error.error);
    }
    throw new OidcCallbackError("failed", error instanceof Error ? error.message : String(error));
  }

  const claims = tokens.claims();
  if (!claims?.sub) throw new OidcCallbackError("failed", "The provider's answer had no ID token");
  const label = [claims.preferred_username, claims.email, claims.name].find(
    (value): value is string => typeof value === "string" && value.trim().length > 0
  );
  return { issuer: claims.iss, subject: claims.sub, label: label?.trim().slice(0, MAX_LABEL_LENGTH) ?? null };
};

// ─── Linked identities ───

export type LinkedIdentity = { label: string | null; createdAt: string; lastUsedAt: string | null };

export const linkedIdentity = async (accountId: string): Promise<LinkedIdentity | null> => {
  const row = await prisma.oidcIdentity.findUnique({
    where: { accountId },
    select: { label: true, createdAt: true, lastUsedAt: true },
  });
  if (!row) return null;
  return {
    label: row.label,
    createdAt: row.createdAt.toISOString(),
    lastUsedAt: row.lastUsedAt?.toISOString() ?? null,
  };
};

/** The account an identity is linked to and the link itself, noting that it was used. */
export const accountForIdentity = async (
  identity: OidcIdentityClaims
): Promise<{ accountId: string; identityId: string } | null> => {
  const row = await prisma.oidcIdentity.findUnique({
    where: { issuer_subject: { issuer: identity.issuer, subject: identity.subject } },
    select: { id: true, accountId: true },
  });
  if (!row) return null;
  await prisma.oidcIdentity
    .update({ where: { id: row.id }, data: { lastUsedAt: new Date(), ...(identity.label ? { label: identity.label } : {}) } })
    .catch(() => undefined);
  return { accountId: row.accountId, identityId: row.id };
};

/**
 * Links an identity to an account, replacing the one it had. Refused when the
 * identity is already another account's: one provider account signs in to one
 * Fetch account, or which one it opens would depend on the order of rows.
 *
 * Refused too when the sign-in that asked is gone. The provider can take its
 * time, and a link started before a password reset or "sign out everywhere"
 * mustn't land after it.
 *
 * A different identity replaces the link rather than changing it, and ends the
 * sign-ins the old one opened: whoever holds that provider account is no
 * longer trusted with this one.
 */
export const linkIdentity = async (
  { accountId, sessionId }: { accountId: string; sessionId: string },
  identity: OidcIdentityClaims
): Promise<{ ok: true } | { ok: false; reason: "taken" | "signed_out" }> => {
  const existing = await prisma.oidcIdentity.findUnique({
    where: { issuer_subject: { issuer: identity.issuer, subject: identity.subject } },
    select: { accountId: true },
  });
  if (existing && existing.accountId !== accountId) return { ok: false, reason: "taken" };
  const data = { issuer: identity.issuer, subject: identity.subject, label: identity.label, lastUsedAt: null };
  try {
    const linked = await prisma.$transaction(async (tx) => {
      // The row a reset takes first, so this waits for one under way.
      await tx.$executeRaw`SELECT id FROM "Account" WHERE id = ${accountId}::uuid FOR NO KEY UPDATE`;
      if ((await tx.session.count({ where: { id: sessionId, accountId } })) === 0) return false;
      const kept = await tx.oidcIdentity.updateMany({
        where: { accountId, issuer: identity.issuer, subject: identity.subject },
        data,
      });
      if (kept.count === 0) {
        await endIdentity(tx, accountId, sessionId);
        await tx.oidcIdentity.create({ data: { accountId, ...data } });
      }
      return true;
    });
    if (!linked) return { ok: false, reason: "signed_out" };
  } catch (error) {
    // Linked to another account between the read and the write.
    if ((error as { code?: unknown } | null)?.code === "P2002") return { ok: false, reason: "taken" };
    throw error;
  }
  return { ok: true };
};

/** Removes an account's linked identity and signs out the browsers it signed in, but for `keepSessionId`. */
const endIdentity = async (tx: Prisma.TransactionClient, accountId: string, keepSessionId: string): Promise<boolean> => {
  const { count } = await tx.oidcIdentity.deleteMany({ where: { accountId } });
  await endSessions(tx, { accountId, singleSignOn: true, id: { not: keepSessionId } });
  return count > 0;
};

/** Unlinks single sign-on. Whether there was anything to unlink. */
export const unlinkIdentity = async (accountId: string, keepSessionId: string): Promise<boolean> =>
  prisma.$transaction(async (tx) => {
    // Making a session takes this row, so one being opened through the
    // identity is either ended here or refused.
    await tx.$executeRaw`SELECT id FROM "Account" WHERE id = ${accountId}::uuid FOR NO KEY UPDATE`;
    return endIdentity(tx, accountId, keepSessionId);
  });
