/** The account file (#1436): reading its entries and matching them to the account's profiles. */

import type { FastifyRequest } from "fastify";
import { prisma } from "../prisma.js";
import { mayEditProfile } from "../profile.js";
import { accountScope } from "../request-auth.js";
import { findAdminAccountId } from "../sessions.js";
import { type KidsRulesWrite } from "../kids-rules.js";
import { isRecord } from "../import-validation.js";
import { EXPORT_VERSION, IMPORTABLE_VERSIONS, isString } from "./format.js";
import { type ImportRefusal, type ImportSummary, type PreparedImport, prepareProfileImport } from "./profile-import.js";

/**
 * The most profiles one account file may carry. Profiles aren't capped per
 * account, so this is far above any real household; it only stops a hand-made
 * file from making the review step read an unbounded number of entries.
 */
const MAX_ACCOUNT_FILE_PROFILES = 1000;

/**
 * The most entries one `POST /import/account` writes, each in a transaction of
 * its own. A larger file is reviewed whole and restored in batches of this
 * many (the website sends them one after another).
 */
export const MAX_ACCOUNT_IMPORT_ENTRIES = 50;

export const ACCOUNT_PROFILE_SELECT = { id: true, name: true, pinHash: true, isKidsProfile: true, accountId: true } as const;
export type AccountProfile = {
  id: string;
  name: string;
  pinHash: string | null;
  isKidsProfile: boolean;
  accountId: string | null;
};

/**
 * The account the account export and import work on. `API_TOKEN` acts for
 * the admin's account, where `POST /profiles` puts the profiles it makes;
 * null only before any account exists, when every profile is the operator's.
 */
export const accountOf = async (request: FastifyRequest): Promise<string | null> =>
  accountScope(request) ?? (await findAdminAccountId());

/** The account's profiles, oldest first. */
export const findAccountProfiles = (accountId: string | null): Promise<AccountProfile[]> =>
  prisma.profile.findMany({
    where: accountId ? { accountId } : {},
    orderBy: { createdAt: "asc" },
    select: ACCOUNT_PROFILE_SELECT,
  });

export const inAccount = (accountId: string | null, profile: { accountId: string | null }) =>
  !accountId || profile.accountId === accountId;

/** One profile's backup inside a file, as the account import reads it. */
type AccountEntry = { payload: unknown; name: string };

/**
 * An entry read and checked, once, by the preview and the import alike: the
 * kids flag the review shows is the one the created profile gets, and an
 * entry whose settings can't be read is refused rather than restored without
 * its limits.
 */
export type ReadEntry =
  | { ok: true; entry: AccountEntry; prepared: PreparedImport; isKidsProfile: boolean }
  | { ok: false; entry: AccountEntry; refusal: ImportRefusal; isKidsProfile: false };

const entryOf = (payload: unknown): AccountEntry => {
  const profile = isRecord(payload) && isRecord(payload.profile) ? payload.profile : null;
  const name = profile && isString(profile.name) ? profile.name.trim() : "Imported profile";
  return { payload, name };
};

export const readEntry = (entry: AccountEntry): ReadEntry => {
  const read = prepareProfileImport(entry.payload);
  if (!read.ok) return { ok: false, entry, refusal: read, isKidsProfile: false };
  const problem = read.prepared.settingsProblem;
  if (problem) {
    return {
      ok: false,
      entry,
      refusal: {
        ok: false,
        status: 400,
        body: { error: `This profile's settings can't be read: ${problem}`, code: "invalid_settings" },
      },
      isKidsProfile: false,
    };
  }
  return { ok: true, entry, prepared: read.prepared, isKidsProfile: read.prepared.settingsData.isKidsProfile === true };
};

/**
 * The entries of an account file, or of a single-profile file read as one
 * entry, so the account import takes either.
 */
export const readAccountFile = (
  file: unknown
): ImportRefusal | { ok: true; kind: "account" | "profile"; entries: AccountEntry[]; skipped: string[] } => {
  if (isRecord(file) && file.kind === "account") {
    if (!Array.isArray(file.profiles)) {
      return { ok: false, status: 400, body: { error: "An account export lists its profiles under `profiles`" } };
    }
    if (file.profiles.length > MAX_ACCOUNT_FILE_PROFILES) {
      return {
        ok: false,
        status: 413,
        body: { error: `An account export can hold at most ${MAX_ACCOUNT_FILE_PROFILES} profiles`, code: "too_many_rows" },
      };
    }
    const skipped = Array.isArray(file.skipped)
      ? file.skipped.flatMap((entry: unknown) => (isRecord(entry) && isString(entry.name) ? [entry.name.trim()] : []))
      : [];
    return { ok: true, kind: "account", entries: file.profiles.map(entryOf), skipped };
  }
  if (isRecord(file) && IMPORTABLE_VERSIONS.includes(file.version)) {
    return { ok: true, kind: "profile", entries: [entryOf(file)], skipped: [] };
  }
  return {
    ok: false,
    status: 400,
    body: { error: `Expected an account export, or a profile export with version 1 or ${EXPORT_VERSION}` },
  };
};

/** Why an entry can't go into `target`, or null when it can. */
export type TargetBlock = "kids_target" | "pin_locked";

export const targetBlock = (
  request: FastifyRequest,
  entry: { isKidsProfile: boolean },
  target: Pick<AccountProfile, "id" | "pinHash" | "isKidsProfile">
): TargetBlock | null => {
  // A grown-up's lists and history don't belong in a kids profile.
  if (target.isKidsProfile && !entry.isKidsProfile) return "kids_target";
  if (!mayEditProfile(request, target)) return "pin_locked";
  return null;
};

export const TARGET_BLOCK_MESSAGES: Record<TargetBlock, string> = {
  kids_target: "A kids profile can only receive data from a kids profile's export",
  pin_locked: "Enter this profile's PIN before importing into it",
};

const sameName = (a: string, b: string) => a.trim().toLocaleLowerCase() === b.trim().toLocaleLowerCase();

/**
 * Which profile each entry goes into by default: the one profile of the same
 * name, ignoring case. An entry two profiles could take (`Alex` and `alex`),
 * or whose one candidate another entry of the file also names, gets none and
 * is marked ambiguous, so the person picks rather than two libraries landing
 * in one profile.
 */
export const matchEntries = (
  entries: AccountEntry[],
  profiles: AccountProfile[]
): { match: AccountProfile | null; ambiguous: boolean }[] => {
  const candidates = entries.map((entry) => profiles.filter((profile) => sameName(profile.name, entry.name)));
  const claims = new Map<string, number>();
  for (const found of candidates) {
    if (found.length === 1) claims.set(found[0]!.id, (claims.get(found[0]!.id) ?? 0) + 1);
  }
  return candidates.map((found) =>
    found.length === 1 && claims.get(found[0]!.id) === 1
      ? { match: found[0]!, ambiguous: false }
      : { match: null, ambiguous: found.length > 0 }
  );
};

/**
 * The account import's retry guard. The website names each entry it sends
 * with a key of its own making, kept across retries of the same review. The
 * key is claimed in the entry's transaction and, once the entry is written,
 * holds what it came to, so a retry (after a timeout the server outlived, say)
 * is answered with that outcome instead of creating the profile again. Kept a
 * day, which outlasts any review left open.
 */
export const IMPORT_KEY_PATTERN = /^[A-Za-z0-9_-]{8,64}$/;
export const IMPORT_KEY_PREFIX = "account-import:";
export const IMPORT_KEY_RETENTION_MS = 24 * 60 * 60_000;

export const importKeyOf = (accountId: string | null, key: string) => `${IMPORT_KEY_PREFIX}${accountId ?? "operator"}:${key}`;

export type ImportedEntry = { profileId: string; profileName: string; created: boolean; summary: ImportSummary };

export const readImportedEntry = (value: string | undefined): ImportedEntry | null => {
  if (!value) return null;
  try {
    const parsed: unknown = JSON.parse(value);
    if (
      isRecord(parsed) &&
      typeof parsed.profileId === "string" &&
      typeof parsed.profileName === "string" &&
      typeof parsed.created === "boolean" &&
      isRecord(parsed.summary)
    ) {
      return parsed as ImportedEntry;
    }
  } catch {
    // Not one of ours; treated as unknown below.
  }
  return null;
};

/** Thrown inside an entry's transaction to roll it back and report the entry as refused. */
export class EntryRefused extends Error {
  constructor(readonly body: { error: string; code?: string }) {
    super(body.error);
  }
}

/** A file's kids rules as `parseProfileAttributes` reads them back, for `createProfileForRequest`. */
export const kidsRulesBody = (write: KidsRulesWrite) => ({
  ...write.patch,
  ...(write.changedAt ? { updatedAt: write.changedAt.toISOString() } : {}),
});
