import type { ListItemWithMeta, SearchResult } from "../api";

// Kept with the Shelf's model rather than here, so the Shelf can name its
// cache without the matcher riding along on the cold start.
export { SHELF_ITEMS_CACHE_KEY } from "../pages/shelf";

/** How many library titles the ⌘K palette shows ahead of the search's own. */
export const LIBRARY_MATCH_LIMIT = 4;

/**
 * Titles from the library whose name holds `query`, for the palette's quick
 * matches (#1208): the search service may not rank a library title for a
 * short prefix ("arr" for Arrival), or answer at all, and these are on hand
 * before it does. Case-insensitive; a match at the start of a word ranks
 * ahead of one inside a word, and otherwise the library's own order holds.
 */
export function libraryMatches(
  items: readonly ListItemWithMeta[] | undefined,
  query: string,
  limit = LIBRARY_MATCH_LIMIT
): SearchResult[] {
  const q = query.trim().toLowerCase();
  if (!q || !items?.length) return [];
  const found = new Map<string, { result: SearchResult; wordStart: boolean }>();
  for (const item of items) {
    const name = item.metadata?.name ?? item.title;
    if (!name) continue;
    const at = name.toLowerCase().indexOf(q);
    if (at < 0) continue;
    const seen = found.get(item.imdbId);
    if (seen) {
      // The same title in another list: one row, in every list it is in.
      if (!seen.result.lists.includes(item.listId)) seen.result.lists.push(item.listId);
      continue;
    }
    const wordStart = name
      .toLowerCase()
      .split(/[^\p{L}\p{N}]+/u)
      .some((word) => word.startsWith(q));
    found.set(item.imdbId, {
      wordStart,
      result: {
        imdbId: item.imdbId,
        type: item.type,
        name,
        year: item.metadata?.year ?? null,
        poster: item.metadata?.poster ?? null,
        description: null,
        genres: item.metadata?.genres ?? [],
        rating: item.metadata?.rating ?? null,
        inWatchlist: false,
        lists: [item.listId],
      },
    });
  }
  const all = [...found.values()];
  return [...all.filter((m) => m.wordStart), ...all.filter((m) => !m.wordStart)].slice(0, limit).map((m) => m.result);
}
