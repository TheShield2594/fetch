import type { SearchResult } from "../api";
import { getCacheScope } from "./dataCache";
import { storageKeys } from "./cacheKeys";

/**
 * The last few titles whose panel was opened, so the command palette has
 * something to offer before anything is typed (#1295).
 *
 * Kept per profile, like recent searches, and in this browser only. A
 * convenience, so every read and write tolerates storage being unavailable or
 * holding something else, and the palette renders the same without it.
 *
 * A snapshot rather than the whole title: enough to draw the row and open the
 * panel, which loads the rest.
 */
export type RecentTitle = Pick<SearchResult, "imdbId" | "type" | "name" | "year" | "poster">;

const LIMIT = 5;
const key = () => storageKeys.recentTitles(getCacheScope());
const id = (t: Pick<RecentTitle, "type" | "imdbId">) => `${t.type}:${t.imdbId}`;

const isRecentTitle = (t: unknown): t is RecentTitle => {
  if (!t || typeof t !== "object") return false;
  const r = t as Record<string, unknown>;
  return (
    typeof r.imdbId === "string" &&
    (r.type === "movie" || r.type === "series") &&
    typeof r.name === "string" &&
    (r.year === null || typeof r.year === "number") &&
    (r.poster === null || typeof r.poster === "string")
  );
};

export function loadRecentTitles(): RecentTitle[] {
  try {
    const parsed: unknown = JSON.parse(window.localStorage.getItem(key()) ?? "[]");
    return Array.isArray(parsed) ? parsed.filter(isRecentTitle).slice(0, LIMIT) : [];
  } catch {
    return [];
  }
}

/** Puts `item` first, drops an earlier copy of it, and returns the new list. */
export function rememberTitle(item: RecentTitle): RecentTitle[] {
  const entry: RecentTitle = { imdbId: item.imdbId, type: item.type, name: item.name, year: item.year, poster: item.poster };
  const next = [entry, ...loadRecentTitles().filter((t) => id(t) !== id(entry))].slice(0, LIMIT);
  try {
    window.localStorage.setItem(key(), JSON.stringify(next));
  } catch {
    // Private mode or a full quota: the list just isn't remembered.
  }
  return next;
}

export function clearRecentTitles(): void {
  try {
    window.localStorage.removeItem(key());
  } catch {
    // As above.
  }
}

/** What `openTitle` takes, from a snapshot; the panel fills in the rest. */
export const recentTitleResult = (t: RecentTitle): SearchResult => ({
  ...t,
  description: null,
  genres: [],
  rating: null,
  inWatchlist: false,
  lists: [],
});
