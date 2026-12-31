import { randomInt } from "node:crypto";
import type { Prisma } from "@prisma/client";
import type { FastifyRequest } from "fastify";
import { prisma } from "./prisma.js";
import { normalizeManifestUrl } from "./addon-manifest.js";
import { decryptSecret, SECRET_CONTEXT, secretLookupKey } from "./secret-box.js";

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

/** How long a session, and the TV's report in it, is kept once its hour is up. */
export const HELP_SESSION_RETENTION_MS = 24 * 60 * 60 * 1000;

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

/** What a session is found by: under the server's key, as six characters are quickly searched without one. */
export const hashHelpCode = (code: string): string => secretLookupKey("HelpSession.codeHash", normalizeHelpCode(code));

/** Open: not stopped and not past its hour. */
export const isOpen = (session: { endedAt: Date | null; expiresAt: Date }, now: Date = new Date()): boolean =>
  session.endedAt === null && session.expiresAt.getTime() > now.getTime();

/** The where-clause for sessions still open at `now`. */
export const openSessionWhere = (now: Date = new Date()) => ({
  endedAt: null,
  expiresAt: { gt: now },
});

/**
 * The most a report may weigh. It is the TV's own sentences for a dozen rows
 * and a list of addons, so this is generous; it only stops a TV (or anything
 * holding its token) from parking megabytes here.
 */
export const MAX_HELP_REPORT_BYTES = 32 * 1024;

export type HelpReportRow = {
  key: string;
  tone: "good" | "attention" | "checking";
  title: string;
  detail: string;
};
export type HelpReportAddon = {
  name: string;
  /**
   * The website's id for this addon, found from the address the TV sent, so
   * the helper's page knows which addon the TV means even when two share a
   * name. The address itself (often holding the owner's key) isn't kept.
   */
  addonId?: string;
  enabled: boolean;
  status: "ok" | "slow" | "failing" | "unknown";
};
export type HelpReport = {
  rows: HelpReportRow[];
  addons: HelpReportAddon[];
  appVersion?: string;
};

const TONES = new Set(["good", "attention", "checking"]);
const STATUSES = new Set(["ok", "slow", "failing", "unknown"]);
const str = (value: unknown, max: number): string | null => (typeof value === "string" ? value.slice(0, max) : null);

/**
 * The report as the website will show it, or null when it isn't one. Unknown
 * fields are dropped and strings are cut short, so what is stored is only what
 * the helper's page draws. It is shown as text, never as markup.
 */
export const parseHelpReport = (raw: unknown): ParsedHelpReport | null => {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  if (Buffer.byteLength(JSON.stringify(raw), "utf8") > MAX_HELP_REPORT_BYTES) return null;
  const body = raw as {
    rows?: unknown;
    addons?: unknown;
    appVersion?: unknown;
  };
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
  const addons: ParsedHelpReport["addons"] = [];
  if (body.addons !== undefined) {
    if (!Array.isArray(body.addons)) return null;
    for (const entry of body.addons.slice(0, 100)) {
      if (!entry || typeof entry !== "object") return null;
      const addon = entry as Record<string, unknown>;
      const name = str(addon.name, 120);
      if (
        !name ||
        typeof addon.enabled !== "boolean" ||
        typeof addon.status !== "string" ||
        !STATUSES.has(addon.status)
      ) {
        return null;
      }
      const manifestUrl = str(addon.manifestUrl, 2048);
      addons.push({
        name,
        enabled: addon.enabled,
        status: addon.status as HelpReportAddon["status"],
        ...(manifestUrl ? { manifestUrl } : {}),
      });
    }
  }
  const appVersion = str(body.appVersion, 40);
  return { rows, addons, ...(appVersion ? { appVersion } : {}) };
};

/** A parsed report whose addons may still carry the address the TV sent. */
export type ParsedHelpReport = Omit<HelpReport, "addons"> & {
  addons: (HelpReportAddon & { manifestUrl?: string })[];
};

/**
 * The report as it is stored: each addon's address swapped for the id of the
 * addon with that address in `addonsProfileId`'s list (the one the TV runs),
 * or dropped when none matches.
 */
export const withAddonIds = async (report: ParsedHelpReport, addonsProfileId: string): Promise<HelpReport> => {
  const byUrl = new Map<string, string>();
  if (report.addons.some((addon) => addon.manifestUrl)) {
    const rows = await prisma.profileAddon.findMany({
      where: { profileId: addonsProfileId },
      select: { id: true, manifestUrl: true },
    });
    for (const row of rows) {
      const url = decryptSecret(SECRET_CONTEXT.profileAddonManifestUrl, row.manifestUrl);
      const normalized = url ? normalizeManifestUrl(url) : null;
      if (normalized && !byUrl.has(normalized)) byUrl.set(normalized, row.id);
    }
  }
  return {
    ...report,
    addons: report.addons.map(({ manifestUrl, ...addon }) => {
      const normalized = manifestUrl ? normalizeManifestUrl(manifestUrl) : null;
      const addonId = normalized ? byUrl.get(normalized) : undefined;
      return addonId ? { ...addon, addonId } : addon;
    }),
  };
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
  now: Date = new Date(),
): Promise<{ id: string } | null> => {
  if (request.auth?.kind !== "session") return null;
  const helperAccountId = request.auth.accountId;
  const direct = await prisma.helpSession.findFirst({
    where: { profileId, helperAccountId, ...openSessionWhere(now) },
    select: { id: true },
  });
  if (direct || !isAddonsRoute(request)) return direct;
  // A helped profile set to use the main profile's addons runs that list on
  // the TV, so the helper may change it there: its addons only, nothing else.
  // Not past the main profile's own PIN: starting the session passed the
  // helped profile's, and anyone can point a profile without one at the main
  // profile's addons.
  const shared = await prisma.helpSession.findMany({
    where: {
      helperAccountId,
      profile: { usesPrimaryAddons: true },
      ...openSessionWhere(now),
    },
    select: { id: true, profileId: true },
  });
  for (const session of shared) {
    if ((await findAddonsProfileId(session.profileId)) !== profileId) continue;
    return (await hasPin(profileId)) ? null : { id: session.id };
  }
  return null;
};

/** A helper's change that was still being made when their help session ended. */
export class HelpEndedError extends Error {}

export const HELP_ENDED_RESPONSE = { error: "This help session has ended.", code: "help_session" } as const;

/**
 * In the transaction that writes a helper's change: throws `HelpEndedError` if
 * the session was stopped since the request was let in, which can be minutes
 * ago when addons had to be fetched first. A stop waits for the write, so
 * nothing lands after one. Does nothing for anyone who isn't helping.
 */
export const assertHelpStillOpen = async (
  tx: Pick<Prisma.TransactionClient, "$queryRaw">,
  request: Pick<FastifyRequest, "helpChangeSessionId">
): Promise<void> => {
  if (!request.helpChangeSessionId) return;
  const open = await tx.$queryRaw<unknown[]>`
    SELECT 1 FROM "HelpSession"
    WHERE id = ${request.helpChangeSessionId}::uuid AND "endedAt" IS NULL AND "expiresAt" > ${new Date()}
    FOR SHARE`;
  if (open.length === 0) throw new HelpEndedError();
};

/** Whether a profile has a PIN. One that doesn't exist answers as if it had. */
export const hasPin = async (profileId: string): Promise<boolean> => {
  const profile = await prisma.profile.findUnique({ where: { id: profileId }, select: { pinHash: true } });
  return !profile || profile.pinHash !== null;
};

/** `/profiles/:id/addons` and the routes under it. */
const isAddonsRoute = (request: FastifyRequest): boolean => {
  const pattern = request.routeOptions?.url ?? "";
  return pattern === "/profiles/:id/addons" || pattern.startsWith("/profiles/:id/addons/");
};

/**
 * The profile whose addons a TV runs for `profileId`: its own, or the main
 * profile's (the account's oldest, slot 1 on a TV) when it is set to use them.
 */
export const findAddonsProfileId = async (profileId: string): Promise<string> => {
  const profile = await prisma.profile.findUnique({
    where: { id: profileId },
    select: { accountId: true, usesPrimaryAddons: true },
  });
  if (!profile?.usesPrimaryAddons) return profileId;
  const primary = await prisma.profile.findFirst({
    where: { accountId: profile.accountId },
    orderBy: [{ createdAt: "asc" }, { id: "asc" }],
    select: { id: true },
  });
  return primary?.id ?? profileId;
};

/** Deletes sessions a day past their hour, reports and all. Run with the other auth clean-up. */
export const sweepOldHelpSessions = async (now: Date = new Date()): Promise<number> => {
  const { count } = await prisma.helpSession.deleteMany({
    where: { expiresAt: { lte: new Date(now.getTime() - HELP_SESSION_RETENTION_MS) } },
  });
  return count;
};

/** The helper changed something: the TV, which asks every few seconds while helped, pulls at once. */
export const markHelpChanged = async (sessionId: string, now: Date = new Date()): Promise<void> => {
  // `updateMany`: a session that ended in the meantime has nothing to tell.
  await prisma.helpSession.updateMany({
    where: { id: sessionId },
    data: { changedAt: now },
  });
};

/** Waits between tries of {@link markHelpChangedReliably}. */
export const HELP_CHANGED_RETRY_DELAYS_MS = [250, 1_000] as const;

/**
 * {@link markHelpChanged} after a helper's write has been saved, tried again on
 * a passing failure: a lost mark leaves the TV with the change saved but
 * unpulled until the next one, as nothing else tells it. It runs after the
 * response, so the waits cost the helper nothing. Throws the last error.
 */
export const markHelpChangedReliably = async (
  sessionId: string,
  wait: (ms: number) => Promise<void> = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
): Promise<void> => {
  for (let attempt = 0; ; attempt++) {
    try {
      await markHelpChanged(sessionId);
      return;
    } catch (error) {
      const delay = HELP_CHANGED_RETRY_DELAYS_MS[attempt];
      if (delay === undefined) throw error;
      await wait(delay);
    }
  }
};
