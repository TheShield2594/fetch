import { randomInt } from "node:crypto";
import type { FastifyRequest } from "fastify";
import { prisma } from "./prisma.js";
import { hashSecret } from "./device-token.js";

/**
 * Ask a helper. The person at a TV presses Get help and reads out a short code;
 * someone signed in to this website types it in and, for an hour at most, may
 * read the TV's Check everything report and change one profile: the one in use
 * on the TV when it asked. Only the TV starts a session, and Stop on the TV (or
 * the hour running out) ends it at once.
 *
 * The helper doesn't get new routes to change things with: `findHelpGrant`
 * lets their own browser session through the profile routes that already edit
 * a TV's settings and addons (`resolveProfileParam`), for that one profile.
 */

/** How long a session lasts from the moment the TV asks. */
export const HELP_SESSION_TTL_MS = 60 * 60 * 1000;

/**
 * Six characters a person reads aloud: no 0/O, 1/I/L or U. About 7 × 10⁸
 * codes, against a join route that needs a signed-in account, allows a few
 * guesses a minute and locks an account out after five wrong ones, for codes
 * that live an hour.
 */
const HELP_CODE_ALPHABET = "ABCDEFGHJKMNPQRSTVWXYZ23456789";
export const HELP_CODE_LENGTH = 6;

export const generateHelpCode = (): string =>
  Array.from({ length: HELP_CODE_LENGTH }, () => HELP_CODE_ALPHABET[randomInt(HELP_CODE_ALPHABET.length)]).join("");

/** Uppercases and drops the dash, spaces and anything else typed around it. */
export const normalizeHelpCode = (raw: string): string => raw.toUpperCase().replace(/[^A-Z0-9]/g, "");

/** `ABC-DEF`, the way the TV and the website show it. */
export const formatHelpCode = (code: string): string => `${code.slice(0, 3)}-${code.slice(3)}`;

export const hashHelpCode = (code: string): string => hashSecret(`help:${normalizeHelpCode(code)}`);

/** Open: not stopped and not past its hour. */
export const isOpen = (session: { endedAt: Date | null; expiresAt: Date }, now: Date = new Date()): boolean =>
  session.endedAt === null && session.expiresAt.getTime() > now.getTime();

/** The where-clause for sessions still open at `now`. */
export const openSessionWhere = (now: Date = new Date()) => ({ endedAt: null, expiresAt: { gt: now } });

/**
 * The most a report may weigh. It is the TV's own sentences for a dozen rows
 * and a list of addons, so this is generous; it only stops a TV (or anything
 * holding its token) from parking megabytes here.
 */
export const MAX_HELP_REPORT_BYTES = 32 * 1024;

export type HelpReportRow = { key: string; tone: "good" | "attention" | "checking"; title: string; detail: string };
export type HelpReportAddon = { name: string; enabled: boolean; status: "ok" | "slow" | "failing" | "unknown" };
export type HelpReport = { rows: HelpReportRow[]; addons: HelpReportAddon[]; appVersion?: string };

const TONES = new Set(["good", "attention", "checking"]);
const STATUSES = new Set(["ok", "slow", "failing", "unknown"]);
const str = (value: unknown, max: number): string | null =>
  typeof value === "string" ? value.slice(0, max) : null;

/**
 * The report as the website will show it, or null when it isn't one. Unknown
 * fields are dropped and strings are cut short, so what is stored is only what
 * the helper's page draws. It is shown as text, never as markup.
 */
export const parseHelpReport = (raw: unknown): HelpReport | null => {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  if (Buffer.byteLength(JSON.stringify(raw), "utf8") > MAX_HELP_REPORT_BYTES) return null;
  const body = raw as { rows?: unknown; addons?: unknown; appVersion?: unknown };
  if (!Array.isArray(body.rows)) return null;
  const rows: HelpReportRow[] = [];
  for (const entry of body.rows.slice(0, 40)) {
    if (!entry || typeof entry !== "object") return null;
    const row = entry as Record<string, unknown>;
    const key = str(row.key, 40);
    const title = str(row.title, 200);
    const detail = str(row.detail ?? "", 600);
    if (!key || title === null || detail === null || typeof row.tone !== "string" || !TONES.has(row.tone)) return null;
    rows.push({ key, tone: row.tone as HelpReportRow["tone"], title, detail });
  }
  const addons: HelpReportAddon[] = [];
  if (body.addons !== undefined) {
    if (!Array.isArray(body.addons)) return null;
    for (const entry of body.addons.slice(0, 100)) {
      if (!entry || typeof entry !== "object") return null;
      const addon = entry as Record<string, unknown>;
      const name = str(addon.name, 120);
      if (!name || typeof addon.enabled !== "boolean" || typeof addon.status !== "string" || !STATUSES.has(addon.status)) {
        return null;
      }
      addons.push({ name, enabled: addon.enabled, status: addon.status as HelpReportAddon["status"] });
    }
  }
  const appVersion = str(body.appVersion, 40);
  return { rows, addons, ...(appVersion ? { appVersion } : {}) };
};

/**
 * The open help session that lets this request change `profileId`, or null.
 * Only someone signed in to the website (a browser session) can be a helper:
 * never a TV, a script's access token or `API_TOKEN`, which have their own
 * ways in or none.
 */
export const findHelpGrant = async (
  request: FastifyRequest,
  profileId: string,
  now: Date = new Date()
): Promise<{ id: string } | null> => {
  if (request.auth?.kind !== "session") return null;
  return prisma.helpSession.findFirst({
    where: { profileId, helperAccountId: request.auth.accountId, ...openSessionWhere(now) },
    select: { id: true },
  });
};

/** The helper changed something: the TV, which asks every few seconds while helped, pulls at once. */
export const markHelpChanged = async (sessionId: string, now: Date = new Date()): Promise<void> => {
  await prisma.helpSession.update({ where: { id: sessionId }, data: { changedAt: now } });
};
