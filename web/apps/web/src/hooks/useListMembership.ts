import { useCallback, useRef, useState } from "react";
import { api, ApiError, type CatalogList, type ListItemWithMeta, type MediaType } from "../api";
import { getCacheScope, readCache, writeCacheForScope } from "../utils/dataCache";
import type { ShowToast } from "./useToast";
import { userMessage } from "../utils/userMessage";
import { cacheKeys } from "../utils/cacheKeys";
import type { CacheKey } from "../utils/cacheKeys";

/**
 * "Put this title in that list" and "take it out again" — the one
 * implementation of it.
 *
 * There used to be three: Search's quick-add disclosure, the title panel's
 * ListsSection and the Lists page's add dialog, each with its own pending map,
 * its own toast copy and its own idea of what a failed add left behind. They
 * had drifted — Search couldn't take a title back out, the panel said "Added
 * to X" where Search said `Added "Y" to X`, and only one of the three knew
 * that creating a list and adding to it are two calls that can fail apart.
 *
 * The hook doesn't own membership. Each caller already keeps it somewhere of
 * its own (a search result's `lists`, a panel's member IDs, the items of the
 * list on screen), so it hands in `apply`, which is called optimistically and
 * called again with the opposite value if the request fails. What the hook
 * owns is everything around that: the request, the pending flag that stops a
 * double tap sending two, the toast, and an Undo on a removal.
 */

export type ListTitle = { type: MediaType; imdbId: string; name: string };

/** What a list needs to be for this: its ID to call, its name to say. */
export type ListRef = Pick<CatalogList, "id" | "name">;

/**
 * What an Undo of a removal puts back besides the title itself (#1001): the
 * `addedAt` it had, and the list's arrangement when the list was arranged, so
 * the title returns to its place instead of jumping to the top. Both are
 * optional — a caller that has neither to hand (the title panel, the
 * quick-add control) keeps the old behaviour, and an undo without them is
 * still a working undo.
 */
export type RemovalRestore = {
  /** The ISO timestamp the title had when it was removed. */
  addedAt?: string;
  /** The list's items in their arranged order, as `arrangementOf` computed it. */
  arrangement?: ListItemWithMeta[] | null;
};

type Apply = (member: boolean) => void;

const pendingKey = (listId: string, title: Pick<ListTitle, "type" | "imdbId">) =>
  `${listId}:${title.type}:${title.imdbId}`;

// A 409 on an add means the title is already there and a 404 on a removal
// means it is already gone: either way the list ended up where the user asked
// for it to be — another tab or the TV got there first — and saying "failed"
// would be telling them something untrue.
const alreadyThere = (error: unknown, member: boolean) =>
  error instanceof ApiError && error.status === (member ? 409 : 404);

/*
 * The rail's count for a list moves with a membership change the server has
 * confirmed (#1063). Nothing refetches "lists:all" for a rail that never
 * unmounts, so without this its rows keep their old numbers until the Lists
 * page is visited. The write goes through `writeCacheForScope`, so the rail's
 * `useCachedState` hears it the way it hears every other writer.
 *
 * The base is captured *before* the request and the patch is written back
 * only once the change is confirmed, because the api layer drops the key when
 * the write lands — over-invalidate rather than serve stale — so a read made
 * after the `await` would find nothing to build a patch on. A 409/404
 * (already there / already gone) and a failure both never call this: the
 * count the rail is already showing is the true one in both cases, and the
 * cache stays dropped for the next mount to refill.
 *
 * The rail's "Shared with you" rows (#1016) are not patched: the rail asks for
 * them again whenever "lists:shared" is dropped, so the server's count lands
 * there, and a patch from a copy taken before the request could only put an
 * older one back over it.
 */
const RAIL_KEYS = [cacheKeys.listsAll];
type RailBases = [key: CacheKey<CatalogList[]>, before: CatalogList[] | undefined][];
const readRailBases = (): RailBases => RAIL_KEYS.map((key) => [key, readCache<CatalogList[]>(key)]);
const adjustCachedListCount = (bases: RailBases, scope: string, listId: string, delta: number) => {
  for (const [key, before] of bases) {
    if (!before?.some((list) => list.id === listId)) continue;
    writeCacheForScope(
      scope,
      key,
      before.map((list) => (list.id === listId ? { ...list, itemCount: Math.max(0, list.itemCount + delta) } : list))
    );
  }
};

// A list made through a panel joins the rail's rows the same way (#1063),
// filed once it exists and counted at what its two calls left behind — 1 with
// the title in it, 0 when only the list made it. The row is only appended
// when the captured base doesn't already have it, so a list another flow
// filed isn't duplicated or overwritten by this one.
const appendCachedList = (before: CatalogList[] | undefined, scope: string, list: CatalogList) => {
  if (!before || before.some((existing) => existing.id === list.id)) return;
  writeCacheForScope(scope, cacheKeys.listsAll, [...before, list]);
};

export function useListMembership(notify: ShowToast) {
  const [pending, setPending] = useState<Record<string, true>>({});
  // The state above draws the spinner; this is what actually guards, since two
  // taps inside one render would both read the same `pending`.
  const inflight = useRef(new Set<string>());

  /** Adds (`member: true`) or removes the title. Resolves to whether it stuck. */
  const setMembership = useCallback(
    (list: ListRef, title: ListTitle, member: boolean, apply: Apply, options?: { quiet?: boolean; restore?: RemovalRestore }) => {
      // Recursive so that the Undo a removal's toast carries goes through the
      // same path — pending guard, optimistic apply, toast — as the removal.
      // `restore` rides along for the undo (#1001): a removal is the only call
      // that gets one, and only its Undo ever reads it.
      const { restore } = options ?? {};
      const run = async (want: boolean, quiet: boolean): Promise<boolean> => {
        const key = pendingKey(list.id, title);
        if (inflight.current.has(key)) return false;
        inflight.current.add(key);
        setPending((current) => ({ ...current, [key]: true }));
        apply(want);
        // #1063: the base for the count patch has to be taken now — the api
        // layer drops "lists:all" as the write lands, so
        // after the `await` there is nothing left to read. The scope rides
        // with it so a write that lands after a profile switch never files
        // one identity's rows under another's key.
        const railBases = readRailBases();
        const scope = getCacheScope();
        try {
          try {
            if (want) {
              await api.addToList(list.id, {
                type: title.type,
                imdbId: title.imdbId,
                title: title.name,
                ...(restore?.addedAt ? { addedAt: restore.addedAt } : {}),
              });
              // #1063: confirmed add — the rail's count moves with it. A 409
              // never reaches here; it jumps to the catch below, where the
              // count the rail already shows stays as true as it was.
              adjustCachedListCount(railBases, scope, list.id, 1);
              // An undo on an arranged list also puts the title back in its
              // place. Best-effort, like the page's own undo: the title is
              // back either way, and a reorder that fails must not read as
              // an add that failed.
              if (restore?.arrangement) {
                try {
                  await api.reorderList(list.id, restore.arrangement);
                } catch {
                  /* the title is back; only its place was lost */
                }
              }
            } else {
              await api.removeFromList(list.id, { type: title.type, imdbId: title.imdbId });
              // #1063: confirmed removal — the count moves the other way.
              adjustCachedListCount(railBases, scope, list.id, -1);
            }
          } catch (error) {
            if (!alreadyThere(error, want)) throw error;
          }
          if (!quiet) {
            if (want) {
              notify(`Added "${title.name}" to ${list.name}`, "success");
            } else {
              notify(`Removed "${title.name}" from ${list.name}`, "info", {
                action: { label: "Undo", onAction: () => void run(true, false) },
              });
            }
          }
          return true;
        } catch (error) {
          apply(!want);
          const reason = userMessage(error, "unknown error");
          notify(want ? `Couldn't add "${title.name}" (${reason})` : `Couldn't remove "${title.name}" (${reason})`, "error");
          return false;
        } finally {
          inflight.current.delete(key);
          setPending((current) => {
            const next = { ...current };
            delete next[key];
            return next;
          });
        }
      };
      return run(member, options?.quiet ?? false);
    },
    [notify]
  );

  /**
   * Makes a list and puts the title in it. Two calls, and they can fail apart:
   * a list that was created is handed to `onCreated` even when the add into it
   * then fails, so it stays on offer and a retry adds to it rather than making
   * a second one. Resolves to the list, or null if it couldn't be made.
   */
  const createListWithTitle = useCallback(
    async (
      rawName: string,
      title: ListTitle,
      { onCreated, apply }: { onCreated: (list: CatalogList) => void; apply: (listId: string, member: boolean) => void }
    ): Promise<CatalogList | null> => {
      const name = rawName.trim();
      if (!name) return null;
      // #1063: same capture as `setMembership` — both of this flow's writes
      // drop "lists:all" as they land.
      const railLists = readCache<CatalogList[]>(cacheKeys.listsAll);
      const scope = getCacheScope();
      let list: CatalogList;
      try {
        ({ list } = await api.createList(name));
      } catch (error) {
        notify(userMessage(error, "Unable to create list"), "error");
        return null;
      }
      onCreated(list);
      try {
        await api.addToList(list.id, { type: title.type, imdbId: title.imdbId, title: title.name });
      } catch (error) {
        notify(`Created "${list.name}", but couldn't add "${title.name}" (${userMessage(error, "unknown error")})`, "error");
        // #1063: the list exists even though the add failed — the rail gets
        // it, counted at zero.
        appendCachedList(railLists, scope, { ...list, itemCount: 0 });
        return list;
      }
      apply(list.id, true);
      // #1063: filed with the title in it, so the rail shows it at one.
      appendCachedList(railLists, scope, { ...list, itemCount: 1 });
      notify(`Created "${list.name}" and added "${title.name}"`, "success");
      return list;
    },
    [notify]
  );

  const isPending = useCallback(
    (listId: string, title: Pick<ListTitle, "type" | "imdbId">) => Boolean(pending[pendingKey(listId, title)]),
    [pending]
  );

  return { setMembership, createListWithTitle, isPending };
}

export type ListMembership = ReturnType<typeof useListMembership>;
