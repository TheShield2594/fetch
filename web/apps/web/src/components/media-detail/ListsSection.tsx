import { useEffect, useRef, useState } from "react";
import { Bookmark, Check, X } from "lucide-react";
import { api, type CatalogList, type MediaType } from "../../api";
import { listMembersApi } from "../../api/listMembers";
import { useListMembership } from "../../hooks/useListMembership";
import type { ShowToast } from "../../hooks/useToast";
import { AddToListControl } from "../AddToListControl";
import { takesTitles } from "../sidebar-data";

/*
 * One shape for every chip in the row. Red is kept for the panel's one primary
 * action, "Mark watched", so adding to the Watchlist is an outline pill like
 * "Add to list", and a list the title is on is a check-and-× chip, whichever
 * list it is. The bookmark is the Watchlist's glyph everywhere: the poster
 * cards' quick action uses it too.
 */
const PILL =
  "inline-flex items-center gap-1.5 rounded-full px-3 py-1.5 text-xs font-medium transition-colors [@media(pointer:coarse)]:min-h-11";

export function ListsSection({
  imdbId, type, name, initialListIds, showToast,
}: {
  imdbId: string;
  type: MediaType;
  name: string;
  initialListIds: string[];
  /**
   * The app's own toast, which can carry an action, so a removal's toast
   * offers Undo like it does everywhere else.
   */
  showToast: ShowToast;
}) {
  const [lists, setLists] = useState<CatalogList[]>([]);
  const [listsLoading, setListsLoading] = useState(true);
  const [memberIds, setMemberIds] = useState<string[]>(initialListIds);

  // Membership resets when the panel moves to a different title, and only then.
  // `initialListIds` is a fresh array on each parent render, so depending on it
  // would discard the optimistic add/remove this component applies locally
  // every time the parent re-rendered for an unrelated reason. The ref lets the
  // reset read the current value without becoming a trigger for it.
  const initialListIdsRef = useRef(initialListIds);
  initialListIdsRef.current = initialListIds;

  useEffect(() => {
    setMemberIds(initialListIdsRef.current);
    // What the opener knew is only a starting point, and often nothing: a
    // title reached by URL, a recommendation hop or a Stats poster arrives
    // with no lists at all, which drew a title already on the Watchlist as
    // one that could be added to it. Ask, and keep what was passed in until
    // the answer lands — or for good, if it never does.
    let cancelled = false;
    listMembersApi.getItemListsWithShared(imdbId)
      .then((res) => {
        if (!cancelled) setMemberIds(res.lists.filter((entry) => entry.type === type).map((entry) => entry.listId));
      })
      .catch(() => { /* best-effort: the passed-in membership stands */ });
    return () => { cancelled = true; };
  }, [imdbId, type]);

  useEffect(() => {
    let cancelled = false;
    // #1016: the lists shared with this profile to edit are somewhere to add
    // a title too, after its own. Best-effort: without them the panel offers
    // its own lists as before. The profile's own lists show as soon as they
    // land; a slow shared answer only adds to them later, rather than holding
    // every list control behind the skeleton.
    const shared = listMembersApi.getSharedLists()
      .then((res) => res.lists.filter((list) => list.role === "edit"))
      .catch(() => [] as CatalogList[]);
    api.getLists()
      .then((res) => {
        if (cancelled) return;
        setLists(res.lists);
        setListsLoading(false);
        void shared.then((editable) => {
          if (cancelled || editable.length === 0) return;
          setLists((current) => [...current, ...editable.filter((list) => !current.some((own) => own.id === list.id))]);
        });
      })
      .catch(() => { /* best-effort */ })
      .finally(() => { if (!cancelled) setListsLoading(false); });
    return () => { cancelled = true; };
  }, []);

  const notify = showToast;
  const membership = useListMembership(notify);
  const title = { type, imdbId, name };

  const applyMember = (listId: string, member: boolean) =>
    setMemberIds((ids) => (member ? (ids.includes(listId) ? ids : [...ids, listId]) : ids.filter((id) => id !== listId)));

  const toggle = (list: CatalogList) => {
    if (membership.isPending(list.id, title)) return;
    void membership.setMembership(list, title, !memberIds.includes(list.id), (member) => applyMember(list.id, member));
  };

  if (listsLoading) return <div className="skeleton h-8 w-40 rounded-full" />;

  const watchlist = lists.find((l) => l.kind === "watchlist");
  const inWatchlist = watchlist ? memberIds.includes(watchlist.id) : false;
  // Not the smart lists it turns up in (#1277): those chips could only fail to remove it.
  const memberLists = lists.filter((l) => memberIds.includes(l.id) && takesTitles(l));

  return (
    <div className="flex flex-wrap items-center gap-2">
      {memberLists.map((list) => (
        <button
          key={list.id}
          type="button"
          onClick={() => toggle(list)}
          disabled={membership.isPending(list.id, title)}
          aria-label={`Remove from ${list.name}`}
          className={`status-chip status-chip--ok ${PILL} disabled:opacity-50`}
        >
          <Check className="h-3 w-3" />{list.name}
          <X className="h-3 w-3" />
        </button>
      ))}

      {watchlist && !inWatchlist && (
        <button
          type="button"
          onClick={() => toggle(watchlist)}
          disabled={membership.isPending(watchlist.id, title)}
          aria-label={`Add ${name} to Watchlist`}
          className={`${PILL} border hover:text-[var(--text)] disabled:opacity-50`}
          style={{ borderColor: "var(--border-strong)", color: "var(--text-dim)" }}
        >
          <Bookmark className="h-3 w-3" aria-hidden="true" /> Add to Watchlist
        </button>
      )}

      {/* The same control Search's cards use. The watchlist already has its
          own button above, so it isn't repeated in the panel. */}
      <AddToListControl
        variant="pill"
        title={title}
        lists={lists}
        memberIds={memberIds}
        hiddenListIds={watchlist ? [watchlist.id] : undefined}
        onMemberChange={applyMember}
        onListCreated={(list) => setLists((prev) => (prev.some((l) => l.id === list.id) ? prev : [...prev, list]))}
        notify={notify}
        membership={membership}
        panelClassName="absolute right-0 top-full z-30 mt-1 w-56 max-w-[calc(100vw-2rem)]"
      />
    </div>
  );
}
