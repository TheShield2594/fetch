import { type ReactNode, useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { useTranslation } from "react-i18next";
import type { CatalogList } from "../api";
import { request } from "../api/client";
import { useCachedState } from "../hooks/useCachedState";
import { isFresh, readCache, subscribe } from "../utils/dataCache";
import { listTint } from "./sidebar-data";
import { cacheKeys } from "../utils/cacheKeys";

/*
 * The rail's "Shared with you" rows (#1016): lists other profiles in the
 * account shared with this one, each with whose it is in its tooltip.
 *
 * Drawn only while the rail is open, since the collapsed rail draws no list
 * rows, so it asks for them only then, and not again while the cache is
 * fresh. The summary has no covers; the Lists page, which shares the key,
 * asks for them again whenever it opens. The rail reads the same key to know
 * which row is current.
 */
export function SharedRailLists({
  openListId,
  rowClassName,
  heading,
}: {
  openListId: string | null;
  rowClassName: string;
  /** The group's label, drawn the way the rail draws its other labels. */
  heading: (text: string) => ReactNode;
}) {
  const { t } = useTranslation();
  const [lists, setLists] = useCachedState<CatalogList[]>(cacheKeys.listsShared, []);
  // A list mutation invalidates the key; the cached rows above keep showing,
  // so ask again rather than wait for the rail to remount. That includes an
  // invalidation while the key is empty because a refetch is still running.
  const [reload, setReload] = useState(0);
  // The request in flight, aborted the moment an invalidation lands: waiting
  // for the effect's cleanup would leave a render's gap in which its older
  // answer could still be cached, and the cache would then look fresh.
  const inFlight = useRef<AbortController | null>(null);
  useEffect(
    () =>
      subscribe(cacheKeys.listsShared, () => {
        if (readCache(cacheKeys.listsShared) !== undefined) return;
        inFlight.current?.abort();
        setReload((n) => n + 1);
      }),
    []
  );
  useEffect(() => {
    if (isFresh(cacheKeys.listsShared)) return;
    const controller = new AbortController();
    inFlight.current = controller;
    // Silent on failure, as the rail's own lists are: an absent group, not an error.
    // The call itself rather than `listMembersApi`, so the rail, which is in
    // the cold start, carries one line of it rather than the whole module.
    void request<{ lists: CatalogList[] }>("/lists/shared?fields=summary", { signal: controller.signal })
      // A later invalidation aborts this request; an answer already on its way
      // may hold the count from before it, so it is dropped.
      .then((res) => {
        if (!controller.signal.aborted) setLists(res.lists);
      })
      .catch(() => {});
    return () => controller.abort();
  }, [setLists, reload]);

  if (lists.length === 0) return null;
  return (
    <>
      {heading(t("shell.sidebar.sharedWithYou"))}
      {lists.map((list) => {
        const isCurrent = openListId === list.id;
        return (
          <Link
            key={list.id}
            to={`/lists?list=${encodeURIComponent(list.id)}`}
            aria-current={isCurrent ? "page" : undefined}
            className={`${rowClassName} ${isCurrent ? "font-medium" : "hover:bg-[var(--surface)]"}`}
            style={{ color: isCurrent ? "var(--text)" : "var(--text-dim)" }}
            // Whose it is: the owner's profile name.
            title={list.owner?.name}
          >
            <span className="flex h-[1.0625rem] w-[1.0625rem] flex-none items-center justify-center">
              <span aria-hidden="true" className="h-2 w-2 rounded-full" style={{ background: listTint(list) }} />
            </span>
            <span className="min-w-0 flex-1 truncate">{list.name}</span>
            <span className="num flex-none" style={{ color: "var(--text-mute)" }}>
              {list.itemCount}
            </span>
          </Link>
        );
      })}
    </>
  );
}
