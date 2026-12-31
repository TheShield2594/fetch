import type { FastifyPluginAsync, FastifyReply, FastifyRequest } from "fastify";
import { Prisma } from "@prisma/client";
import { prisma } from "../lib/prisma.js";
import { findSlotProfileId, MAX_DEVICE_PROFILE_SLOTS, PRIMARY_SLOT } from "../lib/device-slots.js";
import { beginAttempt, releaseAttempt } from "../lib/attempt-lockout.js";
import { recordAccountEvent } from "../lib/account-events.js";
import { UUID_V4_PATTERN } from "../lib/types.js";
import { canUnlockProfile, PROFILE_LOCKED_RESPONSE } from "../lib/profile.js";
import {
  formatHelpCode,
  findAddonsProfileId,
  hasPin,
  generateHelpCode,
  hashHelpCode,
  HELP_CODE_LENGTH,
  HELP_SESSION_TTL_MS,
  isOpen,
  normalizeHelpCode,
  openSessionWhere,
  parseHelpReport,
  withAddonIds,
} from "../lib/help-session.js";
import { isUniqueConstraintError } from "../lib/prisma-tolerant.js";
import { requireDevice } from "../lib/device-gate.js";
import { stringParams } from "../lib/request-schema.js";

/**
 * Ask a helper (see lib/help-session.ts).
 *
 * The TV, with its device token:
 * - `POST   /devices/me/help`        start (ends any session it had), get a code
 * - `GET    /devices/me/help`        is a helper here, and did they change anything
 * - `PUT    /devices/me/help/report` send the Check everything report
 * - `DELETE /devices/me/help`        Stop
 *
 * The helper, signed in to the website:
 * - `POST   /help/join`              type the code, get the session
 * - `GET    /help/sessions/:id`      the TV's report and the profile to fix
 * - `DELETE /help/sessions/:id`      leave
 *
 * Changing settings and addons goes through the profile routes the website
 * already uses, which let the helper in for the session's profile.
 */

/** How often the TV is told to ask while a helper may be working. */
const POLL_INTERVAL_SEC = 5;

const HELP_WEB_PUBLIC = (process.env.FETCH_WEB_PUBLIC ?? process.env.WEB_PUBLIC_BASE)?.trim().replace(/\/+$/, "");

/** Where the helper types the code, for the TV to show; null when the website's address isn't configured. */
export const helpPageUrl = (): string | null => (HELP_WEB_PUBLIC ? `${HELP_WEB_PUBLIC}/help` : null);

const NOT_FOUND_MESSAGE = "That code is wrong or has expired. Ask for the code on the TV again.";

/** A helper is someone signed in to the website, never a TV or a script's token. */
const requireSignedIn = async (request: FastifyRequest, reply: FastifyReply) => {
  if (request.auth?.kind !== "session") {
    return reply.code(403).send({
      error: "Sign in to the Fetch website to help",
      code: "session_required",
    });
  }
};

type SessionRow = Prisma.HelpSessionGetPayload<{
  include: {
    device: { select: { name: true } };
    profile: { select: { id: true; name: true } };
    helperAccount: { select: { username: true } };
  };
}>;

const SESSION_INCLUDE = {
  device: { select: { name: true } },
  profile: { select: { id: true, name: true } },
  helperAccount: { select: { username: true } },
} as const;

/** What the TV is told: no report (it sent it), and the helper only by name. */
const toDeviceSessionView = (session: SessionRow) => ({
  id: session.id,
  expiresAt: session.expiresAt.toISOString(),
  helper: session.helperAccount ? { name: session.helperAccount.username } : null,
  changedAt: session.changedAt?.toISOString() ?? null,
  pollIntervalSec: POLL_INTERVAL_SEC,
});

/** What the helper's page draws. */
const toHelperSessionView = async (session: SessionRow) => {
  // Over: what the TV and its owner shared went with it.
  if (!isOpen(session)) return { id: session.id, open: false as const };
  const addonsProfileId = await findAddonsProfileId(session.profile.id);
  return {
    id: session.id,
    deviceName: session.device.name,
    profile: { id: session.profile.id, name: session.profile.name },
    // Where to change the addons the TV runs: the main profile's, when shared.
    addonsProfileId,
    // Those are behind the main profile's own PIN, which the helper wasn't let past.
    addonsLocked: addonsProfileId !== session.profile.id && (await hasPin(addonsProfileId)),
    expiresAt: session.expiresAt.toISOString(),
    open: true as const,
    report: session.report ?? null,
    reportAt: session.reportAt?.toISOString() ?? null,
  };
};

const parseSlot = (raw: unknown): number | null => {
  if (raw === undefined || raw === null) return PRIMARY_SLOT;
  return typeof raw === "number" && Number.isInteger(raw) && raw >= 1 && raw <= MAX_DEVICE_PROFILE_SLOTS ? raw : null;
};

// `:id` is declared but checked in the handler, after the sign-in check.
const SESSION_BY_ID = { preHandler: requireSignedIn, schema: { params: stringParams("id") } };

const helpRoutes: FastifyPluginAsync = async (app) => {
  // ─── The TV ───

  // No schemas on these routes: their checks are parsers (a profile slot, a
  // whole Check everything report, a code a person reads out), each with an
  // answer in words the TV or the helper can act on.
  app.post<{ Body: { profileSlot?: unknown; report?: unknown } | null }>(
    "/devices/me/help",
    {
      preHandler: requireDevice,
      config: { rateLimit: { max: 10, timeWindow: "1 minute" } },
    },
    async (request, reply) => {
      const deviceId = request.deviceId!;
      const body = request.body ?? {};
      const slot = parseSlot(body.profileSlot);
      if (slot === null) {
        return reply.code(400).send({
          error: `profileSlot must be between 1 and ${MAX_DEVICE_PROFILE_SLOTS}`,
        });
      }
      const profileId = await findSlotProfileId(deviceId, slot);
      if (!profileId) return reply.code(404).send({ error: "That profile isn't on the website yet" });
      // A helper gets what this profile's own requests get: past a PIN only
      // with the token its PIN gave the TV.
      if (!(await canUnlockProfile(request, profileId))) return reply.code(401).send(PROFILE_LOCKED_RESPONSE);
      const parsed = body.report === undefined ? null : parseHelpReport(body.report);
      if (body.report !== undefined && parsed === null)
        return reply.code(400).send({ error: "report isn't a Check everything report" });

      const report = parsed ? await withAddonIds(parsed, await findAddonsProfileId(profileId)) : null;

      const now = new Date();
      // A code clashing with another one (open or not) is drawn again.
      for (let attempt = 0; attempt < 5; attempt++) {
        const code = generateHelpCode();
        try {
          const created = await prisma.$transaction(async (tx) => {
            // One session per TV: asking again ends the last one, so an old
            // code read out earlier stops working. Two starts at once take
            // turns, so neither leaves the other's code open.
            await tx.$executeRaw`SELECT pg_advisory_xact_lock(hashtext(${`help:${deviceId}`}))`;
            await tx.helpSession.updateMany({
              where: { deviceId, endedAt: null },
              data: { endedAt: now },
            });
            return tx.helpSession.create({
              data: {
                codeHash: hashHelpCode(code),
                deviceId,
                profileId,
                expiresAt: new Date(now.getTime() + HELP_SESSION_TTL_MS),
                ...(report ? { report, reportAt: now } : {}),
              },
              include: SESSION_INCLUDE,
            });
          });
          return reply.code(201).send({
            ...toDeviceSessionView(created),
            code: formatHelpCode(code),
            helpUrl: helpPageUrl(),
          });
        } catch (error) {
          if (isUniqueConstraintError(error)) continue;
          throw error;
        }
      }
      return reply.code(503).send({ error: "Couldn't make a code. Try again." });
    },
  );

  app.get("/devices/me/help", { preHandler: requireDevice }, async (request) => {
    const session = await prisma.helpSession.findFirst({
      where: { deviceId: request.deviceId!, ...openSessionWhere() },
      orderBy: { createdAt: "desc" },
      include: SESSION_INCLUDE,
    });
    return { session: session ? toDeviceSessionView(session) : null };
  });

  app.put<{ Body: { report?: unknown } | null }>(
    "/devices/me/help/report",
    {
      preHandler: requireDevice,
      config: { rateLimit: { max: 30, timeWindow: "1 minute" } },
    },
    async (request, reply) => {
      const parsed = parseHelpReport(request.body?.report);
      if (!parsed) return reply.code(400).send({ error: "report isn't a Check everything report" });
      const session = await prisma.helpSession.findFirst({
        where: { deviceId: request.deviceId!, ...openSessionWhere() },
        orderBy: { createdAt: "desc" },
        select: { id: true, profileId: true },
      });
      if (!session) return reply.code(404).send({ error: "No one is helping this TV" });
      const report = await withAddonIds(parsed, await findAddonsProfileId(session.profileId));
      await prisma.helpSession.update({ where: { id: session.id }, data: { report, reportAt: new Date() } });
      return reply.code(204).send();
    },
  );

  app.delete("/devices/me/help", { preHandler: requireDevice }, async (request, reply) => {
    await prisma.helpSession.updateMany({
      where: { deviceId: request.deviceId!, endedAt: null },
      data: { endedAt: new Date() },
    });
    return reply.code(204).send();
  });

  // ─── The helper ───

  app.post<{ Body: { code?: unknown } | null }>(
    "/help/join",
    {
      preHandler: requireSignedIn,
      config: { rateLimit: { max: 10, timeWindow: "1 minute" } },
    },
    async (request, reply) => {
      if (request.auth?.kind !== "session") return reply.code(403).send();
      const accountId = request.auth.accountId;
      const raw = request.body?.code;
      const code = typeof raw === "string" ? normalizeHelpCode(raw) : "";
      if (code.length !== HELP_CODE_LENGTH)
        return reply.code(400).send({ error: "The code is six letters and numbers" });

      // Five wrong codes lock this account out for a while, so a signed-in
      // account can't walk the code space.
      const lockKey = `helpcodeattempts:${accountId}`;
      const attempt = await beginAttempt(lockKey);
      if (attempt.locked) {
        return reply.code(429).header("Retry-After", String(attempt.retryAfterSec)).send({
          error: "Too many wrong codes. Wait a few minutes and try again.",
        });
      }

      const now = new Date();
      const session = await prisma.helpSession.findUnique({
        where: { codeHash: hashHelpCode(code) },
        include: SESSION_INCLUDE,
      });
      // Someone else already helping counts as a wrong code: a code is one helper's.
      if (
        !session ||
        !isOpen(session, now) ||
        (session.helperAccountId !== null && session.helperAccountId !== accountId)
      ) {
        return reply.code(404).send({ error: NOT_FOUND_MESSAGE });
      }
      let joined = session;
      if (session.helperAccountId !== accountId) {
        // Claimed only if still open and nobody else got there first.
        const claimed = await prisma.helpSession.updateMany({
          where: { id: session.id, helperAccountId: null, ...openSessionWhere(now) },
          data: { helperAccountId: accountId, joinedAt: now },
        });
        const reread =
          claimed.count === 1
            ? await prisma.helpSession.findUnique({ where: { id: session.id }, include: SESSION_INCLUDE })
            : null;
        if (!reread) {
          return reply.code(404).send({ error: NOT_FOUND_MESSAGE });
        }
        joined = reread;
        // Once, however often the helper sends the code again.
        const owner = await prisma.profile.findUnique({
          where: { id: session.profileId },
          select: { accountId: true },
        });
        if (owner?.accountId) {
          await recordAccountEvent(owner.accountId, "help_joined", {
            request,
            detail: joined.device.name,
          });
        }
      }
      // Not cleared: a code from one's own TV, joined between guesses at other
      // people's, would start the count over each time.
      await releaseAttempt(lockKey, attempt);
      return { session: await toHelperSessionView(joined) };
    },
  );

  app.get<{ Params: { id: string } }>("/help/sessions/:id", SESSION_BY_ID, async (request, reply) => {
    if (request.auth?.kind !== "session") return reply.code(403).send();
    if (!UUID_V4_PATTERN.test(request.params.id)) return reply.code(400).send({ error: "id must be a valid UUID" });
    const session = await prisma.helpSession.findFirst({
      where: {
        id: request.params.id,
        helperAccountId: request.auth.accountId,
      },
      include: SESSION_INCLUDE,
    });
    if (!session) return reply.code(404).send({ error: "Help session not found" });
    return { session: await toHelperSessionView(session) };
  });

  app.delete<{ Params: { id: string } }>(
    "/help/sessions/:id",
    SESSION_BY_ID,
    async (request, reply) => {
      if (request.auth?.kind !== "session") return reply.code(403).send();
      if (!UUID_V4_PATTERN.test(request.params.id)) return reply.code(400).send({ error: "id must be a valid UUID" });
      await prisma.helpSession.updateMany({
        where: {
          id: request.params.id,
          helperAccountId: request.auth.accountId,
          endedAt: null,
        },
        data: { endedAt: new Date() },
      });
      return reply.code(204).send();
    },
  );
};

export default helpRoutes;
