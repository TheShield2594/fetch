import type { FastifyReply, FastifyRequest } from "fastify";
import type { Prisma } from "@prisma/client";
import { prisma } from "./prisma.js";

/**
 * The addresses that work without signing in: a profile's Stremio addon and
 * calendar feed, a shared list, a shared setup, the account's webhook key and
 * its unused invites. Each is its own credential, so ending the sign-ins of
 * someone who copied one ends nothing unless the address goes too.
 */

/** Ends the invites an account made and nobody has used yet. */
export const deleteOpenInvites = async (tx: Prisma.TransactionClient, accountIds: string[]): Promise<void> => {
  await tx.invite.deleteMany({ where: { createdById: { in: accountIds }, usedAt: null } });
};

/**
 * Stops the addon address and turns off the calendar feed of the profiles
 * matching `where`. The generations are kept as `retiredGeneration` keeps
 * them, so a feed turned back on gets an address it never had.
 */
export const retireProfileLinks = async (
  tx: Prisma.TransactionClient,
  where: { id: string } | { accountId: string }
): Promise<void> => {
  await tx.profile.updateMany({ where, data: { stremioKeyGeneration: { increment: 1 } } });
  await tx.profile.updateMany({
    where: { ...where, calendarFeedGeneration: { gt: 0 } },
    data: { calendarFeedGeneration: { multiply: -1 } },
  });
};

/**
 * Stops every such address an account has. The caller calls
 * `invalidateProfileCache()` once this commits: the cache holds the addon keys'
 * generations.
 */
export const retireAccountLinks = async (tx: Prisma.TransactionClient, accountId: string): Promise<void> => {
  await retireProfileLinks(tx, { accountId });
  await tx.list.updateMany({
    where: { profile: { accountId }, shareGeneration: { gt: 0 } },
    data: { shareGeneration: { multiply: -1 } },
  });
  await tx.setupShare.deleteMany({ where: { accountId } });
  await tx.account.update({
    where: { id: accountId },
    data: { webhookKeyHash: null, webhookKeyCreatedAt: null, webhookKeyLastUsedAt: null },
  });
  await deleteOpenInvites(tx, [accountId]);
};

/**
 * Whether a request may be given one of these addresses. An access token, a TV
 * and the addon service can each be cut off, and an address they had read or
 * made would go on working after that.
 */
export const mayHoldLinks = (request: FastifyRequest): boolean =>
  request.auth?.kind !== "pat" && request.auth?.kind !== "device" && request.auth?.kind !== "addon";

/** preHandler for the routes that make one. */
export const requireLinkHolder = async (request: FastifyRequest, reply: FastifyReply) => {
  if (!mayHoldLinks(request)) {
    return reply.code(403).send({
      error: "Sign in on the website to make a link that works without signing in",
      code: "owner_token_required",
    });
  }
};

/** Deletes setup links nobody can open any more, and the copies of a setup they hold. */
export const sweepClosedSetupShares = async (now: Date = new Date()): Promise<number> =>
  (await prisma.setupShare.deleteMany({ where: { OR: [{ revokedAt: { not: null } }, { expiresAt: { lte: now } }] } })).count;
