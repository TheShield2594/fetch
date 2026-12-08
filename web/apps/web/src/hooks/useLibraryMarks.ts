import { useCallback, useEffect, useMemo } from "react";
import { api, type CatalogList, runtimeConfig, type TrendingMeta } from "../api";
import type { DiscoveryCardState } from "../components/discover/DiscoveryCard";
import { useOnTitleClose } from "../components/media-detail/titlePanel";
import { getCacheScope } from "../utils/dataCache";
import { useCachedState } from "./useCachedState";
import { useListMembership } from "./useListMembership";
import { useToast } from "./useToast";

type ListMembershipState = { lists: CatalogList[]; members: Record<string, string[]> };

/**
 * The watched ticks and list marks Discover's cards carry, for a page that
 * shows Discover cards outside Discover — the person page (#1301).
 *
 * Read from the same cache entries Discover fills ("dash:watched-titles" and
 * "lists:discover-membership"), so a visit straight from Discover paints its
 * marks in the first frame and the two pages never disagree about a title.
 * Read again on mount and whenever the title panel closes after a write.
 */
export function useLibraryMarks(onOpen: (item: TrendingMeta) => void): { cardState: (item: TrendingMeta) => DiscoveryCardState } {
  const { showToast } = useToast();
  const membership = useListMembership(showToast);
  const [watchedTitles, setWatchedTitles] = useCachedState<string[]>("dash:watched-titles", []);
  const [listState, setListState] = useCachedState<ListMembershipState | null>("lists:discover-membership", null);

  const loadWatched = useCallback(
    async (signal?: AbortSignal) => {
      const scope = getCacheScope();
      try {
        const { movies, series } = await api.getWatchedTitles(signal);
        if (signal?.aborted || scope !== getCacheScope()) return;
        setWatchedTitles([...movies, ...series]);
      } catch {
        /* the cards go without ticks */
      }
    },
    [setWatchedTitles]
  );
  const loadLists = useCallback(
    async (signal?: AbortSignal) => {
      const scope = getCacheScope();
      try {
        const [{ lists }, { items }] = await Promise.all([api.getLists(signal), api.getAllListItems(signal)]);
        if (signal?.aborted || scope !== getCacheScope()) return;
        const members: Record<string, string[]> = {};
        for (const row of items) (members[`${row.type}:${row.imdbId}`] ??= []).push(row.listId);
        setListState({ lists, members });
      } catch {
        /* the cards go without list marks */
      }
    },
    [setListState]
  );

  const profileId = runtimeConfig.getProfileId();
  useEffect(() => {
    const controller = new AbortController();
    void loadWatched(controller.signal);
    void loadLists(controller.signal);
    return () => controller.abort();
  }, [profileId, loadWatched, loadLists]);

  useOnTitleClose(({ wrote }) => {
    if (!wrote) return;
    void loadWatched();
    void loadLists();
  });

  const watched = useMemo(() => new Set(watchedTitles), [watchedTitles]);

  const setMember = useCallback(
    (key: string, listId: string, member: boolean) =>
      setListState((prev) => {
        if (!prev) return prev;
        const current = prev.members[key] ?? [];
        if (current.includes(listId) === member) return prev;
        return {
          ...prev,
          members: { ...prev.members, [key]: member ? [...current, listId] : current.filter((id) => id !== listId) },
        };
      }),
    [setListState]
  );

  const cardState = useCallback(
    (item: TrendingMeta): DiscoveryCardState => {
      const type = item.type === "series" ? "series" : "movie";
      const key = `${type}:${item.id}`;
      const lists = listState?.lists ?? null;
      const memberIds = listState?.members[key] ?? [];
      const watchlist = lists?.find((l) => l.kind === "watchlist") ?? null;
      const title = { type, imdbId: item.id, name: item.name } as const;
      const isWatched = watched.has(item.id);
      return {
        watched: isWatched,
        inLists: lists ? lists.filter((l) => memberIds.includes(l.id)).map((l) => l.name) : [],
        addToList: lists
          ? {
              title,
              lists,
              memberIds,
              onMemberChange: (listId, next) => setMember(key, listId, next),
              onListCreated: (created) =>
                setListState((prev) =>
                  prev && !prev.lists.some((l) => l.id === created.id) ? { ...prev, lists: [...prev.lists, created] } : prev
                ),
              notify: showToast,
              membership,
            }
          : undefined,
        actions: {
          title,
          watchlist: watchlist
            ? {
                list: watchlist,
                member: memberIds.includes(watchlist.id),
                onChange: (next) => setMember(key, watchlist.id, next),
                onSaved: (next) => setMember(key, watchlist.id, next),
              }
            : null,
          watched: isWatched,
          onWatched: () => setWatchedTitles((prev) => (prev.includes(item.id) ? prev : [...prev, item.id])),
          // Whether it is still watched depends on its other plays: read again.
          onUnwatched: () => void loadWatched(),
          onOpen: () => onOpen(item),
          membership,
        },
      };
    },
    [listState, watched, setMember, setListState, showToast, membership, setWatchedTitles, loadWatched, onOpen]
  );

  return { cardState };
}
