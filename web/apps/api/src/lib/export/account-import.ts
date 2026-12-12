/** The account import (#1436): its review step, and the import of the entries that step confirmed. */

import type { FastifyReply, FastifyRequest } from "fastify";
import { prisma } from "../prisma.js";
import {
  hasParentalAuthority,
  invalidateProfileCache,
  mayEditProfile,
  PARENTAL_AUTHORITY_RESPONSE,
} from "../profile.js";
import { createProfileForRequest } from "../profile-create.js";
import { isRecord } from "../import-validation.js";
import {
  ACCOUNT_PROFILE_SELECT,
  type AccountProfile,
  EntryRefused,
  IMPORT_KEY_PATTERN,
  IMPORT_KEY_PREFIX,
  IMPORT_KEY_RETENTION_MS,
  type ImportedEntry,
  MAX_ACCOUNT_IMPORT_ENTRIES,
  type ReadEntry,
  TARGET_BLOCK_MESSAGES,
  type TargetBlock,
  accountOf,
  findAccountProfiles,
  importKeyOf,
  inAccount,
  kidsRulesBody,
  matchEntries,
  readAccountFile,
  readEntry,
  readImportedEntry,
  targetBlock,
} from "./account-file.js";
import { IMPORT_TRANSACTION_MAX_WAIT_MS, IMPORT_TRANSACTION_TIMEOUT_MS } from "./format.js";
import { writeProfileImport } from "./profile-import.js";

// The review step of the account import: which profile each entry of the
// file would go into, matched by name, and which it can't. Writes nothing.
export async function previewAccountImport(request: FastifyRequest<{ Body: unknown }>, reply: FastifyReply) {
  const read = readAccountFile(request.body);
  if (!read.ok) return reply.code(read.status).send(read.body);

  const profiles = await findAccountProfiles(await accountOf(request));
  const canCreateProfiles = await hasParentalAuthority(request);
  const matches = matchEntries(read.entries, profiles);
  const entries = read.entries.map((raw, index) => {
    const entry = readEntry(raw);
    const { match, ambiguous } = matches[index]!;
    const blocked: TargetBlock | "unreadable" | "parental_authority" | "ambiguous" | null = !entry.ok
      ? "unreadable"
      : ambiguous
        ? "ambiguous"
        : match
          ? targetBlock(request, entry, match)
          : canCreateProfiles
            ? null
            : "parental_authority";
    return {
      index,
      name: raw.name,
      isKidsProfile: entry.isKidsProfile,
      // null: no profile of that name, so one will be created; or more
      // than one could take it ("ambiguous"), so the person picks.
      match: match ? { id: match.id, name: match.name } : null,
      blocked,
      ...(!entry.ok ? { error: entry.refusal.body.error } : {}),
    };
  });

  return {
    kind: read.kind,
    entries,
    skipped: read.skipped,
    canCreateProfiles,
    // The most entries one import request takes: a larger file goes in batches.
    maxEntriesPerImport: MAX_ACCOUNT_IMPORT_ENTRIES,
    // For picking another target: each with what would stop an entry going in.
    profiles: profiles.map((profile) => ({
      id: profile.id,
      name: profile.name,
      isKidsProfile: profile.isKidsProfile,
      locked: !mayEditProfile(request, profile),
    })),
  };
}

// Restores the entries the review step confirmed, at most
// `MAX_ACCOUNT_IMPORT_ENTRIES` a request. Each is merged into the profile it
// was mapped to (nothing there is deleted), or into a profile created for it
// with the source's kids flag, parental limits and kids rules. Every entry
// is checked before the first write; each is then written in a transaction
// of its own, the new profile included, so one that fails leaves no
// half-made profile and doesn't undo the others. An entry sent with an
// `importKey` it was already imported under answers with that import.
export async function importAccount(request: FastifyRequest<{ Body: unknown }>, reply: FastifyReply) {
  const body = isRecord(request.body) ? request.body : null;
  const read = readAccountFile(body?.file);
  if (!read.ok) return reply.code(read.status).send(read.body);
  if (!Array.isArray(body?.mapping) || body.mapping.length === 0) {
    return reply.code(400).send({ error: "mapping must list at least one entry and its target" });
  }
  if (body.mapping.length > MAX_ACCOUNT_IMPORT_ENTRIES) {
    return reply.code(413).send({
      error: `Import at most ${MAX_ACCOUNT_IMPORT_ENTRIES} profiles at a time`,
      code: "too_many_entries",
    });
  }

  const accountId = await accountOf(request);
  const profiles = await findAccountProfiles(accountId);
  const seen = new Set<number>();
  const seenKeys = new Set<string>();
  type Planned = {
    entryIndex: number;
    name: string;
    entry: ReadEntry & { ok: true };
    target: AccountProfile | "new";
    importKey: string | null;
  };
  const plan: Planned[] = [];
  for (const raw of body.mapping as unknown[]) {
    const entryIndex = isRecord(raw) ? raw.entryIndex : undefined;
    const targetProfileId = isRecord(raw) ? raw.targetProfileId : undefined;
    const rawKey = isRecord(raw) ? raw.importKey : undefined;
    if (typeof entryIndex !== "number" || !Number.isInteger(entryIndex) || entryIndex < 0 || entryIndex >= read.entries.length) {
      return reply.code(400).send({ error: "Each mapping needs the entryIndex of an entry in the file" });
    }
    if (seen.has(entryIndex)) return reply.code(400).send({ error: "Each entry can be mapped once", entryIndex });
    seen.add(entryIndex);
    if (rawKey !== undefined && (typeof rawKey !== "string" || !IMPORT_KEY_PATTERN.test(rawKey) || seenKeys.has(rawKey))) {
      return reply
        .code(400)
        .send({ error: "importKey must be 8 to 64 letters, digits, - or _, and each entry's own", entryIndex });
    }
    if (typeof rawKey === "string") seenKeys.add(rawKey);
    const importKey = typeof rawKey === "string" ? importKeyOf(accountId, rawKey) : null;

    const entry = readEntry(read.entries[entryIndex]!);
    if (!entry.ok) return reply.code(entry.refusal.status).send({ ...entry.refusal.body, entryIndex });

    if (targetProfileId === "new") {
      plan.push({ entryIndex, name: entry.entry.name, entry, target: "new", importKey });
      continue;
    }
    const target = typeof targetProfileId === "string" ? profiles.find((profile) => profile.id === targetProfileId) : undefined;
    // Another account's profile answers as a missing one does.
    if (!target) return reply.code(404).send({ error: "Profile not found", entryIndex });
    const blocked = targetBlock(request, entry, target);
    if (blocked) {
      return reply
        .code(blocked === "pin_locked" ? 403 : 409)
        .send({ error: TARGET_BLOCK_MESSAGES[blocked], code: blocked, entryIndex });
    }
    plan.push({ entryIndex, name: entry.entry.name, entry, target, importKey });
  }
  if (plan.some((item) => item.target === "new") && !(await hasParentalAuthority(request))) {
    return reply.code(403).send(PARENTAL_AUTHORITY_RESPONSE);
  }

  // Keys from imports older than any review still open.
  if (plan.some((item) => item.importKey)) {
    await prisma.kV.deleteMany({
      where: { key: { startsWith: IMPORT_KEY_PREFIX }, updatedAt: { lt: new Date(Date.now() - IMPORT_KEY_RETENTION_MS) } },
    });
  }

  const results: unknown[] = [];
  let createdAny = false;
  for (const item of plan) {
    try {
      const outcome = await prisma.$transaction(
        async (tx): Promise<{ done: ImportedEntry; replayed: boolean }> => {
          if (item.importKey) {
            // A second request with the same key waits here until the
            // first's transaction ends, then finds what it wrote.
            const claimed = await tx.kV.createMany({
              data: [{ key: item.importKey, value: "", updatedAt: new Date() }],
              skipDuplicates: true,
            });
            if (claimed.count === 0) {
              // Locked until this entry commits, so two requests that both
              // find the key's profile gone don't both import it again.
              await tx.$executeRaw`SELECT key FROM "KV" WHERE key = ${item.importKey} FOR UPDATE`;
              const row = await tx.kV.findUnique({ where: { key: item.importKey } });
              const done = readImportedEntry(row?.value);
              if (!done) throw new Error("An account import key holds no outcome");
              const went = await tx.profile.findUnique({ where: { id: done.profileId }, select: { accountId: true } });
              if (went && inAccount(accountId, went)) return { done, replayed: true };
              // The profile it went into was deleted since: import it afresh
              // under the same key, which takes the new outcome below.
            }
          }

          let target: { id: string; name: string };
          if (item.target === "new") {
            // POST /profiles' rules, with the source's appearance, kids flag,
            // parental limits and kids rules; a PIN never travels in a backup.
            const { settingsData, kidsRules } = item.entry.prepared;
            const made = await createProfileForRequest(
              request,
              { ...settingsData, ...(kidsRules ? { kidsRules: kidsRulesBody(kidsRules) } : {}), name: item.name },
              tx
            );
            if (!made.ok) throw new EntryRefused(made.body);
            target = made.profile;
          } else {
            // Checked again on the row as it is now, locked until this entry
            // commits: an earlier entry's import may have taken long enough
            // for the profile to gain a PIN, turn kids or leave the account.
            await tx.$executeRaw`SELECT id FROM "Profile" WHERE id = ${item.target.id}::uuid FOR NO KEY UPDATE`;
            const current = await tx.profile.findUnique({ where: { id: item.target.id }, select: ACCOUNT_PROFILE_SELECT });
            if (!current || !inAccount(accountId, current)) {
              throw new EntryRefused({ error: "Profile not found", code: "profile_not_found" });
            }
            const blocked = targetBlock(request, item.entry, current);
            if (blocked) throw new EntryRefused({ error: TARGET_BLOCK_MESSAGES[blocked], code: blocked });
            target = current;
          }
          const written = await writeProfileImport(request, target.id, item.entry.prepared, tx, { restoreSettings: false });
          const done: ImportedEntry = {
            profileId: target.id,
            profileName: target.name,
            created: item.target === "new",
            summary: written.summary,
          };
          if (item.importKey) {
            await tx.kV.update({ where: { key: item.importKey }, data: { value: JSON.stringify(done) } });
          }
          return { done, replayed: false };
        },
        { maxWait: IMPORT_TRANSACTION_MAX_WAIT_MS, timeout: IMPORT_TRANSACTION_TIMEOUT_MS }
      );
      createdAny ||= outcome.done.created;
      results.push({
        entryIndex: item.entryIndex,
        name: item.name,
        status: "imported",
        ...outcome.done,
        ...(outcome.replayed ? { alreadyImported: true } : {}),
      });
    } catch (error) {
      if (error instanceof EntryRefused) {
        results.push({ entryIndex: item.entryIndex, name: item.name, status: "failed", ...error.body });
        continue;
      }
      request.log.error({ err: error, entryIndex: item.entryIndex }, "Account import entry failed and was rolled back");
      results.push({
        entryIndex: item.entryIndex,
        name: item.name,
        status: "failed",
        error: "This profile's import failed, so nothing from it was saved. Try again in a moment.",
        code: "import_failed",
      });
    }
  }

  // Only once committed, as for a single import.
  if (createdAny) invalidateProfileCache();

  return reply.code(200).send({ status: "imported", profiles: results });
}
