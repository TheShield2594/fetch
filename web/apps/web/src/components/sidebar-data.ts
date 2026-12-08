import type { CatalogList } from "../api";
import { i18n } from "../i18n";

/*
 * What the rail shows besides routes.
 *
 * A source list on the platform is not a menu of pages — it is the app's own
 * contents in the chrome: your lists by name with how many are in each. (Not
 * the sources: how the household's plumbing is doing is one dot on Settings,
 * not a section of every page.)
 *
 * The choices live here rather than in the markup because they are facts about
 * the data, not about the layout: which colour a list gets is worth asserting
 * in a test.
 */

/**
 * The dot beside a list name.
 *
 * Identity, not status — it says *which list*, the way a calendar's colour
 * does, so it comes from the system tint palette rather than from the
 * --status-* trio, which means "working or not" and must not be borrowed for
 * something that is neither.
 */
/*
 * Green and blue are deliberately absent: they are the watchlist's and the
 * collection's, and a custom list that drew one of them would be claiming to be
 * a built-in. Orange is the app's accent and red is what a fault looks like, so
 * neither is a list's identity either. What's left is five that can't be
 * mistaken for anything.
 */
// Non-empty by type, so the modulo below has something to fall back to.
export const LIST_TINTS: [string, ...string[]] = [
  "var(--tint-purple)",
  "var(--tint-pink)",
  "var(--tint-indigo)",
  "var(--tint-cyan)",
  "var(--tint-teal)",
] as const;

/**
 * A list's colour: fixed for the two lists every profile has, hashed for the
 * rest.
 *
 * The watchlist and the collection are the same two things on every install and
 * are worth being recognisable across them. A custom list has no colour in the
 * schema, so its dot is derived from its id — which means it is stable across
 * sessions, devices and renames, and two lists are unlikely to collide. Hashing
 * the *id* rather than the name is the whole point: a renamed list keeps its
 * dot, because it is the same list.
 *
 * Same hash as `titleTint` in carousel-utils, for the same reason: a stable
 * pick out of a small palette, with no state to store.
 */
export function listTint(list: CatalogList): string {
  if (list.kind === "watchlist") return "var(--tint-green)";
  if (list.kind === "collection") return "var(--tint-blue)";
  let hash = 0;
  for (let i = 0; i < list.id.length; i++) hash = (hash * 31 + list.id.charCodeAt(i)) | 0;
  return LIST_TINTS[Math.abs(hash) % LIST_TINTS.length] ?? LIST_TINTS[0];
}

/**
 * The rail's list order, and the Lists index's: the watchlist, the collection,
 * then every custom list in the order the server gives them (#1005).
 *
 * The server's order is the one the user arranged on the Lists index (custom
 * lists never arranged follow, oldest first), so the rail and the index agree.
 * The two built-in lists lead regardless: they are the ones a reader is
 * looking for, and the arranged order is only ever of the custom ones.
 * `Array.prototype.sort` is stable, so lists of one kind keep their order.
 */
const KIND_RANK: Record<CatalogList["kind"], number> = { watchlist: 0, collection: 1, custom: 2, smart: 2 };

export function orderListsForRail<T extends Pick<CatalogList, "kind">>(lists: readonly T[]): T[] {
  return [...lists].sort((a, b) => KIND_RANK[a.kind] - KIND_RANK[b.kind]);
}

/**
 * Whether a list gets a row at all, on the rail and on the Lists index (#991).
 *
 * The collection is the one list nobody makes or edits: a Trakt import of owned
 * titles fills it, and while it is empty there is nothing on it to show or do —
 * its row was "Collection 0" pointing at a page of nothing. Every other list
 * shows whatever its count, because the watchlist is where adding lands and a
 * custom list is something its owner knows they made. A link straight to the
 * empty collection still opens it; this only rules out the rows that browse.
 *
 * One helper because the two surfaces had drifted already: the index hid it
 * and the rail didn't.
 */
export function isShownList(list: Pick<CatalogList, "kind" | "itemCount">): boolean {
  return !(list.kind === "collection" && list.itemCount === 0);
}

/**
 * What a list is called on screen (#991). The built-in collection's default
 * name says the *kind* of row it is — a word that also names TV Home folders
 * and TMDB franchises — while what it holds is everything marked owned, so
 * under its default name it is called that. A renamed name is the owner's own
 * words and shows as is; stored names are not migrated.
 */
export function listDisplayName(list: Pick<CatalogList, "name" | "kind">): string {
  return list.kind === "collection" && list.name === "Collection" ? i18n.t("shell.lists.owned") : list.name;
}

/**
 * Whether titles can be put in or taken out of a list by hand. A smart list
 * (#1277) fills itself from its rules, so it is never offered as a target for
 * Add to list, Move to… or a chip's remove.
 */
export function takesTitles(list: Pick<CatalogList, "kind">): boolean {
  return list.kind !== "smart";
}

/** The lists a profile made itself, custom or smart: arranged on the Lists index (#1005). */
export function isOwnList(list: Pick<CatalogList, "kind">): boolean {
  return list.kind === "custom" || list.kind === "smart";
}
