/**
 * The watchlist, the collection, and every list the user made.
 */

import { request } from "./client";
import type {
  CatalogList,
  ItemListMembership,
  ListArtChoices,
  ListItemRef,
  ListItemWithMeta,
  ListLink,
  ListLinkProvider,
  ListLinkSyncResult,
  ListLinkTarget,
  ListSortMode,
  ListUses,
  MediaType,
  SmartListRules,
} from "./types";

/**
 * A smart list's create, or an edit of its rules, answers once the server has
 * filled it from TMDB: up to five Discover pages and an IMDb lookup per title,
 * which can outlast the usual 30 s. Timing out early would leave the list made
 * while the dialog says it failed.
 */
export const SMART_LIST_RESOLVE_TIMEOUT_MS = 120_000;

export const listsApi = {
  /**
   * Every list's id, name, kind and count. Only the lists index draws covers,
   * and they cost the server a ranking of every item the profile has, so they
   * come only when asked for; otherwise `covers` is empty.
   */
  getLists(signal?: AbortSignal, options?: { covers?: boolean }) {
    return request<{ lists: CatalogList[] }>(options?.covers ? "/lists" : "/lists?fields=summary", { signal });
  },
  /** A custom list, or with `rules` a smart one (#1277), filled from TMDB before this answers. */
  createList(name: string, description?: string, rules?: SmartListRules) {
    return request<{ list: CatalogList }>("/lists", {
      method: "POST",
      body: JSON.stringify({
        name,
        kind: rules ? "smart" : "custom",
        ...(description ? { description } : {}),
        ...(rules ? { rules } : {}),
      }),
      ...(rules ? { timeoutMs: SMART_LIST_RESOLVE_TIMEOUT_MS } : {}),
    });
  },
  deleteList(listId: string) {
    return request<void>(`/lists/${encodeURIComponent(listId)}`, { method: "DELETE" });
  },
  /** The posters and backgrounds a list's cover and backdrop can be picked from (#1006). */
  getListArt(listId: string, signal?: AbortSignal) {
    return request<ListArtChoices>(`/lists/${encodeURIComponent(listId)}/art`, { signal });
  },
  /** Where else the list shows up, for the delete confirmation to say. */
  getListUses(listId: string, signal?: AbortSignal) {
    return request<ListUses>(`/lists/${encodeURIComponent(listId)}/uses`, { signal });
  },
  /**
   * Any field alone is an edit; an empty description clears it. `coverUrl` and
   * `backdropUrl` are a member title's poster and background, or null for
   * automatic (#1006).
   */
  updateList(
    listId: string,
    changes: {
      name?: string;
      description?: string;
      sortMode?: ListSortMode;
      ranked?: boolean;
      coverUrl?: string | null;
      backdropUrl?: string | null;
      /** A smart list's new rules (#1277); it is filled again before this answers. */
      rules?: SmartListRules;
    }
  ) {
    return request<{ list: CatalogList }>(`/lists/${encodeURIComponent(listId)}`, {
      method: "PATCH",
      body: JSON.stringify(changes),
      ...(changes.rules ? { timeoutMs: SMART_LIST_RESOLVE_TIMEOUT_MS } : {}),
    });
  },
  /**
   * The order of the profile's own lists (#1005): custom list ids in the order
   * they should appear. Any custom list left out sorts after them; the
   * watchlist and the collection always come first and aren't named.
   */
  reorderLists(ids: string[]) {
    return request<void>("/lists/order", { method: "PUT", body: JSON.stringify({ ids }) });
  },
  /**
   * The list's manual order. With `from`, `items` is only the stretch of the
   * current order starting there, rearranged (a move); the rest stays put.
   * With `expected` (#1394), the `listOrderFingerprint` of the order this was
   * based on (that stretch before the move, or the whole order), the server
   * refuses it if the list has been arranged since. Either way a 409 means
   * the list changed underneath and should be reloaded.
   *
   * With `append` (#1394), `items` go to the end of the order in the order
   * given and nothing else moves; titles no longer in the list are skipped.
   */
  reorderList(
    listId: string,
    items: ListItemRef[],
    options: { from?: number; expected?: string; append?: boolean } = {}
  ) {
    const refs = items.map(({ type, imdbId }) => ({ type, imdbId }));
    return request<void>(`/lists/${encodeURIComponent(listId)}/order`, {
      method: "PUT",
      body: JSON.stringify({ items: refs, ...options }),
    });
  },
  /** At most 500 a call. Answers with the titles actually removed; ones already gone are skipped. */
  removeFromListBulk(listId: string, items: ListItemRef[]) {
    return request<{ removed: ListItemRef[] }>(`/lists/${encodeURIComponent(listId)}/items/remove`, {
      method: "POST",
      body: JSON.stringify({ items: items.map(({ type, imdbId }) => ({ type, imdbId })) }),
    });
  },
  /**
   * Several titles into one list (at most 500 a call). Answers with the titles
   * actually added; ones already there are skipped, which leaves them in the
   * list as asked. An item may carry its previous `addedAt` — the timestamp
   * an Undo restores alongside the title (#1001).
   */
  addToListBulk(listId: string, items: { type: MediaType; imdbId: string; title?: string; addedAt?: string }[]) {
    return request<{ added: ListItemRef[] }>(`/lists/${encodeURIComponent(listId)}/items/add`, {
      method: "POST",
      body: JSON.stringify({
        items: items.map(({ type, imdbId, title, addedAt }) => ({
          type,
          imdbId,
          ...(title ? { title } : {}),
          ...(addedAt ? { addedAt } : {}),
        })),
      }),
    });
  },
  /** `addedAt` is the timestamp an Undo puts back with the title (#1001); a fresh add sends none. */
  addToList(listId: string, payload: { type: MediaType; imdbId: string; title: string; addedAt?: string }) {
    const encodedListId = encodeURIComponent(listId);

    return request(`/lists/${encodedListId}/items`, {
      method: "POST",
      body: JSON.stringify(payload)
    });
  },
  /**
   * Every row of every list the profile has, in one request — one row per
   * membership, so a title in two lists arrives twice. The Shelf's library.
   */
  getAllListItems(signal?: AbortSignal) {
    return request<{ items: ListItemWithMeta[] }>("/lists/items", { signal });
  },
  getListItems(listId: string, signal?: AbortSignal) {
    return request<{ items: ListItemWithMeta[] }>(
      `/lists/${encodeURIComponent(listId)}/items`,
      { signal }
    );
  },
  removeFromList(listId: string, item: { type: MediaType; imdbId: string }) {
    const encodedListId = encodeURIComponent(listId);
    const encodedImdbId = encodeURIComponent(item.imdbId);

    return request(`/lists/${encodedListId}/items/${item.type}/${encodedImdbId}`, {
      method: "DELETE"
    });
  },
  getListLinkTargets(provider: ListLinkProvider, signal?: AbortSignal) {
    return request<{ lists: ListLinkTarget[] }>(`/lists/link-targets/${provider}`, { signal });
  },
  /** `remoteId` "new" makes a list on the service named after this one. */
  linkList(listId: string, provider: ListLinkProvider, remoteId: string) {
    return request<{ link: ListLink | null; sync: ListLinkSyncResult }>(
      `/lists/${encodeURIComponent(listId)}/link`,
      // The first merge reads both lists in full and may push many batches.
      { method: "PUT", body: JSON.stringify({ provider, remoteId }), timeoutMs: 120000 }
    );
  },
  unlinkList(listId: string) {
    return request<void>(`/lists/${encodeURIComponent(listId)}/link`, { method: "DELETE" });
  },
  syncListLink(listId: string) {
    return request<{ link: ListLink | null; sync: ListLinkSyncResult }>(
      `/lists/${encodeURIComponent(listId)}/link/sync`,
      { method: "POST", timeoutMs: 120000 }
    );
  },
  /** Shares a list read-only, or replaces its link. `sharePath` is the API path of the shared list. */
  shareList(listId: string) {
    return request<{ sharePath: string | null }>(`/lists/${encodeURIComponent(listId)}/share`, { method: "POST" });
  },
  unshareList(listId: string) {
    return request<void>(`/lists/${encodeURIComponent(listId)}/share`, { method: "DELETE" });
  },
  /** This profile's calendar feed: whether it is on, and the API path of the feed when it is. */
  getCalendarFeed() {
    return request<{ enabled: boolean; path: string | null }>("/calendar/feed");
  },
  /** Turns the feed on, or replaces its address. */
  enableCalendarFeed() {
    return request<{ enabled: boolean; path: string | null }>("/calendar/feed", { method: "POST" });
  },
  disableCalendarFeed() {
    return request<void>("/calendar/feed", { method: "DELETE" });
  },
  getItemLists(imdbId: string) {
    return request<{ lists: ItemListMembership[] }>(`/items/${encodeURIComponent(imdbId)}/lists`);
  },
};
