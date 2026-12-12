import { Prisma, WatchEventType } from "@prisma/client";
import type { FastifyPluginAsync } from "fastify";
import { prisma } from "../lib/prisma.js";
import {
  hasParentalAuthority,
  invalidateProfileCache,
  mayEditProfile,
  PARENTAL_AUTHORITY_RESPONSE,
  resolveProfile,
} from "../lib/profile.js";
import { createProfileForRequest } from "../lib/profile-create.js";
import { batchUpsertWatchEvents, type WatchEventInput } from "../lib/batch-watch-events.js";
import {
  boundedInt,
  isRecord,
  MAX_EPISODE,
  MAX_IMPORT_ROWS,
  MAX_SEASON,
  tooManyRowsMessage,
} from "../lib/import-validation.js";
import { requireProfileId } from "../lib/request-profile.js";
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
} from "../lib/export/account-file.js";
import { parseCsv } from "../lib/export/csv.js";
import {
  EXPORT_VERSION,
  type ExportPayload,
  IMPORT_TRANSACTION_MAX_WAIT_MS,
  IMPORT_TRANSACTION_TIMEOUT_MS,
  normalizeImdbId,
  parseDate,
} from "../lib/export/format.js";
import { buildProfileExport } from "../lib/export/profile-export.js";
import { importIntoProfile, writeProfileImport } from "../lib/export/profile-import.js";

const exportRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  app.get("/export", async (request) => buildProfileExport(requireProfileId(request)));

  // Clears the active profile's watch history (with the progress worked out
  // from it and its resume points) or its ratings, short of deleting the
  // profile. Lists and settings are left alone.
  app.post<{ Body: { history?: unknown; ratings?: unknown } | undefined }>("/data/clear", async (request, reply) => {
    const profileId = requireProfileId(request);
    const body = request.body ?? {};
    const history = body.history === true;
    const ratings = body.ratings === true;
    if (!history && !ratings) return reply.code(400).send({ error: "Choose history, ratings or both" });

    const cleared = await prisma.$transaction(async (tx) => {
      const counts = { watchEvents: 0, seriesProgress: 0, playbackProgress: 0, ratings: 0 };
      if (history) {
        counts.watchEvents = (await tx.watchEvent.deleteMany({ where: { profileId } })).count;
        counts.seriesProgress = (await tx.seriesProgress.deleteMany({ where: { profileId } })).count;
        counts.playbackProgress = (await tx.playbackProgress.deleteMany({ where: { profileId } })).count;
        await tx.checkIn.deleteMany({ where: { profileId } });
      }
      if (ratings) counts.ratings = (await tx.rating.deleteMany({ where: { profileId } })).count;
      return counts;
    });
    return { cleared };
  });

  app.post<{ Body: unknown }>("/import", async (request, reply) => {
    const result = await importIntoProfile(request, requireProfileId(request), request.body);
    if (!result.ok) return reply.code(result.status).send(result.body);
    return reply.code(200).send({ status: "imported", summary: result.summary });
  });

  // Every profile of the account this request can open, one backup each. A
  // PIN profile whose PIN wasn't entered here is left out and named under
  // `skipped`, so the person knows the file isn't the whole account.
  app.get("/export/account", async (request) => {
    const accountId = await accountOf(request);
    const profiles = await findAccountProfiles(accountId);
    const payloads: ExportPayload[] = [];
    const skipped: { name: string }[] = [];
    // One at a time: each export is already ten queries at once. Each is read
    // in one repeatable-read transaction, its PIN checked first, so the
    // backup is of the profile as it was when that check passed: a PIN set
    // since the list above was read keeps the profile out.
    for (const listed of profiles) {
      const read = await prisma.$transaction(
        async (tx) => {
          const profile = await tx.profile.findUnique({ where: { id: listed.id }, select: ACCOUNT_PROFILE_SELECT });
          // Deleted, or moved out of the account, since the list was read.
          if (!profile || !inAccount(accountId, profile)) return null;
          if (!mayEditProfile(request, profile)) return { skipped: profile.name };
          return { payload: await buildProfileExport(profile.id, tx, { kidsRules: true }) };
        },
        {
          isolationLevel: Prisma.TransactionIsolationLevel.RepeatableRead,
          maxWait: IMPORT_TRANSACTION_MAX_WAIT_MS,
          timeout: IMPORT_TRANSACTION_TIMEOUT_MS,
        }
      );
      if (read && "payload" in read) payloads.push(read.payload);
      else if (read) skipped.push({ name: read.skipped });
    }
    return {
      kind: "account",
      version: EXPORT_VERSION,
      exportedAt: new Date().toISOString(),
      profiles: payloads,
      skipped,
    };
  });

  // The review step of the account import: which profile each entry of the
  // file would go into, matched by name, and which it can't. Writes nothing.
  app.post<{ Body: unknown }>("/import/account/preview", async (request, reply) => {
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
  });

  // Restores the entries the review step confirmed, at most
  // `MAX_ACCOUNT_IMPORT_ENTRIES` a request. Each is merged into the profile it
  // was mapped to (nothing there is deleted), or into a profile created for it
  // with the source's kids flag, parental limits and kids rules. Every entry
  // is checked before the first write; each is then written in a transaction
  // of its own, the new profile included, so one that fails leaves no
  // half-made profile and doesn't undo the others. An entry sent with an
  // `importKey` it was already imported under answers with that import.
  app.post<{ Body: unknown }>("/import/account", async (request, reply) => {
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
  });

  app.post<{ Body: { csv?: unknown } | null }>("/import/csv", async (request, reply) => {
    const profileId = requireProfileId(request);
    const body = request.body;
    if (!body || typeof body.csv !== "string" || !body.csv.trim()) {
      return reply.code(400).send({ error: "csv is required" });
    }

    const [headerRow, ...rest] = parseCsv(body.csv);
    if (!headerRow) {
      return reply.code(400).send({ error: "No rows found in CSV" });
    }
    const rows = [headerRow, ...rest];

    const header = headerRow.map((h) => h.trim().toLowerCase());
    const col = (name: string) => header.indexOf(name);
    const imdbIdCol = col("imdbid");
    const typeCol = col("type");
    const seasonCol = col("season");
    const episodeCol = col("episode");
    const watchedAtCol = col("watchedat");

    if (imdbIdCol === -1 || typeCol === -1 || watchedAtCol === -1) {
      return reply.code(400).send({
        error: "CSV header must include at least: imdbId,type,watchedAt (season,episode optional)",
      });
    }

    const dataRows = rows.slice(1);
    if (dataRows.length > MAX_IMPORT_ROWS) {
      return reply.code(413).send({ error: tooManyRowsMessage("CSV rows"), code: "too_many_rows" });
    }

    let imported = 0;
    let skipped = 0;
    const watchEventInputs: WatchEventInput[] = [];

    for (const row of dataRows) {
      if (row.length === 0 || row.every((cell) => cell.trim() === "")) continue;

      const imdbId = normalizeImdbId(row[imdbIdCol]);
      const rawType = row[typeCol]?.trim().toLowerCase();
      const watchedAt = parseDate(row[watchedAtCol]?.trim());

      if (!imdbId || (rawType !== "movie" && rawType !== "episode") || !watchedAt) {
        skipped += 1;
        continue;
      }

      const rawSeason = seasonCol !== -1 ? row[seasonCol]?.trim() : "";
      const rawEpisode = episodeCol !== -1 ? row[episodeCol]?.trim() : "";
      const season = rawSeason ? boundedInt(rawSeason, 0, MAX_SEASON) : null;
      const episode = rawEpisode ? boundedInt(rawEpisode, 0, MAX_EPISODE) : null;
      if ((rawSeason && season === null) || (rawEpisode && episode === null)) {
        skipped += 1;
        continue;
      }

      const type = rawType as WatchEventType;
      const seriesImdbId = type === "episode" ? imdbId : null;

      watchEventInputs.push({ type, imdbId, seriesImdbId, season, episode, watchedAt });
      imported += 1;
    }

    await batchUpsertWatchEvents(profileId, watchEventInputs, request.log);

    return reply.code(200).send({ status: "imported", summary: { imported, skipped } });
  });
};

export default exportRoutes;
