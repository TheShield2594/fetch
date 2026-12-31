import { randomInt } from "node:crypto";
import { prisma } from "./prisma.js";
import { hashPin } from "./pin-hash.js";
import { deleteOpenInvites, retireAccountLinks } from "./account-links.js";
import { clearAttempts, clearPinAttempts } from "./attempt-lockout.js";
import { invalidateDeviceCache } from "./device-token.js";
import { invalidateProfileCache } from "./profile.js";
import { deleteOwnerIntegrations } from "./integration-owner.js";
import { deleteProfileConnectionState } from "./profile-connections.js";
import { endSessions } from "./sessions.js";
import { resetTraktClient } from "./trakt-client.js";

/**
 * Account operations shared by the HTTP routes and the `fetch` recovery
 * command (src/cli.ts), so a password reset or a cleared PIN does the same
 * thing whether the admin did it from Settings or the operator from a shell.
 */

export const MIN_PASSWORD_LENGTH = 8;
export const MAX_PASSWORD_LENGTH = 256;
export const PASSWORD_ERROR = `Password must be between ${MIN_PASSWORD_LENGTH} and ${MAX_PASSWORD_LENGTH} characters`;

export const isValidPassword = (value: unknown): value is string =>
  typeof value === "string" && value.length >= MIN_PASSWORD_LENGTH && value.length <= MAX_PASSWORD_LENGTH;

/**
 * A temporary password for someone to type once and then replace: 16
 * characters from an alphabet without look-alikes, about 90 bits.
 */
const TEMP_ALPHABET = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKMNPQRSTUVWXYZ23456789";
export const generateTemporaryPassword = (): string =>
  Array.from({ length: 16 }, () => TEMP_ALPHABET[randomInt(TEMP_ALPHABET.length)]).join("");

/** Wrong two-factor codes, counted for the account whatever address they come from. */
export const totpAttemptKey = (accountId: string) => `totpattempts:${accountId}`;

/**
 * Puts a password someone else chose on an account: the account is signed out
 * everywhere and asked for a new password at its next sign-in. A reset is also
 * how someone takes an account back, so every other way in that an intruder
 * could have left behind goes with it: access tokens, a linked single sign-on
 * identity (which could otherwise sign in and choose the new password), a TV
 * confirmed but not yet signed in, a half-finished two-factor setup, and every
 * address that works without signing in (`retireAccountLinks`). Its TVs stay
 * signed in, because the person who forgot a password still owns
 * those.
 */
export const setTemporaryPassword = async (accountId: string, password: string): Promise<void> => {
  const passwordHash = await hashPin(password);
  await prisma.$transaction(async (tx) => {
    // First: it locks the account row, which making a session or an access
    // token waits on, so none made meanwhile outlives the deletes below.
    await tx.account.update({
      where: { id: accountId },
      data: { passwordHash, mustChangePassword: true, totpPendingSecret: null },
    });
    await endSessions(tx, { accountId });
    // One from before push noted its sign-in included.
    await tx.pushSubscription.deleteMany({ where: { profile: { accountId } } });
    await tx.accessToken.deleteMany({ where: { accountId } });
    await tx.oidcIdentity.deleteMany({ where: { accountId } });
    await tx.devicePairing.deleteMany({ where: { accountId } });
    await retireAccountLinks(tx, accountId);
  });
  invalidateProfileCache();
  // Whoever knew the old password could have locked the code step with it.
  await clearAttempts(totpAttemptKey(accountId));
};

/**
 * Turns two-factor sign-in off for an account: its secret, any half-finished
 * setup and its recovery codes all go. For the account itself (with its
 * password and a code), the admin, and `fetch reset-2fa`.
 */
export const removeTotp = async (accountId: string): Promise<void> => {
  await prisma.account.update({
    where: { id: accountId },
    data: {
      totpSecret: null,
      totpPendingSecret: null,
      totpEnabledAt: null,
      totpLastUsedStep: null,
      totpRecoveryCodes: [],
    },
  });
};

/** Removes a profile's PIN, and with it any lockout its wrong guesses earned. */
export const clearProfilePin = async (profileId: string): Promise<void> => {
  await prisma.profile.update({ where: { id: profileId }, data: { pinHash: null } });
  invalidateProfileCache();
  await clearPinAttempts(profileId);
};

/** The account was made the admin while its deletion was being checked. */
export class AdminAccountError extends Error {}

/**
 * Deletes an account and everything its profiles own, TVs included. Throws
 * `AdminAccountError` for the admin's, asked again here because the role can
 * change hands after a caller looked: the install would have nobody to run it.
 */
export const deleteAccountAndData = async (accountId: string): Promise<void> => {
  const profileIds = await prisma.$transaction(async (tx) => {
    // Locking the account row holds off a profile being created for it until
    // this commits (the insert's foreign-key check waits on the lock), so the
    // profiles read next are every profile the delete below takes with it.
    await tx.$executeRaw`SELECT id FROM "Account" WHERE id = ${accountId}::uuid FOR UPDATE`;
    const current = await tx.account.findUnique({ where: { id: accountId }, select: { isAdmin: true } });
    if (current?.isAdmin) throw new AdminAccountError();
    const ids = (await tx.profile.findMany({ where: { accountId }, select: { id: true } })).map((profile) => profile.id);
    // Kept in KV, keyed by id rather than tied to the rows by a foreign key.
    await deleteOwnerIntegrations(tx, accountId);
    await deleteProfileConnectionState(tx, ids);
    // Kept without their maker otherwise, and still good for a new account.
    await deleteOpenInvites(tx, [accountId]);
    await tx.account.delete({ where: { id: accountId } });
    return ids;
  });
  for (const profileId of profileIds) resetTraktClient(profileId);
  invalidateProfileCache();
  // Its TVs went with it; their tokens must stop working now, not when the
  // lookup cache next expires.
  invalidateDeviceCache();
};
