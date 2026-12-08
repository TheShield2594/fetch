import type { ListItemWithMeta, ListSortMode } from "../api";

/*
 * The ordering a list's items follow. #1001 moved these out of ListsPage so
 * the undo of a single removal can put a title back in its place without the
 * page handing the rules over one by one: itemName is the fallback chain
 * every copy of a title agrees on, sortItems is the page's sort, and
 * arrangementOf is the order an undo restores.
 */

// Metadata rows are backfilled in the background, so an item can arrive without
// one. Fall back to the title captured when it was added before showing the bare
// IMDb ID, which is never what the user is looking for.
export function itemName(item: ListItemWithMeta): string {
  return item.metadata?.name ?? item.title ?? item.imdbId;
}

// The server's own manual order (GET /lists covers use it too): arranged rows by
// position, then the never-arranged ones newest first, ties (an import stamps a
// batch with one time) by type and ID. A move is saved as a stretch of this
// order, so it has to agree with the server's to the row.
const byCodePoint = (a: string, b: string) => (a < b ? -1 : a > b ? 1 : 0);
function compareManual(a: ListItemWithMeta, b: ListItemWithMeta): number {
  const pa = a.position ?? null;
  const pb = b.position ?? null;
  if (pa !== null && pb !== null) return pa - pb;
  if (pa !== null) return -1;
  if (pb !== null) return 1;
  return (
    new Date(b.addedAt).getTime() - new Date(a.addedAt).getTime() ||
    byCodePoint(a.type, b.type) ||
    byCodePoint(a.imdbId, b.imdbId)
  );
}

/**
 * `reversed` flips the key's default direction (name A→Z; year, rating and
 * date added newest or highest first). My order has no direction.
 */
export function sortItems(
  items: readonly ListItemWithMeta[],
  sortBy: ListSortMode,
  reversed = false
): ListItemWithMeta[] {
  if (reversed && sortBy !== "manual") return sortItems(items, sortBy).reverse();
  const sorted = [...items];
  switch (sortBy) {
    case "name":
      return sorted.sort((a, b) => itemName(a).localeCompare(itemName(b)));
    case "year":
      return sorted.sort((a, b) => (b.metadata?.year ?? 0) - (a.metadata?.year ?? 0));
    case "rating":
      return sorted.sort((a, b) => (b.metadata?.rating ?? 0) - (a.metadata?.rating ?? 0));
    case "added":
      return sorted.sort((a, b) => new Date(b.addedAt).getTime() - new Date(a.addedAt).getTime());
    case "manual":
    default:
      return sorted.sort(compareManual);
  }
}

// A list's arrangement, for an undo to put back: re-added titles come back
// with no position, so without this an undone removal would also quietly
// shuffle an arranged list.
export const arrangementOf = (all: readonly ListItemWithMeta[]) =>
  all.some((item) => item.position != null) ? sortItems(all, "manual") : null;
