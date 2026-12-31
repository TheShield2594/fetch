import type { Prisma } from "@prisma/client";
import { prisma } from "./prisma.js";

// Escalating lockout after repeated wrong guesses, kept in a KV row per key.
// Used for profile PINs ("pinattempts:<profileId>", and ":<caller>" after it), account passwords
// ("loginattempts:<username>:<address>"), two-factor codes
// ("totpattempts:<accountId>"), and help and setup codes. The comments below were written for PINs; the
// reasoning is the same for a password.

const MAX_ATTEMPTS = 5;
const LOCKOUT_MS = 5 * 60 * 1000;
/** Ceiling on the doubling below — an hour, not a permanent lockout. */
const MAX_LOCKOUT_MS = 60 * 60 * 1000;
/**
 * Quiet period after which the escalation resets. Without it a household that
 * fat-fingers a PIN twice a year would eventually be starting from the long
 * end of the backoff; with it, only sustained guessing keeps the multiplier up.
 */
const LOCKOUT_DECAY_MS = 24 * 60 * 60 * 1000;

type AttemptData = { count: number; lockedUntil: string; lockouts: number };

/** An attempt that may go ahead, already counted as a wrong one until it is cleared or released. */
export type StartedAttempt = {
  locked: false;
  /** The attempts counted before this one. */
  countBefore: number;
  /** When the lockout this attempt earned ends, if it was the one too many. */
  startedLock: string | null;
};
export type Attempt = { locked: true; retryAfterSec: number } | StartedAttempt;

const parseAttempts = (value: string): AttemptData => {
  try {
    const parsed = JSON.parse(value) as Partial<AttemptData>;
    const whole = (raw: unknown) => (typeof raw === "number" && Number.isInteger(raw) ? raw : 0);
    return {
      count: whole(parsed.count),
      lockedUntil: typeof parsed.lockedUntil === "string" ? parsed.lockedUntil : "",
      // Absent on rows written before it existed.
      lockouts: whole(parsed.lockouts),
    };
  } catch {
    // Unreadable value: start the record over.
    return { count: 0, lockedUntil: "", lockouts: 0 };
  }
};

/**
 * One request at a time per key. Taken on the key rather than the row, which
 * the first attempts don't have yet: a row lock let them all start from none.
 */
const lockKey = (tx: Pick<Prisma.TransactionClient, "$executeRaw">, key: string) =>
  tx.$executeRaw`SELECT pg_advisory_xact_lock(hashtext(${`attempts:${key}`}))`;

/**
 * Asks to check one guess, and counts it before it is checked. Guesses sent
 * all at once used to each find the count as it stood before any of them, so
 * the limit held only for those sent one after another.
 *
 * The caller then checks the secret, and:
 * - wrong: does nothing more, as the guess is already counted;
 * - right: `clearAttempts`, or `releaseAttempt` when this right answer mustn't
 *   wipe out the wrong ones before it.
 */
export const beginAttempt = async (key: string, maxAttempts: number = MAX_ATTEMPTS): Promise<Attempt> =>
  prisma.$transaction(async (tx) => {
    await lockKey(tx, key);
    const now = new Date();
    const row = await tx.kV.findUnique({ where: { key } });
    let data: AttemptData = row ? parseAttempts(row.value) : { count: 0, lockedUntil: "", lockouts: 0 };

    const lockedForMs = data.lockedUntil ? new Date(data.lockedUntil).getTime() - now.getTime() : 0;
    if (lockedForMs > 0) return { locked: true, retryAfterSec: Math.ceil(lockedForMs / 1000) };

    // A quiet day wipes the slate, escalation tier included; otherwise an
    // expired lockout restarts the attempt count but keeps the tier, so a
    // griefer can't reset the backoff by waiting each lockout out.
    if (row && now.getTime() - row.updatedAt.getTime() > LOCKOUT_DECAY_MS) {
      data = { count: 0, lockedUntil: "", lockouts: 0 };
    } else if (data.lockedUntil) {
      data = { count: 0, lockedUntil: "", lockouts: data.lockouts };
    }

    const countBefore = data.count;
    let startedLock: string | null = null;
    data.count += 1;
    if (data.count >= maxAttempts) {
      // Each successive lockout lasts twice as long, up to an hour. A flat
      // 5 minutes let anyone holding the shared API_TOKEN re-lock a profile
      // every five minutes forever for the cost of five wrong guesses;
      // doubling makes sustaining that cost the griefer real time, while the
      // first mistake still only costs the owner five minutes. Verifying the
      // PIN clears the record entirely.
      const lockouts = data.lockouts + 1;
      const lockoutMs = Math.min(LOCKOUT_MS * 2 ** (lockouts - 1), MAX_LOCKOUT_MS);
      startedLock = new Date(now.getTime() + lockoutMs).toISOString();
      data = { count: 0, lockedUntil: startedLock, lockouts };
    }

    await tx.kV.upsert({
      where: { key },
      create: { key, value: JSON.stringify(data), updatedAt: now },
      update: { value: JSON.stringify(data), updatedAt: now },
    });
    return { locked: false, countBefore, startedLock };
  });

/**
 * Takes back the one attempt `beginAttempt` counted, and the lockout if it was
 * the attempt that started it, leaving the wrong guesses before it counted.
 */
export const releaseAttempt = async (key: string, attempt: StartedAttempt): Promise<void> => {
  await prisma.$transaction(async (tx) => {
    await lockKey(tx, key);
    const row = await tx.kV.findUnique({ where: { key } });
    if (!row) return;
    const data = parseAttempts(row.value);
    if (attempt.startedLock !== null && data.lockedUntil === attempt.startedLock) {
      data.count = attempt.countBefore;
      data.lockedUntil = "";
      data.lockouts = Math.max(0, data.lockouts - 1);
    } else {
      data.count = Math.max(0, data.count - 1);
    }
    await tx.kV.update({ where: { key }, data: { value: JSON.stringify(data) } });
  });
};

export const clearAttempts = async (key: string): Promise<void> => {
  await prisma.kV.deleteMany({ where: { key } });
};

const pinAttemptKey = (profileId: string) => `pinattempts:${profileId}`;
/** Wrong PINs one browser, TV or address may try, below the profile's own limit. */
const MAX_PIN_ATTEMPTS_PER_CALLER = MAX_ATTEMPTS;
/** Wrong PINs a profile takes from everyone together, so signing in again and again isn't a way round. */
const MAX_PIN_ATTEMPTS_PER_PROFILE = 15;

/**
 * `beginAttempt` for a profile's PIN. Each caller has its own five tries, so
 * someone guessing on one device doesn't lock the profile's owner out on
 * another, under a limit for the profile that counts everyone's.
 */
export const beginPinAttempt = async (profileId: string, caller: string): Promise<Attempt> => {
  const own = await beginAttempt(`${pinAttemptKey(profileId)}:${caller}`, MAX_PIN_ATTEMPTS_PER_CALLER);
  if (own.locked) return own;
  const shared = await beginAttempt(pinAttemptKey(profileId), MAX_PIN_ATTEMPTS_PER_PROFILE);
  if (shared.locked) return shared;
  return { ...shared, startedLock: own.startedLock ?? shared.startedLock };
};

/** Forgets a profile's wrong PINs, whoever typed them: after the right one, or a new one. */
export const clearPinAttempts = async (profileId: string): Promise<void> => {
  const key = pinAttemptKey(profileId);
  await prisma.kV.deleteMany({ where: { OR: [{ key }, { key: { startsWith: `${key}:` } }] } });
};

/** Every key this module writes starts with one of these. */
const ATTEMPT_KEY_PREFIXES = [
  "loginattempts:",
  "pinattempts:",
  "totpattempts:",
  "helpcodeattempts:",
  "setupcodeattempts:",
] as const;

/**
 * Deletes attempt records nobody has added to for the decay window. Such a
 * record no longer changes anything: `beginAttempt` starts it over, and a
 * lockout lasts an hour at most, so none can still be running. Left alone they
 * are kept forever, usernames and client addresses included, for names that
 * never existed as much as for real ones.
 */
export const sweepStaleAttempts = async (now: Date = new Date()): Promise<number> => {
  const { count } = await prisma.kV.deleteMany({
    where: {
      OR: ATTEMPT_KEY_PREFIXES.map((prefix) => ({ key: { startsWith: prefix } })),
      updatedAt: { lt: new Date(now.getTime() - LOCKOUT_DECAY_MS) },
    },
  });
  return count;
};
