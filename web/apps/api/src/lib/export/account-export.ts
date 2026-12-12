/** GET /export/account (#1436): one backup per profile the request can open, each read as it stood when its PIN check passed. */

import { Prisma } from "@prisma/client";
import type { FastifyRequest } from "fastify";
import { prisma } from "../prisma.js";
import { mayEditProfile } from "../profile.js";
import { ACCOUNT_PROFILE_SELECT, accountOf, findAccountProfiles, inAccount } from "./account-file.js";
import {
  EXPORT_VERSION,
  type ExportPayload,
  IMPORT_TRANSACTION_MAX_WAIT_MS,
  IMPORT_TRANSACTION_TIMEOUT_MS,
} from "./format.js";
import { buildProfileExport } from "./profile-export.js";

// Every profile of the account this request can open, one backup each. A
// PIN profile whose PIN wasn't entered here is left out and named under
// `skipped`, so the person knows the file isn't the whole account.
export async function exportAccount(request: FastifyRequest) {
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
}
