import { DotSpinner } from "../components/DotSpinner";
import { useCallback, useEffect, useId, useMemo, useRef, useState } from "react";
import { Link, type To, useSearchParams } from "react-router";
import {
  AlertTriangle,
  ArrowLeft,
  ArrowDownUp,
  ArrowRightLeft,
  ArrowUpDown,
  Check,
  CheckSquare,
  Clapperboard,
  Copy,
  CopyPlus,
  Download,
  Film,
  FolderOpen,
  GitMerge,
  GripVertical,
  Link2,
  LogOut,
  MoreHorizontal,
  Pencil,
  Plus,
  RefreshCw,
  Search,
  Snowflake,
  Sparkles,
  Trash2,
  Tv,
  Users,
} from "lucide-react";
import { api, ApiError, markWatchStateStale, type CatalogList, type ListItemWithMeta, type ListSortMode, type ListUses, type MediaType, type SearchResult, type SmartListRules } from "../api";
import { useOnTitleClose, useTitlePanel } from "../components/media-detail/titlePanel";
import { useToast } from "../hooks/useToast";
import { useCachedState } from "../hooks/useCachedState";
import { useIsKidsProfile } from "../hooks/useProfile";
import { isFresh, readCache } from "../utils/dataCache";
// #1001: the ordering rules moved to a util so the undo of a single removal
// can share them with the page.
import { arrangementOf, itemName, sortItems } from "../utils/listArrangement";
import { useDebouncedSearch } from "../hooks/useDebouncedSearch";
import { useListMembership } from "../hooks/useListMembership";
import { mergeByRelevance } from "../utils/mergeSearchResults";
import { SearchAddDialog, SearchAddResultRow } from "../components/SearchAddDialog";
import { Poster } from "../components/Poster";
import { PAGE_TITLE, SECTION_TITLE } from "../components/typography";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { SegmentedControl, type SegmentedOption } from "../components/SegmentedControl";
import { EmptyState, EMPTY_STATE_ACTION } from "../components/EmptyState";
import { SectionError } from "../components/SectionError";
import { PosterGrid } from "../components/PosterGrid";
import { kindWord, metaRun, PosterCard, PosterCardSkeleton } from "../components/PosterCard";
import { ListLinkPanel, LIST_LINK_SERVICE_NAMES } from "../components/ListLinkPanel";
import { ListSharePanel } from "../components/ListSharePanel";
import { ListMembersPanel } from "../components/ListMembersPanel";
import { LIST_NAME_MAX, ListDetailsDialog } from "../components/ListDetailsDialog";
import { ListBackdrop } from "../components/ListBackdrop";
import { RankBadge } from "../components/RankBadge";
import {
  countActiveFilters,
  genresOf,
  ListFiltersButton,
  ListFiltersPanel,
  matchesListFilters,
  NO_LIST_FILTERS,
  type ListFilterState,
} from "../components/ListFilters";
import { ShowOnTvMenu } from "../components/ShowOnTvMenu";
import { SelectField } from "../components/SelectField";
import { isOwnList, isShownList, listDisplayName, orderListsForRail, takesTitles } from "../components/sidebar-data";
import { moveItem, ReorderControls, useDragReorder } from "../components/tv/reorder";
import { ACTION_MENU_ITEM as menuItemClass, ActionMenu } from "../components/ActionMenu";
import { SelectionToolbar } from "../components/SelectionToolbar";
import { inBulkChunks } from "../utils/bulkChunks";
import { copyText } from "../utils/copyText";
import { downloadFile, exportFileName, toImdbCsv, toLetterboxdCsv, toPlainText } from "../utils/listExport";
import { COPY_SHARED_PARAM, forgetSharedCopy, parseCopyShared } from "../utils/sharedCopy";
import { request } from "../api/client";
import { listMembersApi } from "../api/listMembers";
import { currentIdentity } from "../api/runtime";

/*
 * Lists.
 *
 * Two views on one route. Without `?list=` it is the index: every list as a
 * cover made of its first four posters, with its name, its count and the line
 * the user wrote about it — lists used to be rows of text in a sidebar, and a
 * row of text is not something anyone recognises a list by. With `?list=` it is
 * that list: a compact header, one row for search and sort, and then the
 * posters, which on a phone used to arrive after the tabs, the create form,
 * the title, the search field and the sort pills.
 *
 * Inside a list there are two modes besides browsing. Reorder (from "My order")
 * arranges the list by drag or by the move buttons, and saves the order to the
 * server, where it also orders the list's cover. Select puts a checkbox on every
 * card and an action bar under them: remove, with an Undo, or move to another
 * list. Removing ten titles used to be ten hover-only trash taps; the trash is
 * gone, and a single title still comes out through select or the title panel.
 */

type SortOption = ListSortMode;

// Large imported collections (Letterboxd/Trakt) can carry thousands of items;
// rendering them all as DOM nodes at once is what actually costs, not the fetch
// (which is one indexed query), so grow the rendered slice as the user scrolls
// instead of paginating the already-sorted/filtered in-memory list.
const RENDER_PAGE_SIZE = 60;

const SORT_LABELS: Record<SortOption, string> = {
  manual: "My order",
  added: "Date added",
  name: "Name",
  year: "Year",
  rating: "Rating",
};

const DEFAULT_SORT: SortOption = "manual";

/** Every title the profile has watched: Discover's and the Shelf's key (#1269). */
const WATCHED_TITLES_CACHE_KEY = "dash:watched-titles";

// Per list, and the list's own (#1190): a sort is a way of looking at one list
// — the watchlist by date added, a ranked list in its own order — so one
// setting for every list would be wrong for most of them. It is saved on the
// list, so the TV row, its Stremio catalog and every other browser serve it the
// same way. It used to be kept in this browser's localStorage; a sort found
// there is carried over to the list once, then forgotten.
const LEGACY_SORT_PREFIX = "fetch:list-sort:";

const isSortOption = (value: unknown): value is SortOption => typeof value === "string" && value in SORT_LABELS;

function readLegacySort(listId: string): SortOption | null {
  try {
    const stored = window.localStorage.getItem(LEGACY_SORT_PREFIX + listId);
    return isSortOption(stored) ? stored : null;
  } catch {
    // Storage unavailable: there is nothing to carry over.
    return null;
  }
}

/** Drops this browser's old copy of the list's sort; true if there was one. */
function forgetLegacySort(listId: string): boolean {
  try {
    if (window.localStorage.getItem(LEGACY_SORT_PREFIX + listId) === null) return false;
    window.localStorage.removeItem(LEGACY_SORT_PREFIX + listId);
    return true;
  } catch {
    return false;
  }
}

// The direction of the sort (#1266) is this browser's own, per list: the list
// keeps its sort key, and the TV row, Stremio and the shared page serve that
// key in its default direction. Only a flipped direction is stored.
const SORT_DIRECTION_PREFIX = "fetch:list-sort-dir:";

function readSortReversed(listId: string): boolean {
  try {
    return window.localStorage.getItem(SORT_DIRECTION_PREFIX + listId) === "reversed";
  } catch {
    return false;
  }
}

function writeSortReversed(listId: string, reversed: boolean): void {
  try {
    if (reversed) window.localStorage.setItem(SORT_DIRECTION_PREFIX + listId, "reversed");
    else window.localStorage.removeItem(SORT_DIRECTION_PREFIX + listId);
  } catch {
    // Storage unavailable: the direction lasts for this visit only.
  }
}

// Metadata rows are backfilled in the background, so an item can arrive without
// one. Fall back to the title captured when it was added before showing the bare
// IMDb ID, which is never what the user is looking for.
// Copies a shared list into the current profile, in the shared list's order
// (#1258). Here rather than with the other list calls in api/lists.ts, which
// every page's first load carries, because only this page makes it.
const copySharedList = (listId: string, key: string) =>
  request<{ list: CatalogList }>(`/shared/lists/${encodeURIComponent(listId)}/${encodeURIComponent(key)}/copy`, {
    method: "POST",
  });

// A copy of one of the profile's own lists, of any kind (#1263): here rather
// than in api/lists.ts for the same reason as `copySharedList`.
const duplicateList = (listId: string) =>
  request<{ list: CatalogList }>(`/lists/${encodeURIComponent(listId)}/duplicate`, { method: "POST" });

const itemKey = (item: { type: string; imdbId: string }) => `${item.type}:${item.imdbId}`;

/**
 * An arrangement in progress carried over to the list as it now is (#996):
 * titles gone from the list leave it, titles new to it join at the end (where
 * a never-arranged title sorts), and every title takes its fresh copy, so
 * what was arranged so far survives a refresh, a title added in the panel or
 * a change made on another device.
 */
function rebaseDraft(
  draft: readonly ListItemWithMeta[],
  fresh: readonly ListItemWithMeta[]
): ListItemWithMeta[] {
  const freshByKey = new Map(fresh.map((item) => [itemKey(item), item]));
  const kept = draft.flatMap((item) => {
    const current = freshByKey.get(itemKey(item));
    return current ? [current] : [];
  });
  const keptKeys = new Set(kept.map(itemKey));
  const joined = sortItems(
    fresh.filter((item) => !keptKeys.has(itemKey(item))),
    "manual"
  );
  return [...kept, ...joined];
}

const plural = (count: number, one: string, many = `${one}s`) => `${count} ${count === 1 ? one : many}`;

const reasonOf = (error: unknown, fallback: string) =>
  error instanceof Error && error.message ? error.message : fallback;

function toSearchResult(item: ListItemWithMeta, list?: CatalogList): SearchResult {
  return {
    imdbId: item.imdbId,
    type: item.type,
    name: itemName(item),
    year: item.metadata?.year ?? null,
    poster: item.metadata?.poster ?? null,
    description: null,
    genres: item.metadata?.genres ?? [],
    rating: item.metadata?.rating ?? null,
    inWatchlist: list?.kind === "watchlist",
    lists: list ? [list.id] : [],
  };
}

// Same three-way choice the search page offers, rather than the movie-or-series
// toggle this modal used to force — one task should not have two models.
type AddFilter = "all" | MediaType;

const ADD_FILTERS: SegmentedOption<AddFilter>[] = [
  { value: "all", label: "All" },
  { value: "movie", label: "Films" },
  { value: "series", label: "Shows" },
];

const resultKey = (type: string, imdbId: string) => `${type}:${imdbId}`;

// Paste (#1271): IMDb ids and IMDb or TMDB links, one per line, which the
// server resolves before anything is added. Never free text: a line that
// isn't a reference is listed back as skipped rather than guessed at. Here
// rather than in api/lists.ts for the same reason as `copySharedList`.
const MAX_PASTE_LINES = 100;

type AddMode = "search" | "paste";

const ADD_MODES: SegmentedOption<AddMode>[] = [
  { value: "search", label: "Search" },
  { value: "paste", label: "Paste" },
];

type ResolvedLine = {
  line: string;
  type: MediaType;
  imdbId: string;
  name: string;
  year: number | null;
  poster: string | null;
  // Absent from a server older than this page.
  description?: string | null;
  genres?: string[];
  rating?: number | null;
};
type SkippedLine = { line: string; reason: "not recognised" | "not found" };

const resolveReferences = (lines: string[]) =>
  request<{ results: ResolvedLine[]; skipped: SkippedLine[] }>("/lists/resolve", {
    method: "POST",
    body: JSON.stringify({ lines }),
  });

// The most titles PUT /lists/:id/order takes (MAX_REORDER_ITEMS in the API).
const MAX_REORDER_ITEMS = 5000;

const pastedLines = (text: string) =>
  text
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean);

const fromResolved = (found: ResolvedLine): SearchResult => ({
  imdbId: found.imdbId,
  type: found.type,
  name: found.name,
  year: found.year,
  poster: found.poster,
  description: found.description ?? null,
  genres: found.genres ?? [],
  rating: found.rating ?? null,
  inWatchlist: false,
  lists: [],
});

function AddItemModal({
  listId,
  listName,
  existingKeys,
  onClose,
  onAdded,
}: {
  listId: string;
  listName: string;
  /** `type:imdbId` for everything already in the list, so results can say so. */
  existingKeys: Set<string>;
  onClose: () => void;
  /** Titles went in (one, or several ticked at once), with what the search knew about them. */
  onAdded: (results: SearchResult[]) => void;
}) {
  const [query, setQuery] = useState("");
  const [filter, setFilter] = useState<AddFilter>("all");
  // Added during this modal's lifetime. `existingKeys` is a snapshot taken when
  // the modal opened and the parent's refetch is in flight behind it, so without
  // this a row would sit unchanged for as long as the reload took.
  const [addedKeys, setAddedKeys] = useState<Set<string>>(new Set());
  // Ticked to add together (#1270), keyed by `type:imdbId`. Kept across
  // searches, so several can be found one after another and added once.
  const [ticked, setTicked] = useState<Map<string, SearchResult>>(() => new Map());
  const [addingTicked, setAddingTicked] = useState(false);
  const [mode, setMode] = useState<AddMode>("search");
  const [pasteText, setPasteText] = useState("");
  const [pasted, setPasted] = useState<{ results: SearchResult[]; skipped: SkippedLine[] } | null>(null);
  const [resolving, setResolving] = useState(false);
  const [pasteError, setPasteError] = useState<string | null>(null);
  const pasteRef = useRef<HTMLTextAreaElement>(null);
  const pasteId = useId();
  const { showToast } = useToast();
  // The same add the Search cards and the title panel make, toast and all.
  const membership = useListMembership(showToast);

  // "All" is two requests per search, so both have to be carried by the same
  // guard — a half-resolved pair is exactly the case a bare abort misses. See
  // `useDebouncedSearch`.
  const search = useCallback(
    async (q: string, signal: AbortSignal): Promise<SearchResult[]> => {
      if (filter === "all") {
        const [movies, series] = await Promise.all([
          api.search("movie", q, signal),
          api.search("series", q, signal),
        ]);
        return mergeByRelevance(movies, series, q);
      }
      return api.search(filter, q, signal);
    },
    [filter]
  );

  const { results, searching, error } = useDebouncedSearch<SearchResult>(query, search);

  const handleAdd = (result: SearchResult) => {
    const key = resultKey(result.type, result.imdbId);
    if (addedKeys.has(key) || existingKeys.has(key)) return;
    const markAdded = (member: boolean) =>
      setAddedKeys((prev) => {
        const next = new Set(prev);
        if (member) next.add(key);
        else next.delete(key);
        return next;
      });
    void membership
      .setMembership({ id: listId, name: listName }, { type: result.type, imdbId: result.imdbId, name: result.name }, true, markAdded)
      .then((added) => {
        if (added) onAdded([result]);
      });
  };

  const isIn = (key: string) => existingKeys.has(key) || addedKeys.has(key);
  // A ticked title added on its own meanwhile is no longer waiting.
  const waiting = [...ticked.entries()].filter(([key]) => !isIn(key)).map(([, result]) => result);
  const toggleTicked = (result: SearchResult) =>
    setTicked((prev) => {
      const next = new Map(prev);
      const key = resultKey(result.type, result.imdbId);
      if (next.has(key)) next.delete(key);
      else next.set(key, result);
      return next;
    });

  // Into Paste, focus goes to the box the lines go in.
  useEffect(() => {
    if (mode === "paste") pasteRef.current?.focus();
  }, [mode]);

  // Counted here first: more than the server takes is refused before it is sent.
  const findPasted = async () => {
    const lines = pastedLines(pasteText);
    if (lines.length === 0 || resolving) return;
    if (lines.length > MAX_PASTE_LINES) {
      setPasteError(`That's ${lines.length} lines. Paste at most ${MAX_PASTE_LINES} at a time.`);
      return;
    }
    setPasteError(null);
    setResolving(true);
    try {
      const answer = await resolveReferences(lines);
      const results = answer.results.map(fromResolved);
      setPasted({ results, skipped: answer.skipped });
      // Ready to add: every title found is ticked, except those already in the list.
      setTicked((prev) => {
        const next = new Map(prev);
        for (const result of results) {
          const key = resultKey(result.type, result.imdbId);
          if (!isIn(key)) next.set(key, result);
        }
        return next;
      });
    } catch (err) {
      setPasteError(`Couldn't look those up (${reasonOf(err, "unknown error")})`);
    } finally {
      setResolving(false);
    }
  };

  const addTicked = async () => {
    const chosen = waiting;
    if (chosen.length === 0 || addingTicked) return;
    setAddingTicked(true);
    try {
      const { done, failed, error } = await inBulkChunks(chosen, (chunk) =>
        api.addToListBulk(
          listId,
          chunk.map((result) => ({ type: result.type, imdbId: result.imdbId, title: result.name }))
        )
      );
      if (done.length > 0) {
        const doneKeys = done.map((result) => resultKey(result.type, result.imdbId));
        setAddedKeys((prev) => new Set([...prev, ...doneKeys]));
        // What failed stays ticked, so it can be tried again.
        setTicked((prev) => {
          const next = new Map(prev);
          for (const key of doneKeys) next.delete(key);
          return next;
        });
        onAdded(done);
      }
      const reason = reasonOf(error, "unknown error");
      if (failed.length === 0) {
        showToast(`Added ${plural(done.length, "title")} to ${listName}`, "success");
      } else if (done.length > 0) {
        showToast(`Added ${plural(done.length, "title")} to ${listName}; couldn't add ${failed.length} (${reason})`, "error");
      } else {
        showToast(`Couldn't add ${plural(failed.length, "title")} to ${listName} (${reason})`, "error");
      }
    } finally {
      setAddingTicked(false);
    }
  };

  // One row of results, the same whether it was searched for or pasted.
  const renderRow = (r: SearchResult) => {
    const key = resultKey(r.type, r.imdbId);
    const already = isIn(key);
    const pending = membership.isPending(listId, r);
    return (
      <SearchAddResultRow
        key={key}
        disabled={pending || already}
        muted={already}
        onAdd={() => handleAdd(r)}
        selection={
          <input
            type="checkbox"
            checked={!already && ticked.has(key)}
            disabled={already || pending || addingTicked}
            onChange={() => toggleTicked(r)}
            aria-label={`Select ${r.name}`}
            className="h-5 w-5 flex-none cursor-pointer accent-accent-500 disabled:cursor-default disabled:opacity-40"
          />
        }
        thumbnail={
          r.poster ? (
            <Poster src={r.poster} alt="" className="h-full w-full" sizes="40px" />
          ) : (
            <div className="flex h-full w-full items-center justify-center"><Film className="h-4 w-4" style={{ color: "var(--text-mute)" }} /></div>
          )
        }
        title={r.name}
        subtitle={<>{r.year ?? "Unknown"} &middot; {r.type}</>}
        trailing={
          pending ? (
            <span role="status" aria-label={`Adding ${r.name}`} className="flex flex-none" style={{ color: "var(--text-mute)" }}>
              <DotSpinner size={16} />
            </span>
          ) : already ? (
            <span className="flex flex-none items-center gap-1 text-2xs font-semibold" style={{ color: "var(--text-mute)" }}>
              <Check className="h-4 w-4 text-success" />
              Added
            </span>
          ) : (
            <Plus className="h-4 w-4 flex-none text-accent-text" />
          )
        }
      />
    );
  };

  const pasteLineCount = pastedLines(pasteText).length;

  return (
    <SearchAddDialog
      title={`Add to ${listName}`}
      titleId="add-item-modal-title"
      query={query}
      onQueryChange={setQuery}
      placeholder="Search films & shows…"
      inputLabel="Search films and shows"
      onClose={onClose}
      field={
        mode === "paste" ? (
          <form
            onSubmit={(event) => {
              event.preventDefault();
              void findPasted();
            }}
          >
            <label htmlFor={pasteId} className="sr-only">IMDb ids or links, one per line</label>
            <textarea
              ref={pasteRef}
              id={pasteId}
              value={pasteText}
              onChange={(event) => {
                setPasteText(event.target.value);
                setPasteError(null);
              }}
              rows={4}
              placeholder={"tt0110912\nhttps://www.imdb.com/title/tt0133093/\nhttps://www.themoviedb.org/tv/1399"}
              className="w-full resize-y rounded-2xl border px-3 py-2 font-mono text-xs field-control"
              style={{ borderColor: "var(--border-field)", background: "var(--surface)", color: "var(--text)" }}
            />
            <div className="mt-2 flex items-center gap-2">
              <p className="min-w-0 flex-1 text-xs" style={{ color: "var(--text-mute)" }}>
                IMDb ids, IMDb links or TMDB links, one per line, up to {MAX_PASTE_LINES}.
              </p>
              <button type="submit" disabled={pasteLineCount === 0 || resolving} className="btn-secondary btn-sm flex-none">
                {resolving ? "Finding…" : "Find titles"}
              </button>
            </div>
          </form>
        ) : undefined
      }
      footer={
        waiting.length > 0 ? (
          <>
            <p className="min-w-0 flex-1 text-sm" style={{ color: "var(--text-dim)" }} aria-live="polite">
              {plural(waiting.length, "title")} ticked
            </p>
            <button type="button" onClick={() => setTicked(new Map())} disabled={addingTicked} className="btn-secondary btn-sm">
              Clear
            </button>
            <button type="button" onClick={() => void addTicked()} disabled={addingTicked} className="btn-primary btn-sm">
              {addingTicked ? "Adding…" : `Add ${plural(waiting.length, "title")}`}
            </button>
          </>
        ) : undefined
      }
      filters={
        <div className="mt-2.5 flex flex-wrap gap-2">
          <SegmentedControl label="Add by" options={ADD_MODES} value={mode} onChange={setMode} className="w-40" />
          {mode === "search" && (
            <SegmentedControl label="Filter by type" options={ADD_FILTERS} value={filter} onChange={setFilter} className="w-56" />
          )}
        </div>
      }
    >
      {mode === "paste" ? (
        <>
          {pasteError && (
            <p role="alert" className="mb-2 rounded-lg bg-danger/10 border border-danger/20 px-3 py-2 text-xs text-danger">{pasteError}</p>
          )}
          {pasted && pasted.results.length === 0 && (
            <p className="py-4 text-center text-sm" style={{ color: "var(--text-mute)" }}>No titles found.</p>
          )}
          {pasted && <div className="space-y-1">{pasted.results.map(renderRow)}</div>}
          {pasted && pasted.skipped.length > 0 && (
            <div className="mt-3">
              <p className="mb-1 text-xs font-semibold" style={{ color: "var(--text-dim)" }}>
                Skipped {plural(pasted.skipped.length, "line")}
              </p>
              <ul aria-label="Skipped lines" className="space-y-0.5 text-xs" style={{ color: "var(--text-mute)" }}>
                {pasted.skipped.map(({ line, reason }) => (
                  <li key={line} className="flex gap-2">
                    <span className="min-w-0 truncate font-mono">{line}</span>
                    <span className="flex-none">· {reason}</span>
                  </li>
                ))}
              </ul>
            </div>
          )}
        </>
      ) : (
        <>
          {error && <p role="alert" className="mb-2 rounded-lg bg-danger/10 border border-danger/20 px-3 py-2 text-xs text-danger">{error}</p>}
          {searching && <p className="py-6 text-center text-sm" style={{ color: "var(--text-mute)" }}>Searching…</p>}
          {!searching && query.trim() && results.length === 0 && (
            <p className="py-6 text-center text-sm" style={{ color: "var(--text-mute)" }}>No results found.</p>
          )}
          <div className="space-y-1">{results.map(renderRow)}</div>
        </>
      )}
    </SearchAddDialog>
  );
}

/**
 * A list's face on the index: the poster chosen as its cover (#1006), else its
 * first four posters in a 2×2, or a folder when it has none.
 */
function ListCover({ covers, coverUrl }: { covers: readonly string[]; coverUrl?: string | null | undefined }) {
  if (coverUrl) {
    return (
      // Decorative, as the 2×2 is: the card's name and count are what it is called.
      <div aria-hidden="true" data-testid="list-cover-chosen" className="aspect-poster overflow-hidden rounded-2xl" style={{ background: "var(--surface)" }}>
        <Poster src={coverUrl} alt="" className="h-full w-full" sizes="(min-width: 640px) 220px, 45vw" />
      </div>
    );
  }
  if (covers.length === 0) {
    return (
      <div
        className="flex aspect-poster items-center justify-center rounded-2xl"
        style={{ background: "var(--surface)", borderWidth: 1, borderStyle: "solid", borderColor: "var(--border)" }}
      >
        <FolderOpen className="h-10 w-10" style={{ color: "var(--text-mute)" }} aria-hidden="true" />
      </div>
    );
  }
  return (
    // Decorative: the card's name and count are what it is called.
    <div
      aria-hidden="true"
      className="grid aspect-poster grid-cols-2 grid-rows-2 gap-0.5 overflow-hidden rounded-2xl"
      style={{ background: "var(--surface)" }}
    >
      {[0, 1, 2, 3].map((index) => {
        const src = covers[index];
        return src ? (
          <Poster key={index} src={src} alt="" className="h-full w-full" sizes="(min-width: 640px) 110px, 25vw" />
        ) : (
          <div key={index} style={{ background: "var(--bg-1)" }} />
        );
      })}
    </div>
  );
}

/**
 * A smart list's rules as one string to compare: the server leaves out empty
 * filters and an unset sort (popularity), the editor sends them, and the two
 * must read as the same rules.
 */
function smartRulesKey(rules: SmartListRules | null): string {
  if (!rules) return "";
  const filters = Object.entries(rules.filters ?? {})
    .filter(([, value]) => value !== undefined && value !== null && value !== "")
    .sort(([a], [b]) => a.localeCompare(b));
  return JSON.stringify([rules.mediaType, rules.sortBy || "popularity.desc", filters]);
}

/**
 * Where a list reaches beyond this page, under its card: shared, kept in step
 * with a service, on the TV's Home, in Stremio. All of it comes with the
 * index's one request for lists, so the cards cost nothing more to draw.
 */
function ListBadges({ list }: { list: CatalogList }) {
  const badges = [
    list.kind === "smart" ? { key: "smart", icon: Sparkles, label: "Smart" } : null,
    // A list shared with this profile (#1016): whose it is and what it may do.
    list.owner ? { key: "owner", icon: Users, label: list.role === "edit" ? `${list.owner.name} · Can edit` : `${list.owner.name} · Can view` } : null,
    list.sharePath ? { key: "shared", icon: Link2, label: "Shared" } : null,
    list.link ? { key: "link", icon: RefreshCw, label: LIST_LINK_SERVICE_NAMES[list.link.provider] } : null,
    list.onTvHome ? { key: "home", icon: Tv, label: "TV Home" } : null,
    list.stremioCatalog ? { key: "stremio", icon: Clapperboard, label: "Stremio" } : null,
  ].filter((badge) => badge !== null);
  if (badges.length === 0) return null;
  return (
    // Spans, not a list: the card is a button, which holds only phrasing content.
    <span className="mt-1 flex flex-wrap gap-1">
      {badges.map(({ key, icon: Icon, label }) => (
        <span
          key={key}
          className="inline-flex items-center gap-1 rounded-full px-1.5 py-0.5 text-2xs font-medium"
          style={{ background: "var(--surface)", color: "var(--text-dim)" }}
        >
          <Icon className="h-3 w-3" aria-hidden="true" />
          {label}
        </span>
      ))}
    </span>
  );
}

/** A list's card on the index: its cover, name, count, badges and description. */
function ListCardBody({ list }: { list: CatalogList }) {
  return (
    <>
      <div className="transition-transform duration-base group-hover:scale-[1.03]">
        <ListCover covers={list.covers ?? []} coverUrl={list.coverUrl} />
      </div>
      <p className="mt-2 truncate text-footnote font-semibold" style={{ color: "var(--text)" }}>{listDisplayName(list)}</p>
      <p className="meta truncate" style={{ color: "var(--text-mute)" }}>
        {plural(list.itemCount, "title")}
      </p>
      <ListBadges list={list} />
      {list.description && (
        <p className="mt-0.5 line-clamp-2 text-2xs leading-snug" style={{ color: "var(--text-dim)" }}>
          {list.description}
        </p>
      )}
    </>
  );
}

/**
 * Every list, as covers: the watchlist and the collection first, then the
 * lists the user made in the order they arranged them (#1005), which is the
 * rail's order too. Arrange moves only the custom lists, by drag or by the
 * move buttons, the same controls a list's own titles are arranged with.
 */
function ListsIndex({
  lists,
  shared,
  loading,
  onOpen,
  listHref,
  onCreate,
  onArranged,
}: {
  lists: readonly CatalogList[];
  /** Lists other profiles in the account shared with this one (#1016). */
  shared: readonly CatalogList[];
  loading: boolean;
  onOpen: (listId: string) => void;
  /** The address `onOpen` goes to, for a card that is a link. */
  listHref: (listId: string) => To;
  onCreate: () => void;
  /** Saves the custom lists' new order; rejects when the server refuses it. */
  onArranged: (ordered: CatalogList[]) => Promise<void>;
}) {
  const ordered = useMemo(() => orderListsForRail(lists), [lists]);
  const builtIn = useMemo(() => ordered.filter((list) => !isOwnList(list)), [ordered]);
  const custom = useMemo(() => ordered.filter(isOwnList), [ordered]);
  // The custom lists being arranged, or null when not arranging.
  // The arrangement is kept as ids and read against the lists as they are now,
  // so a list deleted or made elsewhere while arranging drops out or joins at
  // the end (where a never-arranged list sorts) without losing the rest.
  const [draftIds, setDraftIds] = useState<string[] | null>(null);
  const [saving, setSaving] = useState(false);
  const { showToast } = useToast();
  const draft = useMemo(() => {
    if (!draftIds) return null;
    const byId = new Map(custom.map((list) => [list.id, list]));
    const kept = draftIds.flatMap((id) => {
      const list = byId.get(id);
      return list ? [list] : [];
    });
    const keptIds = new Set(kept.map((list) => list.id));
    return [...kept, ...custom.filter((list) => !keptIds.has(list.id))];
  }, [draftIds, custom]);
  const setDraft = (next: CatalogList[] | null) => setDraftIds(next ? next.map((list) => list.id) : null);
  const move = (from: number, to: number) => {
    if (draft) setDraft(moveItem(draft, from, to));
  };
  const { rowProps, dragIndex, dragOverIndex } = useDragReorder(move, { disabled: saving, itemCount: draft?.length });

  const save = async () => {
    if (!draft) return;
    if (draft.every((list, index) => list.id === custom[index]?.id)) {
      setDraft(null);
      return;
    }
    setSaving(true);
    try {
      await onArranged(draft);
      setDraft(null);
      showToast("Order saved", "success");
    } catch (err) {
      showToast(`Couldn't save the order (${reasonOf(err, "unknown error")})`, "error");
    } finally {
      setSaving(false);
    }
  };

  const cardClass =
    "group rounded-2xl text-left focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset";

  return (
    <section aria-labelledby="lists-index-title">
      <PageHeader
        title="Lists"
        titleId="lists-index-title"
        className="mb-5"
        summary={lists.length > 0 ? `${lists.length} ${lists.length === 1 ? "list" : "lists"}` : undefined}
        actions={
          <>
            {custom.length > 1 && !draft && !loading && (
              <button
                type="button"
                onClick={() => setDraft(custom)}
                className="btn-secondary flex-none"
                aria-label="Arrange lists"
              >
                <GripVertical className="h-4 w-4" />
                Arrange
              </button>
            )}
            <button type="button" onClick={onCreate} className="btn-primary flex-none">
              <Plus className="h-4 w-4" />
              New list
            </button>
          </>
        }
      />
      {draft && (
        <div
          className="mb-4 flex flex-wrap items-center gap-2 rounded-xl border px-3 py-2"
          style={{ borderColor: "var(--border)", background: "var(--bg-1)" }}
        >
          <p className="min-w-0 flex-1 text-sm" style={{ color: "var(--text-dim)" }}>
            Drag your lists, or use the arrows, to arrange them. The watchlist and the collection stay first.
          </p>
          <button type="button" onClick={() => setDraft(null)} disabled={saving} className="btn-secondary btn-sm">
            Cancel
          </button>
          <button type="button" onClick={() => void save()} disabled={saving} className="btn-primary btn-sm">
            {saving ? "Saving…" : "Save order"}
          </button>
        </div>
      )}
      {loading ? (
        <PosterGrid>
          {Array.from({ length: 4 }).map((_, i) => <PosterCardSkeleton key={i} />)}
        </PosterGrid>
      ) : draft ? (
        <PosterGrid>
          {builtIn.map((list) => (
            <div key={list.id} className="rounded-2xl text-left opacity-60">
              <ListCardBody list={list} />
            </div>
          ))}
          {draft.map((list, index) => {
            const name = listDisplayName(list);
            return (
              <div
                key={list.id}
                {...rowProps(index)}
                data-testid="arrange-list"
                className={`rounded-2xl text-left transition-opacity ${dragIndex === index ? "opacity-40" : ""} ${
                  dragOverIndex === index && dragIndex !== index ? "ring-2 ring-accent-500 ring-offset-2 ring-offset-[var(--bg-0)]" : ""
                }`}
              >
                <ListCardBody list={list} />
                <div className="mt-1 flex justify-center">
                  <ReorderControls index={index} count={draft.length} label={name} disabled={saving} onMove={move} />
                </div>
              </div>
            );
          })}
        </PosterGrid>
      ) : (
        <PosterGrid className="content-in">
          {ordered.map((list) => (
            <button key={list.id} type="button" onClick={() => onOpen(list.id)} className={cardClass}>
              <ListCardBody list={list} />
            </button>
          ))}
        </PosterGrid>
      )}
      {/* #1016: below the profile's own, and never arranged with them. */}
      {!draft && shared.length > 0 && (
        <section aria-labelledby="lists-shared-title" className="mt-8">
          <h2 id="lists-shared-title" className={`mb-3 ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>
            Shared with you
          </h2>
          <PosterGrid className="content-in">
            {/* A link, so it opens in a new tab and has the browser's link menu. */}
            {shared.map((list) => (
              <Link key={list.id} to={listHref(list.id)} className={`block ${cardClass}`}>
                <ListCardBody list={list} />
              </Link>
            ))}
          </PosterGrid>
        </section>
      )}
    </section>
  );
}

/**
 * What else goes when a list is deleted (#997): a list can be a row on the
 * TV, fill Home folders there, be a catalog in Stremio and have a link out,
 * none of which the list page itself shows. `uses` is null until the server
 * has said; the share link is known from the list before that.
 */
function DeleteListConsequences({ uses, sharedNow }: { uses: ListUses | null; sharedNow: boolean }) {
  const lines: string[] = [];
  if (uses?.homeRow) lines.push("Its row on the TV's Home goes too.");
  if (uses && uses.homeFolders.length > 0) {
    const folders = uses.homeFolders.map((name) => `"${name}"`).join(", ");
    lines.push(
      uses.homeFolders.length === 1
        ? `The Home folder ${folders} on the TV stops showing it.`
        : `The Home folders ${folders} on the TV stop showing it.`
    );
  }
  if (uses?.stremioCatalog) lines.push("Its catalog in Stremio goes too.");
  if (uses ? uses.shared : sharedNow) lines.push("Its share link stops working for anyone who has it.");
  if (lines.length === 0) return null;
  return (
    <ul className="mb-3 list-disc space-y-0.5 pl-5 text-xs" style={{ color: "var(--text-mute)" }} aria-label="Also removed">
      {lines.map((line) => (
        <li key={line}>{line}</li>
      ))}
    </ul>
  );
}

/** One list: its header, its controls and its posters. Keyed by list, so every mode resets on a switch. */
function ListView({
  list,
  lists,
  fullLoads,
  onBack,
  onListsChanged,
  onDeleted,
  onDuplicated,
  onLeft,
}: {
  list: CatalogList;
  lists: readonly CatalogList[];
  /** How many full lists answers the page has applied; see ListsPage. */
  fullLoads: number;
  onBack: () => void;
  onListsChanged: () => Promise<unknown>;
  onDeleted: () => void;
  /** A copy of this list was made (#1263); the page opens it. */
  onDuplicated: (copy: CatalogList) => void;
  /** This profile left a list shared with it (#1016); the page goes back to the index. */
  onLeft: () => void;
}) {
  const [items, setItems] = useState<ListItemWithMeta[]>([]);
  const [loadingItems, setLoadingItems] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [showAddModal, setShowAddModal] = useState(false);
  const [editing, setEditing] = useState(false);
  // Its rules choose its titles (#1277): nothing is added, removed or arranged by hand.
  const isSmart = list.kind === "smart";
  // A list shared with this profile (#1016) has a role; the profile's own has
  // none. Only the owner renames, deletes, links or shares it; an editor adds,
  // removes and arranges its titles; a viewer only reads it.
  const isOwner = list.role === undefined;
  const canEdit = isOwner || list.role === "edit";
  const [leaving, setLeaving] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [duplicating, setDuplicating] = useState(false);
  // Merge into… (#1265): the picker is open, the linked list waiting on a
  // confirm, and a merge under way.
  const [mergeOpen, setMergeOpen] = useState(false);
  const [mergeConfirm, setMergeConfirm] = useState<CatalogList | null>(null);
  const [merging, setMerging] = useState(false);
  const mergePanelRef = useRef<HTMLDivElement>(null);
  // A sort picked in this browser before the list kept its own (see
  // LEGACY_SORT_PREFIX), while the list is still in the default order.
  const [legacySort] = useState(() =>
    list.sortMode === undefined || list.sortMode === DEFAULT_SORT ? readLegacySort(list.id) : null
  );
  const [sortOverride, setSortOverride] = useState<SortOption | null>(
    legacySort && legacySort !== DEFAULT_SORT ? legacySort : null
  );
  const [sortReversed, setSortReversed] = useState(() => readSortReversed(list.id));
  const [filterQuery, setFilterQuery] = useState("");
  // The filters panel (#1267): this view's own, so a switch of list resets it.
  const [filters, setFilters] = useState<ListFilterState>(NO_LIST_FILTERS);
  const [filtersOpen, setFiltersOpen] = useState(false);
  const filtersPanelId = useId();
  const [renderLimit, setRenderLimit] = useState(RENDER_PAGE_SIZE);
  // Reorder mode: the order being arranged, or null when not arranging.
  const [draft, setDraft] = useState<ListItemWithMeta[] | null>(null);
  const [savingOrder, setSavingOrder] = useState(false);
  const [selecting, setSelecting] = useState(false);
  const [selected, setSelected] = useState<Set<string>>(() => new Set());
  const [bulkBusy, setBulkBusy] = useState(false);
  const sentinelRef = useRef<HTMLDivElement>(null);
  const cancelDeleteRef = useRef<HTMLButtonElement>(null);
  // The one in-flight items request, so a newer one can cancel it.
  const itemsRequestRef = useRef<AbortController | null>(null);
  const { showToast } = useToast();
  const { openTitle } = useTitlePanel();
  // A kids profile is kept out of TV and Settings, so it isn't offered their changes here either.
  const isKids = useIsKidsProfile();
  const sortId = useId();

  const sortBy = sortOverride ?? (isSortOption(list.sortMode) ? list.sortMode : DEFAULT_SORT);
  // Saved on the list as soon as it is picked, like every select (#1167): the
  // list shows it at once, and goes back if the server refuses it.
  const saveSort = useCallback(
    async (sort: SortOption, previous: SortOption, { quiet = false }: { quiet?: boolean } = {}) => {
      try {
        await api.updateList(list.id, { sortMode: sort });
        void onListsChanged();
      } catch (err) {
        if (quiet) return;
        setSortOverride(previous);
        showToast(`Couldn't save the sort (${reasonOf(err, "unknown error")})`, "error");
      }
    },
    [list.id, onListsChanged, showToast]
  );
  const setSortBy = (sort: SortOption) => {
    const previous = sortBy;
    setSortOverride(sort);
    setRenderLimit(RENDER_PAGE_SIZE);
    // The list's sort is the owner's (#1016): a collaborator's pick is for
    // this view only.
    if (isOwner) void saveSort(sort, previous);
  };
  const toggleSortDirection = () => {
    const next = !sortReversed;
    setSortReversed(next);
    setRenderLimit(RENDER_PAGE_SIZE);
    writeSortReversed(list.id, next);
  };

  // A sort picked in this browser before the list kept its own goes to the
  // list once, if the list is still in the default order; then it is dropped,
  // so a later change on another device isn't undone from here. A server
  // that doesn't know list sorts (no `sortMode`) keeps it where it is.
  useEffect(() => {
    if (!isOwner || list.sortMode === undefined || !forgetLegacySort(list.id)) return;
    if (legacySort && legacySort !== DEFAULT_SORT) void saveSort(legacySort, DEFAULT_SORT, { quiet: true });
    // Once per list: `list` changes identity on every lists refresh.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [list.id]);

  // Every path that loads items — the first load and the refetch after an undo
  // or a link sync — goes through here, and each cancels the one before it, so
  // a slow response can never land on top of a newer one. Leaving the list
  // (this view is keyed by it) aborts whatever is still out.
  //
  // A refetch is `quiet`: the grid stays as it is until the answer lands, so
  // it doesn't flash to skeletons and lose the scroll position.
  const loadItems = useCallback(async ({ quiet = false }: { quiet?: boolean } = {}) => {
    itemsRequestRef.current?.abort();
    const controller = new AbortController();
    itemsRequestRef.current = controller;
    const { signal } = controller;

    if (!quiet) setLoadingItems(true);
    setError(null);
    try {
      const { items: loaded } = await api.getListItems(list.id, signal);
      if (signal.aborted) return;
      setItems(loaded);
      // Arranging while the list refreshes (the title panel closing, a
      // return to the tab): the arrangement follows the list rather than
      // dropping what changed until the next reload (#996).
      setDraft((current) => (current ? rebaseDraft(current, loaded) : current));
    } catch (err) {
      if (signal.aborted) return;
      setError(reasonOf(err, "Failed to load items"));
    } finally {
      if (!signal.aborted) setLoadingItems(false);
    }
  }, [list.id]);

  useEffect(() => {
    void loadItems();
    return () => itemsRequestRef.current?.abort();
  }, [loadItems]);

  // The title panel is one of the ways out of a list (see the note at the top
  // of this file), and in; a close that wrote reads the items again, quietly
  // (#993).
  useOnTitleClose(({ wrote }) => {
    if (wrote) void loadItems({ quiet: true });
  });

  // Focus follows the confirm block in, landing on Cancel rather than Delete:
  // the block exists to make the second step deliberate.
  useEffect(() => {
    if (confirmDelete) cancelDeleteRef.current?.focus();
  }, [confirmDelete]);

  // Where else the list shows up, asked when the confirmation opens so it can
  // say what goes with it (#997). Unanswered, the confirmation still stands on
  // what it knows from the list itself.
  const [uses, setUses] = useState<ListUses | null>(null);
  useEffect(() => {
    if (!confirmDelete) return;
    const controller = new AbortController();
    api.getListUses(list.id, controller.signal).then(
      (answer) => {
        if (!controller.signal.aborted) setUses(answer);
      },
      () => {}
    );
    return () => {
      controller.abort();
      setUses(null);
    };
  }, [confirmDelete, list.id]);

  // What the add modal marks as "Added". Built from the full list rather than
  // what the search box narrows it to — a filtered-out item is still in it.
  const existingItemKeys = useMemo(() => new Set(items.map(itemKey)), [items]);

  // Every title the profile has watched (#1269), for the watched filter:
  // Discover's and the Shelf's answer, under their key, so a recent one shows
  // at once. Asked for only once that filter is first used; until there is an
  // answer the filter waits rather than hiding everything.
  const [watchedTitles, setWatchedTitles, watchedMeta] = useCachedState<string[]>(WATCHED_TITLES_CACHE_KEY, []);
  const [watchedKnown, setWatchedKnown] = useState(watchedMeta.hadCachedValue);
  const [watchedLoading, setWatchedLoading] = useState(false);
  const watchedRequestRef = useRef<AbortController | null>(null);
  useEffect(() => () => watchedRequestRef.current?.abort(), []);
  const watchedIds = useMemo(() => (watchedKnown ? new Set(watchedTitles) : null), [watchedKnown, watchedTitles]);
  const loadWatched = () => {
    if (watchedRequestRef.current) return;
    if (watchedMeta.isFresh()) {
      setWatchedKnown(true);
      return;
    }
    const controller = new AbortController();
    watchedRequestRef.current = controller;
    const hadAnswer = watchedKnown;
    if (!hadAnswer) setWatchedLoading(true);
    api.getWatchedTitles(controller.signal).then(
      (answer) => {
        if (controller.signal.aborted) return;
        setWatchedTitles([...answer.movies, ...answer.series]);
        setWatchedKnown(true);
        setWatchedLoading(false);
      },
      (err: unknown) => {
        if (controller.signal.aborted) return;
        // Asked again the next time the filter is used.
        watchedRequestRef.current = null;
        setWatchedLoading(false);
        // A cached answer is still shown; with none, the filter can't be applied.
        if (hadAnswer) return;
        setFilters((current) => ({ ...current, watched: "all" }));
        showToast(`Couldn't load what you've watched (${reasonOf(err, "unknown error")})`, "error");
      }
    );
  };

  const activeFilters = countActiveFilters(filters);
  const genreChoices = useMemo(() => genresOf(items), [items]);
  const displayedItems = useMemo(() => {
    const q = filterQuery.trim().toLowerCase();
    const matching = items.filter(
      (item) => (!q || itemName(item).toLowerCase().includes(q)) && matchesListFilters(item, filters, watchedIds)
    );
    return sortItems(matching, sortBy, sortReversed);
  }, [items, filterQuery, filters, watchedIds, sortBy, sortReversed]);
  const updateFilters = (next: Partial<ListFilterState>) => {
    setFilters((current) => ({ ...current, ...next }));
    setRenderLimit(RENDER_PAGE_SIZE);
    if (next.watched !== undefined && next.watched !== "all") loadWatched();
  };
  const clearFilters = () => {
    setFilters(NO_LIST_FILTERS);
    setRenderLimit(RENDER_PAGE_SIZE);
  };

  // What the grid is a window onto: the arrangement while arranging (all of
  // it, filter or not), the sorted and filtered titles otherwise. Arranging
  // renders the same growing slice as browsing; a few thousand draggable
  // cards at once is the cost the window exists to avoid.
  const windowLength = draft ? draft.length : displayedItems.length;

  useEffect(() => {
    const el = sentinelRef.current;
    if (!el || renderLimit >= windowLength) return;

    const observer = new IntersectionObserver(
      (entries) => {
        if (entries[0]?.isIntersecting) {
          setRenderLimit((prev) => Math.min(prev + RENDER_PAGE_SIZE, windowLength));
        }
      },
      { rootMargin: "800px" }
    );
    observer.observe(el);
    return () => observer.disconnect();
  }, [renderLimit, windowLength]);

  const visibleItems = displayedItems.slice(0, renderLimit);

  const handleDelete = async () => {
    setDeleting(true);
    setError(null);
    try {
      await api.deleteList(list.id);
      onDeleted();
    } catch (err) {
      setError(reasonOf(err, "Failed to delete list"));
      setDeleting(false);
    }
  };

  const handleLeave = async () => {
    if (leaving) return;
    setLeaving(true);
    try {
      await listMembersApi.leaveList(list.id);
      showToast(`Left “${list.name}”`, "success");
      onLeft();
    } catch (err) {
      showToast(`Couldn't leave the list (${reasonOf(err, "unknown error")})`, "error");
      setLeaving(false);
    }
  };

  const handleDuplicate = async () => {
    if (duplicating) return;
    setDuplicating(true);
    try {
      const { list: copy } = await duplicateList(list.id);
      showToast(`Duplicated as “${copy.name}”`, "success");
      onDuplicated(copy);
    } catch (err) {
      showToast(`Couldn't duplicate the list (${reasonOf(err, "unknown error")})`, "error");
      setDuplicating(false);
    }
  };

  // A smart list's titles as they are now, kept as an ordinary list (#1277):
  // in the order the view shows them, which is the order the copy keeps.
  const [freezing, setFreezing] = useState(false);
  // Whether this view is still the one on screen: a freeze that ends after
  // the user went back to the index (or to another list) doesn't take them away.
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  const handleFreeze = async () => {
    if (freezing) return;
    setFreezing(true);
    const suffix = " (frozen)";
    let copy: CatalogList | null = null;
    try {
      ({ list: copy } = await api.createList(
        `${list.name.slice(0, LIST_NAME_MAX - suffix.length)}${suffix}`,
        list.description || undefined
      ));
      const made = copy;
      const ordered = sortItems(items, sortBy, sortReversed);
      if (ordered.length > 0) {
        const { failed, error } = await inBulkChunks(ordered, (chunk) =>
          api.addToListBulk(
            made.id,
            chunk.map((item) => ({ type: item.type, imdbId: item.imdbId, title: itemName(item) }))
          )
        );
        if (failed.length > 0) throw error;
        await api.reorderList(made.id, ordered);
      }
      showToast(`Frozen as “${made.name}”`, "success");
      if (mounted.current) onDuplicated({ ...made, itemCount: ordered.length });
      else void onListsChanged();
    } catch (err) {
      const reason = reasonOf(err, "unknown error");
      // A copy made but not filled (or not put in order) isn't the frozen list
      // asked for: it goes, so trying again doesn't leave a second one behind.
      let kept: string | null = null;
      if (copy) {
        try {
          await api.deleteList(copy.id);
        } catch {
          kept = copy.name;
          void onListsChanged();
        }
      }
      showToast(
        kept
          ? `Couldn't freeze the list (${reason}). A partial copy, “${kept}”, is in your lists.`
          : `Couldn't freeze the list (${reason})`,
        "error"
      );
      if (mounted.current) setFreezing(false);
    }
  };

  // ─── Export (#1264) ───

  // The whole list in the order it is sorted, whatever the search or the
  // filters narrow the grid to: an export is of the list, not of a view of it.
  const exportItems = () => sortItems(items, sortBy, sortReversed);
  const canExport = !loadingItems && items.length > 0;
  const exportCsv = (build: (rows: readonly ListItemWithMeta[]) => string) =>
    downloadFile(build(exportItems()), exportFileName(listDisplayName(list), "csv"), "text/csv;charset=utf-8");
  const copyAsText = async () => {
    try {
      await copyText(toPlainText(exportItems()));
      showToast(`Copied ${plural(items.length, "title")} from ${listDisplayName(list)}`, "success");
    } catch {
      showToast("Couldn't copy the list", "error");
    }
  };

  // The art goes only when it changed: a choice whose title has since left
  // the list is kept by the server but would no longer pass its check.
  const saveDetails = async ({
    name,
    description,
    ranked,
    coverUrl,
    backdropUrl,
    rules,
  }: {
    name: string;
    description: string;
    ranked?: boolean | undefined;
    coverUrl?: string | null | undefined;
    backdropUrl?: string | null | undefined;
    rules?: SmartListRules | undefined;
  }) => {
    // Compared as the server stores them, so a name-only edit doesn't fill the
    // list again: no filters and empty filters are the same rules.
    const rulesChanged = isSmart && rules !== undefined && smartRulesKey(rules) !== smartRulesKey(list.rules ?? null);
    await api.updateList(list.id, {
      name,
      description,
      ...(rulesChanged ? { rules } : {}),
      ...(ranked !== undefined && ranked !== (list.ranked ?? false) ? { ranked } : {}),
      ...(coverUrl !== undefined && coverUrl !== (list.coverUrl ?? null) ? { coverUrl } : {}),
      ...(backdropUrl !== undefined && backdropUrl !== (list.backdropUrl ?? null) ? { backdropUrl } : {}),
    });
    await onListsChanged();
    // New rules mean new titles: the server has resolved them by now.
    if (rulesChanged) void loadItems({ quiet: true });
  };
  const loadArt = useCallback((signal: AbortSignal) => api.getListArt(list.id, signal), [list.id]);

  // ─── Reorder ───

  // Only the first rows of a long draft are rendered; End and positions count them all.
  const { rowProps, dragIndex, dragOverIndex, grabbedIndex, cancel: cancelGesture } = useDragReorder(
    (from, to) => setDraft((current) => (current ? moveItem(current, from, to) : current)),
    // Held while the order saves: a move then would be dropped when the save puts its draft in.
    { disabled: savingOrder, itemCount: draft?.length }
  );
  // Which titles the arrangement holds, whatever their order. When a refresh changes that
  // (#996), a drag or keyboard pick-up under way holds indices into rows that have moved, so
  // it is dropped rather than left to move the wrong title.
  const draftMembers = useMemo(() => (draft ? draft.map(itemKey).sort().join("\n") : null), [draft]);
  const previousMembers = useRef(draftMembers);
  useEffect(() => {
    const before = previousMembers.current;
    previousMembers.current = draftMembers;
    if (before !== null && draftMembers !== null && before !== draftMembers) cancelGesture();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- cancelGesture only touches the hook's own state
  }, [draftMembers]);
  // A row picked up from the keyboard stays rendered wherever it goes (End can send it past the
  // rendered rows), and after it is put down, so its grip keeps focus. The limit is raised during
  // render, so the row is never left out of a committed render.
  if (grabbedIndex !== null && grabbedIndex + 1 > renderLimit) setRenderLimit(grabbedIndex + 1);
  const draftRenderLimit = Math.max(renderLimit, (grabbedIndex ?? -1) + 1);

  const startArranging = () => {
    setSelecting(false);
    // The whole list is arranged, so nothing narrows it meanwhile.
    setFilterQuery("");
    setFilters(NO_LIST_FILTERS);
    setFiltersOpen(false);
    setDraft(sortItems(items, "manual"));
  };

  const saveOrder = async () => {
    if (!draft) return;
    const before = sortItems(items, "manual");
    const differs = (index: number) => itemKey(draft[index]!) !== itemKey(before[index] ?? draft[index]!);
    let first = 0;
    while (first < draft.length && !differs(first)) first += 1;
    if (first === draft.length) {
      setDraft(null);
      return;
    }
    let last = draft.length - 1;
    while (last > first && !differs(last)) last -= 1;
    setSavingOrder(true);
    try {
      // Only the stretch that moved: the whole list would be thousands of
      // titles for one drag, and past the server's cap on a large import.
      await api.reorderList(list.id, draft.slice(first, last + 1), first);
      // Anything the list gained that the arrangement doesn't hold stays on
      // the list, unarranged, rather than vanishing until a reload (#996).
      const draftKeys = new Set(draft.map(itemKey));
      setItems([
        ...draft.map((item, position) => ({ ...item, position })),
        ...items.filter((item) => !draftKeys.has(itemKey(item))),
      ]);
      setDraft(null);
      showToast("Order saved", "success");
      // The cover on the index follows the order.
      void onListsChanged();
    } catch (err) {
      if (err instanceof ApiError && (err.status === 409 || err.status === 400)) {
        // Changed elsewhere since it loaded (a title removed or added on
        // another device): read the list as it is now and carry the
        // arrangement over to it, still arranging, so Save can go again
        // rather than the arrangement being lost (#996).
        // The one items request, as loadItems keeps it: an older quiet load
        // landing after this would otherwise put a removed title back.
        itemsRequestRef.current?.abort();
        const controller = new AbortController();
        itemsRequestRef.current = controller;
        try {
          const { items: fresh } = await api.getListItems(list.id, controller.signal);
          if (controller.signal.aborted) return;
          setItems(fresh);
          setDraft(rebaseDraft(draft, fresh));
          showToast(
            "This list changed elsewhere, so the order wasn't saved. Your arrangement is kept for the titles still on it: check it and save again.",
            "error"
          );
        } catch {
          if (controller.signal.aborted) return;
          setDraft(null);
          void loadItems({ quiet: true });
          showToast("This list changed elsewhere, so the order wasn't saved. Arrange it again.", "error");
        }
        return;
      }
      showToast(`Couldn't save the order (${reasonOf(err, "unknown error")})`, "error");
    } finally {
      setSavingOrder(false);
    }
  };

  // ─── Select ───

  const selectedItems = items.filter((item) => selected.has(itemKey(item)));

  // The title toggled last (#1272): a Shift-click, or Shift+Space on a box,
  // sets every title shown between it and this one to the state it was given.
  const anchorRef = useRef<string | null>(null);
  // Shift held on the focused box when Space toggles it; a click says so itself.
  const shiftSpaceRef = useRef(false);
  const toggleSelected = (key: string, extend = false) => {
    const anchor = anchorRef.current;
    anchorRef.current = key;
    setSelected((prev) => {
      const next = new Set(prev);
      if (extend && anchor !== null && anchor !== key) {
        // In the order shown, so the current sort, search and filters decide the range.
        const keys = displayedItems.map(itemKey);
        const from = keys.indexOf(anchor);
        const to = keys.indexOf(key);
        if (from !== -1 && to !== -1) {
          const on = prev.has(anchor);
          for (const rangeKey of keys.slice(Math.min(from, to), Math.max(from, to) + 1)) {
            if (on) next.add(rangeKey);
            else next.delete(rangeKey);
          }
          return next;
        }
      }
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  };

  const allShownSelected = displayedItems.length > 0 && displayedItems.every((item) => selected.has(itemKey(item)));

  const endSelecting = () => {
    setSelecting(false);
    setSelected(new Set());
    anchorRef.current = null;
  };

  const undoRemove = async (removed: readonly ListItemWithMeta[], arrangement: ListItemWithMeta[] | null) => {
    // A title already back — another tab, the TV — is skipped by the server,
    // which is the same outcome as putting it back. Each comes back with the
    // addedAt it had (#1001), so the recent-first sort and the recent strip
    // read the same after an undo as before the removal.
    const { failed } = await inBulkChunks(removed, (chunk) =>
      api.addToListBulk(
        list.id,
        chunk.map((item) => ({
          type: item.type,
          imdbId: item.imdbId,
          title: itemName(item),
          addedAt: item.addedAt,
        }))
      )
    );
    if (arrangement) {
      try {
        await api.reorderList(list.id, arrangement);
      } catch {
        /* the titles are back; only their places were lost */
      }
    }
    if (failed.length > 0) showToast(`Couldn't put back ${plural(failed.length, "title")}`, "error");
    await Promise.all([loadItems({ quiet: true }), onListsChanged()]);
  };

  const removeSelected = async () => {
    const chosen = selectedItems;
    if (chosen.length === 0 || bulkBusy) return;
    const arrangement = arrangementOf(items);
    const chosenKeys = new Set(chosen.map(itemKey));
    setBulkBusy(true);
    // Optimistic: they leave the grid now, and the ones whose call fails come back.
    setItems((prev) => prev.filter((item) => !chosenKeys.has(itemKey(item))));
    try {
      const { done, failed, error } = await inBulkChunks(chosen, (chunk) => api.removeFromListBulk(list.id, chunk));
      if (failed.length > 0) {
        setItems((prev) => [...prev, ...failed.filter((item) => !prev.some((p) => itemKey(p) === itemKey(item)))]);
      }
      if (done.length === 0) {
        showToast(`Couldn't remove ${plural(chosen.length, "title")} (${reasonOf(error, "unknown error")})`, "error");
        return;
      }
      endSelecting();
      const undo = { action: { label: "Undo", onAction: () => void undoRemove(done, arrangement) } };
      if (failed.length > 0) {
        showToast(
          `Removed ${plural(done.length, "title")}; couldn't remove ${failed.length} (${reasonOf(error, "unknown error")})`,
          "error",
          undo
        );
      } else {
        showToast(done.length === 1 ? `Removed "${itemName(done[0]!)}"` : `Removed ${plural(done.length, "title")}`, "info", undo);
      }
      void onListsChanged();
    } finally {
      setBulkBusy(false);
    }
  };

  // The selection into another list, in chunks the server accepts: the half
  // of a move that adds, and the whole of a copy.
  const addToTarget = (target: CatalogList, chosen: readonly ListItemWithMeta[]) =>
    inBulkChunks(chosen, (chunk) =>
      api.addToListBulk(
        target.id,
        chunk.map((item) => ({ type: item.type, imdbId: item.imdbId, title: itemName(item) }))
      )
    );

  // Into the other list first, out of this one second, and only the ones that
  // made it across come out — a move that half fails leaves a title in both
  // lists, never in neither.
  const moveSelected = async (target: CatalogList) => {
    const chosen = selectedItems;
    if (chosen.length === 0 || bulkBusy) return;
    setBulkBusy(true);
    try {
      const { done: landed, failed } = await addToTarget(target, chosen);
      if (landed.length === 0) {
        showToast(`Couldn't move to ${target.name}`, "error");
        return;
      }
      const { done: moved, error } = await inBulkChunks(landed, (chunk) => api.removeFromListBulk(list.id, chunk));
      const movedKeys = new Set(moved.map(itemKey));
      setItems((prev) => prev.filter((item) => !movedKeys.has(itemKey(item))));
      if (moved.length < landed.length) {
        const notAdded = failed.length > 0 ? `; ${failed.length} couldn't be added to ${target.name}` : "";
        showToast(
          `Added to ${target.name}, but couldn't take ${plural(landed.length - moved.length, "title")} out of ${list.name} (${reasonOf(error, "unknown error")})${notAdded}`,
          "error"
        );
        void onListsChanged();
        return;
      }
      endSelecting();
      showToast(
        failed.length > 0
          ? `Moved ${plural(moved.length, "title")} to ${target.name}; ${failed.length} couldn't be moved`
          : `Moved ${plural(moved.length, "title")} to ${target.name}`,
        failed.length > 0 ? "error" : "success"
      );
      void onListsChanged();
    } finally {
      setBulkBusy(false);
    }
  };

  // Into another list and left in this one too (#1272).
  const copySelected = async (target: CatalogList) => {
    const chosen = selectedItems;
    if (chosen.length === 0 || bulkBusy) return;
    setBulkBusy(true);
    try {
      const { done, failed, error } = await addToTarget(target, chosen);
      if (done.length === 0) {
        showToast(`Couldn't copy to ${target.name} (${reasonOf(error, "unknown error")})`, "error");
        return;
      }
      endSelecting();
      showToast(
        failed.length > 0
          ? `Copied ${plural(done.length, "title")} to ${target.name}; ${failed.length} couldn't be copied`
          : `Copied ${plural(done.length, "title")} to ${target.name}`,
        failed.length > 0 ? "error" : "success"
      );
      void onListsChanged();
    } finally {
      setBulkBusy(false);
    }
  };

  // Mark watched (#1273): the films in the selection, each logged once with
  // its date unknown. Shows are skipped (a show is watched an episode at a
  // time), and so are films already watched: this is not a rewatch. One
  // after another, stopping at the first that fails (a 429 says to slow
  // down, not to try the rest). The server takes a logged film off the
  // watchlist when that setting is on, as it does for a single mark.
  const markWatchedSelected = async () => {
    const chosen = selectedItems;
    if (chosen.length === 0 || bulkBusy) return;
    setBulkBusy(true);
    // Every write goes to whichever profile is current when it is sent, so a
    // switch mid-run would log the rest of this profile's films to the other
    // one: stop at the first sign of it.
    const identity = currentIdentity();
    try {
      const films = chosen.filter((item) => item.type === "movie");
      const showsSkipped = chosen.length - films.length;
      let watched: { movies: string[]; series: string[] };
      try {
        watched = await api.getWatchedTitles();
      } catch (err) {
        showToast(`Couldn't mark them watched (${reasonOf(err, "unknown error")})`, "error");
        return;
      }
      if (currentIdentity() !== identity) return;
      const seen = new Set(watched.movies);
      const toLog = films.filter((item) => !seen.has(item.imdbId));
      const alreadyWatched = films.length - toLog.length;
      const logged: string[] = [];
      let failure: unknown = null;
      for (const film of toLog) {
        if (currentIdentity() !== identity) return;
        try {
          await api.logWatch({ type: "movie", imdbId: film.imdbId, watchedAt: new Date().toISOString(), dateUnknown: true });
          logged.push(film.imdbId);
        } catch (err) {
          failure = err;
          break;
        }
      }
      const notes = [
        showsSkipped > 0 ? `${plural(showsSkipped, "show")} skipped` : null,
        alreadyWatched > 0 ? `${alreadyWatched} already watched` : null,
      ]
        .filter((note) => note !== null)
        .map((note) => ` · ${note}`)
        .join("");
      if (logged.length > 0) {
        // What the watched filter, Discover and the Shelf read, with these in it.
        setWatchedTitles([...new Set([...watched.movies, ...watched.series, ...logged])]);
        setWatchedKnown(true);
        markWatchStateStale();
        // Off the watchlist on the server, so off it here too.
        if (list.kind === "watchlist") {
          void loadItems({ quiet: true });
          void onListsChanged();
        }
      }
      if (failure !== null) {
        // The selection stays, to try again: what was logged is skipped as watched then.
        showToast(
          `Marked ${logged.length} of ${plural(toLog.length, "film")} watched; couldn't mark the rest (${reasonOf(failure, "unknown error")})${notes}`,
          "error"
        );
        return;
      }
      endSelecting();
      showToast(
        logged.length > 0 ? `Marked ${plural(logged.length, "film")} watched${notes}` : `Nothing to mark watched${notes}`,
        logged.length > 0 ? "success" : "info"
      );
    } finally {
      setBulkBusy(false);
    }
  };

  // ─── Merge into… (#1265) ───

  // Only a list someone made takes the titles: the watchlist and the
  // collection each mean something of their own. The source can be the
  // watchlist too; the collection is what is owned, not a list to fold away.
  const mergeTargets = lists.filter((other) => other.kind === "custom" && other.id !== list.id);
  const canMergeFrom = list.kind === "custom" || list.kind === "watchlist";
  const closeMerge = () => {
    setMergeOpen(false);
    setMergeConfirm(null);
  };

  // Focus follows the picker in, and the confirm that replaces it.
  useEffect(() => {
    if (mergeOpen) mergePanelRef.current?.querySelector<HTMLButtonElement>("button:not(:disabled)")?.focus();
  }, [mergeOpen, mergeConfirm]);

  // This list's titles, in the order it is sorted, onto the end of the
  // target: titles already there are skipped, and this list is left as it
  // is. The adds are the same bulk path Copy to… takes; a target that was
  // arranged then gets its order back with the new titles after it, in one
  // call. One never arranged sorts new titles first by date added, which is
  // where they belong there.
  const mergeInto = async (target: CatalogList) => {
    if (merging) return;
    setMerging(true);
    try {
      let theirs: ListItemWithMeta[];
      try {
        ({ items: theirs } = await api.getListItems(target.id));
      } catch (err) {
        showToast(`Couldn't merge into ${target.name} (${reasonOf(err, "unknown error")})`, "error");
        return;
      }
      const theirKeys = new Set(theirs.map(itemKey));
      const ours = exportItems();
      const fresh = ours.filter((item) => !theirKeys.has(itemKey(item)));
      const already = ours.length - fresh.length;
      const alreadyNote = already > 0 ? `; ${already} ${already === 1 ? "was" : "were"} already there` : "";
      closeMerge();
      if (fresh.length === 0) {
        showToast(`Nothing to add: every title here is already in ${target.name}`, "info");
        return;
      }
      const { done, failed, error } = await addToTarget(target, fresh);
      if (done.length === 0) {
        showToast(`Couldn't merge into ${target.name} (${reasonOf(error, "unknown error")})`, "error");
        return;
      }
      // An arranged target's new titles have no place in it yet (the server
      // sorts them after the arranged ones), so they're moved to the end of
      // its order, in this list's order. Each move (`from`) names only the
      // stretch from the first title out of place, at most MAX_REORDER_ITEMS
      // of them: a longer stretch (thousands of older, never-arranged titles
      // after the new ones, say) is walked in windows, each moving the new
      // titles in it to its end. The order is read again before every move,
      // and the server refuses one (409) if another tab changed that stretch
      // meanwhile rather than overwriting it; then it's read and tried again.
      let orderNote = "";
      if (arrangementOf(theirs)) {
        const added = new Map(done.map((item, i) => [itemKey(item), i]));
        const rank = (item: Parameters<typeof itemKey>[0]) => added.get(itemKey(item)) ?? -1;
        const moveOnce = async (): Promise<boolean> => {
          const { items: now } = await api.getListItems(target.id);
          const current = sortItems(now, "manual");
          const present = new Set(current.map(itemKey));
          const wanted = [
            ...current.filter((item) => !added.has(itemKey(item))),
            ...done.filter((item) => present.has(itemKey(item))),
          ];
          let from = 0;
          while (from < current.length && itemKey(current[from]!) === itemKey(wanted[from]!)) from += 1;
          if (from >= current.length) return true;
          const window = current.slice(from, from + MAX_REORDER_ITEMS);
          const moved = window.filter((item) => added.has(itemKey(item)));
          const last = from + window.length >= current.length;
          // A window before the last has to let at least one older title past
          // the new ones, or the walk would never get any further.
          if (!last && moved.length >= MAX_REORDER_ITEMS) throw new Error("too many to place");
          const stretch = last
            ? wanted.slice(from)
            : [...window.filter((item) => !added.has(itemKey(item))), ...moved.sort((a, b) => rank(a) - rank(b))];
          await api.reorderList(target.id, stretch, from);
          return last;
        };
        try {
          let retried = false;
          for (;;) {
            try {
              if (await moveOnce()) break;
            } catch (err) {
              if (retried || !(err instanceof ApiError && err.status === 409)) throw err;
              retried = true;
            }
          }
        } catch {
          orderNote = "; couldn't put them at the end of its order";
        }
      }
      void onListsChanged();
      if (failed.length > 0) {
        showToast(
          `Added ${plural(done.length, "title")} to ${target.name}; couldn't add ${failed.length} (${reasonOf(error, "unknown error")})${alreadyNote}${orderNote}`,
          "error"
        );
      } else {
        showToast(
          `Added ${plural(done.length, "title")} to ${target.name}${alreadyNote}${orderNote}`,
          orderNote ? "error" : "success"
        );
      }
    } finally {
      setMerging(false);
    }
  };

  const moveTargets = lists.filter((other) => other.id !== list.id && takesTitles(other));
  const canArrange = canEdit && !isSmart && sortBy === "manual" && items.length > 1;
  // A ranked list numbers its titles in My order (#1268), when the grid is the
  // whole order: a search or a filter would number what is left instead.
  const showRanks = Boolean(list.ranked) && sortBy === "manual" && !filterQuery.trim() && activeFilters === 0;
  const iconButton =
    "flex h-9 w-9 flex-none items-center justify-center rounded-full border transition-colors hover:bg-[var(--surface)] hover:text-[var(--text)]";
  const iconButtonStyle = { borderColor: "var(--border-strong)", color: "var(--text-dim)" };

  return (
    <div className="flex flex-col">
      {/* The visible headline is the list's name; the page keeps a stable h1. */}
      <h1 className="sr-only">Lists</h1>

      {/* Header: back, name, count — and the list's actions in one row, over
          the list's chosen backdrop when it has one (#1006). */}
      <div className={`relative isolate mb-4 ${list.backdropUrl ? "px-3 pt-8" : ""}`}>
        <ListBackdrop src={list.backdropUrl} />
        <button
          type="button"
          onClick={onBack}
          className="-ml-1 mb-2 inline-flex items-center gap-1 rounded-lg px-1 py-0.5 text-xs font-medium hover:text-[var(--text)]"
          style={{ color: "var(--text-mute)" }}
        >
          <ArrowLeft className="h-3.5 w-3.5" />
          All lists
        </button>
        <div className="flex items-start gap-3">
          <div className="min-w-0 flex-1">
            <h2 className={`truncate ${PAGE_TITLE}`} style={{ color: "var(--text)" }}>{listDisplayName(list)}</h2>
            <p className="meta-row mt-1" style={{ color: "var(--text-mute)" }}>
              {loadingItems ? plural(list.itemCount, "title") : plural(items.length, "title")}
              {isSmart && " · Fills itself from TMDB · refreshed daily"}
              {list.owner && ` · Shared by ${list.owner.name} · ${canEdit ? "Can edit" : "Can view"}`}
            </p>
          </div>
          <div className="flex flex-none items-center gap-2">
            {isOwner && (
              <button
                type="button"
                onClick={() => setEditing(true)}
                aria-label={isSmart ? "Edit list details and rules" : "Edit list details"}
                className={iconButton}
                style={iconButtonStyle}
              >
                <Pencil className="h-3.5 w-3.5" />
              </button>
            )}
            {/* Custom lists only: the TV's list rows and Stremio's list catalogs serve no other kind. */}
            {isOwner && isOwnList(list) && !isKids && (
              <ShowOnTvMenu list={list} fullLoads={fullLoads} className="btn-secondary flex-none" onChanged={() => void onListsChanged()} />
            )}
            {/* Every kind: a watchlist can be copied into a list of its own
                (#1263) or exported (#1264). Only a custom list can be deleted. */}
            <ActionMenu
              label="More list actions"
              trigger={<MoreHorizontal className="h-4 w-4" />}
              triggerClassName={iconButton}
            >
              {(close) => (
                <>
                  {isSmart && (
                    <button
                      type="button"
                      onClick={() => {
                        close();
                        setEditing(true);
                      }}
                      className={menuItemClass}
                      style={{ color: "var(--text-dim)" }}
                    >
                      <Sparkles className="h-3.5 w-3.5" />
                      Edit rules
                    </button>
                  )}
                  {isSmart && (
                    <button
                      type="button"
                      // From the titles already loaded, like the exports.
                      disabled={!canExport || freezing}
                      onClick={() => {
                        close();
                        void handleFreeze();
                      }}
                      className={menuItemClass}
                      style={{ color: "var(--text-dim)" }}
                    >
                      <Snowflake className="h-3.5 w-3.5" />
                      Freeze as a list
                    </button>
                  )}
                  {!isSmart && (
                  <button
                    type="button"
                    disabled={duplicating}
                    onClick={() => {
                      close();
                      void handleDuplicate();
                    }}
                    className={menuItemClass}
                    style={{ color: "var(--text-dim)" }}
                  >
                    <CopyPlus className="h-3.5 w-3.5" />
                    Duplicate
                  </button>
                  )}
                  {canMergeFrom && (
                    <button
                      type="button"
                      // From the titles already loaded, like the exports.
                      disabled={!canExport || merging || mergeTargets.length === 0}
                      title={mergeTargets.length === 0 ? "Make another list to merge into first" : undefined}
                      onClick={() => {
                        close();
                        setConfirmDelete(false);
                        setMergeConfirm(null);
                        setMergeOpen(true);
                      }}
                      className={menuItemClass}
                      style={{ color: "var(--text-dim)" }}
                    >
                      <GitMerge className="h-3.5 w-3.5" />
                      Merge into…
                    </button>
                  )}
                  {/* Built from the titles already loaded, so not before they are. */}
                  <button
                    type="button"
                    disabled={!canExport}
                    onClick={() => {
                      close();
                      exportCsv(toImdbCsv);
                    }}
                    className={menuItemClass}
                    style={{ color: "var(--text-dim)" }}
                  >
                    <Download className="h-3.5 w-3.5" />
                    Export as IMDb CSV
                  </button>
                  <button
                    type="button"
                    disabled={!canExport}
                    onClick={() => {
                      close();
                      exportCsv(toLetterboxdCsv);
                    }}
                    className={menuItemClass}
                    style={{ color: "var(--text-dim)" }}
                  >
                    <Download className="h-3.5 w-3.5" />
                    Export as Letterboxd CSV
                  </button>
                  <button
                    type="button"
                    disabled={!canExport}
                    onClick={() => {
                      close();
                      void copyAsText();
                    }}
                    className={menuItemClass}
                    style={{ color: "var(--text-dim)" }}
                  >
                    <Copy className="h-3.5 w-3.5" />
                    Copy as text
                  </button>
                  {!isOwner && (
                    <button
                      type="button"
                      disabled={leaving}
                      onClick={() => {
                        close();
                        void handleLeave();
                      }}
                      className={`${menuItemClass} text-danger`}
                    >
                      <LogOut className="h-3.5 w-3.5" />
                      Leave list
                    </button>
                  )}
                  {isOwner && isOwnList(list) && (
                    <button
                      type="button"
                      onClick={() => {
                        close();
                        closeMerge();
                        setConfirmDelete(true);
                      }}
                      className={`${menuItemClass} text-danger`}
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                      Delete list
                    </button>
                  )}
                </>
              )}
            </ActionMenu>
            {/* Not while arranging: Save or Cancel first, so a title added
                mid-arrangement isn't left out of the order being saved (#996).
                Not on a smart list either: its rules choose its titles. */}
            {canEdit && !isSmart && (
              <button
                type="button"
                onClick={() => setShowAddModal(true)}
                disabled={draft !== null}
                title={draft !== null ? "Save or cancel the order first" : undefined}
                className="btn-primary flex-none"
              >
                <Plus className="h-4 w-4" />
                Add
              </button>
            )}
          </div>
        </div>
        {list.description && (
          <p className="mt-2 max-w-prose text-sm" style={{ color: "var(--text-dim)" }}>{list.description}</p>
        )}
      </div>

      {confirmDelete && (
        <div className="mb-4 rounded-xl border border-danger/40 bg-danger/10 px-4 py-3">
          <div className="mb-2 flex items-center gap-2">
            <AlertTriangle className="h-4 w-4 flex-none text-danger" />
            <p role="alert" className="text-xs font-semibold text-danger">Delete "{list.name}"?</p>
          </div>
          <p className="mb-2 text-xs" style={{ color: "var(--text-mute)" }}>
            This will remove the list and all its items.
            {list.link && ` Its ${LIST_LINK_SERVICE_NAMES[list.link.provider]} list is kept.`}
          </p>
          <DeleteListConsequences uses={uses} sharedNow={Boolean(list.sharePath)} />
          <div className="flex gap-2">
            <button type="button" disabled={deleting} onClick={() => void handleDelete()} className="btn-danger btn-sm">
              {deleting ? "Deleting…" : "Delete"}
            </button>
            <button ref={cancelDeleteRef} type="button" onClick={() => setConfirmDelete(false)} className="btn-secondary btn-sm">
              Cancel
            </button>
          </div>
        </div>
      )}

      {mergeOpen && (
        <div
          ref={mergePanelRef}
          role="group"
          aria-label="Merge into another list"
          className="mb-4 rounded-xl border px-4 py-3"
          style={{ borderColor: "var(--border)", background: "var(--bg-1)" }}
        >
          {mergeConfirm ? (
            // A linked list passes what it gains on to Trakt or MDBList, so
            // that is said before anything is added.
            <>
              <p className="mb-1 text-sm font-semibold" style={{ color: "var(--text)" }}>
                Merge into “{mergeConfirm.name}”?
              </p>
              <p className="mb-2 text-xs" style={{ color: "var(--text-mute)" }}>
                This also adds the titles to your linked {mergeConfirm.link ? LIST_LINK_SERVICE_NAMES[mergeConfirm.link.provider] : ""} list.
              </p>
              <div className="flex gap-2">
                <button type="button" disabled={merging} onClick={() => void mergeInto(mergeConfirm)} className="btn-primary btn-sm">
                  {merging ? "Merging…" : "Merge"}
                </button>
                <button type="button" onClick={closeMerge} className="btn-secondary btn-sm">
                  Cancel
                </button>
              </div>
            </>
          ) : (
            <>
              <p className="mb-1 text-sm font-semibold" style={{ color: "var(--text)" }}>
                Merge “{listDisplayName(list)}” into…
              </p>
              <p className="mb-2 text-xs" style={{ color: "var(--text-mute)" }}>
                Its titles go on the end of the list you pick, in this list's order. Titles already there are skipped, and this list stays as it is.
              </p>
              <div className="flex flex-wrap gap-2">
                {mergeTargets.map((target) => (
                  <button
                    key={target.id}
                    type="button"
                    disabled={merging}
                    onClick={() =>
                      // A TMDB link only pulls (#1279): nothing is passed on, so nothing to confirm.
                      target.link && target.link.provider !== "tmdb" ? setMergeConfirm(target) : void mergeInto(target)
                    }
                    className="btn-secondary btn-sm max-w-full"
                  >
                    <span className="truncate">{target.name}</span>
                  </button>
                ))}
                <button type="button" onClick={closeMerge} className="btn-secondary btn-sm">
                  Cancel
                </button>
              </div>
            </>
          )}
        </div>
      )}

      {error && (
        <p role="alert" className="mb-4 rounded-xl border border-danger/20 bg-danger/5 px-4 py-3 text-sm text-danger">{error}</p>
      )}

      {/* Search and sort on one row, then the mode switches beside them. */}
      {items.length > 0 && !draft && (
        <div className="mb-4 flex items-center gap-2">
          <div className="relative min-w-0 flex-1">
            <Search className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2" style={{ color: "var(--text-mute)" }} />
            <input
              value={filterQuery}
              onChange={(e) => {
                setFilterQuery(e.target.value);
                setRenderLimit(RENDER_PAGE_SIZE);
              }}
              placeholder="Search this list…"
              aria-label="Search within list"
              className="w-full rounded-full border py-2 pl-9 pr-3 text-sm field-control"
              style={{ borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-1)" }}
            />
          </div>
          <ListFiltersButton
            count={activeFilters}
            open={filtersOpen}
            onToggle={() => setFiltersOpen((open) => !open)}
            controls={filtersPanelId}
          />
          <label htmlFor={sortId} className="sr-only">Sort by</label>
          <SelectField
            id={sortId}
            value={sortBy}
            onChange={(e) => setSortBy(e.target.value as SortOption)}
            wrapperClassName="flex-none"
            className="rounded-full py-2 pl-3 pr-8 text-sm"
            style={{ color: "var(--text-dim)" }}
          >
            {(Object.entries(SORT_LABELS) as [SortOption, string][]).map(([value, label]) => (
              <option key={value} value={value}>{label}</option>
            ))}
          </SelectField>
          {sortBy !== "manual" && (
            <button
              type="button"
              onClick={toggleSortDirection}
              aria-pressed={sortReversed}
              aria-label="Reverse order"
              title={sortReversed ? "Back to the usual order" : "Reverse order"}
              className={`${iconButton} ${sortReversed ? "bg-accent-500/15 text-accent-text" : ""}`}
              style={sortReversed ? { borderColor: "var(--border-strong)" } : iconButtonStyle}
            >
              {sortReversed ? <ArrowDownUp className="h-4 w-4" /> : <ArrowUpDown className="h-4 w-4" />}
            </button>
          )}
          {canArrange && !selecting && (
            <button type="button" onClick={startArranging} aria-label="Reorder" title="Reorder" className={iconButton} style={iconButtonStyle}>
              <GripVertical className="h-4 w-4" />
            </button>
          )}
          {!isSmart && (
            <button
              type="button"
              onClick={() => (selecting ? endSelecting() : setSelecting(true))}
              aria-pressed={selecting}
              aria-label="Select"
              title="Select"
              className={`${iconButton} ${selecting ? "bg-accent-500/15 text-accent-text" : ""}`}
              style={selecting ? { borderColor: "var(--border-strong)" } : iconButtonStyle}
            >
              <CheckSquare className="h-4 w-4" />
            </button>
          )}
        </div>
      )}

      {items.length > 0 && !draft && filtersOpen && (
        <ListFiltersPanel
          id={filtersPanelId}
          filters={filters}
          onChange={updateFilters}
          onClear={clearFilters}
          genres={genreChoices}
          watchedLoading={watchedLoading}
        />
      )}

      {draft && (
        <div
          className="mb-4 flex flex-wrap items-center gap-2 rounded-xl border px-3 py-2"
          style={{ borderColor: "var(--border)", background: "var(--bg-1)" }}
        >
          <p className="min-w-0 flex-1 text-sm" style={{ color: "var(--text-dim)" }}>
            Drag the posters, or use the arrows, to arrange this list.
          </p>
          <button type="button" onClick={() => setDraft(null)} disabled={savingOrder} className="btn-secondary btn-sm">
            Cancel
          </button>
          <button type="button" onClick={() => void saveOrder()} disabled={savingOrder} className="btn-primary btn-sm">
            {savingOrder ? "Saving…" : "Save order"}
          </button>
        </div>
      )}

      {/* Items grid */}
      {loadingItems ? (
        <PosterGrid>
          {Array.from({ length: 8 }).map((_, i) => <PosterCardSkeleton key={i} />)}
        </PosterGrid>
      ) : items.length === 0 ? (
        isSmart ? (
          <EmptyState title="Nothing matches these rules yet">
            TMDB has no titles for this list's filters. Edit the rules to widen them.
          </EmptyState>
        ) : !canEdit ? (
          <EmptyState title="This list is empty">Titles {list.owner?.name ?? "its owner"} adds show up here.</EmptyState>
        ) : (
          <EmptyState title="This list is empty">
            Use <span className="font-semibold text-accent-text">Add</span> to search for titles and put them here.
          </EmptyState>
        )
      ) : draft ? (
        <PosterGrid>
          {draft.slice(0, draftRenderLimit).map((item, index) => {
            const name = itemName(item);
            return (
              <div
                key={itemKey(item)}
                {...rowProps(index)}
                className={`rounded-2xl transition-opacity ${dragIndex === index ? "opacity-40" : ""} ${
                  dragOverIndex === index && dragIndex !== index ? "ring-2 ring-accent-500 ring-offset-2 ring-offset-[var(--bg-0)]" : ""
                }`}
              >
                <PosterCard
                  poster={item.metadata?.poster}
                  name={name}
                  hover={false}
                  meta={metaRun(kindWord(item.type), item.metadata?.year)}
                  marker={list.ranked ? <RankBadge rank={index + 1} /> : undefined}
                />
                <div className="mt-1 flex justify-center">
                  <ReorderControls index={index} count={draft.length} label={name} disabled={savingOrder} onMove={(from, to) => setDraft((current) => (current ? moveItem(current, from, to) : current))} />
                </div>
              </div>
            );
          })}
        </PosterGrid>
      ) : displayedItems.length === 0 ? (
        <div className="flex flex-col items-center justify-center py-20 text-center">
          <div className="flex h-20 w-20 items-center justify-center rounded-full ring-1" style={{ backgroundColor: "var(--surface)", "--tw-ring-color": "var(--border)" } as React.CSSProperties}>
            <Search className="h-10 w-10" style={{ color: "var(--text-mute)" }} />
          </div>
          <p className={`mt-4 ${SECTION_TITLE}`} style={{ color: "var(--text-dim)" }}>No titles match</p>
          <p className="mt-1 text-sm" style={{ color: "var(--text-mute)" }}>
            {activeFilters > 0 ? "Nothing on this list matches every filter. Try loosening one." : "Try a different search term."}
          </p>
          {activeFilters > 0 && (
            <button type="button" onClick={clearFilters} className={`mt-3 ${EMPTY_STATE_ACTION}`}>
              Clear filters
            </button>
          )}
        </div>
      ) : (
        <PosterGrid className="content-in">
          {visibleItems.map((item, index) => {
            const name = itemName(item);
            const rating = item.metadata?.rating;
            const key = itemKey(item);
            const isSelected = selected.has(key);
            return (
              <PosterCard
                key={key}
                poster={item.metadata?.poster}
                name={name}
                onOpen={selecting ? undefined : () => openTitle(toSearchResult(item, list))}
                openLabel={`Open details for ${name}`}
                eager={index < 5}
                meta={metaRun(kindWord(item.type), item.metadata?.year)}
                rating={rating != null && rating > 0 ? { source: "tmdb", value: rating } : null}
                // The whole manual order is displayed and the window starts at
                // its top, so the index here is the title's place in it.
                // Not while selecting: the checkbox takes that corner.
                marker={showRanks && !selecting ? <RankBadge rank={index + 1} /> : undefined}
                selected={selecting && isSelected}
                selection={
                  selecting ? (
                    // The whole card is the label, so a tap anywhere on it
                    // toggles the box — and the box is a real checkbox.
                    <label className="absolute inset-0 cursor-pointer rounded-2xl">
                      <input
                        type="checkbox"
                        checked={isSelected}
                        onChange={(event) => {
                          const shift = (event.nativeEvent as MouseEvent).shiftKey === true || shiftSpaceRef.current;
                          shiftSpaceRef.current = false;
                          toggleSelected(key, shift);
                        }}
                        onKeyDown={(event) => {
                          if (event.key === " ") shiftSpaceRef.current = event.shiftKey;
                        }}
                        aria-label={`Select ${name}`}
                        className="absolute left-2 top-2 h-5 w-5 cursor-pointer accent-accent-500"
                      />
                    </label>
                  ) : undefined
                }
              />
            );
          })}
        </PosterGrid>
      )}
      {!loadingItems && renderLimit < windowLength && <div ref={sentinelRef} className="h-4" />}

      {selecting && (
        <SelectionToolbar
          count={selected.size}
          allSelected={allShownSelected}
          onToggleAll={() => setSelected(allShownSelected ? new Set() : new Set(displayedItems.map(itemKey)))}
          onDone={endSelecting}
        >
          {canEdit && moveTargets.length > 0 && (
            <ActionMenu
              label="Move to…"
              placement="above"
              trigger={
                <>
                  <ArrowRightLeft className="h-3.5 w-3.5" />
                  <span>Move to…</span>
                </>
              }
              triggerClassName="btn-secondary btn-sm disabled:opacity-50"
            >
              {(close) =>
                moveTargets.map((target) => (
                  <button
                    key={target.id}
                    type="button"
                    disabled={selected.size === 0 || bulkBusy}
                    onClick={() => {
                      close();
                      void moveSelected(target);
                    }}
                    className={menuItemClass}
                    style={{ color: "var(--text-dim)" }}
                  >
                    <span className="truncate">{target.name}</span>
                  </button>
                ))
              }
            </ActionMenu>
          )}
          {moveTargets.length > 0 && (
            <ActionMenu
              label="Copy to…"
              placement="above"
              trigger={
                <>
                  <Copy className="h-3.5 w-3.5" />
                  <span>Copy to…</span>
                </>
              }
              triggerClassName="btn-secondary btn-sm disabled:opacity-50"
            >
              {(close) =>
                moveTargets.map((target) => (
                  <button
                    key={target.id}
                    type="button"
                    disabled={selected.size === 0 || bulkBusy}
                    onClick={() => {
                      close();
                      void copySelected(target);
                    }}
                    className={menuItemClass}
                    style={{ color: "var(--text-dim)" }}
                  >
                    <span className="truncate">{target.name}</span>
                  </button>
                ))
              }
            </ActionMenu>
          )}
          <button
            type="button"
            onClick={() => void markWatchedSelected()}
            disabled={selected.size === 0 || bulkBusy}
            className="btn-secondary btn-sm"
          >
            <Check className="h-3.5 w-3.5" />
            Mark watched
          </button>
          {canEdit && (
            <button
              type="button"
              onClick={() => void removeSelected()}
              disabled={selected.size === 0 || bulkBusy}
              className="btn-danger btn-sm"
            >
              <Trash2 className="h-3.5 w-3.5" />
              Remove
            </button>
          )}
        </SelectionToolbar>
      )}

      {/* The link to Trakt or MDBList is set up once and rarely looked at, so it
          sits under the posters rather than between them and the header. */}
      {/* #1016: the other profiles in the account, beside the public link. */}
      {isOwner && list.kind === "custom" && !isKids && (
        <div className="mt-6">
          <ListMembersPanel list={list} onMessage={showToast} />
        </div>
      )}

      {isOwner && list.kind !== "collection" && !isSmart && (
        <div className="mt-6">
          <ListSharePanel list={list} onMessage={showToast} onChanged={() => void onListsChanged()} />
        </div>
      )}

      {isOwner && list.kind === "custom" && (
        <div className="mt-6">
          <ListLinkPanel
            list={list}
            onMessage={showToast}
            onChanged={() => {
              void onListsChanged();
              void loadItems({ quiet: true });
            }}
          />
        </div>
      )}

      {/* Where a custom list shows its link: the watchlist's is Trakt's own, made
          by connecting Trakt rather than here (#1280). */}
      {list.kind === "watchlist" && list.traktMirror && (
        <p className="mt-6 flex items-center gap-1.5 text-xs" style={{ color: "var(--text-mute)" }}>
          <RefreshCw className="h-3.5 w-3.5 flex-none" aria-hidden="true" />
          <span>
            Kept in step with your Trakt watchlist.{" "}
            <Link to="/settings?section=trakt" className="font-medium text-accent-text hover:underline">
              Trakt settings
            </Link>
          </span>
        </p>
      )}

      {showAddModal && (
        <AddItemModal
          listId={list.id}
          listName={list.name}
          existingKeys={existingItemKeys}
          onClose={() => setShowAddModal(false)}
          onAdded={(results) => {
            // Into the grid from what the search already knows, rather than a
            // refetch of the whole list per add: on a few thousand titles
            // that was the whole list again each time. A new title has no
            // place in an arranged order yet, so it sorts where the server
            // would put it.
            const addedAt = new Date().toISOString();
            const added = results.map(
              (result): ListItemWithMeta => ({
                listId: list.id,
                type: result.type,
                imdbId: result.imdbId,
                addedAt,
                position: null,
                title: result.name,
                metadata: {
                  name: result.name,
                  poster: result.poster,
                  year: result.year,
                  genres: result.genres,
                  rating: result.rating,
                },
              })
            );
            setItems((prev) => {
              const have = new Set(prev.map(itemKey));
              return [...prev, ...added.filter((item) => !have.has(itemKey(item)))];
            });
            void onListsChanged();
          }}
        />
      )}

      {editing && (
        <ListDetailsDialog
          title="Edit list"
          submitLabel="Save"
          initialName={list.name}
          initialDescription={list.description ?? ""}
          initialRanked={list.ranked ?? false}
          // #1000: the duplicate hint compares against the profile's other
          // lists — this one's own name is not a duplicate of itself.
          otherNames={lists.filter((other) => other.id !== list.id).map((other) => other.name)}
          // #1006: a cover and backdrop from the list's own titles, once it has any.
          art={
            list.itemCount > 0 || list.coverUrl || list.backdropUrl
              ? { coverUrl: list.coverUrl ?? null, backdropUrl: list.backdropUrl ?? null, load: loadArt }
              : undefined
          }
          initialRules={isSmart ? (list.rules ?? undefined) : undefined}
          onSubmit={saveDetails}
          onClose={() => setEditing(false)}
        />
      )}
    </div>
  );
}

/**
 * The lists page. The open list lives in the URL (`?list=`) so it can be
 * linked, bookmarked and reloaded, and so Back goes from a list to the index.
 */
export function ListsPage() {
  const [lists, setLists] = useCachedState<CatalogList[]>("lists:all", []);
  // Lists other profiles in the account shared with this one (#1016), the
  // rail's cache too. A kids profile receives none.
  const [sharedLists, setSharedLists] = useCachedState<CatalogList[]>("lists:shared", []);
  // A smart list pulls whatever TMDB's Discover gives, past a kids profile's limits.
  const isKids = useIsKidsProfile();
  const [searchParams, setSearchParams] = useSearchParams();
  const selectedListId = searchParams.get("list");
  // Deliberately false even when the cache seeded `lists`: this flag gates
  // "that list doesn't exist", and a list deleted on another device is still
  // present in a stale cache. That message waits for the fresh response.
  //
  // The exception is a cache only moments old, which the mount then trusts
  // instead of asking again (#976): a list deleted anywhere in this tab drops it.
  const [listsLoaded, setListsLoaded] = useState(() => isFresh("lists:all"));
  // Counts the server's full answers applied here, whatever asked for them. The sidebar's summary
  // shares the cache and can't move this, so a panel can tell a full answer from a summary.
  const [fullLoads, setFullLoads] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);

  // Pushing (rather than replacing) is what makes Back go from a list to the
  // index rather than off the page.
  const selectList = useCallback(
    (listId: string | null, options?: { replace?: boolean }) => {
      setSearchParams(
        (prev) => {
          const next = new URLSearchParams(prev);
          if (listId) next.set("list", listId);
          else next.delete("list");
          return next;
        },
        { replace: options?.replace ?? false }
      );
    },
    [setSearchParams]
  );

  // Numbers each load, so only the newest answer is applied: the mount's
  // request can still be out when a panel write asks again, and landing last
  // it would put back the counts and covers from before the write.
  const listsRequestRef = useRef(0);
  // The lists shared with this profile (#1016), beside its own and on their
  // own terms: a failure leaves the "Shared with you" group as it was rather
  // than failing the page. Only a successful answer can judge a link to a
  // shared list missing, as with the profile's own; a failed one is said as
  // that, with a retry, wherever it leaves a link unresolved.
  const sharedRequestRef = useRef(0);
  const [sharedLoaded, setSharedLoaded] = useState(() => isFresh("lists:shared"));
  const [sharedFailed, setSharedFailed] = useState(false);
  const loadShared = useCallback(
    async (signal?: AbortSignal) => {
      const request = ++sharedRequestRef.current;
      try {
        const { lists: shared } = await listMembersApi.getSharedLists(signal, { covers: true });
        if (signal?.aborted || request !== sharedRequestRef.current) return;
        setSharedLists(shared);
        setSharedLoaded(true);
        setSharedFailed(false);
      } catch {
        // The group stays as it was.
        if (!signal?.aborted && request === sharedRequestRef.current) setSharedFailed(true);
      }
    },
    [setSharedLists]
  );
  const loadLists = useCallback(async (signal?: AbortSignal) => {
    const request = ++listsRequestRef.current;
    setError(null);
    void loadShared(signal);
    try {
      const { lists: loaded } = await api.getLists(signal, { covers: true });
      // `setLists` writes through to the shared cache, so a response that
      // outlives the page has to be dropped here rather than filed under
      // whichever profile is active when it lands.
      if (signal?.aborted || request !== listsRequestRef.current) return;
      setLists(loaded);
      // Only a *successful* load can judge an unknown ID: marking this on
      // failure too would report a list missing when what failed was the
      // request that would have found it.
      setListsLoaded(true);
      setFullLoads((n) => n + 1);
    } catch (err) {
      if (signal?.aborted || request !== listsRequestRef.current) return;
      setError(reasonOf(err, "Failed to load lists"));
    }
  }, [setLists, loadShared]);

  // The sidebar writes the same cache entry from the light summary, which has no TV badges: a
  // fresh entry without them still needs this page's full answer. The cache is read here, in the
  // effect, so a summary the sidebar wrote after this page rendered counts too.
  useEffect(() => {
    const cached = readCache<CatalogList[]>("lists:all");
    const hasBadges = cached !== undefined && cached.every((list) => list.onTvHome !== undefined);
    const controller = new AbortController();
    // The shared lists are asked for all the same: the rail's summary of
    // them has no covers.
    if (isFresh("lists:all") && hasBadges) void loadShared(controller.signal);
    else void loadLists(controller.signal);
    return () => controller.abort();
  }, [loadLists, loadShared]);

  // "Copy to my Fetch" from a shared list's page (#1258): the copy is made
  // once, then the address drops the request and the copy opens. The ref
  // keeps StrictMode's second effect, and a re-render, from copying again.
  const copyValue = searchParams.get(COPY_SHARED_PARAM);
  const copyStartedRef = useRef<string | null>(null);
  const mountedRef = useRef(true);
  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);
  const { showToast } = useToast();
  useEffect(() => {
    if (copyValue === null || copyStartedRef.current === copyValue) return;
    copyStartedRef.current = copyValue;
    forgetSharedCopy();
    const dropParam = () =>
      setSearchParams(
        (prev) => {
          const next = new URLSearchParams(prev);
          next.delete(COPY_SHARED_PARAM);
          return next;
        },
        { replace: true }
      );
    const target = parseCopyShared(copyValue);
    if (!target) {
      dropParam();
      return;
    }
    // Off the address before the request goes out, so a reload while it is
    // out can't send a second one and make a second copy.
    dropParam();
    // Whose copy it is: after a profile switch (or a sign-out) the answer is
    // about someone else's lists, so it says nothing here.
    const identity = currentIdentity();
    void (async () => {
      try {
        const { list } = await copySharedList(target.listId, target.key);
        if (currentIdentity() !== identity) return;
        // Left for another page meanwhile: the copy is made and the toast says
        // so, but the user stays where they went.
        if (!mountedRef.current) {
          showToast(`Copied “${list.name}” to your lists`, "success");
          return;
        }
        setLists((prev) => (prev.some((l) => l.id === list.id) ? prev : [...prev, list]));
        // From the request's own render: the address it read, less the request.
        setSearchParams(
          (prev) => {
            const next = new URLSearchParams(prev);
            next.delete(COPY_SHARED_PARAM);
            next.set("list", list.id);
            return next;
          },
          { replace: true }
        );
        showToast(`Copied “${list.name}” to your lists`, "success");
        void loadLists();
      } catch (err) {
        if (currentIdentity() !== identity) return;
        showToast(
          err instanceof ApiError && err.status === 404
            ? "This list isn't shared any more"
            : `Couldn't copy the list (${reasonOf(err, "unknown error")})`,
          "error"
        );
      }
    })();
  }, [copyValue, loadLists, setLists, setSearchParams, showToast]);

  // A title added to or taken off a list in the panel moves that list's count
  // and maybe its cover, on the index and in the header of an open list.
  useOnTitleClose(({ wrote }) => {
    if (wrote) void loadLists();
  });

  const selectedList = lists.find((l) => l.id === selectedListId) ?? sharedLists.find((l) => l.id === selectedListId);
  // Not among the profile's own, and the shared lists didn't answer: it may
  // well be one of those, so that is what's said, not that it's gone.
  const sharedUnresolved = listsLoaded && sharedFailed && selectedListId !== null && !selectedList;
  const listNotFound = !sharedUnresolved && listsLoaded && sharedLoaded && selectedListId !== null && !selectedList;
  // Read by a Leave that lands after the view has moved on (#1016).
  const selectedListIdRef = useRef(selectedListId);
  useEffect(() => {
    selectedListIdRef.current = selectedListId;
  }, [selectedListId]);
  const listHref = useCallback(
    (listId: string) => {
      const next = new URLSearchParams(searchParams);
      next.set("list", listId);
      return { search: `?${next.toString()}` };
    },
    [searchParams]
  );

  // The built-in collection is a list nobody made; empty, it is a card of
  // nothing on the index. It turns up once something is in it — and a link
  // straight to it still opens it. The rail hides it by the same rule
  // (`isShownList`, shared so the two can't drift).
  const shownLists = useMemo(() => lists.filter(isShownList), [lists]);

  const createList = async ({ name, description, rules }: { name: string; description: string; rules?: SmartListRules }) => {
    const { list } = rules
      ? await api.createList(name, description || undefined, rules)
      : await api.createList(name, description || undefined);
    // In right away rather than after the reload (#1002): the list opens below
    // before the index's answer lands, and it stays open if that answer never
    // comes — a fresh list would otherwise read as "no longer exists" on a
    // failed reload, since `listsLoaded` is already true by then.
    setLists((prev) => (prev.some((l) => l.id === list.id) ? prev : [...prev, list]));
    selectList(list.id);
    void loadLists();
  };

  // The custom lists' new order (#1005), on the index and the rail (which
  // shares this cache) at once, and back as it was if the server refuses it.
  const arrangeLists = async (ordered: CatalogList[]) => {
    const before = lists;
    const ids = ordered.map((list) => list.id);
    const placed = new Set(ids);
    const byId = new Map(lists.map((list) => [list.id, list]));
    setLists([
      ...lists.filter((list) => !isOwnList(list)),
      ...ids.flatMap((id, position) => {
        const list = byId.get(id);
        return list ? [{ ...list, position }] : [];
      }),
      ...lists.filter((list) => isOwnList(list) && !placed.has(list.id)),
    ]);
    try {
      await api.reorderLists(ids);
    } catch (err) {
      setLists(before);
      throw err;
    }
    void loadLists();
  };

  return (
    <PageFrame>
      {error && (
        <p role="alert" className="mb-4 rounded-xl border border-danger/20 bg-danger/5 px-4 py-3 text-sm text-danger">{error}</p>
      )}

      {selectedListId === null ? (
        <ListsIndex
          lists={shownLists}
          shared={isKids ? [] : sharedLists}
          loading={!listsLoaded && lists.length === 0 && !error}
          onOpen={(listId) => selectList(listId)}
          listHref={listHref}
          onCreate={() => setCreating(true)}
          onArranged={arrangeLists}
        />
      ) : selectedList ? (
        <ListView
          key={selectedList.id}
          list={selectedList}
          lists={lists}
          fullLoads={fullLoads}
          onBack={() => selectList(null)}
          onListsChanged={loadLists}
          onDeleted={() => {
            // Back to the index, replacing the entry: Back shouldn't lead to
            // a list that no longer exists.
            selectList(null, { replace: true });
            void loadLists();
          }}
          onDuplicated={(copy) => {
            // In right away, as a new list is (#1002), so it opens before the
            // index's answer lands.
            setLists((prev) => (prev.some((l) => l.id === copy.id) ? prev : [...prev, copy]));
            selectList(copy.id);
            void loadLists();
          }}
          onLeft={() => {
            const left = selectedList.id;
            setSharedLists((prev) => prev.filter((l) => l.id !== left));
            // A Leave can land after the user went on to another list: it
            // drops the list it left, but only takes the user off that one.
            if (selectedListIdRef.current === left) selectList(null, { replace: true });
            void loadLists();
          }}
        />
      ) : sharedUnresolved ? (
        <>
          <h1 className="sr-only">Lists</h1>
          <SectionError
            variant="page"
            message="Couldn't load the lists shared with you"
            onRetry={() => {
              // An earlier answer, even an empty cached one, says nothing
              // until this one is in: no "no longer exists" meanwhile.
              setSharedFailed(false);
              setSharedLoaded(false);
              void loadShared();
            }}
          />
        </>
      ) : listNotFound ? (
        <>
          <h1 className="sr-only">Lists</h1>
          <EmptyState
            title="That list no longer exists"
            action={
              <button type="button" onClick={() => selectList(null)} className={EMPTY_STATE_ACTION}>
                All lists
              </button>
            }
          >
            It may have been deleted since you saved the link.
          </EmptyState>
        </>
      ) : (
        <>
          <h1 className="sr-only">Lists</h1>
          <PosterGrid>
            {Array.from({ length: 8 }).map((_, i) => <PosterCardSkeleton key={i} />)}
          </PosterGrid>
        </>
      )}

      {creating && (
        <ListDetailsDialog
          title="New list"
          submitLabel="Create"
          // #1000: the lists are already loaded; the hint needs nothing new.
          otherNames={lists.map((other) => other.name)}
          // #1277: a list that fills itself from Discover rules.
          offerSmart={!isKids}
          onSubmit={createList}
          onClose={() => setCreating(false)}
        />
      )}
    </PageFrame>
  );
}
