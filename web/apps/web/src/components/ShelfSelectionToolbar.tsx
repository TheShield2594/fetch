import { useState } from "react";
import { Check, Plus, Trash2 } from "lucide-react";
import { api, type CatalogList, type ListItemWithMeta, OfflineWriteQueuedError } from "../api";
import { useToast } from "../hooks/useToast";
import { inBulkChunks } from "../utils/bulkChunks";
import { userMessage } from "../utils/userMessage";
import type { ShelfEntry } from "../pages/shelf";
import { ACTION_MENU_ITEM, ActionMenu } from "./ActionMenu";
import { SelectionToolbar } from "./SelectionToolbar";
import { listDisplayName, takesTitles } from "./sidebar-data";
import { plural } from "../utils/plural";

/**
 * The Shelf Library's select mode bar (#1090): the shared `SelectionToolbar`
 * with the three things worth doing to many titles at once — add them to a
 * list, mark them watched, take them off the Watchlist.
 *
 * Loaded only once select mode is on: the Shelf is the landing page, and its
 * cold start shouldn't carry the bulk actions for a mode most visits never
 * enter.
 */
export function ShelfSelectionToolbar({
  shown,
  selected,
  onSelect,
  onDone,
  lists,
  watchlist,
  rows,
  onChanged,
  onWatched,
}: {
  /** The Library as filtered and sorted now: what Select all picks from. */
  shown: readonly ShelfEntry[];
  selected: ReadonlySet<string>;
  onSelect: (keys: ReadonlySet<string>) => void;
  onDone: () => void;
  lists: readonly CatalogList[];
  watchlist: CatalogList | null;
  /** The library's list rows, for the dates an Undo puts back. */
  rows: readonly ListItemWithMeta[];
  /** After an action: the page reloads what it shows. */
  onChanged: () => void;
  /** Titles a watch was just logged for, for their ticks and Up next. */
  onWatched: (titles: readonly { imdbId: string; type: string }[]) => void;
}) {
  const { showToast } = useToast();
  const [busy, setBusy] = useState(false);

  const chosen = shown.filter((entry) => selected.has(entry.key) && !!entry.item);
  const allSelected = shown.length > 0 && shown.every((entry) => selected.has(entry.key));
  const onWatchlist = watchlist ? chosen.filter((entry) => entry.lists.includes(watchlist.id)) : [];
  const ref = (entry: ShelfEntry) => ({ type: entry.item!.type, imdbId: entry.item!.imdbId, title: entry.title });

  /** Runs one action with the bar busy, then leaves select mode and reloads on success. */
  const run = async (action: () => Promise<boolean>) => {
    if (busy || chosen.length === 0) return;
    setBusy(true);
    try {
      if (await action()) onDone();
    } finally {
      setBusy(false);
      onChanged();
    }
  };

  const addTo = (list: CatalogList) =>
    run(async () => {
      const name = listDisplayName(list);
      const { done, failed, error } = await inBulkChunks(chosen, (chunk) => api.addToListBulk(list.id, chunk.map(ref)));
      if (done.length === 0) {
        showToast(userMessage(error, `Couldn't add to ${name}`), "error");
        return false;
      }
      showToast(
        failed.length > 0
          ? `Added ${plural(done.length, "title")} to ${name}; ${failed.length} couldn't be added`
          : `Added ${plural(done.length, "title")} to ${name}`,
        failed.length > 0 ? "error" : "success"
      );
      return true;
    });

  /*
   * One title at a time, the call its card's own "Mark watched" makes: a film
   * logged as watched now, a show's next episode (the server picks which).
   * Stops at the first that fails, as a rate limit would fail the rest too.
   */
  const markWatched = () =>
    run(async () => {
      const marked: ShelfEntry[] = [];
      let error: unknown = null;
      for (const entry of chosen) {
        const title = entry.item!;
        try {
          if (title.type === "movie") {
            await api.logWatch({ type: "movie", imdbId: title.imdbId, watchedAt: new Date().toISOString() });
          } else {
            await api.markNextEpisodeWatched(title.imdbId);
          }
        } catch (err) {
          // Held by the worker until the connection is back: as good as written.
          if (!(err instanceof OfflineWriteQueuedError)) {
            error = err;
            break;
          }
        }
        marked.push(entry);
      }
      if (marked.length > 0) onWatched(marked.map((entry) => entry.item!));
      if (error) {
        const left = chosen.length - marked.length;
        // Only what is left stays picked: marking a show again would take its next episode too.
        const markedKeys = new Set(marked.map((entry) => entry.key));
        onSelect(new Set([...selected].filter((key) => !markedKeys.has(key))));
        showToast(
          marked.length > 0
            ? `Marked ${plural(marked.length, "title")} watched; couldn't mark ${left} (${userMessage(error, "unknown error")})`
            : userMessage(error, "Couldn't mark them watched"),
          "error"
        );
        return false;
      }
      showToast(
        marked.length === 1 ? `Marked ${marked[0]!.title} watched` : `Marked ${plural(marked.length, "title")} watched`,
        "success"
      );
      return true;
    });

  const removeFromWatchlist = () =>
    run(async () => {
      if (!watchlist || onWatchlist.length === 0) return false;
      const name = listDisplayName(watchlist);
      const keys = new Set(onWatchlist.map((entry) => `${entry.item!.type}:${entry.item!.imdbId}`));
      // The rows themselves, so an Undo puts each back with the date it had.
      const removedRows = rows.filter((row) => row.listId === watchlist.id && keys.has(`${row.type}:${row.imdbId}`));
      const { done, failed, error } = await inBulkChunks(onWatchlist, (chunk) =>
        api.removeFromListBulk(watchlist.id, chunk.map(ref))
      );
      if (done.length === 0) {
        showToast(userMessage(error, `Couldn't remove from ${name}`), "error");
        return false;
      }
      const doneKeys = new Set(done.map((entry) => `${entry.item!.type}:${entry.item!.imdbId}`));
      const undoRows = removedRows.filter((row) => doneKeys.has(`${row.type}:${row.imdbId}`));
      const undo = {
        action: {
          label: "Undo",
          onAction: () => {
            void inBulkChunks(undoRows, (chunk) =>
              api.addToListBulk(
                watchlist.id,
                chunk.map((row) => ({
                  type: row.type,
                  imdbId: row.imdbId,
                  title: row.metadata?.name ?? row.title ?? row.imdbId,
                  addedAt: row.addedAt,
                }))
              )
            ).then(({ failed: notBack }) => {
              if (notBack.length > 0) showToast(`Couldn't put back ${plural(notBack.length, "title")}`, "error");
              onChanged();
            });
          },
        },
      };
      showToast(
        failed.length > 0
          ? `Removed ${plural(done.length, "title")} from ${name}; couldn't remove ${failed.length}`
          : done.length === 1
            ? `Removed ${done[0]!.title} from ${name}`
            : `Removed ${plural(done.length, "title")} from ${name}`,
        failed.length > 0 ? "error" : "info",
        undo
      );
      return true;
    });

  const nothing = chosen.length === 0 || busy;

  return (
    <SelectionToolbar
      count={chosen.length}
      allSelected={allSelected}
      onToggleAll={() => onSelect(allSelected ? new Set() : new Set(shown.map((entry) => entry.key)))}
      onDone={onDone}
    >
      {lists.length > 0 && (
        <ActionMenu
          label="Add to list…"
          placement="above"
          trigger={
            <>
              <Plus className="h-3.5 w-3.5" />
              <span>Add to list…</span>
            </>
          }
          triggerClassName="btn-secondary btn-sm disabled:opacity-50"
        >
          {(close) =>
            lists.filter(takesTitles).map((list) => (
              <button
                key={list.id}
                type="button"
                disabled={nothing}
                onClick={() => {
                  close();
                  void addTo(list);
                }}
                className={`${ACTION_MENU_ITEM} text-ink-dim`}
              >
                <span className="truncate">{listDisplayName(list)}</span>
              </button>
            ))
          }
        </ActionMenu>
      )}
      <button type="button" onClick={() => void markWatched()} disabled={nothing} className="btn-secondary btn-sm">
        <Check className="h-3.5 w-3.5" />
        Mark watched
      </button>
      {watchlist && (
        <button
          type="button"
          onClick={() => void removeFromWatchlist()}
          // Only once a title on the Watchlist is among those picked.
          disabled={onWatchlist.length === 0 || busy}
          className="btn-danger btn-sm"
        >
          <Trash2 className="h-3.5 w-3.5" />
          Remove from {listDisplayName(watchlist)}
        </button>
      )}
    </SelectionToolbar>
  );
}
