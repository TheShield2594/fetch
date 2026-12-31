import type { FastifyRequest } from "fastify";
import { addressKey } from "./address-key.js";
import { beginAttempt, clearAttempts, releaseAttempt } from "./attempt-lockout.js";
import { recordAccountEvent } from "./account-events.js";
import { MAX_PASSWORD_LENGTH } from "./account-admin.js";
import { pinMatches } from "./pin-hash.js";
import { prisma } from "./prisma.js";

/**
 * Wrong passwords are counted per (username, client address). Keyed on the name
 * alone, anyone could keep an account — the admin's included — locked out
 * indefinitely from one address by guessing badly every so often; per IP, a
 * guesser locks out only themselves. The route's rate limit already bounds how
 * fast any one address can guess.
 */
export const loginAttemptKey = (username: string, request: FastifyRequest) => 
  `loginattempts:${username}:${addressKey(request.ip)}`;

export const lockedOut = (retryAfterSec: number) => ({
  error: "Too many incorrect attempts. Try again later.",
  retryAfterSec,
});

/**
 * Checks the signed-in account's own password, for the changes that ask for it
 * again (a new password or username, deleting the account, the admin's
 * recovery actions, linking single sign-on, signing in a TV, making an access
 * token). Wrong guesses count towards the same lockout as signing in from this
 * address, and show in the account's recent activity.
 *
 * With two-factor on, a right password leaves the count alone: wrong codes
 * count there too, and only a right code may clear it (`verifySecondFactor`).
 */
export const verifyOwnPassword = async (
  request: FastifyRequest,
  account: { id: string; username: string; passwordHash: string; totpSecret: string | null },
  raw: unknown
): Promise<{ ok: true } | { ok: false; status: 401 | 429; body: object }> => {
  const attemptKey = loginAttemptKey(account.username, request);
  const attempt = await beginAttempt(attemptKey);
  if (attempt.locked) return { ok: false, status: 429, body: lockedOut(attempt.retryAfterSec) };
  const password = typeof raw === "string" && raw.length <= MAX_PASSWORD_LENGTH ? raw : "";
  if (!password || !(await pinMatches(password, account.passwordHash))) {
    await recordAccountEvent(account.id, "password_check_failed", { request });
    return { ok: false, status: 401, body: { error: "Incorrect password", code: "password_incorrect" } };
  }
  await (account.totpSecret ? releaseAttempt(attemptKey, attempt) : clearAttempts(attemptKey));
  return { ok: true };
};

/**
 * Asks a signed-in browser for its account's password before it makes a sign-in
 * that outlives it (a TV, an access token), so a browser left open isn't enough.
 * Null when it may go on, else what to answer. `API_TOKEN` has no account and is
 * itself the proof; a missing password is asked for without counting as a guess.
 */
export const refuseWithoutPassword = async (
  request: FastifyRequest,
  raw: unknown
): Promise<{ status: 401 | 422 | 429; body: object } | null> => {
  if (request.auth?.kind !== "session") return null;
  if (raw === undefined || raw === null || raw === "") {
    return { status: 422, body: { error: "Type your password. Reload the page if it doesn't ask for one.", code: "password_required" } };
  }
  const account = await prisma.account.findUnique({ where: { id: request.auth.accountId } });
  if (!account) return { status: 401, body: { error: "Sign in again" } };
  const proof = await verifyOwnPassword(request, account, raw);
  return proof.ok ? null : proof;
};
