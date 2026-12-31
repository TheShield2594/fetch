import type { FastifyReply, FastifyRequest } from "fastify";
import { accountScope } from "./request-auth.js";

/**
 * Bounds how many long jobs of one kind run at once, for each account and for
 * the whole process. A route's rate limit counts requests as they arrive, which
 * says nothing about how many are still running, and these jobs hold a database
 * connection or a lot of memory for as long as they do.
 *
 * Two for an account rather than one: a browser that gave up waiting sends the
 * same import again while the first still runs, and the account import answers
 * that one with the first's result.
 */
export const createWorkSlots = ({ perAccount, total, busyMessage }: { perAccount: number; total: number; busyMessage: string }) => {
  const running = new Map<string, number>();
  let all = 0;

  /** Runs `work`, or answers 429 when the caller's account or the server has enough of these running. */
  return async <T>(request: FastifyRequest, reply: FastifyReply, work: () => Promise<T>): Promise<T | FastifyReply> => {
    const owner = accountScope(request) ?? "server";
    const mine = running.get(owner) ?? 0;
    if (mine >= perAccount || all >= total) {
      return reply.code(429).header("Retry-After", "30").send({ error: busyMessage, code: "busy" });
    }
    running.set(owner, mine + 1);
    all += 1;
    try {
      return await work();
    } finally {
      all -= 1;
      const left = (running.get(owner) ?? 1) - 1;
      if (left > 0) running.set(owner, left);
      else running.delete(owner);
    }
  };
};

/**
 * Imports and exports of a profile's or an account's data. Each can hold one of
 * the pool's connections (10 by default) for up to ten minutes, so together
 * they must leave most of it to everyone else.
 */
export const withBackupSlot = createWorkSlots({
  perAccount: 2,
  total: 4,
  busyMessage: "Another import or export is still running. Wait for it to finish, then try again.",
});

/** "Sync now" on a media server: up to `MAX_SYNC_ITEMS` titles held in memory each. */
export const withMediaSyncSlot = createWorkSlots({
  perAccount: 2,
  total: 4,
  busyMessage: "Another media server sync is still running. Wait for it to finish, then try again.",
});
