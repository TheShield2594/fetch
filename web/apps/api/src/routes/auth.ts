import type { FastifyPluginAsync, FastifyReply, FastifyRequest } from "fastify";
import {
  clearAuthCookies,
  isWebClient,
  PROFILE_COOKIE,
  setProfileCookie,
  setSessionCookie,
} from "../lib/session-cookie.js";
import { deleteOpenInvites, retireAccountLinks } from "../lib/account-links.js";
import { PROFILE_TOKEN_TTL_MS, verifyProfileToken } from "../lib/profile-token.js";
import { prisma } from "../lib/prisma.js";
import { bearerToken, isApiToken } from "../lib/auth.js";
import { isServiceRequest } from "../lib/service-request.js";
import { hashPin, pinMatches } from "../lib/pin-hash.js";
import { beginAttempt, clearAttempts, releaseAttempt } from "../lib/attempt-lockout.js";
import { invalidateDeviceCache, signOutDevices } from "../lib/device-token.js";
import { invalidateProfileCache } from "../lib/profile.js";
import { adoptLegacyAiConfig, claimLegacyIntegrations } from "../lib/integration-owner.js";
import { resetTraktClient } from "../lib/trakt-client.js";
import { ADMIN_REQUIRED_RESPONSE, hashSecret, isAdminRequest, requireAdmin } from "../lib/request-auth.js";
import {
  createSession,
  findAdminAccountId,
  mintInviteCode,
  SESSION_COOKIE_MAX_AGE_SEC,
  SESSION_MAX_AGE_MS,
} from "../lib/sessions.js";
import { UUID_V4_PATTERN } from "../lib/types.js";
import { stringParams, uuidSchema } from "../lib/request-schema.js";
import { lockedOut, loginAttemptKey, verifyOwnPassword } from "../lib/own-password.js";
import { oidcSettings } from "../lib/oidc.js";
import { listAccountEvents, recordAccountEvent, requestOrigin } from "../lib/account-events.js";
import {
  AdminAccountError,
  deleteAccountAndData,
  isValidPassword,
  MAX_PASSWORD_LENGTH,
  PASSWORD_ERROR,
  removeTotp,
  setTemporaryPassword,
  totpAttemptKey,
} from "../lib/account-admin.js";
import { decryptSecret, encryptSecret, SECRET_CONTEXT } from "../lib/secret-box.js";
import {
  challengeMatchesAccount,
  generateRecoveryCodes,
  generateTotpSecret,
  hashRecoveryCode,
  matchTotp,
  challengeSsoIdentity,
  mintTotpChallenge,
  normalizeRecoveryCode,
  normalizeTotpCode,
  readTotpChallenge,
  totpUri,
} from "../lib/totp.js";

// Sign-in for the website. Invite-only: the first account is the admin, made
// with API_TOKEN (`POST /auth/bootstrap`); everyone else redeems a single-use
// invite the admin created (`POST /auth/register`). Passwords use the same
// scrypt hashing as profile PINs.
//
// Recovery: the admin can give a member a temporary password and hand the
// admin role on; a forgotten admin password is reset from the server's shell
// with `fetch reset-password` (src/cli.ts, docs/troubleshooting.md).
//
// Two-factor sign-in is optional, per account and off by default (#564). With
// it on, a right password at `POST /auth/login` earns a challenge rather than a
// session, and `POST /auth/login/totp` takes that challenge with a code from
// the authenticator, or one of the recovery codes, to finish signing in. A lost
// authenticator is recovered with a recovery code, by the admin, or with
// `fetch reset-2fa`. TVs sign in by pairing and are not asked.

const USERNAME_PATTERN = /^[a-z0-9_.-]{3,32}$/;
const USERNAME_ERROR = "Username must be 3–32 characters: letters, numbers, dots, dashes or underscores";

const DEFAULT_INVITE_DAYS = 7;
const MAX_INVITE_DAYS = 30;
const DAY_MS = 24 * 60 * 60 * 1000;

const WEB_PUBLIC_BASE = (process.env.FETCH_WEB_PUBLIC ?? process.env.WEB_PUBLIC_BASE)?.replace(/\/+$/, "");

// The same budget as PIN verification: these take a password, and the server
// is reachable from the internet.
const CREDENTIAL_RATE_LIMIT = { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } };

// `:id` is declared but checked in the handler, after the sign-in or admin
// check, so a caller who may not use the route learns nothing from a 400.
const ACTIVITY_QUERY = { type: "object", properties: { before: uuidSchema } } as const;
const ID_PARAMS = stringParams("id");
const ADMIN_BY_ID = { preHandler: requireAdmin, schema: { params: ID_PARAMS } };

/**
 * Compared against when the username doesn't exist, so a wrong username takes
 * as long to reject as a wrong password and the timing doesn't say which.
 */
const DUMMY_PASSWORD_HASH = await hashPin("not-a-real-password");

const normalizeUsername = (value: unknown): string | null => {
  if (typeof value !== "string") return null;
  const username = value.trim().toLowerCase();
  return USERNAME_PATTERN.test(username) ? username : null;
};

type AccountRow = {
  id: string;
  username: string;
  passwordHash: string;
  isAdmin: boolean;
  mustChangePassword?: boolean;
  totpSecret?: string | null;
};
const publicAccount = (account: AccountRow) => ({
  id: account.id,
  username: account.username,
  isAdmin: account.isAdmin,
  mustChangePassword: account.mustChangePassword ?? false,
  totpEnabled: Boolean(account.totpSecret),
});

type TotpAccount = {
  id: string;
  username: string;
  totpSecret: string | null;
  totpLastUsedStep: number | null;
  totpRecoveryCodes: string[];
};

/**
 * Checks a second-factor code for an account with two-factor on: a code from
 * the authenticator, or failing that a recovery code, which is used up. Each
 * is accepted once (a code's time step is recorded; a recovery code is
 * removed) with a conditional write, so two requests racing with the same code
 * can't both get in.
 *
 * Call it through `verifySecondFactor`, which counts the attempt.
 */
const checkSecondFactor = async (
  account: TotpAccount,
  body: Record<string, unknown>
): Promise<"code" | "recovery_code" | null> => {
  const code = normalizeTotpCode(body.code);
  if (code && account.totpSecret) {
    // An undecryptable secret means API_TOKEN changed since it was saved; only
    // a recovery code (or the admin, or `fetch reset-2fa`) gets past it then.
    const secret = decryptSecret(SECRET_CONTEXT.accountTotpSecret, account.totpSecret);
    const step = secret ? matchTotp(secret, code, Date.now(), account.totpLastUsedStep) : null;
    if (step !== null) {
      const { count } = await prisma.account.updateMany({
        where: {
          id: account.id,
          OR: [{ totpLastUsedStep: null }, { totpLastUsedStep: { lt: step } }],
        },
        data: { totpLastUsedStep: step },
      });
      if (count === 1) return "code";
    }
    return null;
  }

  const recovery = normalizeRecoveryCode(body.recoveryCode ?? body.code);
  if (recovery) {
    const hash = hashRecoveryCode(recovery);
    if (!account.totpRecoveryCodes.includes(hash)) return null;
    // Removed from the column as it is now, not from the copy read above: two
    // different codes used at once would otherwise each write back the other.
    const count = await prisma.$executeRaw`
      UPDATE "Account" SET "totpRecoveryCodes" = array_remove("totpRecoveryCodes", ${hash})
      WHERE id = ${account.id}::uuid AND ${hash} = ANY("totpRecoveryCodes")`;
    return count === 1 ? "recovery_code" : null;
  }
  return null;
};

/**
 * Wrong codes allowed for one account across every address before the code step
 * locks. Only someone who has the password gets that far, and counted per
 * address alone, one with many addresses could go on trying codes.
 */
const MAX_ACCOUNT_TOTP_ATTEMPTS = 10;

/**
 * `checkSecondFactor` with its attempt counted, against this address (with the
 * wrong passwords) and against the account. Both counts are cleared once a
 * code is right.
 */
const verifySecondFactor = async (
  request: FastifyRequest,
  account: TotpAccount,
  body: Record<string, unknown>
): Promise<{ ok: true; used: "code" | "recovery_code" } | { ok: false; status: 401 | 429; body: object }> => {
  const addressAttemptKey = loginAttemptKey(account.username, request);
  const accountAttemptKey = totpAttemptKey(account.id);
  const byAddress = await beginAttempt(addressAttemptKey);
  if (byAddress.locked) return { ok: false, status: 429, body: lockedOut(byAddress.retryAfterSec) };
  const byAccount = await beginAttempt(accountAttemptKey, MAX_ACCOUNT_TOTP_ATTEMPTS);
  if (byAccount.locked) {
    await releaseAttempt(addressAttemptKey, byAddress);
    return { ok: false, status: 429, body: lockedOut(byAccount.retryAfterSec) };
  }
  const used = await checkSecondFactor(account, body);
  if (!used) {
    await recordAccountEvent(account.id, "totp_failed", { request });
    return { ok: false, status: 401, body: WRONG_CODE_RESPONSE };
  }
  await clearAttempts(addressAttemptKey);
  await clearAttempts(accountAttemptKey);
  return { ok: true, used };
};

/** The recovery codes to show once, and their hashes to keep. */
const freshRecoveryCodes = () => {
  const codes = generateRecoveryCodes();
  return { codes, hashes: codes.map((code) => hashRecoveryCode(normalizeRecoveryCode(code)!)) };
};

/** How long a two-factor setup waits for its first code. */
const TOTP_SETUP_TTL_MS = 15 * 60 * 1000;

/**
 * The secret of a setup that was begun recently enough to finish. Kept as
 * `<when it began>:<secret>`; one from before that was recorded has no start
 * and has to be begun again.
 */
const currentPendingSecret = (stored: string | null): string | null => {
  const [startedAt, secret] = stored?.split(":") ?? [];
  return secret && Date.now() - Number(startedAt) <= TOTP_SETUP_TTL_MS ? secret : null;
};

const WRONG_CODE_RESPONSE = { error: "That code isn't right", code: "totp_incorrect" } as const;

/** Whether a request carries something to check as a second factor at all. */
const hasSecondFactorInput = (body: Record<string, unknown>) =>
  [body.code, body.recoveryCode].some((value) => typeof value === "string" && value.trim() !== "");

const TOTP_REQUIRED_RESPONSE = { error: "Enter a code from your authenticator app", code: "totp_required" } as const;

const ADMIN_CANNOT_DELETE = {
  error: "Make another account the admin before deleting this one",
  code: "admin_cannot_delete",
} as const;

/** Deletes an account, or says it couldn't because it has just become the admin's. */
const deletedUnlessAdmin = (accountId: string): Promise<boolean> =>
  deleteAccountAndData(accountId).then(
    () => true,
    (error: unknown) => {
      if (error instanceof AdminAccountError) return false;
      throw error;
    }
  );

/**
 * The admin's own password (`adminPassword`), re-entered for an action on
 * someone else's account, and with two-factor on a code from their app too:
 * these actions can take over another account, or the server. `API_TOKEN` is
 * the operator and needs neither.
 */
const verifyAdminReauth = async (request: FastifyRequest, body: Record<string, unknown>) => {
  if (request.auth?.kind !== "session") return { ok: true as const };
  const admin = await prisma.account.findUnique({ where: { id: request.auth.accountId } });
  if (!admin) return { ok: false as const, status: 401 as const, body: { error: "Account not found" } };
  // `requireAdmin` judged by the role as the request came in; it can have been
  // handed on while the rest of the request was still arriving.
  if (!admin.isAdmin) return { ok: false as const, status: 403 as const, body: ADMIN_REQUIRED_RESPONSE };
  const hasSecondFactor = Boolean(admin.totpSecret);
  // Said before the password is checked, so asking for the code costs no attempt.
  if (hasSecondFactor && !hasSecondFactorInput(body)) {
    return { ok: false as const, status: 401 as const, body: TOTP_REQUIRED_RESPONSE };
  }
  const proof = await verifyOwnPassword(request, admin, body.adminPassword);
  if (!proof.ok || !hasSecondFactor) return proof;
  const factor = await verifySecondFactor(request, admin, body);
  if (factor.ok && factor.used === "recovery_code") await recordAccountEvent(admin.id, "recovery_code_used", { request });
  return factor;
};

const firstHeader = (value: string | string[] | undefined): string | undefined =>
  (Array.isArray(value) ? value[0] : value)?.trim() || undefined;

const bodyOf = (request: FastifyRequest) => (request.body ?? {}) as Record<string, unknown>;

/**
 * Starts a session for `account` and answers with it. The website (which says
 * so with `X-Fetch-Client: web`) gets it as an HttpOnly cookie and never sees
 * the token; any other client gets the token in the body, as it always has.
 * The website's profile cookie belonged to whoever was signed in before, so it
 * goes.
 */
const signedIn = async (
  request: FastifyRequest,
  reply: FastifyReply,
  account: AccountRow,
  status: 200 | 201,
  ssoIdentityId: string | null = null
) => {
  const session = await createSession(account, requestOrigin(request), ssoIdentityId);
  if (!session) return reply.code(401).send({ error: "Your password or sign-in changed meanwhile. Sign in again." });
  const { token, sessionId } = session;
  await recordAccountEvent(account.id, "sign_in", { request });
  if (isWebClient(request)) {
    clearAuthCookies(request, reply, [PROFILE_COOKIE]);
    setSessionCookie(request, reply, token, SESSION_COOKIE_MAX_AGE_SEC);
    return reply.code(status).send({ account: publicAccount(account), sessionId });
  }
  return reply.code(status).send({ token, account: publicAccount(account), sessionId });
};

const isUniqueViolation = (error: unknown) =>
  typeof error === "object" && error !== null && (error as { code?: unknown }).code === "P2002";

const authRoutes: FastifyPluginAsync = async (app) => {
  // Public. Tells the web app which screen to show before anyone is signed in.
  // With `API_TOKEN`, or the add-on's service token, it also says whether more
  // than one account exists: the Stremio addon service asks, because the
  // keyless addon URLs it can serve are only safe while one account owns
  // every profile. Anyone else is told nothing about how many accounts there
  // are.
  //
  // `sso` names the single sign-on provider when one is set up (lib/oidc.ts),
  // for the sign-in screen's "Sign in with …" button; null otherwise.
  app.get("/auth/status", async (request) => {
    const accounts = await prisma.account.count();
    const settings = oidcSettings();
    const sso = settings ? { providerName: settings.providerName } : null;
    const token = bearerToken(request);
    if ((token && isApiToken(token)) || isServiceRequest(request)) {
      return { setupRequired: accounts === 0, multipleAccounts: accounts > 1, sso };
    }
    return { setupRequired: accounts === 0, sso };
  });

  // The first account, made with API_TOKEN. It becomes the admin and takes
  // every profile that existed before accounts did.
  app.post("/auth/bootstrap", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    if (request.auth?.kind !== "token") {
      return reply.code(403).send({ error: "Use the server's API token to create the first account" });
    }
    const body = bodyOf(request);
    const username = normalizeUsername(body.username);
    if (!username) return reply.code(400).send({ error: USERNAME_ERROR });
    if (!isValidPassword(body.password)) return reply.code(400).send({ error: PASSWORD_ERROR });

    const passwordHash = await hashPin(body.password);
    const account = await prisma.$transaction(async (tx) => {
      if ((await tx.account.count()) > 0) return null;
      const created = await tx.account.create({ data: { username, passwordHash, isAdmin: true } });
      await tx.profile.updateMany({ where: { accountId: null }, data: { accountId: created.id } });
      // TVs paired before accounts existed see the profiles they always did.
      await tx.device.updateMany({ where: { accountId: null }, data: { accountId: created.id } });
      await tx.devicePairing.updateMany({ where: { accountId: null }, data: { accountId: created.id } });
      // So do the Trakt accounts the install had connected.
      await claimLegacyIntegrations(tx, created.id);
      return created;
    });
    if (!account) return reply.code(409).send({ error: "An admin account already exists. Sign in instead." });

    invalidateProfileCache();
    resetTraktClient();
    await adoptLegacyAiConfig();
    return signedIn(request, reply, account, 201);
  });

  app.post("/auth/login", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    const body = bodyOf(request);
    const username = normalizeUsername(body.username);
    // Over-long input is refused before it reaches scrypt.
    const password =
      typeof body.password === "string" && body.password.length <= MAX_PASSWORD_LENGTH ? body.password : "";
    const failed = () => reply.code(401).send({ error: "Incorrect username or password" });

    // A name that can't be valid can't exist either, so refusing it reveals
    // nothing and needs no attempt record.
    if (!username) {
      await pinMatches(password || "x", DUMMY_PASSWORD_HASH);
      return failed();
    }

    // The lockout is checked, and a failure recorded, the same way whether or
    // not the account exists: a 429 that only real names could earn would say
    // which names are real.
    const attemptKey = loginAttemptKey(username, request);
    const attempt = await beginAttempt(attemptKey);
    if (attempt.locked) return reply.code(429).send(lockedOut(attempt.retryAfterSec));

    // Exactly one hash comparison per attempt, whatever the username or the
    // password looks like: an empty or over-long password used to skip it for
    // a name that exists and run it for one that doesn't, which answered
    // faster for real names. The outcome is decided only afterwards.
    const account = await prisma.account.findUnique({ where: { username } });
    const matches = await pinMatches(password || "x", account?.passwordHash ?? DUMMY_PASSWORD_HASH);
    if (!account || !password || !matches) {
      // Not awaited: the write happens only for names that exist, and waiting
      // for it would make those answers slower than the rest.
      if (account) void recordAccountEvent(account.id, "sign_in_failed", { request });
      return failed();
    }

    // Two-factor on: the password was right, but that earns a challenge, not a
    // session. The failed-attempt count is left as it is, since wrong codes
    // count towards the same lockout and a right password must not reset it
    // between guesses at the code.
    if (account.totpSecret) {
      await releaseAttempt(attemptKey, attempt);
      return reply.code(200).send({ totpRequired: true, challenge: mintTotpChallenge(account) });
    }

    await clearAttempts(attemptKey);
    return signedIn(request, reply, account, 200);
  });

  // The second step of signing in with two-factor on: the challenge from
  // `POST /auth/login` and a code from the authenticator, or a recovery code.
  app.post("/auth/login/totp", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    const body = bodyOf(request);
    const expired = () =>
      reply.code(401).send({ error: "Sign-in timed out. Enter your password again.", code: "totp_challenge_invalid" });

    const accountId = readTotpChallenge(body.challenge);
    if (!accountId || !UUID_V4_PATTERN.test(accountId)) return expired();
    const account = await prisma.account.findUnique({ where: { id: accountId } });
    if (!account?.totpSecret || !challengeMatchesAccount(body.challenge as string, account)) return expired();

    const factor = await verifySecondFactor(request, account, body);
    if (!factor.ok) return reply.code(factor.status).send(factor.body);
    if (factor.used === "recovery_code") {
      await recordAccountEvent(account.id, "recovery_code_used", {
        request,
        detail: `${account.totpRecoveryCodes.length - 1} left`,
      });
    }
    return signedIn(request, reply, account, 200, challengeSsoIdentity(body.challenge as string));
  });

  // Moves a browser's session from a bearer token into the cookie. The website
  // used to keep its token in localStorage; on its first load after the switch
  // it sends that token here once, gets the same session back as a cookie, and
  // deletes its copy — so nobody is signed out by the upgrade. The session is
  // not re-issued: its expiry, and revoking it from another device, work as
  // they always did. Called with the cookie already in place it just answers.
  app.post("/auth/session", async (request, reply) => {
    if (request.auth?.kind !== "session") {
      return reply.code(400).send({ error: "Only a signed-in session can be moved into a cookie" });
    }
    const account = await prisma.account.findUnique({ where: { id: request.auth.accountId } });
    if (!account) return reply.code(404).send({ error: "Account not found" });
    const token = request.authVia === "bearer" ? bearerToken(request) : null;
    if (token) setSessionCookie(request, reply, token, SESSION_COOKIE_MAX_AGE_SEC);
    // A PIN-protected profile's access token moves the same way, if it is
    // still good, so the upgrade doesn't ask for the PIN again either.
    const profileId = firstHeader(request.headers["x-profile-id"]);
    const profileToken = firstHeader(request.headers["x-profile-token"]);
    if (token && profileId && profileToken && UUID_V4_PATTERN.test(profileId)) {
      // Checked against the profile's PIN as it is now, like any use of the
      // token, and only for one of this account's own profiles.
      const profile = await prisma.profile.findUnique({
        where: { id: profileId },
        select: { id: true, pinHash: true, accountId: true },
      });
      if (
        profile &&
        profile.accountId === request.auth.accountId &&
        verifyProfileToken(profileToken, profile.id, profile.pinHash)
      ) {
        setProfileCookie(request, reply, profileToken, PROFILE_TOKEN_TTL_MS / 1000);
      }
    }
    return { account: publicAccount(account), sessionId: request.auth.sessionId };
  });

  app.post("/auth/logout", async (request, reply) => {
    if (request.auth?.kind === "session") {
      await prisma.session.deleteMany({ where: { id: request.auth.sessionId } });
    }
    // Always, whatever the request authenticated with: a browser signing out
    // must not keep a cookie behind, even one the server has already forgotten.
    clearAuthCookies(request, reply);
    return reply.code(204).send();
  });

  // Who is signed in. `API_TOKEN` is not an account, so it answers null with
  // admin rights, which is what the web app uses to offer the first-run setup.
  // `sessionId` is the session row's id — not a credential — which the website
  // partitions its offline cache by.
  app.get("/auth/me", async (request) => {
    if (request.auth?.kind !== "session") {
      return { account: null, isAdmin: isAdminRequest(request), sessionId: null };
    }
    const account = await prisma.account.findUnique({ where: { id: request.auth.accountId } });
    return {
      account: account ? publicAccount(account) : null,
      isAdmin: isAdminRequest(request),
      sessionId: request.auth.sessionId,
    };
  });

  // Changing the username. The password is asked again, as for any change to
  // how the account signs in.
  app.patch("/auth/me", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    if (request.auth?.kind !== "session") return reply.code(400).send({ error: "Sign in to change your account" });
    const body = bodyOf(request);
    const username = normalizeUsername(body.username);
    if (!username) return reply.code(400).send({ error: USERNAME_ERROR });

    const account = await prisma.account.findUnique({ where: { id: request.auth.accountId } });
    if (!account) return reply.code(404).send({ error: "Account not found" });
    const proof = await verifyOwnPassword(request, account, body.currentPassword);
    if (!proof.ok) return reply.code(proof.status).send(proof.body);
    if (username === account.username) return { account: publicAccount(account) };

    try {
      const updated = await prisma.account.update({ where: { id: account.id }, data: { username } });
      await recordAccountEvent(account.id, "username_changed", { request, detail: `${account.username} → ${username}` });
      return { account: publicAccount(updated) };
    } catch (error) {
      if (isUniqueViolation(error)) return reply.code(409).send({ error: "That username is taken" });
      throw error;
    }
  });

  // Deleting your own account, with everything in it. The admin can't: the
  // install would be left with nobody to run it, so admin is handed on first.
  app.delete("/auth/me", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    if (request.auth?.kind !== "session") return reply.code(400).send({ error: "Sign in to delete your account" });
    const account = await prisma.account.findUnique({ where: { id: request.auth.accountId } });
    if (!account) return reply.code(404).send({ error: "Account not found" });
    if (account.isAdmin) {
      return reply.code(400).send(ADMIN_CANNOT_DELETE);
    }
    const body = bodyOf(request);
    // With two-factor on, the password alone is not enough to delete
    // everything (#1146): a code from the app, or a recovery code, as for
    // turning two-factor off. Without one the answer says a code is needed,
    // before the password is checked, so asking for it costs no attempt.
    const hasSecondFactor = Boolean(account.totpSecret);
    if (hasSecondFactor && !hasSecondFactorInput(body)) {
      return reply.code(401).send(TOTP_REQUIRED_RESPONSE);
    }
    const proof = await verifyOwnPassword(request, account, body.currentPassword);
    if (!proof.ok) return reply.code(proof.status).send(proof.body);
    if (hasSecondFactor) {
      const factor = await verifySecondFactor(request, account, body);
      if (!factor.ok) return reply.code(factor.status).send(factor.body);
    }

    if (!(await deletedUnlessAdmin(account.id))) return reply.code(400).send(ADMIN_CANNOT_DELETE);
    clearAuthCookies(request, reply);
    return reply.code(204).send();
  });

  // Changing the password signs out every other browser and deletes the
  // account's access tokens, which would otherwise go on working for whoever
  // made one; `revokeAccessTokens: false` keeps them. `replaceLinks` also stops
  // every address that works without signing in. TVs stay signed in
  // unless `signOutTvs` says otherwise: the password is not what they hold.
  app.post("/auth/password", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    if (request.auth?.kind !== "session") return reply.code(400).send({ error: "Sign in to change a password" });
    const body = bodyOf(request);
    if (!isValidPassword(body.newPassword)) return reply.code(400).send({ error: PASSWORD_ERROR });

    const account = await prisma.account.findUnique({ where: { id: request.auth.accountId } });
    if (!account) return reply.code(404).send({ error: "Account not found" });

    const attemptKey = loginAttemptKey(account.username, request);
    const attempt = await beginAttempt(attemptKey);
    if (attempt.locked) return reply.code(429).send(lockedOut(attempt.retryAfterSec));
    // A temporary password is not asked again: setting one signs the account
    // out everywhere (`setTemporaryPassword`), so a session that is still
    // waiting on a new password was signed in with it moments ago. Asking
    // again stranded anyone who reloaded the page and no longer had it (#1143).
    // Judged by what the session was when this request came in, too: one from
    // before the reset, still being answered as it landed, never had it.
    if (!(account.mustChangePassword && request.auth.mustChangePassword)) {
      const current = typeof body.currentPassword === "string" ? body.currentPassword : "";
      if (!current || !(await pinMatches(current, account.passwordHash))) {
        await recordAccountEvent(account.id, "password_check_failed", { request });
        return reply.code(401).send({ error: "Incorrect current password" });
      }
    }
    // The same rule as the first-run and temporary-password screens: a new
    // password has to be new (#1146). Checked once the current one is known
    // right, so this answer says nothing to someone guessing it.
    if (await pinMatches(body.newPassword as string, account.passwordHash)) {
      await releaseAttempt(attemptKey, attempt);
      return reply
        .code(400)
        .send({ error: "Choose a password different from your current one", code: "password_unchanged" });
    }

    const { sessionId } = request.auth;
    const accountId = account.id;
    const signOutTvs = body.signOutTvs === true;
    const replaceLinks = body.replaceLinks === true;
    const passwordHash = await hashPin(body.newPassword);
    const accessTokens = await prisma
      .$transaction(async (tx) => {
        // Only over the password that was checked, and only while this sign-in
        // still stands: a reset or a "sign out everywhere" that landed
        // meanwhile wins over this change.
        const { count } = await tx.account.updateMany({
          where: { id: accountId, passwordHash: account.passwordHash },
          // A two-factor setup begun with the old password doesn't outlast it.
          data: { passwordHash, mustChangePassword: false, totpPendingSecret: null },
        });
        if (count !== 1 || (await tx.session.count({ where: { id: sessionId, accountId } })) === 0) {
          throw new SignInChanged();
        }
        await tx.session.deleteMany({ where: { accountId, id: { not: sessionId } } });
        if (signOutTvs) await signOutDevices(tx, accountId);
        if (replaceLinks) await retireAccountLinks(tx, accountId);
        return body.revokeAccessTokens === false ? 0 : (await tx.accessToken.deleteMany({ where: { accountId } })).count;
      })
      .catch((error: unknown) => {
        if (error instanceof SignInChanged) return null;
        throw error;
      });
    if (accessTokens === null) {
      return reply.code(409).send({
        error: "Your password or sign-in changed meanwhile. Reload the page and try again.",
        code: "sign_in_changed",
      });
    }
    if (signOutTvs) invalidateDeviceCache();
    if (replaceLinks) invalidateProfileCache();
    await clearAttempts(attemptKey);
    await clearAttempts(totpAttemptKey(accountId));
    await recordAccountEvent(accountId, "password_changed", {
      request,
      detail:
        [signOutTvs && "TVs signed out", accessTokens > 0 && "Access tokens deleted", replaceLinks && "Links stopped"]
          .filter(Boolean)
          .join(" · ") || null,
    });
    return reply.code(204).send();
  });

  // ─── Where the account is signed in ───

  // Browsers and TVs in one list, newest use first. A browser is ended with
  // `DELETE /auth/sessions/:id`, a TV with `DELETE /devices/:id`.
  app.get("/auth/sessions", async (request, reply) => {
    if (request.auth?.kind !== "session") return reply.code(400).send({ error: "Sign in to see your sign-ins" });
    const { accountId, sessionId } = request.auth;
    const [sessions, devices] = await Promise.all([
      // Both limits, as findSession applies them: a session from before the
      // absolute lifetime existed can still carry a later sliding expiry.
      prisma.session.findMany({
        where: {
          accountId,
          expiresAt: { gt: new Date() },
          createdAt: { gt: new Date(Date.now() - SESSION_MAX_AGE_MS) },
        },
        orderBy: { lastUsedAt: "desc" },
      }),
      prisma.device.findMany({ where: { accountId }, orderBy: { createdAt: "asc" } }),
    ]);
    return {
      sessions: [
        ...sessions.map((session) => ({
          kind: "browser" as const,
          id: session.id,
          current: session.id === sessionId,
          userAgent: session.userAgent,
          ipAddress: session.ipAddress,
          createdAt: session.createdAt.toISOString(),
          lastUsedAt: session.lastUsedAt.toISOString(),
          expiresAt: session.expiresAt.toISOString(),
        })),
        ...devices.map((device) => ({
          kind: "tv" as const,
          id: device.id,
          current: false,
          name: device.name,
          appVersion: device.appVersion,
          createdAt: device.createdAt.toISOString(),
          lastUsedAt: device.lastSeenAt?.toISOString() ?? null,
        })),
      ],
    };
  });

  app.delete<{ Params: { id: string } }>("/auth/sessions/:id", { schema: { params: ID_PARAMS } }, async (request, reply) => {
    if (request.auth?.kind !== "session") return reply.code(400).send({ error: "Sign in to manage your sign-ins" });
    if (!UUID_V4_PATTERN.test(request.params.id)) return reply.code(400).send({ error: "id must be a valid UUID" });
    const { count } = await prisma.session.deleteMany({
      where: { id: request.params.id, accountId: request.auth.accountId },
    });
    if (count === 0) return reply.code(404).send({ error: "Sign-in not found" });
    if (request.params.id !== request.auth.sessionId) {
      await recordAccountEvent(request.auth.accountId, "session_revoked", { request });
    } else {
      // This browser's own sign-in: its cookie names nothing now.
      clearAuthCookies(request, reply);
    }
    return reply.code(204).send();
  });

  // Ends every other browser's sign-in and deletes the access tokens (unless
  // `revokeAccessTokens` is false), and with `includeTvs` ends every TV's too.
  // This browser stays signed in; "Sign out" is how it leaves.
  app.post("/auth/sessions/revoke-others", async (request, reply) => {
    if (request.auth?.kind !== "session") return reply.code(400).send({ error: "Sign in to manage your sign-ins" });
    const { accountId, sessionId } = request.auth;
    const includeTvs = bodyOf(request).includeTvs === true;
    const includeTokens = bodyOf(request).revokeAccessTokens !== false;
    const replaceLinks = bodyOf(request).replaceLinks === true;
    const ended = await prisma.$transaction(async (tx) => {
      // Making an access token takes this row too, so one being made by a
      // browser this ends is either deleted here or refused.
      await tx.$executeRaw`SELECT id FROM "Account" WHERE id = ${accountId}::uuid FOR NO KEY UPDATE`;
      const browsers = (await tx.session.deleteMany({ where: { accountId, id: { not: sessionId } } })).count;
      const tvs = includeTvs ? await signOutDevices(tx, accountId) : 0;
      const accessTokens = includeTokens ? (await tx.accessToken.deleteMany({ where: { accountId } })).count : 0;
      if (replaceLinks) await retireAccountLinks(tx, accountId);
      return { browsers, tvs, accessTokens };
    });
    // Cleared so a signed-out TV's next request is looked up again and refused.
    if (includeTvs) invalidateDeviceCache();
    if (replaceLinks) invalidateProfileCache();
    await recordAccountEvent(accountId, "signed_out_everywhere", {
      request,
      detail: [
        includeTvs ? "Browsers and TVs" : "Browsers",
        ended.accessTokens > 0 && "Access tokens deleted",
        replaceLinks && "Links stopped",
      ]
        .filter(Boolean)
        .join(" · "),
    });
    return ended;
  });

  // The account's recent security events: sign-ins, failed attempts, TV
  // pairings, password and PIN changes. Fifty at a time, newest first, from the
  // last 90 days; `before` is the id of the oldest one already shown.
  app.get<{ Querystring: { before?: string } }>("/auth/activity", { schema: { querystring: ACTIVITY_QUERY } }, async (request, reply) => {
    if (request.auth?.kind !== "session") return reply.code(400).send({ error: "Sign in to see your activity" });
    return listAccountEvents(request.auth.accountId, request.query.before);
  });

  // ─── Invites (admin) ───

  // The code is returned once and only its digest is kept, so a lost link is
  // revoked and replaced rather than looked up again.
  // ─── Two-factor sign-in (the account's own) ───

  app.get("/auth/totp", async (request, reply) => {
    if (request.auth?.kind !== "session") return reply.code(400).send({ error: "Sign in to see two-factor sign-in" });
    const account = await prisma.account.findUnique({ where: { id: request.auth.accountId } });
    if (!account) return reply.code(404).send({ error: "Account not found" });
    return {
      enabled: Boolean(account.totpSecret),
      enabledAt: account.totpEnabledAt?.toISOString() ?? null,
      recoveryCodesLeft: account.totpSecret ? account.totpRecoveryCodes.length : 0,
    };
  });

  // Starts setting up two-factor: a new secret, held aside until a code from
  // it is confirmed. The password is asked again, so a browser left signed in
  // can't be used to tie the account to someone else's phone.
  app.post("/auth/totp/setup", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    if (request.auth?.kind !== "session") return reply.code(400).send({ error: "Sign in to set up two-factor sign-in" });
    const account = await prisma.account.findUnique({ where: { id: request.auth.accountId } });
    if (!account) return reply.code(404).send({ error: "Account not found" });
    if (account.totpSecret) {
      return reply.code(409).send({ error: "Two-factor sign-in is already on", code: "totp_already_enabled" });
    }
    const proof = await verifyOwnPassword(request, account, bodyOf(request).currentPassword);
    if (!proof.ok) return reply.code(proof.status).send(proof.body);

    const secret = generateTotpSecret();
    await prisma.account.update({
      where: { id: account.id },
      data: { totpPendingSecret: encryptSecret(SECRET_CONTEXT.accountTotpPendingSecret, `${Date.now()}:${secret}`) },
    });
    return { secret, uri: totpUri(secret, account.username) };
  });

  // Finishes setting up: one code from the new secret turns two-factor on and
  // answers with the recovery codes, which are shown this once.
  app.post("/auth/totp/enable", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    if (request.auth?.kind !== "session") return reply.code(400).send({ error: "Sign in to set up two-factor sign-in" });
    const account = await prisma.account.findUnique({ where: { id: request.auth.accountId } });
    if (!account) return reply.code(404).send({ error: "Account not found" });
    if (account.totpSecret) {
      return reply.code(409).send({ error: "Two-factor sign-in is already on", code: "totp_already_enabled" });
    }
    const pending = account.totpPendingSecret
      ? currentPendingSecret(decryptSecret(SECRET_CONTEXT.accountTotpPendingSecret, account.totpPendingSecret))
      : null;
    if (!pending) {
      return reply.code(400).send({ error: "Start setting up two-factor sign-in again", code: "totp_setup_missing" });
    }
    const code = normalizeTotpCode(bodyOf(request).code);
    const step = code ? matchTotp(pending, code, Date.now()) : null;
    if (step === null) return reply.code(400).send(WRONG_CODE_RESPONSE);

    const { codes, hashes } = freshRecoveryCodes();
    // Only from the setup this code was checked against: two confirmations at
    // once must not both succeed with different recovery codes.
    const { count } = await prisma.account.updateMany({
      where: { id: account.id, totpSecret: null, totpPendingSecret: account.totpPendingSecret },
      data: {
        totpSecret: encryptSecret(SECRET_CONTEXT.accountTotpSecret, pending),
        totpPendingSecret: null,
        totpEnabledAt: new Date(),
        totpLastUsedStep: step,
        totpRecoveryCodes: hashes,
      },
    });
    if (count !== 1) {
      return reply.code(409).send({ error: "Two-factor sign-in changed meanwhile. Start again.", code: "totp_setup_changed" });
    }
    await recordAccountEvent(account.id, "totp_enabled", { request });
    return { recoveryCodes: codes };
  });

  // Turning two-factor off, or replacing the recovery codes, asks for the
  // password and a current code (or a recovery code).
  const reauthWithSecondFactor = async (request: FastifyRequest, reply: FastifyReply) => {
    if (request.auth?.kind !== "session") {
      void reply.code(400).send({ error: "Sign in to change two-factor sign-in" });
      return null;
    }
    const account = await prisma.account.findUnique({ where: { id: request.auth.accountId } });
    if (!account) {
      void reply.code(404).send({ error: "Account not found" });
      return null;
    }
    if (!account.totpSecret) {
      void reply.code(400).send({ error: "Two-factor sign-in is off", code: "totp_not_enabled" });
      return null;
    }
    const body = bodyOf(request);
    const proof = await verifyOwnPassword(request, account, body.currentPassword);
    if (!proof.ok) {
      void reply.code(proof.status).send(proof.body);
      return null;
    }
    const factor = await verifySecondFactor(request, account, body);
    if (!factor.ok) {
      void reply.code(factor.status).send(factor.body);
      return null;
    }
    if (factor.used === "recovery_code") await recordAccountEvent(account.id, "recovery_code_used", { request });
    return account;
  };

  app.post("/auth/totp/disable", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    const account = await reauthWithSecondFactor(request, reply);
    if (!account) return reply;
    await removeTotp(account.id);
    await recordAccountEvent(account.id, "totp_disabled", { request });
    return reply.code(204).send();
  });

  app.post("/auth/totp/recovery-codes", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    const account = await reauthWithSecondFactor(request, reply);
    if (!account) return reply;
    const { codes, hashes } = freshRecoveryCodes();
    await prisma.account.update({ where: { id: account.id }, data: { totpRecoveryCodes: hashes } });
    await recordAccountEvent(account.id, "recovery_codes_replaced", { request });
    return { recoveryCodes: codes };
  });

  app.post("/auth/invites", { preHandler: requireAdmin }, async (request, reply) => {
    const body = bodyOf(request);
    const days = body.expiresInDays === undefined ? DEFAULT_INVITE_DAYS : Number(body.expiresInDays);
    if (!Number.isInteger(days) || days < 1 || days > MAX_INVITE_DAYS) {
      return reply.code(400).send({ error: `expiresInDays must be a whole number from 1 to ${MAX_INVITE_DAYS}` });
    }

    const code = mintInviteCode();
    const createdById = request.auth?.kind === "session" ? request.auth.accountId : await findAdminAccountId();
    const invite = await prisma.invite.create({
      data: { codeHash: hashSecret(code), expiresAt: new Date(Date.now() + days * DAY_MS), createdById },
    });
    return reply.code(201).send({
      invite: { id: invite.id, code, expiresAt: invite.expiresAt.toISOString() },
      url: WEB_PUBLIC_BASE ? `${WEB_PUBLIC_BASE}/invite/${code}` : null,
    });
  });

  app.get("/auth/invites", { preHandler: requireAdmin }, async () => {
    const invites = await prisma.invite.findMany({
      orderBy: { createdAt: "desc" },
      include: { usedBy: { select: { username: true } } },
    });
    return {
      invites: invites.map((invite) => ({
        id: invite.id,
        createdAt: invite.createdAt.toISOString(),
        expiresAt: invite.expiresAt.toISOString(),
        usedAt: invite.usedAt?.toISOString() ?? null,
        usedBy: invite.usedBy?.username ?? null,
      })),
    };
  });

  app.delete<{ Params: { id: string } }>("/auth/invites/:id", ADMIN_BY_ID, async (request, reply) => {
    if (!UUID_V4_PATTERN.test(request.params.id)) return reply.code(400).send({ error: "id must be a valid UUID" });
    await prisma.invite.deleteMany({ where: { id: request.params.id } });
    return reply.code(204).send();
  });

  // Public. Whether an invite link can still be used, asked when its page
  // opens, so an expired, used or revoked link is said before anyone picks a
  // username and types a password twice (#1140). Rate limited like the other
  // credential routes, and it says no more than registering would: the code
  // is an unguessable secret, and a revoked invite is gone, so it reads as
  // one that was never made.
  app.post("/auth/invite/check", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    const body = bodyOf(request);
    const code = typeof body.inviteCode === "string" ? body.inviteCode.trim() : "";
    if (!code) return reply.code(400).send({ error: "inviteCode is required" });
    const invite = await prisma.invite.findFirst({ where: { codeHash: hashSecret(code), ...FROM_ADMIN } });
    if (!invite) return { valid: false, reason: "unknown" };
    if (invite.usedAt) return { valid: false, reason: "used" };
    if (invite.expiresAt.getTime() <= Date.now()) return { valid: false, reason: "expired" };
    return { valid: true, expiresAt: invite.expiresAt.toISOString() };
  });

  // Public. Redeems an invite: makes the account and its first profile, and
  // signs it in.
  app.post("/auth/register", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    const body = bodyOf(request);
    const code = typeof body.inviteCode === "string" ? body.inviteCode.trim() : "";
    const username = normalizeUsername(body.username);
    if (!code) return reply.code(400).send({ error: "inviteCode is required" });
    if (!username) return reply.code(400).send({ error: USERNAME_ERROR });
    if (!isValidPassword(body.password)) return reply.code(400).send({ error: PASSWORD_ERROR });

    const invalidInvite = { error: "This invite link is invalid, expired or already used", code: "invite_invalid" };
    const invite = await prisma.invite.findFirst({ where: { codeHash: hashSecret(code), ...FROM_ADMIN } });
    if (!invite || invite.usedAt || invite.expiresAt.getTime() <= Date.now()) {
      return reply.code(400).send(invalidInvite);
    }

    const passwordHash = await hashPin(body.password);
    let account: AccountRow | null;
    try {
      account = await prisma.$transaction(async (tx) => {
        const created = await tx.account.create({ data: { username, passwordHash } });
        // Claimed with a condition rather than read-then-write, so two people
        // racing one link can't both get an account from it.
        const claimed = await tx.invite.updateMany({
          where: { id: invite.id, usedAt: null, expiresAt: { gt: new Date() }, ...FROM_ADMIN },
          data: { usedAt: new Date(), usedByAccountId: created.id },
        });
        if (claimed.count !== 1) throw new InviteAlreadyUsed();
        await tx.profile.create({ data: { name: username, accountId: created.id } });
        return created;
      });
    } catch (error) {
      if (error instanceof InviteAlreadyUsed) return reply.code(400).send(invalidInvite);
      if (isUniqueViolation(error)) return reply.code(409).send({ error: "That username is taken" });
      throw error;
    }

    invalidateProfileCache();
    return signedIn(request, reply, account, 201);
  });

  // ─── Accounts (admin) ───

  app.get("/auth/accounts", { preHandler: requireAdmin }, async () => {
    const accounts = await prisma.account.findMany({
      orderBy: { createdAt: "asc" },
      include: { _count: { select: { profiles: true } } },
    });
    return {
      accounts: accounts.map((account) => ({
        ...publicAccount(account),
        createdAt: account.createdAt.toISOString(),
        profileCount: account._count.profiles,
      })),
    };
  });

  // Deletes the account and everything its profiles own. The admin's own
  // password is asked again: nothing here can be undone.
  app.delete<{ Params: { id: string } }>("/auth/accounts/:id", { ...ADMIN_BY_ID, ...CREDENTIAL_RATE_LIMIT }, async (request, reply) => {
    if (!UUID_V4_PATTERN.test(request.params.id)) return reply.code(400).send({ error: "id must be a valid UUID" });
    const account = await prisma.account.findUnique({ where: { id: request.params.id } });
    if (!account) return reply.code(404).send({ error: "Account not found" });
    const adminAccount = { error: "The admin account can't be deleted" };
    if (account.isAdmin) return reply.code(400).send(adminAccount);
    const proof = await verifyAdminReauth(request, bodyOf(request));
    if (!proof.ok) return reply.code(proof.status).send(proof.body);

    if (!(await deletedUnlessAdmin(account.id))) return reply.code(400).send(adminAccount);
    return reply.code(204).send();
  });

  // A temporary password for a member who forgot theirs. They are signed out
  // everywhere and asked for a new one when they next sign in. The admin's own
  // password is asked again; the admin changes their own in Account.
  app.post<{ Params: { id: string } }>(
    "/auth/accounts/:id/password",
    { ...ADMIN_BY_ID, ...CREDENTIAL_RATE_LIMIT },
    async (request, reply) => {
      if (!UUID_V4_PATTERN.test(request.params.id)) return reply.code(400).send({ error: "id must be a valid UUID" });
      const body = bodyOf(request);
      if (!isValidPassword(body.newPassword)) return reply.code(400).send({ error: PASSWORD_ERROR });
      if (request.auth?.kind === "session" && request.auth.accountId === request.params.id) {
        return reply.code(400).send({ error: "Change your own password in Account" });
      }
      const target = await prisma.account.findUnique({ where: { id: request.params.id } });
      if (!target) return reply.code(404).send({ error: "Account not found" });
      const proof = await verifyAdminReauth(request, body);
      if (!proof.ok) return reply.code(proof.status).send(proof.body);

      await setTemporaryPassword(target.id, body.newPassword);
      await recordAccountEvent(target.id, "password_reset", { request, detail: "By the admin" });
      return reply.code(204).send();
    }
  );

  // Turns off two-factor sign-in for a member who lost their authenticator and
  // their recovery codes. The admin's own password is asked again, as for a
  // temporary password; the admin turns their own off in Account.
  app.post<{ Params: { id: string } }>(
    "/auth/accounts/:id/totp/remove",
    { ...ADMIN_BY_ID, ...CREDENTIAL_RATE_LIMIT },
    async (request, reply) => {
      if (!UUID_V4_PATTERN.test(request.params.id)) return reply.code(400).send({ error: "id must be a valid UUID" });
      if (request.auth?.kind === "session" && request.auth.accountId === request.params.id) {
        return reply.code(400).send({ error: "Turn off your own two-factor sign-in in Account" });
      }
      const target = await prisma.account.findUnique({ where: { id: request.params.id } });
      if (!target) return reply.code(404).send({ error: "Account not found" });
      if (!target.totpSecret) return reply.code(400).send({ error: "That account doesn't use two-factor sign-in" });
      const proof = await verifyAdminReauth(request, bodyOf(request));
      if (!proof.ok) return reply.code(proof.status).send(proof.body);

      await removeTotp(target.id);
      await recordAccountEvent(target.id, "totp_disabled", { request, detail: "By the admin" });
      return reply.code(204).send();
    }
  );

  // Hands the admin role to another account. There is one admin at a time, so
  // the caller stops being it. The admin's password is asked again.
  app.post<{ Params: { id: string } }>(
    "/auth/accounts/:id/make-admin",
    { ...ADMIN_BY_ID, ...CREDENTIAL_RATE_LIMIT },
    async (request, reply) => {
      if (!UUID_V4_PATTERN.test(request.params.id)) return reply.code(400).send({ error: "id must be a valid UUID" });
      const target = await prisma.account.findUnique({ where: { id: request.params.id } });
      if (!target) return reply.code(404).send({ error: "Account not found" });
      if (target.isAdmin) return reply.code(400).send({ error: "That account is already the admin" });
      const proof = await verifyAdminReauth(request, bodyOf(request));
      if (!proof.ok) return reply.code(proof.status).send(proof.body);

      // One transfer at a time: two running at once under READ COMMITTED could
      // each demote the old admin and promote their own target, leaving two
      // admins. The advisory lock serialises them, and the checks are made
      // again under it, so the second one finds the state the first left.
      const outcome = await prisma.$transaction(async (tx) => {
        await tx.$executeRaw`SELECT pg_advisory_xact_lock(hashtext('fetch:admin-transfer'))`;
        if (request.auth?.kind === "session") {
          const caller = await tx.account.findUnique({ where: { id: request.auth.accountId }, select: { isAdmin: true } });
          if (!caller?.isAdmin) return "not_admin" as const;
        }
        const current = await tx.account.findUnique({ where: { id: target.id }, select: { isAdmin: true } });
        if (!current) return "gone" as const;
        if (current.isAdmin) return "already" as const;
        const demoted = await tx.account.findMany({ where: { isAdmin: true }, select: { id: true, username: true } });
        await tx.account.updateMany({ where: { isAdmin: true }, data: { isAdmin: false } });
        await tx.account.update({ where: { id: target.id }, data: { isAdmin: true } });
        // Only the admin may let people in, so what the last one handed out ends with the role.
        await deleteOpenInvites(tx, demoted.map((account) => account.id));
        return demoted;
      });
      if (outcome === "not_admin") return reply.code(403).send(ADMIN_REQUIRED_RESPONSE);
      if (outcome === "gone") return reply.code(404).send({ error: "Account not found" });
      if (outcome === "already") return reply.code(400).send({ error: "That account is already the admin" });
      const previous = outcome;
      await recordAccountEvent(target.id, "admin_granted", {
        request,
        detail: previous.length ? `From ${previous.map((account) => account.username).join(", ")}` : null,
      });
      for (const account of previous) {
        await recordAccountEvent(account.id, "admin_transferred", { request, detail: `To ${target.username}` });
      }
      return reply.code(204).send();
    }
  );
};

/**
 * An invite lets someone in only while its maker is still the admin. One made
 * with `API_TOKEN` before there was an admin has no maker.
 */
const FROM_ADMIN = { OR: [{ createdById: null }, { createdBy: { isAdmin: true } }] };

class InviteAlreadyUsed extends Error {}

/** A reset, or this session being ended, landed while its password change was being worked out. */
class SignInChanged extends Error {}

export default authRoutes;
