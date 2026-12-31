import type { FastifyRequest } from "fastify";
import { prisma } from "./prisma.js";

/**
 * The account activity log: what Settings → Account → Recent activity shows.
 *
 * Writes are best-effort. A log that can't be written must never turn a
 * sign-in or a password change into a failure, so `recordAccountEvent` swallows
 * its own errors (and logs them where it can).
 */

export type AccountEventKind =
  | "sign_in"
  | "sign_in_failed"
  // A signed-in browser gave a wrong password for something that asks for it.
  | "password_check_failed"
  | "password_changed"
  | "password_reset"
  | "pin_changed"
  | "pin_removed"
  | "pin_cleared"
  // Wrong PINs locked a profile for a while; the detail is its name.
  | "pin_locked"
  | "tv_paired"
  | "tv_signed_out"
  // Someone typed a TV's Get help code; the detail is the TV's name.
  | "help_joined"
  // A setup link was made; the detail is the name it is shared under.
  | "setup_shared"
  | "session_revoked"
  | "signed_out_everywhere"
  | "username_changed"
  | "admin_granted"
  | "admin_transferred"
  | "addon_url_rotated"
  | "totp_enabled"
  | "totp_disabled"
  | "totp_failed"
  | "recovery_code_used"
  | "recovery_codes_replaced"
  | "webhook_key_created"
  | "webhook_key_removed"
  // Something was added that is told what the account does; the detail is its name.
  | "notification_channel_added"
  | "notification_channel_changed"
  | "access_token_created"
  | "access_token_revoked"
  | "sso_linked"
  | "sso_unlinked";

/** How long an event is kept. */
export const ACCOUNT_EVENT_RETENTION_MS = 90 * 24 * 60 * 60 * 1000;
/** How many a reader is given at a time; `before` asks for the ones older than an event. */
export const ACCOUNT_EVENT_PAGE = 50;

const MAX_USER_AGENT_LENGTH = 300;
const MAX_DETAIL_LENGTH = 200;

/** Where a request came from, as a session or event records it. */
export type RequestOrigin = { userAgent: string | null; ipAddress: string | null };

export const requestOrigin = (request: FastifyRequest | undefined): RequestOrigin => {
  if (!request) return { userAgent: null, ipAddress: null };
  const raw = request.headers["user-agent"];
  const userAgent = (Array.isArray(raw) ? raw[0] : raw)?.trim().slice(0, MAX_USER_AGENT_LENGTH) || null;
  return { userAgent, ipAddress: request.ip || null };
};

export const recordAccountEvent = async (
  accountId: string,
  kind: AccountEventKind,
  options: { request?: FastifyRequest; detail?: string | null } = {}
): Promise<void> => {
  try {
    const origin = requestOrigin(options.request);
    await prisma.accountEvent.create({
      data: {
        accountId,
        kind,
        detail: options.detail ? options.detail.slice(0, MAX_DETAIL_LENGTH) : null,
        ...origin,
      },
    });
  } catch (error) {
    options.request?.log.warn({ err: error, kind }, "Could not record an account event");
  }
};

/**
 * An account's events, newest first, and whether there are older ones. Every
 * event can be reached: with only the newest page to read, fifty harmless ones
 * would hide whatever came before them.
 */
export const listAccountEvents = async (accountId: string, before?: string) => {
  const from = before
    ? await prisma.accountEvent.findFirst({ where: { id: before, accountId }, select: { id: true, createdAt: true } })
    : null;
  if (before && !from) return { events: [], more: false };
  const rows = await prisma.accountEvent.findMany({
    where: {
      accountId,
      ...(from && { OR: [{ createdAt: { lt: from.createdAt } }, { createdAt: from.createdAt, id: { lt: from.id } }] }),
    },
    orderBy: [{ createdAt: "desc" }, { id: "desc" }],
    take: ACCOUNT_EVENT_PAGE + 1,
  });
  const events = rows.slice(0, ACCOUNT_EVENT_PAGE).map((event) => ({
    id: event.id,
    kind: event.kind,
    detail: event.detail,
    ipAddress: event.ipAddress,
    userAgent: event.userAgent,
    createdAt: event.createdAt.toISOString(),
  }));
  return { events, more: rows.length > ACCOUNT_EVENT_PAGE };
};

/** Deletes events past the retention window. Run with the other auth clean-up. */
export const sweepOldAccountEvents = async (now: Date = new Date()): Promise<number> => {
  const { count } = await prisma.accountEvent.deleteMany({
    where: { createdAt: { lte: new Date(now.getTime() - ACCOUNT_EVENT_RETENTION_MS) } },
  });
  return count;
};
