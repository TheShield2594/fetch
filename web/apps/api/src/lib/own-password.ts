import type { FastifyRequest } from "fastify";
import { addressKey } from "./address-key.js";
import { beginAttempt, clearAttempts, releaseAttempt } from "./attempt-lockout.js";
import { MAX_PASSWORD_LENGTH } from "./account-admin.js";
import { pinMatches } from "./pin-hash.js";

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
 * recovery actions, linking single sign-on). Wrong guesses count towards the
 * same lockout as signing in from this address.
 */
export const verifyOwnPassword = async (
  request: FastifyRequest,
  account: { username: string; passwordHash: string },
  raw: unknown,
  // False when a second factor is checked next: the count is then cleared only
  // once that passes too, so a right password can't reset it between guesses.
  clearOnSuccess = true
): Promise<{ ok: true } | { ok: false; status: 401 | 429; body: object }> => {
  const attemptKey = loginAttemptKey(account.username, request);
  const attempt = await beginAttempt(attemptKey);
  if (attempt.locked) return { ok: false, status: 429, body: lockedOut(attempt.retryAfterSec) };
  const password = typeof raw === "string" && raw.length <= MAX_PASSWORD_LENGTH ? raw : "";
  if (!password || !(await pinMatches(password, account.passwordHash))) {
    return { ok: false, status: 401, body: { error: "Incorrect password", code: "password_incorrect" } };
  }
  await (clearOnSuccess ? clearAttempts(attemptKey) : releaseAttempt(attemptKey, attempt));
  return { ok: true };
};
