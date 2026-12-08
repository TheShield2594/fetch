/**
 * The account-wide export and import (#1324). Kept out of `api.ts`, which
 * every page loads: only Settings → Data, a lazy chunk, uses these.
 */

import { request } from "./client";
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
 * A key naming one entry of one review, for `importKey`. From
 * `getRandomValues`, which (unlike `randomUUID`) a server reached over plain
 * HTTP on the home network still has.
 */
export function newImportKey(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  return Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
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
  for (let start = 0; start < mapping.length; start += size) {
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
