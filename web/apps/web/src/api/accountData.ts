/**
 * The account-wide export and import (#1324). Kept out of `api.ts`, which
 * every page loads: only Settings → Data, a lazy chunk, uses these.
 */

import { request } from "./client";
import { currentIdentity } from "./runtime";
import type { AccountExportFile, AccountImportMapping, AccountImportPreview, AccountImportResult } from "./types";

/** What the server takes per import request when its preview doesn't say. */
export const DEFAULT_ACCOUNT_IMPORT_BATCH = 50;

export const accountDataApi = {
  exportAccount() {
    return request<AccountExportFile>("/export/account", { timeoutMs: 120000 });
  },
  /** Writes nothing: which profile each entry of `file` would go into. */
  previewAccountImport(file: unknown) {
    return request<AccountImportPreview>("/import/account/preview", {
      method: "POST",
      body: JSON.stringify(file),
      timeoutMs: 60000,
    });
  },
  /** One request: at most the preview's `maxEntriesPerImport` entries. */
  importAccount(file: unknown, mapping: AccountImportMapping[]) {
    return request<AccountImportResult>("/import/account", {
      method: "POST",
      body: JSON.stringify({ file, mapping }),
      timeoutMs: 120000,
    });
  },
};

/**
 * 128 bits of a string as 32 hex digits. Not cryptographic: it tells two
 * files apart, which is all an import key needs. Synchronous and with no
 * `crypto.subtle`, which a server reached over plain HTTP on the home network
 * doesn't have. (cyrb128, public domain.)
 */
function digest(text: string): string {
  let h1 = 1779033703;
  let h2 = 3144134277;
  let h3 = 1013904242;
  let h4 = 2773480762;
  for (let i = 0; i < text.length; i++) {
    const k = text.charCodeAt(i);
    h1 = h2 ^ Math.imul(h1 ^ k, 597399067);
    h2 = h3 ^ Math.imul(h2 ^ k, 2869860233);
    h3 = h4 ^ Math.imul(h3 ^ k, 951274213);
    h4 = h1 ^ Math.imul(h4 ^ k, 2716044179);
  }
  h1 = Math.imul(h3 ^ (h1 >>> 18), 597399067);
  h2 = Math.imul(h4 ^ (h2 >>> 22), 2869860233);
  h3 = Math.imul(h1 ^ (h3 >>> 17), 951274213);
  h4 = Math.imul(h2 ^ (h4 >>> 19), 2716044179);
  h1 ^= h2 ^ h3 ^ h4;
  h2 ^= h1;
  h3 ^= h1;
  h4 ^= h1;
  return [h1, h2, h3, h4].map((h) => (h >>> 0).toString(16).padStart(8, "0")).join("");
}

/** What an account file holds, for `importKeyFor`. */
export function fileDigest(file: unknown): string {
  return digest(JSON.stringify(file) ?? "");
}

/**
 * The `importKey` for one entry of a file going into one target. Made from
 * the file rather than at random, so picking the same file again sends the
 * same keys: an import that timed out may still be running on the server, a
 * fresh preview can't see the profile it is making, and only the key lets
 * the server answer with that import instead of making the profile twice.
 */
export function importKeyFor(fileDigest: string, entryIndex: number, target: string): string {
  return digest(`${fileDigest}:${entryIndex}:${target}`);
}

/**
 * Imports `mapping` in requests of at most `batchSize` entries, one after
 * another, and joins their results. A request that fails stops the rest and
 * throws; every entry carries its `importKey`, so importing again answers the
 * entries that already went in (in an earlier batch, or in one the browser
 * stopped waiting for) with what they came to, rather than making them twice.
 */
export async function importAccountInBatches(
  file: unknown,
  mapping: AccountImportMapping[],
  batchSize: number = DEFAULT_ACCOUNT_IMPORT_BATCH
): Promise<AccountImportResult> {
  const size = Math.max(1, batchSize);
  const profiles: AccountImportResult["profiles"] = [];
  // Each request goes as whoever is signed in when it is sent. A sign-out or a
  // switch while an earlier batch runs would send the rest as someone else,
  // making their profiles from this file, so the rest stop there instead.
  const identity = currentIdentity();
  for (let start = 0; start < mapping.length; start += size) {
    if (currentIdentity() !== identity) {
      throw new Error("The profile changed while importing, so the rest of the file wasn't sent.");
    }
    const result = await accountDataApi.importAccount(file, mapping.slice(start, start + size));
    profiles.push(...result.profiles);
  }
  return { status: "imported", profiles };
}

/** Downloads `payload` as a pretty-printed JSON file. */
export function downloadJson(payload: unknown, fileName: string): void {
  const blob = new Blob([JSON.stringify(payload, null, 2)], { type: "application/json" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = fileName;
  a.click();
  URL.revokeObjectURL(url);
}

/**
 * Downloads every profile this browser can open as
 * `fetch-export-account-<date>.json`, and resolves to the names of the PIN
 * profiles left out of it.
 */
export async function downloadAccountExport(): Promise<{ exported: number; skipped: string[] }> {
  const file = await accountDataApi.exportAccount();
  downloadJson(file, `fetch-export-account-${new Date().toISOString().slice(0, 10)}.json`);
  return { exported: file.profiles.length, skipped: file.skipped.map((entry) => entry.name) };
}
