import { getCacheScope } from "./dataCache";
import { storageKeys } from "./cacheKeys";

/**
 * The last few things searched for, so the Search page has something to offer
 * before anything is typed.
 *
 * Kept per profile — a child's searches are not the parent's — and in this
 * browser only. A convenience, so every read and write tolerates storage being
 * unavailable and the page renders the same without it.
 */

const LIMIT = 8;
const key = () => storageKeys.recentSearches(getCacheScope());

export function loadRecentSearches(): string[] {
  try {
    const parsed: unknown = JSON.parse(window.localStorage.getItem(key()) ?? "[]");
    return Array.isArray(parsed) ? parsed.filter((q): q is string => typeof q === "string").slice(0, LIMIT) : [];
  } catch {
    return [];
  }
}

/**
 * Puts `query` first and returns the new list. Drops an earlier copy of it
 * (case-insensitively), and any entry that is a prefix of it.
 *
 * Search runs as you type, so "the", "the ma" and "the matr" each arrived here
 * on the way to "the matrix" and pushed real searches out of the eight slots
 * (#1122). A prefix is a search that was still being typed; and a query that is
 * a prefix of the newest entry is that one being deleted back, not a new search.
 */
export function rememberSearch(query: string): string[] {
  const trimmed = query.trim();
  const current = loadRecentSearches();
  if (!trimmed) return current;
  const lower = trimmed.toLowerCase();
  const newest = current[0]?.toLowerCase();
  if (newest !== undefined && newest !== lower && newest.startsWith(lower)) return current;
  const next = [trimmed, ...current.filter((q) => !lower.startsWith(q.toLowerCase()))].slice(0, LIMIT);
  save(next);
  return next;
}

/** Drops one entry (case-insensitively) and returns the new list. */
export function forgetSearch(query: string): string[] {
  const lower = query.trim().toLowerCase();
  const next = loadRecentSearches().filter((q) => q.toLowerCase() !== lower);
  save(next);
  return next;
}

function save(list: string[]): void {
  try {
    window.localStorage.setItem(key(), JSON.stringify(list));
  } catch {
    // Private mode or a full quota: the list just isn't remembered.
  }
}

export function clearRecentSearches(): void {
  try {
    window.localStorage.removeItem(key());
  } catch {
    // As above.
  }
}
