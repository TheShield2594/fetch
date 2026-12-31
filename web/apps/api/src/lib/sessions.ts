import { randomBytes } from "node:crypto";
import { type AuthPrincipal, hashSecret, SESSION_TOKEN_PREFIX } from "./request-auth.js";
import type { RequestOrigin } from "./account-events.js";
import type { Prisma } from "@prisma/client";
import { prisma } from "./prisma.js";

/** How long a sign-in lasts without being used. Each use pushes it out again. */
export const SESSION_TTL_MS = 30 * 24 * 60 * 60 * 1000;
/**
 * How long a sign-in lasts however often it is used. Without a ceiling a
 * browser that opens the site once a month would stay signed in for ever.
 */
export const SESSION_MAX_AGE_MS = 90 * 24 * 60 * 60 * 1000;
/** A session's expiry is written back at most this often, not on every request. */
const SESSION_TOUCH_INTERVAL_MS = 60 * 60 * 1000;

const randomSecret = () => randomBytes(32).toString("base64url");

/** A session's expiry as of `now`: the idle window, never past the session's absolute lifetime. */
export const sessionExpiry = (createdAt: number, now: number): Date =>
  new Date(Math.min(now + SESSION_TTL_MS, createdAt + SESSION_MAX_AGE_MS));

/**
 * Locks an account's row for the rest of the transaction and says whether its
 * password is still the one the caller checked. A password change or reset
 * takes the same row before it deletes sessions and access tokens, so one made
 * under this lock is either deleted by it or refused here: a sign-in with the
 * old password can't land just after the reset that was meant to end it.
 */
const passwordStillCurrent = async (
  tx: Pick<Prisma.TransactionClient, "$queryRaw">,
  account: { id: string; passwordHash: string }
): Promise<boolean> => {
  const [row] = await tx.$queryRaw<{ passwordHash: string }[]>`
    SELECT "passwordHash" FROM "Account" WHERE id = ${account.id}::uuid FOR SHARE`;
  return row?.passwordHash === account.passwordHash;
};

/**
 * A new session's token, and its row id — which is not a secret: the website
 * keeps it to partition its offline cache per sign-in, since it can no longer
 * read the token itself. Null when the account's password changed since
 * `account` was read, so the sign-in it was checked for no longer counts.
 *
 * `ssoIdentityId` is the linked identity a single sign-on came through. Null is
 * returned when it has been unlinked since; the session is marked, so
 * unlinking can end it (lib/oidc.ts).
 */
export const createSession = async (
  account: { id: string; passwordHash: string },
  origin?: RequestOrigin,
  ssoIdentityId: string | null = null
): Promise<{ token: string; sessionId: string } | null> => {
  const token = `${SESSION_TOKEN_PREFIX}${randomSecret()}`;
  const now = Date.now();
  const session = await prisma.$transaction(async (tx) => {
    if (!(await passwordStillCurrent(tx, account))) return null;
    if (ssoIdentityId && (await tx.oidcIdentity.count({ where: { id: ssoIdentityId, accountId: account.id } })) === 0) {
      return null;
    }
    return tx.session.create({
      data: {
        accountId: account.id,
        tokenHash: hashSecret(token),
        expiresAt: sessionExpiry(now, now),
        userAgent: origin?.userAgent ?? null,
        ipAddress: origin?.ipAddress ?? null,
        singleSignOn: ssoIdentityId !== null,
      },
      select: { id: true },
    });
  });
  return session && { token, sessionId: session.id };
};

/** A fresh invite code. Callers store `hashSecret(code)` and show `code` once. */
export const mintInviteCode = (): string => randomSecret();

/** How long a session cookie is told to live: the same as the session itself. */
export const SESSION_COOKIE_MAX_AGE_SEC = SESSION_TTL_MS / 1000;

/**
 * The session a token belongs to, or null if it is unknown or expired. An
 * expired row is deleted on the way out; `sweepExpiredSessions` removes the
 * ones whose token is never presented again. `renewed` says the expiry was
 * just pushed out, so a cookie carrying the token can be re-issued with a
 * fresh lifetime to match.
 */
export const findSession = async (
  token: string
): Promise<(Extract<AuthPrincipal, { kind: "session" }> & { renewed: boolean; expiresAt: Date }) | null> => {
  const session = await prisma.session.findUnique({
    where: { tokenHash: hashSecret(token) },
    select: {
      id: true,
      createdAt: true,
      expiresAt: true,
      lastUsedAt: true,
      account: { select: { id: true, isAdmin: true, mustChangePassword: true } },
    },
  });
  if (!session) return null;

  const now = Date.now();
  if (session.expiresAt.getTime() <= now || session.createdAt.getTime() + SESSION_MAX_AGE_MS <= now) {
    await prisma.session.deleteMany({ where: { id: session.id } });
    return null;
  }

  const renewed = now - session.lastUsedAt.getTime() > SESSION_TOUCH_INTERVAL_MS;
  if (renewed) {
    await prisma.session.updateMany({
      where: { id: session.id },
      data: { lastUsedAt: new Date(now), expiresAt: sessionExpiry(session.createdAt.getTime(), now) },
    });
  }

  return {
    kind: "session",
    sessionId: session.id,
    accountId: session.account.id,
    isAdmin: session.account.isAdmin,
    mustChangePassword: session.account.mustChangePassword,
    renewed,
    expiresAt: renewed ? sessionExpiry(session.createdAt.getTime(), now) : session.expiresAt,
  };
};

/** Deletes sessions past their expiry, so a sign-in nobody returns to doesn't stay on record. */
export const sweepExpiredSessions = async (now: Date = new Date()): Promise<number> => {
  const { count } = await prisma.session.deleteMany({ where: { expiresAt: { lte: now } } });
  return count;
};

/**
 * The admin account, if one has been created yet. Given `client`, it is asked
 * through that transaction's connection: a caller already holding one (the
 * account import, with a pool of one) mustn't wait on a second.
 */
export const findAdminAccountId = async (
  client: Pick<Prisma.TransactionClient, "account"> = prisma
): Promise<string | null> => {
  const admin = await client.account.findFirst({
    where: { isAdmin: true },
    orderBy: { createdAt: "asc" },
    select: { id: true },
  });
  return admin?.id ?? null;
};

/**
 * Signs browsers out for good, and with each the push alerts it turned on,
 * which would otherwise keep arriving there. How many were signed out.
 */
export const endSessions = async (
  tx: Pick<Prisma.TransactionClient, "session" | "pushSubscription">,
  where: Prisma.SessionWhereInput
): Promise<number> => {
  const ids = (await tx.session.findMany({ where, select: { id: true } })).map((session) => session.id);
  if (ids.length === 0) return 0;
  await tx.pushSubscription.deleteMany({ where: { sessionId: { in: ids } } });
  return (await tx.session.deleteMany({ where: { id: { in: ids } } })).count;
};
