import { userMessage } from "../utils/userMessage";
import { lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useHorizontalScroll } from "../components/carousel-utils";
import { ScrollArrows } from "../components/ScrollArrows";
import { CarouselTrack } from "../components/CarouselTrack";
import { Link, useSearchParams } from "react-router";
import { CheckSquare, ChevronRight, Search } from "lucide-react";
import { browseGenre, canonicalGenres, canonicalGenreSet } from "../utils/genres";
import { useRovingRow } from "../hooks/useRovingRow";
import {
  api,
  ApiError,
  type CalendarEntry,
  type CatalogList,
  type CheckIn,
  type ListItemWithMeta,
  OfflineWriteQueuedError,
  type PlaybackProgress,
  type SeriesProgress,
  type WatchEvent,
  WATCH_STATE_STALE_EVENT,
} from "../api";
import { useOnTitleClose, useTitlePanel } from "../components/media-detail/titlePanel";
import { LoadErrorBanner } from "../components/LoadErrorBanner";
import { SectionError } from "../components/SectionError";
import { UpNextCard, type UpNextItem } from "../components/UpNextCard";
import { ShelfHero } from "../components/ShelfHero";
import { type CardActionsConfig, useCardActions } from "../components/CardQuickActions";
import { ProgressRuler } from "../components/ProgressRuler";
import { useListMembership } from "../hooks/useListMembership";
import { agendaWindow } from "../utils/calendarDate";
import { calendarDayLabel, calendarEntryDay, calendarEntryLabel, nextAiring } from "../utils/calendarEntry";
import { SegmentedControl, type SegmentedOption } from "../components/SegmentedControl";
import { SelectField } from "../components/SelectField";
import { SECTION_TITLE } from "../components/typography";
import { EmptyState } from "../components/EmptyState";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { FinishSetupCard } from "../components/setup/FinishSetupCard";
import { useCachedState } from "../hooks/useCachedState";
import { allFresh, invalidate } from "../utils/dataCache";
import { usePullToRefresh } from "../hooks/usePullToRefresh";
import { useToast } from "../hooks/useToast";
import { useRefreshOnReturn } from "../hooks/useRefreshOnReturn";
import { useRefreshWhileVisible, WATCH_STATE_REFRESH_MS } from "../hooks/useRefreshWhileVisible";
import { useMarkNextEpisode } from "../hooks/useMarkNextEpisode";
import { WatchDateModal } from "../components/media-detail/LazyWatchDateModal";
import type { WatchWhen } from "../components/media-detail/detailPanelUtils";
import { loadEpisodeAirDate, loadMovieReleaseDate } from "../utils/releaseDates";
import { loadErrorMessage } from "../utils/loadError";
import { timeAgo } from "../utils/timeAgo";
import {
  applyShelfFilter,
  buildShelf,
  countByKind,
  isResumedNextEpisode,
  metaWithoutKind,
  ratingKey,
  shelfEntryFromPlayback,
  parseTime,
  planUpNext,
  foldForMatch,
  shelfEntryFromSeriesProgress,
  sortShelf,
  withLibraryFacts,
  SHELF_FILTERS,
  SHELF_ITEMS_CACHE_KEY,
  SHELF_SORTS,
  type ShelfEntry,
  type ShelfFilter,
  type ShelfRuler,
  type ShelfSort,
} from "./shelf";
import { PosterGrid } from "../components/PosterGrid";
import { useWindowedGrid } from "../hooks/useWindowedGrid";
import { PosterCard, PosterCardSkeleton } from "../components/PosterCard";
import { cacheKeys, type AnyCacheKey } from "../utils/cacheKeys";

// Only an empty shelf draws it, so it stays off the cold start.
const ShelfStarter = lazy(() => import("../components/ShelfStarter").then((m) => ({ default: m.ShelfStarter })));
// Only select mode draws it (#1090), likewise.
const ShelfSelectionToolbar = lazy(() =>
  import("../components/ShelfSelectionToolbar").then((m) => ({ default: m.ShelfSelectionToolbar }))
);
// Only `?tag=` draws it, and it does the fetching (#1117).
const ShelfTagChip = lazy(() => import("../components/ShelfTagChip").then((m) => ({ default: m.ShelfTagChip })));

/*
 * The Shelf.
 *
 * Lists and History were separate destinations for one idea, separated by the
 * table each thing happened to be stored in. This page is that idea with
 * the tabs removed: everything you track, in one grid, behind one filter, with
 * whatever you are part-way through pinned above it.
 *
 * The unification is only worth doing if it costs no precision, so nothing here
 * flattens a show and a film into a shared percentage — see `shelf.ts`, where
 * each kind's units are chosen, and `ProgressRuler`, which draws episodes as
 * ticks and continuous quantities as a bar. A grid of forty tells you what is
 * part-watched, and in what unit, with no badge and no hover.
 *
 * The pages this replaces as a *browsing* surface still exist as the places you
 * manage things: /lists creates and edits lists, /history is the full log. They are reachable from the rail's
 * "Manage" group, and from the tab bar's "More" sheet.
 */

/**
 * Shared with Discover's `dash:progress`. Two surfaces asking the same question should not each pay
 * for it, and arriving on either from the other then paints in the first frame.
 */
const PROGRESS_CACHE_KEY = cacheKeys.progress;
const PLAYBACK_CACHE_KEY = cacheKeys.shelfPlayback;
const LISTS_CACHE_KEY = cacheKeys.shelfLists;
/** Shared with Discover, which asks the same question. */
const CHECKIN_CACHE_KEY = cacheKeys.checkin;
/** Under `dash:` so a watch logged anywhere drops it (`invalidatedCachePrefixes`). */
const LAST_EVENT_CACHE_KEY = cacheKeys.lastEvent;
/**
 * Every title ever watched, for the library's watched marks — Discover's
 * answer to the same question, under its key. Best-effort and not one of the
 * opening keys: an API from before `/watch/titles` would otherwise make every
 * visit reload the whole page to ask it again.
 */
const WATCHED_TITLES_CACHE_KEY = cacheKeys.watchedTitles;
/** Discover's "Coming up", read for the hero's last fallback: the next thing airing. */
const CALENDAR_CACHE_KEY = cacheKeys.calendar;
/**
 * Everything the opening load answers. All fresh and the mount asks for none
 * of it again (#976) — coming back to the Shelf from another page a few seconds
 * later costs no requests.
 */
const OPENING_LOAD_KEYS = [
  SHELF_ITEMS_CACHE_KEY,
  LISTS_CACHE_KEY,
  PROGRESS_CACHE_KEY,
  PLAYBACK_CACHE_KEY,
  CHECKIN_CACHE_KEY,
  LAST_EVENT_CACHE_KEY,
] as const;

/** What a watch on the TV changes: Up next, the resume points, what is playing and the newest watch. */
const WATCH_STATE_KEYS = [PROGRESS_CACHE_KEY, PLAYBACK_CACHE_KEY, CHECKIN_CACHE_KEY, LAST_EVENT_CACHE_KEY] as const;

/* ─── The filter row ───────────────────────────────────────── */

/**
 * The kind filter, as options for the segmented control.
 *
 * The counts moved out of the labels and into the accessible names. They were
 * carried as a second number inside each button — "Shows 12" — which is a
 * useful fact and the wrong place for it: a segmented control is a row of peers
 * whose widths are fixed and equal, and labels each carrying a variable
 * number is how that row starts wrapping on a 320px phone. The page already
 * writes the totals out under its title, and the Library header repeats the
 * count for whatever filter is on.
 *
 * The fact itself is not lost. It stays in the announced name — "Shows, 12
 * titles" — which is where it was doing the most work anyway: it is the reason
 * an empty kind can be disabled rather than hidden, and a disabled control with
 * no explanation is the thing that reads as a fault.
 */
function kindOptions(counts: Record<ShelfFilter, number>): SegmentedOption<ShelfFilter>[] {
  return SHELF_FILTERS.map((filter) => {
    const count = counts[filter.value];
    return {
      value: filter.value,
      label: filter.label,
      // The visible label leads, which is what SC 2.5.3 asks of a name longer
      // than its text.
      ariaLabel: `${filter.label}, ${count} ${count === 1 ? "title" : "titles"}`,
      // A kind with nothing in it is still shown, but disabled — hiding it
      // would make the row change length as a library grows, and a viewer who
      // has learned where "Films" sits would find "Shows" there instead.
      disabled: count === 0,
    };
  });
}

/* ─── Loading ──────────────────────────────────────────────── */

/**
 * The library: every row of every list, in one request. An API from before
 * that route existed answers 404, and gets asked list by list as it used to be
 * — slower, but the page still fills.
 */
/** The library, and whether every list in it answered (`complete`). */
async function getLibrary(signal: AbortSignal): Promise<{ items: ListItemWithMeta[]; complete: boolean }> {
  try {
    return { items: (await api.getAllListItems(signal)).items, complete: true };
  } catch (err) {
    if (!(err instanceof ApiError) || err.status !== 404) throw err;
    const { lists } = await api.getLists(signal);
    let complete = true;
    const pages = await Promise.all(
      lists.map((list) =>
        api
          .getListItems(list.id, signal)
          .then((res) => res.items)
          .catch(() => {
            complete = false;
            return [] as ListItemWithMeta[];
          })
      )
    );
    return { items: pages.flat(), complete };
  }
}

/* ─── Up Next ──────────────────────────────────────────────── */

/**
 * The Shelf while its first answer is out: the Up next row and the library
 * grid, at the sizes they land at, so nothing moves when the real cards
 * arrive. A centred spinner here meant the whole page jumped twice — once when
 * it went, and again as the row and grid pushed down past where it had been.
 */
function ShelfSkeleton() {
  return (
    <div className="mt-6 flex flex-col gap-7" role="status" aria-busy="true">
      <span className="sr-only">Loading your shelf…</span>
      <div aria-hidden="true">
        <div className="skeleton min-h-[17rem] rounded-3xl sm:min-h-[19rem] lg:min-h-[21rem]" />
        <div className="mt-3 hidden min-w-0 gap-3 overflow-hidden sm:flex">
          {Array.from({ length: 4 }).map((_, i) => (
            <div key={i} className="skeleton aspect-video w-[15rem] flex-none rounded-2xl" />
          ))}
        </div>
      </div>
      <LibraryGhost />
    </div>
  );
}

/** The library's heading and grid, not there yet. */
function LibraryGhost() {
  return (
    <div aria-hidden="true">
      <div className="skeleton mb-3 h-6 w-24 rounded" />
      <PosterGrid density="library">
        {Array.from({ length: 12 }).map((_, i) => (
          <PosterCardSkeleton key={i} />
        ))}
      </PosterGrid>
    </div>
  );
}

/* ─── A cell in the grid ───────────────────────────────────── */

/**
 * One cell of the library: the shared poster card, with the kind as the first
 * token of its meta run rather than a badge over the art — the same cell for
 * shows and films, so the run underneath is where they differ.
 *
 * It carries what the library knows about the title: the watched tick, the
 * lists it is in, the ruler when it is part-watched (a narrowed library keeps
 * those in the grid rather than pinned above), and the quick actions — the
 * hover cluster and the long-press sheet.
 */
function ShelfCell({
  entry,
  eager,
  myRating,
  watched,
  inLists,
  ruler,
  actions,
  onOpen,
  selection,
}: {
  entry: ShelfEntry;
  eager: boolean;
  /** Shown while the library is sorted by it, so the order has its reason beside it. */
  myRating: number | null;
  watched: boolean;
  inLists: readonly string[];
  ruler: ShelfRuler | null;
  actions: CardActionsConfig | null;
  onOpen: () => void;
  /** In select mode: whether the card is picked, and how to flip it. A tap selects rather than opens. */
  selection?: { selected: boolean; onToggle: () => void } | undefined;
}) {
  // No quick actions while selecting: the tap is the selection's.
  const quick = useCardActions(selection ? null : actions);
  return (
    <PosterCard
      poster={entry.art}
      name={entry.title}
      onOpen={selection ? undefined : onOpen}
      selected={!!selection?.selected}
      selection={
        selection ? (
          // As on the Lists page: the whole card is the label, so a tap
          // anywhere on it toggles the box, and the box is a real checkbox.
          <label className="absolute inset-0 cursor-pointer rounded-2xl">
            <input
              type="checkbox"
              checked={selection.selected}
              onChange={selection.onToggle}
              aria-label={`Select ${entry.title}`}
              className="absolute left-2 top-2 h-5 w-5 cursor-pointer accent-accent-500"
            />
          </label>
        ) : undefined
      }
      openLabel={`Open details for ${entry.title}`}
      eager={eager}
      meta={entry.meta}
      rating={myRating != null ? { source: "mine", value: myRating } : null}
      watched={watched}
      inLists={inLists}
      progress={
        ruler ? (
          <ProgressRuler
            value={ruler.value}
            total={ruler.total}
            partial={ruler.partial}
            discrete={ruler.discrete}
            label={ruler.label}
            onArt
          />
        ) : undefined
      }
      actions={quick.cluster}
      onLongPress={quick.onLongPress}
    >
      {quick.overlays}
    </PosterCard>
  );
}

/**
 * The hero for a title from the watchlist, when nothing is in progress: its
 * "Mark watched" is the cards' own, so a film asks when, as everywhere.
 */
function WatchlistHero({ entry, actions, onOpen }: { entry: ShelfEntry; actions: CardActionsConfig; onOpen: () => void }) {
  const quick = useCardActions(actions);
  const film = entry.kind === "film";
  return (
    <>
      <ShelfHero
        kicker="From your Watchlist"
        kickerId="shelf-hero"
        title={entry.title}
        art={entry.item?.background ?? entry.art}
        artIsBackdrop={!!entry.item?.background}
        meta={entry.meta}
        action={{
          text: "Mark watched",
          label: film ? `Mark watched: ${entry.title}` : `Mark watched: the next episode of ${entry.title}`,
          onClick: quick.markWatched,
          busy: quick.marking,
          icon: "check",
        }}
        onDetails={onOpen}
      />
      {quick.overlays}
    </>
  );
}

/* ─── The page ─────────────────────────────────────────────── */

export function ShelfPage() {
  const [searchParams, setSearchParams] = useSearchParams();
  const filterParam = searchParams.get("kind");
  const filter: ShelfFilter = SHELF_FILTERS.some((f) => f.value === filterParam)
    ? (filterParam as ShelfFilter)
    : "all";
  // `/?genre=Drama` — what a genre on the Stats page links to. Not a control of
  // its own on this page: it arrives by link and is cleared from the chip it
  // shows up as.
  const genre = searchParams.get("genre")?.trim() || null;
  const searchGenre = genre ? browseGenre(genre) : null;
  const sortParam = searchParams.get("sort");
  const sort: ShelfSort = SHELF_SORTS.some((s) => s.value === sortParam) ? (sortParam as ShelfSort) : "added";
  // `/?list=<id>` — the Library narrowed to one list. Like a genre, a question
  // about the whole library, so it is answered from all of it.
  const listParam = searchParams.get("list") || null;
  // `/?unwatched=1` — the Library without what the profile has already seen.
  // A show counts as seen once any episode is (that is what `watchedTitles`
  // holds), so it means films never watched and shows never started.
  const unwatchedOnly = searchParams.get("unwatched") === "1";
  // `/?tag=<id>` (#1117): the same, for the titles with one tag. The chip
  // fetches which those are; until it answers, nothing matches.
  const tagParam = searchParams.get("tag") || null;
  const [tagged, setTagged] = useState<{ id: string; keys: ReadonlySet<string> } | null>(null);

  const [items, setItems, itemsMeta] = useCachedState<ListItemWithMeta[]>(SHELF_ITEMS_CACHE_KEY, []);
  const [lists, setLists] = useCachedState<CatalogList[]>(LISTS_CACHE_KEY, []);
  // Asked for only once the Library is sorted by it: most visits never are.
  const [ratings, setRatings] = useState<ReadonlyMap<string, number> | null>(null);
  const [ratingsFailed, setRatingsFailed] = useState(false);
  const [progress, setProgress] = useCachedState<SeriesProgress[]>(PROGRESS_CACHE_KEY, []);
  const [playback, setPlayback] = useCachedState<PlaybackProgress[]>(PLAYBACK_CACHE_KEY, []);
  const [checkin, setCheckin] = useCachedState<CheckIn | null>(CHECKIN_CACHE_KEY, null);
  const [lastEvent, setLastEvent] = useCachedState<WatchEvent | null>(LAST_EVENT_CACHE_KEY, null);
  const [watchedTitles, setWatchedTitles] = useCachedState<string[]>(WATCHED_TITLES_CACHE_KEY, []);
  const [calendar, setCalendar] = useCachedState<CalendarEntry[]>(CALENDAR_CACHE_KEY, []);

  const hadLibrary = itemsMeta.hadCachedValue;
  const [loading, setLoading] = useState(!hadLibrary);
  const [error, setError] = useState<string | null>(null);
  // Whether there is a real answer on screen — from this load or the cache.
  // Before a load has succeeded, an empty shelf is not an answer, it is a guess.
  const [loaded, setLoaded] = useState(hadLibrary);
  const [playbackBusyId, setPlaybackBusyId] = useState<string | null>(null);
  const loadAbortRef = useRef<AbortController | null>(null);

  const { showToast } = useToast();
  const { openTitle } = useTitlePanel();

  // Counts the watch-state changes made here, so a full load that began before
  // one doesn't put its older answer back over it.
  const watchWrites = useRef(0);
  // Whether anything is on the page yet, from the cache or a load.
  const shown = useRef(hadLibrary);
  // Whether a whole load has been put on the page, now or in the cache.
  const hadLoad = useRef(hadLibrary);
  const load = useCallback(async () => {
    loadAbortRef.current?.abort();
    const controller = new AbortController();
    loadAbortRef.current = controller;
    const signal = controller.signal;
    const writesBefore = watchWrites.current;
    setError(null);

    try {
      // The six questions the page opens with, asked at once — six however
      // many lists the profile has, since the library comes back as one answer.
      // Each one that isn't the shelf itself is allowed to fail on its own: a
      // broken check-in should cost the row its "42 min left", not the grid.
      //
      // A failure's stand-in (`[]`, no check-in) is shown but not kept as an
      // answer: written through, it would make the key fresh, and the next
      // mount within the window would skip the load (`OPENING_LOAD_KEYS`) and
      // never ask the failed question again.
      const failed: AnyCacheKey[] = [];
      const optional = <T,>(key: AnyCacheKey, request: Promise<T>, fallback: T): Promise<T> =>
        request.catch(() => {
          failed.push(key);
          return fallback;
        });
      const upNextKeys: AnyCacheKey[] = [PROGRESS_CACHE_KEY, CHECKIN_CACHE_KEY, PLAYBACK_CACHE_KEY];
      const upNext = Promise.all([
        optional(PROGRESS_CACHE_KEY, api.getSeriesProgress(signal), [] as SeriesProgress[]),
        optional(CHECKIN_CACHE_KEY, api.getCheckin(signal), { checkin: null }),
        optional(PLAYBACK_CACHE_KEY, api.getPlayback(signal), { playback: [] as PlaybackProgress[] }),
      ]);
      // On an empty page Up next is drawn as soon as its own three questions
      // are answered, all of them, rather than after the library (#1735). Over
      // anything already shown it waits for the rest, as it does when one failed.
      if (!shown.current) {
        void upNext.then(([progressRes, checkinRes, playbackRes]) => {
          if (loadAbortRef.current !== controller || signal.aborted) return;
          if (failed.some((key) => upNextKeys.includes(key)) || watchWrites.current !== writesBefore) return;
          shown.current = true;
          setProgress(progressRes ?? []);
          setCheckin(checkinRes.checkin);
          setPlayback(playbackRes.playback ?? []);
        });
      }
      const [lists, library, [progressRes, checkinRes, playbackRes], historyRes, watchedRes] = await Promise.all([
        api.getLists(signal),
        getLibrary(signal),
        upNext,
        optional(LAST_EVENT_CACHE_KEY, api.getWatchHistory(1, 0, { signal }), [] as WatchEvent[]),
        // The watched marks. A failure costs the marks, not the page, and
        // isn't written as an answer (see WATCHED_TITLES_CACHE_KEY).
        api.getWatchedTitles(signal).catch(() => null),
      ]);

      if (loadAbortRef.current !== controller) return;
      setLists(lists.lists);
      setItems(library.items);
      // A list that failed is missing from what is shown; kept as a fresh
      // answer, a return within the window would never ask for it again.
      if (!library.complete) failed.push(SHELF_ITEMS_CACHE_KEY);
      // Marked or dismissed while this was out (a pull runs it under a page in
      // use): its watch state predates that, so only the library is taken.
      const watchStateHolds = watchWrites.current === writesBefore;
      if (watchStateHolds) {
        setProgress(progressRes ?? []);
        setCheckin(checkinRes.checkin);
        setLastEvent(historyRes[0] ?? null);
        setPlayback(playbackRes.playback ?? []);
        if (watchedRes) setWatchedTitles([...watchedRes.movies, ...watchedRes.series]);
      } else if (!hadLoad.current && watchedRes) {
        // Something in an early Up next was marked or dismissed: there are no
        // marks yet for this to be older than, but for what was just marked.
        setWatchedTitles((prev) => [...new Set([...prev, ...watchedRes.movies, ...watchedRes.series])]);
      }
      // The setters wrote the stand-ins through; drop those entries so the keys
      // read as missing. What is on screen stays — an empty read is ignored by
      // the subscribers (see useCachedState). Exact keys: none of these is a
      // prefix of another cached key.
      for (const key of failed) {
        if (watchStateHolds || key === SHELF_ITEMS_CACHE_KEY) invalidate(key);
      }
      setLoaded(true);
      shown.current = true;
      hadLoad.current = true;
    } catch (err) {
      if (err instanceof DOMException && err.name === "AbortError") return;
      if (loadAbortRef.current !== controller) return;
      setError(loadErrorMessage(err, "your shelf"));
    } finally {
      if (loadAbortRef.current === controller) setLoading(false);
    }
  }, [setItems, setLists, setProgress, setPlayback, setCheckin, setLastEvent, setWatchedTitles]);

  useEffect(() => {
    if (allFresh(OPENING_LOAD_KEYS)) return;
    void load();
    return () => loadAbortRef.current?.abort();
  }, [load]);

  // A return's or a pull's load ends with the page too, not only the mount's.
  useEffect(() => () => loadAbortRef.current?.abort(), []);

  // Coming back to a Shelf left open (another tab, the installed app in the
  // background, the connection back): asked again once the answers are no
  // longer fresh, so Up next and "42 min left" follow what was watched on the
  // TV meanwhile (#1104).
  useRefreshOnReturn(() => {
    if (!allFresh(OPENING_LOAD_KEYS)) void load();
  });
  // Pulled down in the installed app: the same load, asked for by hand.
  usePullToRefresh(() => load());

  /*
   * Left open on screen beside the TV, the Shelf asks for its watch state again
   * every half minute: Up next, the resume points and what is playing, so an
   * episode finished (or started) on the TV shows here without a reload. The
   * lists and the library aren't asked; a watch doesn't change them. One read
   * at a time, and a failure leaves what is shown.
   */
  const watchStateAbort = useRef<AbortController | null>(null);
  // Shared with `refreshProgress` below: a mark or an Undo started after this
  // read began makes its answer stale, so it is dropped rather than put back
  // over the newer one.
  const refreshGeneration = useRef(0);
  useEffect(() => () => watchStateAbort.current?.abort(), []);
  const refreshWatchState = useCallback(
    (force: boolean) => {
      if (!force && allFresh(WATCH_STATE_KEYS, WATCH_STATE_REFRESH_MS / 2)) return;
      if (!force && watchStateAbort.current && !watchStateAbort.current.signal.aborted) return;
      if (force) ++watchWrites.current;
      watchStateAbort.current?.abort();
      const controller = new AbortController();
      watchStateAbort.current = controller;
      const generation = ++refreshGeneration.current;
      const { signal } = controller;
      void Promise.all([
        api.getSeriesProgress(signal),
        api.getPlayback(signal),
        api.getCheckin(signal),
        api.getWatchHistory(1, 0, { signal }),
        // The watched marks: a film finished on the TV leaves the watchlist
        // pick, rather than coming back as the "unwatched" pick it was.
        api.getWatchedTitles(signal).catch(() => null),
      ])
        .then(([progressRes, playbackRes, checkinRes, historyRes, watchedRes]) => {
          if (signal.aborted || generation !== refreshGeneration.current) return;
          setProgress(progressRes ?? []);
          setPlayback(playbackRes.playback ?? []);
          setCheckin(checkinRes.checkin);
          setLastEvent(historyRes[0] ?? null);
          if (watchedRes) setWatchedTitles([...watchedRes.movies, ...watchedRes.series]);
        })
        .catch(() => {
          /* keep what is shown; the next tick asks again */
        })
        .finally(() => {
          if (watchStateAbort.current === controller) watchStateAbort.current = null;
        });
    },
    [setProgress, setPlayback, setCheckin, setLastEvent, setWatchedTitles]
  );
  /** A change made here: a read already in flight predates it, so it is called off. */
  const cancelWatchStateRead = useCallback(() => {
    watchStateAbort.current?.abort();
    watchStateAbort.current = null;
    ++refreshGeneration.current;
    ++watchWrites.current;
  }, []);
  useRefreshWhileVisible(() => refreshWatchState(false));
  // A watch logged, unmarked or checked out from the title panel over this
  // page (or a queued write the API refused): ask now, not at the next tick.
  useEffect(() => {
    const onStale = () => refreshWatchState(true);
    window.addEventListener(WATCH_STATE_STALE_EVENT, onStale);
    return () => window.removeEventListener(WATCH_STATE_STALE_EVENT, onStale);
  }, [refreshWatchState]);

  /*
   * After a mark, only the series progress is asked again. A watched episode
   * moves a show's Up next card — on, to the next season, or off — and touches
   * nothing else the page holds: the library is lists, which a watch doesn't
   * change. Refetching all of it made one tap cost every request the page
   * opens with, and a few quick taps tripped the API's rate limit. Only the
   * newest answer is applied, so a late one can't put back a card an Undo
   * already moved.
   */
  const refreshProgress = useCallback(async () => {
    watchStateAbort.current?.abort();
    ++watchWrites.current;
    const generation = ++refreshGeneration.current;
    try {
      const progressRes = await api.getSeriesProgress();
      if (generation !== refreshGeneration.current) return;
      setProgress(progressRes ?? []);
    } catch {
      /* keep showing the last known progress */
    }
  }, [setProgress]);

  // The same mark, toast and Undo as Discover's pick-up strip: the mark and
  // one progress read, two requests in all.
  const { markNext, isMarking, markDialog } = useMarkNextEpisode(refreshProgress);

  useEffect(() => {
    if (sort !== "rating" || ratings !== null || ratingsFailed) return;
    let cancelled = false;
    // The two kinds a list row can be. Season and episode ratings don't place
    // a title in the Library, so they are not asked for. All of each, a page
    // at a time: the newest 200 left older ratings sorting as unrated (#1103).
    // Either failing is said rather than shown as titles nobody rated.
    void Promise.all([api.getEveryRating("movie"), api.getEveryRating("series")])
      .then(([movies, series]) => {
        if (cancelled) return;
        setRatings(new Map([...movies.ratings, ...series.ratings].map((r) => [ratingKey(r.type, r.imdbId), r.rating])));
      })
      .catch(() => {
        if (!cancelled) setRatingsFailed(true);
      });
    return () => {
      cancelled = true;
    };
  }, [sort, ratings, ratingsFailed]);

  /* ── Continue Watching ── */

  // Already newest-paused first from the API, which is the order to resume in.
  const continueWatching = useMemo(() => playback.map(shelfEntryFromPlayback), [playback]);
  const visibleContinue = useMemo(() => applyShelfFilter(continueWatching, filter), [continueWatching, filter]);

  /* ── In progress ── */

  const inProgress = useMemo(() => {
    // The series progress feed is already ordered by recency at the API.
    return progress
      .filter((s) => !isResumedNextEpisode(s, playback))
      .map((s) => shelfEntryFromSeriesProgress(s, checkin));
  }, [progress, checkin, playback]);

  const visibleInProgress = useMemo(() => applyShelfFilter(inProgress, filter), [inProgress, filter]);

  // A narrowed Library (a genre, a list) is a question about the whole
  // library, so Up Next steps aside while it is on — see `rest` below.
  const narrowed = genre !== null || listParam !== null || tagParam !== null;

  /* ── Everything else ── */

  const shelf = useMemo(() => buildShelf(items), [items]);

  /* ── The marks, and the hero's fallback ── */

  const watchlistList = useMemo(() => lists.find((l) => l.kind === "watchlist") ?? null, [lists]);
  const listNames = useMemo(() => new Map(lists.map((l) => [l.id, l.name])), [lists]);
  const watchedSet = useMemo(() => new Set(watchedTitles), [watchedTitles]);
  const hasLead = !narrowed && (visibleContinue.length > 0 || visibleInProgress.length > 0);
  // With nothing in progress the hero leads with the newest title on the
  // watchlist not yet watched — under the kind filter, like the rest.
  const watchlistPick = useMemo(() => {
    if (hasLead || narrowed || !watchlistList) return null;
    return (
      applyShelfFilter(shelf, filter).find(
        (entry) => entry.lists.includes(watchlistList.id) && !!entry.item && !watchedSet.has(entry.item.imdbId)
      ) ?? null
    );
  }, [hasLead, narrowed, watchlistList, shelf, filter, watchedSet]);
  // And with nothing on the watchlist either, the next thing airing.
  const airing = useMemo(() => {
    if (hasLead || narrowed || watchlistPick) return null;
    // Filtered before the pick, so an earlier entry of the other kind doesn't
    // hide a later one of the kind on show.
    const matching =
      filter === "all" ? calendar : calendar.filter((entry) => (entry.kind === "movie" ? "film" : "show") === filter);
    return nextAiring(matching);
  }, [hasLead, narrowed, watchlistPick, calendar, filter]);

  /*
   * Everything the page can render, which is not the same as `shelf`.
   *
   * The grid is built from lists; the in-progress block is
   * built from the series-progress feed, and a show you watch through a Plex
   * webhook without ever adding it to a list appears only in the second. Counting
   * `shelf` alone therefore undercounts the page — and worse, a library whose
   * only series is one of those left the "Shows" filter reading 0 and *disabled*
   * while shows were visible on screen above it.
   *
   * In-progress wins a key collision: its entry carries the ruler and the
   * episode the list row knows nothing about.
   */
  const everything = useMemo(() => {
    const byKey = new Map(shelf.map((entry) => [entry.key, entry]));
    for (const entry of continueWatching) byKey.set(entry.key, entry);
    for (const entry of inProgress) byKey.set(entry.key, entry);
    return [...byKey.values()];
  }, [shelf, continueWatching, inProgress]);

  const counts = useMemo(() => countByKind(everything), [everything]);

  // What is already pinned at the top doesn't also belong in the grid — the
  // section is called "everything else" and has to mean it.
  const inProgressKeys = useMemo(
    () => new Set([...continueWatching, ...inProgress].map((entry) => entry.key)),
    [continueWatching, inProgress]
  );
  // The Library's title filter: a word or two to find one poster among a few
  // hundred. Local to the grid, so Up next stays as it is above it.
  const [titleQuery, setTitleQuery] = useState("");
  const titleNeedle = foldForMatch(titleQuery.trim());
  const { rest, watchedHidden } = useMemo(() => {
    let ofKind = applyShelfFilter(shelf, filter);
    if (titleNeedle) ofKind = ofKind.filter((entry) => foldForMatch(entry.title).includes(titleNeedle));
    // A genre or a list is a question about the whole library, so it is
    // answered from the whole library: the row pinned above is hidden while it
    // is on (it comes from feeds that carry neither), and a title that would
    // have been up there is counted here instead of nowhere.
    if (listParam) ofKind = ofKind.filter((entry) => entry.lists.includes(listParam));
    if (tagParam) ofKind = ofKind.filter((entry) => tagged?.id === tagParam && tagged.keys.has(entry.key));
    if (genre) {
      // In the one taxonomy (utils/genres): Stats' "Science Fiction" finds a
      // show TMDB files under "Sci-Fi & Fantasy".
      const wanted = new Set(canonicalGenres(genre).map((g) => g.toLowerCase()));
      ofKind = ofKind.filter((entry) =>
        canonicalGenreSet(entry.item?.genres ?? []).some((g) => wanted.has(g.toLowerCase())),
      );
    }
    // The hero's watchlist pick stays in the grid as well: it is a suggestion
    // drawn from the library, not something pinned out of it, and a title
    // added to the watchlist from its card would otherwise jump out of the
    // grid and into the band under the pointer.
    const unpinned = narrowed ? ofKind : ofKind.filter((entry) => !inProgressKeys.has(entry.key));
    // Last, so the empty state can tell "all of it is watched" from "none of
    // it matches".
    const shown = unwatchedOnly
      ? unpinned.filter((entry) => !(entry.item && watchedSet.has(entry.item.imdbId)))
      : unpinned;
    return { rest: sortShelf(shown, sort, ratings ?? undefined), watchedHidden: unpinned.length - shown.length };
  }, [shelf, filter, titleNeedle, genre, listParam, tagParam, tagged, narrowed, inProgressKeys, unwatchedOnly, watchedSet, sort, ratings]);

  // The ruler for a part-watched title, for a narrowed library, which keeps
  // those in the grid. Unnarrowed they are pinned above and never reach it.
  const rulers = useMemo(() => {
    const byKey = new Map<string, ShelfRuler>();
    for (const entry of [...continueWatching, ...inProgress]) if (entry.ruler) byKey.set(entry.key, entry.ruler);
    return byKey;
  }, [continueWatching, inProgress]);

  // The next thing airing, asked for only when the hero would otherwise have
  // nothing to lead with — and only once a visit. Discover's "Coming up" asks
  // the same question under the same key, so often it is already here.
  const calendarAsked = useRef(false);
  const wantsCalendar = loaded && !loading && !hasLead && !narrowed && !watchlistPick && calendar.length === 0;
  const loadCalendar = useCallback(() => {
    const range = agendaWindow(14);
    void api
      .getCalendar(range.days, range.start)
      .then((res) => setCalendar(res.calendar ?? []))
      .catch(() => undefined);
  }, [setCalendar]);
  useEffect(() => {
    if (!wantsCalendar || calendarAsked.current) return;
    calendarAsked.current = true;
    loadCalendar();
  }, [wantsCalendar, loadCalendar]);

  // The panel can mark episodes watched and change lists, which moves the rows
  // on this page — and rate things, which moves the Library under "My rating".
  // Only then: a panel opened to read and closed again changed none of it, and
  // the reload is every request the page opens with.
  useOnTitleClose(({ wrote }) => {
    if (!wrote) return;
    void load();
    setRatings(null);
    setRatingsFailed(false);
    // The load doesn't cover the calendar, whose entries carry their own
    // watched flag: a hero leading with a film just logged in the panel would
    // keep offering it. Asked again only while the hero is drawn from it.
    if (airing) loadCalendar();
  });

  // An imported Letterboxd collection can carry thousands of rows, and the
  // cost is the DOM nodes rather than the fetch: past a few hundred titles only
  // the rows near the viewport are drawn.
  const windowed = useWindowedGrid(rest.length);
  // One Tab stop for the whole grid, as Up next is one: the arrow keys move
  // across and down it, and a card's actions are its keys or a click. Four
  // stops a title (the card and three hidden quick actions) was 48 presses
  // to get past twelve.
  useRovingRow(windowed.gridRef, rest.length > 0);
  const visibleRest = rest.slice(windowed.start, windowed.end);
  // Whether the Library grid has had its first paint, and its cascade (#1092).
  const [libraryDrawn, setLibraryDrawn] = useState(false);

  /* ── Select mode (#1090) ── */

  const [selecting, setSelecting] = useState(false);
  const [selected, setSelected] = useState<ReadonlySet<string>>(() => new Set());
  const endSelecting = useCallback(() => {
    setSelecting(false);
    setSelected(new Set());
  }, []);
  const toggleSelected = (key: string) =>
    setSelected((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  // A filter or a sort keeps the selection only for titles still shown: one
  // filtered away is not picked again when the filter comes off.
  const [selectionFor, setSelectionFor] = useState(rest);
  if (selectionFor !== rest) {
    setSelectionFor(rest);
    const shownKeys = new Set(rest.map((entry) => entry.key));
    if ([...selected].some((key) => !shownKeys.has(key))) {
      setSelected(new Set([...selected].filter((key) => shownKeys.has(key))));
    }
  }
  // Esc leaves select mode, as Done does. An Escape something inside already
  // used (the title filter clearing itself, a menu closing) stops there.
  useEffect(() => {
    if (!selecting) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape" && !event.defaultPrevented) endSelecting();
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [selecting, endSelecting]);

  /* ── Actions ── */

  // The library's own row for a title, by the key every feed shares.
  const shelfByKey = useMemo(() => new Map(shelf.map((entry) => [entry.key, entry])), [shelf]);
  const openEntry = (entry: ShelfEntry) => {
    // An in-progress row knows the title's name and little else; the library
    // row, when there is one, has its year, genres and the rest (#1106).
    if (entry.item) openTitle(withLibraryFacts(entry.item, shelfByKey.get(entry.key)?.item));
  };

  // One instance for every card, so a pending add is pending on all of them.
  const membership = useListMembership(showToast);

  /**
   * A card's watchlist toggle, written into the library the grid is built
   * from: a row in, or the row out. Taking the last list away takes the title
   * off the shelf, which is true — and the toast's Undo puts it back.
   */
  // A row taken out, kept so that its Undo (or a failed removal) puts back the
  // same row, in the same place in "Recently added", rather than a new one.
  const removedRows = useRef(new Map<string, ListItemWithMeta>());
  const setWatchlistMember = useCallback(
    (entry: ShelfEntry, listId: string, member: boolean) => {
      const title = entry.item;
      if (!title) return;
      const rowKey = `${listId}:${title.type}:${title.imdbId}`;
      const isRow = (row: ListItemWithMeta) => row.listId === listId && row.type === title.type && row.imdbId === title.imdbId;
      setItems((prev) => {
        const existing = prev.find(isRow);
        const without = prev.filter((row) => !isRow(row));
        if (!member) {
          if (existing) removedRows.current.set(rowKey, existing);
          return without;
        }
        const row: ListItemWithMeta = removedRows.current.get(rowKey) ?? {
          listId,
          type: title.type,
          imdbId: title.imdbId,
          addedAt: new Date().toISOString(),
          title: title.name,
          metadata: { name: title.name, poster: title.poster, year: title.year, genres: title.genres, rating: title.rating },
        };
        return [row, ...without];
      });
    },
    [setItems]
  );

  /** A title with a watch just logged (or queued), for its tick and the hero's pick. */
  const addWatched = useCallback(
    (imdbId: string) => setWatchedTitles((prev) => (prev.includes(imdbId) ? prev : [...prev, imdbId])),
    [setWatchedTitles]
  );

  /** A watch logged from a card: the tick goes on, and a show may now be Up next. */
  const markedWatched = useCallback(
    (imdbId: string, type: string) => {
      addWatched(imdbId);
      if (type === "series") void refreshProgress();
    },
    [addWatched, refreshProgress]
  );

  const cardActions = (entry: ShelfEntry): CardActionsConfig | null => {
    const title = entry.item;
    if (!title) return null;
    return {
      title: { type: title.type, imdbId: title.imdbId, name: entry.title },
      watchlist: watchlistList
        ? {
            list: watchlistList,
            member: entry.lists.includes(watchlistList.id),
            onChange: (member) => setWatchlistMember(entry, watchlistList.id, member),
          }
        : null,
      watched: watchedSet.has(title.imdbId),
      onWatched: () => markedWatched(title.imdbId, title.type),
      onOpen: () => openEntry(entry),
      membership,
    };
  };

  /**
   * Logs the paused title as watched. That is an ordinary watch, so it goes
   * through the offline queue like any other — and recording it is what clears
   * the resume point at the API. The explicit delete after it is for a browser
   * whose clock runs behind the server's: the API only clears points paused at
   * or before the watch, and a watch stamped a minute "earlier" than the pause
   * would leave the card standing.
   */
  const finishPlayback = async (p: PlaybackProgress, title: string, when: WatchWhen) => {
    cancelWatchStateRead();
    setPlaybackBusyId(p.id);
    const label = p.season != null && p.episode != null ? `S${p.season} E${p.episode} of ${title}` : title;
    try {
      try {
        await api.logWatch({
          type: p.type,
          imdbId: p.imdbId,
          seriesImdbId: p.type === "episode" ? p.imdbId : undefined,
          season: p.season ?? undefined,
          episode: p.episode ?? undefined,
          watchedAt: when.watchedAt,
          dateUnknown: when.dateUnknown,
        });
      } catch (err) {
        if (!(err instanceof OfflineWriteQueuedError)) throw err;
        // The watch will land when the connection does, and clear the point
        // then. Until it has, the card would only offer to log it twice.
        setPlayback((prev) => prev.filter((row) => row.id !== p.id));
        // Watched too, or a film that was on the watchlist comes straight
        // back as the hero's unwatched pick.
        addWatched(p.imdbId);
        showToast(err.message, "info");
        return;
      }
      showToast(`Marked ${label} watched`, "success");
      setPlayback((prev) => prev.filter((row) => row.id !== p.id));
      addWatched(p.imdbId);
      // The resume point goes from here as well as from the API's own clear
      // (see above), and an episode moves its show's Up next card on, which is
      // the only other thing a watch changes on this page. Both at once.
      await Promise.all([
        api.deletePlayback(p.id).catch(() => undefined),
        p.type === "episode" ? refreshProgress() : undefined,
      ]);
    } catch (err) {
      showToast(userMessage(err, "Failed to mark as watched"), "error");
    } finally {
      setPlaybackBusyId(null);
    }
  };

  /** The paused title the watch dialog is open for, from its "Mark watched". */
  const [finishing, setFinishing] = useState<{ p: PlaybackProgress; title: string } | null>(null);
  const loadPlaybackReleaseDate = useCallback(
    async (episode: { season: number; episode: number } | undefined) => {
      if (!finishing) return null;
      return episode
        ? loadEpisodeAirDate(finishing.p.imdbId, episode.season, episode.episode)
        : loadMovieReleaseDate(finishing.p.imdbId);
    },
    [finishing]
  );

  /**
   * Takes a title off Continue Watching without logging anything — the "I'm
   * not going back to this" action. Undo puts the same position back; the
   * point gets a new id and a fresh pause time, which is what moves it to the
   * front of the row it left.
   */
  const dismissPlayback = async (p: PlaybackProgress, title: string) => {
    cancelWatchStateRead();
    setPlaybackBusyId(p.id);
    try {
      await api.deletePlayback(p.id);
      setPlayback((prev) => prev.filter((row) => row.id !== p.id));
      showToast(`Removed ${title} from Up next`, "info", {
        action: {
          label: "Undo",
          onAction: () => {
            cancelWatchStateRead();
            void api
              .savePlayback({
                type: p.type,
                imdbId: p.imdbId,
                season: p.season,
                episode: p.episode,
                progress: p.progress,
                positionSeconds: p.positionSeconds,
                durationSeconds: p.durationSeconds,
              })
              // The PUT answers with the point alone; the title and poster the
              // list joins in come from the row that was just removed.
              .then((res) => {
                const saved = res.playback;
                if (saved) setPlayback((prev) => [{ ...saved, name: p.name, poster: p.poster }, ...prev]);
              })
              .catch((err: unknown) =>
                showToast(userMessage(err, "Couldn't put it back"), "error")
              );
          },
        },
      });
    } catch (err) {
      showToast(userMessage(err, "Failed to remove it"), "error");
    } finally {
      setPlaybackBusyId(null);
    }
  };

  const candidates: UpNextItem[] = narrowed
    ? []
    : [
        ...visibleContinue.map((entry): UpNextItem => {
          const p = entry.playback!;
          const what =
            p.season != null && p.episode != null ? `S${p.season} E${p.episode} of ${entry.title}` : entry.title;
          return {
            // By the resume point, not the entry key: one show can be paused
            // on two episodes, which share `series:<id>` (`planUpNext` keeps
            // the newer of the two).
            key: p.id,
            entry,
            touchedAt: parseTime(p.pausedAt),
            action: {
              icon: "check",
              // Starts with the words on the button (SC 2.5.3).
              label: `Mark watched: ${what}`,
              onClick: () => setFinishing({ p, title: entry.title }),
              busy: playbackBusyId === p.id,
            },
            dismiss: { label: `Remove ${what} from Up next`, onClick: () => void dismissPlayback(p, entry.title) },
          };
        }),
        ...visibleInProgress.map((entry): UpNextItem => {
          const series =
            entry.kind === "show" ? progress.find((s) => `series:${s.imdbId}` === entry.key) : undefined;
          return {
            key: entry.key,
            entry,
            touchedAt: parseTime(series?.lastWatchedAt),
            action: series
              ? {
                  icon: "check",
                  label: `Mark watched: S${series.nextSeason} E${series.nextEpisode} of ${entry.title}`,
                  onClick: () => markNext(series),
                  busy: isMarking(series.imdbId),
                }
              : undefined,
          };
        }),
      ];
  // Tonight's: one card per title, newest first, the first dozen on show.
  // What has sat untouched for two months is under "Paused" instead.
  const plan = planUpNext(candidates);
  const [leadItem, ...railItems] = plan.shown;
  const [seeAll, setSeeAll] = useState(false);
  const railShown = seeAll ? [...railItems, ...plan.more] : railItems;
  // The same previous/next pair and edge fades Discover's rows have, for a
  // mouse that has no sideways wheel. The rail is one Tab stop, ← → along it:
  // `CarouselTrack` runs the roving focus (hooks/useRovingRow).
  const railScroll = useHorizontalScroll();

  // The hero slides in (`card-advance`) when the lead *changes*: the one
  // finished, the next moving up. The first one the page draws is already
  // fading in with the content, and sliding it too only held back the
  // largest thing on screen.
  const heroKey = leadItem?.key ?? watchlistPick?.key ?? null;
  const [firstHeroKey, setFirstHeroKey] = useState<string | null>(heroKey);
  useEffect(() => {
    if (firstHeroKey === null && heroKey !== null) setFirstHeroKey(heroKey);
  }, [firstHeroKey, heroKey]);
  const heroAdvance = (key: string) => (firstHeroKey !== null && key !== firstHeroKey ? "card-advance" : "");

  const setParam = (name: string, value: string | null) =>
    setSearchParams(
      (prev) => {
        const params = new URLSearchParams(prev);
        if (value) params.set(name, value);
        else params.delete(name);
        return params;
      },
      { replace: true }
    );

  // Only when anything last moved. It used to lead with "426 titles · 2
  // kinds": a total of the Library and what is in progress together, which
  // never matched the Library's own count below it, and "kinds" is the
  // schema's word. The Library header says how many it holds.
  const summary = lastEvent ? `Last watched ${timeAgo(lastEvent.watchedAt)}` : null;

  /*
   * A failed load with nothing to show is a failure, not an empty shelf.
   *
   * Without this the page rendered three things at once after a 429: "0
   * titles", the error, and the first-run "Nothing on the shelf yet" with its
   * Search and Connect buttons — which reads as a library that has been
   * emptied and invites starting over. With nothing cached the error is the
   * only true thing to say; with something cached, the cache stays on screen
   * and the error is a banner above it.
   */
  const failedEmpty = error != null && everything.length === 0;
  const somethingShown = everything.length > 0;
  const nothingAtAll = !loading && !failedEmpty && everything.length === 0;

  /*
   * When the page opens on an empty shelf, "Start your shelf" stays until
   * "Show my shelf". A reload underneath it — after adding from a title's
   * panel, say — would otherwise find one title on the shelf and pull the
   * starter away mid-pick. Judged once, on the first load that answers, or
   * as soon as Up next has something, which can be before it: a shelf emptied
   * later (the last title removed, with an Undo on offer) is
   * not a first run.
   */
  const [starterHeld, setStarterHeld] = useState(false);
  const starterJudgedRef = useRef(false);
  useEffect(() => {
    if (starterJudgedRef.current) return;
    if (!somethingShown && (!loaded || loading)) return;
    starterJudgedRef.current = true;
    if (nothingAtAll) setStarterHeld(true);
  }, [loaded, loading, nothingAtAll, somethingShown]);
  const showStarter = !failedEmpty && (nothingAtAll || starterHeld);

  return (
    <PageFrame>
      <PageHeader
        title="Shelf"
        summary={loaded && !failedEmpty && summary ? <p className="truncate">{summary}</p> : undefined}
      />

      {error && !failedEmpty && <LoadErrorBanner message={error} onRetry={() => void load()} />}
      {sort === "rating" && ratingsFailed && (
        <LoadErrorBanner
          message="Couldn't load your ratings, so the Library isn't sorted by them."
          onRetry={() => setRatingsFailed(false)}
        />
      )}

      <FinishSetupCard />

      {!showStarter && !failedEmpty && (
        <SegmentedControl
          label="Filter the shelf by kind"
          options={kindOptions(counts)}
          value={filter}
          onChange={(next) =>
            setSearchParams(
              (prev) => {
                const params = new URLSearchParams(prev);
                if (next === "all") params.delete("kind");
                else params.set("kind", next);
                return params;
              },
              // Replace rather than push: flicking along the filter row is one
              // act of looking, and Back should leave the Shelf rather than
              // walk back through every filter to get there.
              { replace: true }
            )
          }
          className="sm:max-w-md"
        />
      )}

      {failedEmpty ? (
        <div className="mt-6">
          <SectionError variant="page" message={error ?? ""} onRetry={() => void load()} />
        </div>
      ) : showStarter ? (
        // Artwork first: this week's trending titles, each one tap from the
        // watchlist. Without a TMDB key there is none to show, and the plain
        // empty state says what to do instead.
        <Suspense fallback={<ShelfSkeleton />}>
        <ShelfStarter
          onDone={() => {
            setStarterHeld(false);
            void load();
          }}
          fallback={
            <EmptyState
              title="Nothing on the shelf yet"
              action={
                <>
                  <Link to="/search" className="btn-primary btn-sm">
                    Search
                  </Link>
                  <Link to="/settings" className="btn-secondary btn-sm">
                    Connect a source
                  </Link>
                </>
              }
            >
              Search for a show or a film to add it to a list, or connect a source in Settings and let
              your history fill this in on its own.
            </EmptyState>
          }
          footer={
            <p className="text-sm text-ink-mute">
              Already track somewhere else?{" "}
              <Link to="/settings" className="font-medium text-accent-text underline underline-offset-2">
                Connect a source
              </Link>{" "}
              and your history fills this in on its own, or{" "}
              <Link to="/search" className="font-medium text-accent-text underline underline-offset-2">
                search
              </Link>{" "}
              for something in particular.
            </p>
          }
        />
        </Suspense>
      ) : loading && shelf.length === 0 && inProgress.length === 0 && continueWatching.length === 0 ? (
        <ShelfSkeleton />
      ) : (
        // Fades in over the ghost it replaces rather than cutting to it.
        <div className="content-in mt-6 flex flex-col gap-7">
          {leadItem && (
            <section aria-labelledby="shelf-up-next">
              {/*
               * The hero, then a rail.
               *
               * The lead is the most recent thing you were in the middle of,
               * across the full width of the page (#1082) — where you are in
               * it, the ruler, "Mark watched" and "Details". The rest are
               * compact cards in one horizontal row under it at every width:
               * a wrapping grid of them pushed the library a screen and a half
               * down.
               *
               * Keyed on the item, so when the lead is finished and the next
               * thing moves up, it slides into the place rather than the band
               * being redrawn under you.
               */}
              <div key={leadItem.key} className={heroAdvance(leadItem.key)}>
                <ShelfHero
                  kicker="Up next"
                  kickerId="shelf-up-next"
                  title={leadItem.entry.title}
                  art={leadItem.entry.item?.background ?? leadItem.entry.art}
                  artIsBackdrop={!!leadItem.entry.item?.background}
                  meta={metaWithoutKind(leadItem.entry)}
                  ruler={leadItem.entry.ruler}
                  action={
                    leadItem.action
                      ? {
                          text: "Mark watched",
                          label: leadItem.action.label,
                          onClick: leadItem.action.onClick,
                          busy: leadItem.action.busy,
                          icon: "check",
                        }
                      : undefined
                  }
                  onDetails={() => openEntry(leadItem.entry)}
                  dismiss={leadItem.dismiss}
                />
              </div>
              {/* The rail bleeds to the screen edge on a phone (the negative
                  margin) so its last card doesn't stop a gutter short. From
                  `sm` it keeps a few pixels of room each side, so a card's
                  corners aren't flush on the scroller's clip edge. Its edges
                  fade toward whichever way it can still scroll (#1091). */}
              {railShown.length > 0 && (
                <CarouselTrack
                  scrollRef={railScroll.ref}
                  canScrollLeft={railScroll.canScrollLeft}
                  canScrollRight={railScroll.canScrollRight}
                  listLabel="More to pick up"
                  wrapperClassName="-mx-5 mt-1.5 sm:-mx-2"
                  className="min-w-0 gap-3 px-5 py-1.5 sm:px-2"
                >
                  {railShown.map((item, index) => (
                    <div role="listitem" key={item.key} className="flex-none">
                      <UpNextCard item={item} lead={false} eager={index < 3} onOpen={() => openEntry(item.entry)} />
                    </div>
                  ))}
                </CarouselTrack>
              )}
              {(plan.more.length > 0 || railShown.length > 0) && (
                <div className="mt-2 flex items-center justify-between gap-3">
                  {plan.more.length > 0 ? (
                    <button
                      type="button"
                      onClick={() => setSeeAll((open) => !open)}
                      aria-expanded={seeAll}
                      className="inline-flex items-center rounded-full px-1 text-sm font-medium text-accent-text focus:outline-none focus-visible:ring-2 focus-visible:ring-focus [@media(pointer:coarse)]:min-h-11"
                    >
                      {seeAll ? "Show fewer" : `See all ${plan.shown.length + plan.more.length}`}
                    </button>
                  ) : <span />}
                  {railShown.length > 0 && (
                    <ScrollArrows
                      canScrollLeft={railScroll.canScrollLeft}
                      canScrollRight={railScroll.canScrollRight}
                      onScroll={railScroll.scroll}
                      subject="Up next"
                    />
                  )}
                </div>
              )}
            </section>
          )}

          {/* Shows and films nobody has touched in two months: still one tap
              from picking up, but not tonight's, so they wait folded away. */}
          {plan.paused.length > 0 && (
            <details className="group">
              <summary className="inline-flex cursor-pointer list-none items-center gap-2 rounded-full text-sm font-medium focus:outline-none focus-visible:ring-2 focus-visible:ring-focus [@media(pointer:coarse)]:min-h-11 [&::-webkit-details-marker]:hidden text-ink-dim">
                <ChevronRight aria-hidden="true" className="h-4 w-4 transition-transform duration-fast group-open:rotate-90" />
                Paused <span className="num text-ink-mute">{plan.paused.length}</span>
              </summary>
              <p className="mt-1 text-sm text-ink-mute">Nothing watched in two months.</p>
              <div role="list" aria-label="Paused" className="mt-3 flex flex-wrap gap-3">
                {plan.paused.map((item) => (
                  <div role="listitem" key={item.key} className="flex-none">
                    <UpNextCard item={item} lead={false} eager={false} onOpen={() => openEntry(item.entry)} />
                  </div>
                ))}
              </div>
            </details>
          )}

          {/* Nothing in progress: the hero leads with the next best thing. */}
          {!leadItem && watchlistPick && (
            <section aria-labelledby="shelf-hero" key={watchlistPick.key} className={heroAdvance(watchlistPick.key)}>
              <WatchlistHero
                entry={watchlistPick}
                actions={cardActions(watchlistPick)!}
                onOpen={() => openEntry(watchlistPick)}
              />
            </section>
          )}
          {!leadItem && !watchlistPick && airing && (
            <section aria-labelledby="shelf-hero">
              <ShelfHero
                kicker="Airing next"
                kickerId="shelf-hero"
                title={airing.seriesName}
                art={airing.backdrop ?? airing.still ?? airing.poster}
                artIsBackdrop={!!(airing.backdrop ?? airing.still)}
                meta={
                  airing.kind === "movie"
                    ? `Film · ${calendarDayLabel(calendarEntryDay(airing))}`
                    : `${calendarEntryLabel(airing, { withName: false })} · ${calendarDayLabel(calendarEntryDay(airing))}`
                }
                onDetails={() =>
                  openTitle({
                    imdbId: airing.seriesImdbId,
                    type: airing.kind === "movie" ? "movie" : "series",
                    name: airing.seriesName,
                    year: null,
                    poster: airing.poster,
                    description: null,
                    genres: [],
                    rating: null,
                    inWatchlist: false,
                    lists: [],
                    background: airing.backdrop,
                  })
                }
              />
            </section>
          )}

          {/* Up next can be here before the library has answered. */}
          {!loaded && !error && (
            <div role="status" aria-busy="true">
              <span className="sr-only">Loading your library…</span>
              <LibraryGhost />
            </div>
          )}
          {loaded && (
            <section aria-labelledby="shelf-rest">
              <div className="mb-3 flex flex-wrap items-center justify-between gap-x-4 gap-y-2">
                <h2 id="shelf-rest" className={`${SECTION_TITLE} text-ink`}>
                  Library <span className="meta font-normal text-ink-mute">{rest.length}</span>
                </h2>
                {/* Real controls where a label used to look like one: "31 ·
                    Recently added" read as a sort and wasn't. */}
                {/* Two full rows on a phone: find it, then narrow and sort it.
                    Left to wrap by their own widths they took three ragged ones. */}
                <div className="flex flex-wrap items-center gap-2 max-sm:w-full">
                  <label className="relative block max-sm:min-w-0 max-sm:flex-1 max-sm:basis-[52%]">
                    <span className="sr-only">Filter the library by title</span>
                    <Search
                      aria-hidden="true"
                      className="pointer-events-none absolute left-3 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-ink-mute"
                    />
                    <input
                      type="search"
                      value={titleQuery}
                      onChange={(e) => setTitleQuery(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key === "Escape" && titleQuery) {
                          e.stopPropagation();
                          setTitleQuery("");
                        }
                      }}
                      placeholder="Filter by title"
                      autoComplete="off"
                      className="field-control w-full rounded-full sm:w-[11rem] py-1.5 pl-8 pr-3 text-sm placeholder:text-[var(--text-mute)] [@media(pointer:coarse)]:min-h-11 border border-line-field bg-page-0 text-ink"
                    />
                  </label>
                  <button
                    type="button"
                    aria-pressed={unwatchedOnly}
                    onClick={() => setParam("unwatched", unwatchedOnly ? null : "1")}
                    className={`rounded-full px-3 py-1.5 text-sm font-medium transition-colors duration-fast focus:outline-none focus-visible:ring-2 focus-visible:ring-focus [@media(pointer:coarse)]:min-h-11 border ${
                      unwatchedOnly ? "border-line-strong bg-accent-500/15 text-accent-text" : "border-line-field bg-page-0 text-ink-dim"
                    }`}
                  >
                    Unwatched
                  </button>
                  {lists.length > 1 && (
                    <SelectField
                      aria-label="Show one list"
                      value={listParam ?? ""}
                      onChange={(e) => setParam("list", e.target.value || null)}
                      wrapperClassName="max-sm:min-w-0 max-sm:flex-1 max-sm:basis-[34%]"
                      className="w-full rounded-full py-1.5 pl-3 pr-7 text-sm text-ink-dim sm:w-auto sm:pr-8 sm:max-w-[11rem]"
                    >
                      <option value="">All saved titles</option>
                      {/* Smart lists aren't part of the library (#1277). */}
                      {lists.filter((list) => list.kind !== "smart").map((list) => (
                        <option key={list.id} value={list.id}>
                          {list.name}
                        </option>
                      ))}
                    </SelectField>
                  )}
                  {tagParam && (
                    <Suspense fallback={null}>
                      <ShelfTagChip tagId={tagParam} onTagged={setTagged} />
                    </Suspense>
                  )}
                  {(selecting || rest.length > 0) && (
                    <button
                      type="button"
                      onClick={() => (selecting ? endSelecting() : setSelecting(true))}
                      aria-pressed={selecting}
                      aria-label="Select"
                      title="Select"
                      className={`tap-target flex h-9 w-9 flex-none items-center justify-center rounded-full border border-line-strong max-sm:order-last transition-colors hover:bg-[var(--surface)] hover:text-[var(--text)] ${
                        selecting ? "bg-accent-500/15 text-accent-text" : "text-ink-dim"
                      }`}
                    >
                      <CheckSquare className="h-4 w-4" />
                    </button>
                  )}
                  <SelectField
                    aria-label="Sort the library"
                    value={sort}
                    onChange={(e) => setParam("sort", e.target.value === "added" ? null : e.target.value)}
                    wrapperClassName="max-sm:min-w-0 max-sm:flex-1 max-sm:basis-[34%]"
                    className="w-full rounded-full py-1.5 pl-3 pr-7 text-sm text-ink-dim sm:w-auto sm:pr-8"
                  >
                    {SHELF_SORTS.map((option) => (
                      <option key={option.value} value={option.value}>
                        {option.label}
                      </option>
                    ))}
                  </SelectField>
                </div>
              </div>

              {genre && (
                <p className="mb-3 flex flex-wrap items-center gap-2 text-sm text-ink-dim">
                  <span
                    className="rounded-full px-3 py-1 text-xs font-medium border border-line bg-surface-strong text-ink"
                  >
                    {genre}
                  </span>
                  <button
                    type="button"
                    onClick={() =>
                      setSearchParams(
                        (prev) => {
                          const params = new URLSearchParams(prev);
                          params.delete("genre");
                          return params;
                        },
                        { replace: true }
                      )
                    }
                    className="font-medium text-accent-text underline-offset-2 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
                  >
                    Show every genre
                  </button>
                </p>
              )}

              {rest.length === 0 ? (
                // Until the tag's titles are known, an empty grid says nothing
                // about the library; the chip says it if they can't be loaded.
                tagParam && tagged?.id !== tagParam ? null : watchedHidden > 0 ? (
                  <p role="status" className="py-10 text-center text-sm text-ink-mute">
                    You’ve watched everything here.{" "}
                    <button
                      type="button"
                      onClick={() => setParam("unwatched", null)}
                      className="font-medium text-accent-text underline-offset-2 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
                    >
                      Show watched titles too
                    </button>
                  </p>
                ) : titleNeedle ? (
                  <p role="status" className="py-10 text-center text-sm text-ink-mute">
                    Nothing in the library called “{titleQuery.trim()}”.{" "}
                    <Link
                      to={`/search?q=${encodeURIComponent(titleQuery.trim())}`}
                      className="font-medium text-accent-text underline-offset-2 hover:underline"
                    >
                      Search for it
                    </Link>
                  </p>
                ) : genre ? (
                  <p className="py-10 text-center text-sm text-ink-mute">
                    Nothing on the shelf in {genre}.
                    {/* Search browses its own genres: a show's "Sci-Fi & Fantasy" as Sci-Fi, "Soap" not at all (#1101). */}
                    {searchGenre && (
                      <>
                        {" "}
                        <Link
                          to={`/search?genre=${encodeURIComponent(searchGenre)}`}
                          className="font-medium text-accent-text underline-offset-2 hover:underline"
                        >
                          Browse {searchGenre} in Search
                        </Link>
                      </>
                    )}
                  </p>
                ) : (
                  <p className="py-10 text-center text-sm text-ink-mute">
                    {listParam ? "Nothing in this list under this filter." : "Nothing else under this filter."}
                  </p>
                )
              ) : (
                /* Three across on a phone rather than two. A poster is
                   recognisable well below the width two-up gives it, and three is
                   what turns the grid into a *library* — you see a shelf of them
                   at once instead of a stack you scroll through a pair at a
                   time. */
                <PosterGrid
                  density="library"
                  gridRef={windowed.gridRef}
                  style={windowed.style}
                  // The first time the grid is drawn this visit, only: a grid
                  // emptied by a filter and filled again just appears.
                  stagger={!libraryDrawn}
                  onStaggerEnd={() => setLibraryDrawn(true)}
                >
                  {visibleRest.map((entry, index) => (
                    <ShelfCell
                      key={entry.key}
                      entry={entry}
                      eager={windowed.start + index < 7}
                      myRating={sort === "rating" ? (ratings?.get(entry.key) ?? null) : null}
                      watched={!!entry.item && watchedSet.has(entry.item.imdbId)}
                      // On one list's own view, saying it is in that list is
                      // only the obvious.
                      inLists={
                        listParam
                          ? []
                          : entry.lists.map((id) => listNames.get(id)).filter((name): name is string => !!name)
                      }
                      ruler={rulers.get(entry.key) ?? null}
                      actions={cardActions(entry)}
                      onOpen={() => openEntry(entry)}
                      selection={
                        selecting
                          ? { selected: selected.has(entry.key), onToggle: () => toggleSelected(entry.key) }
                          : undefined
                      }
                    />
                  ))}
                </PosterGrid>
              )}
              {selecting && (
                <Suspense fallback={null}>
                  <ShelfSelectionToolbar
                    shown={rest}
                    selected={selected}
                    onSelect={setSelected}
                    onDone={endSelecting}
                    lists={lists}
                    watchlist={watchlistList}
                    rows={items}
                    onChanged={() => void load()}
                    onWatched={(titles) => {
                      for (const title of titles) addWatched(title.imdbId);
                      if (titles.some((title) => title.type === "series")) void refreshProgress();
                    }}
                  />
                </Suspense>
              )}
            </section>
          )}
        </div>
      )}
      {markDialog}
      {finishing && (
        <WatchDateModal
          target={
            finishing.p.type === "episode" && finishing.p.season != null && finishing.p.episode != null
              ? {
                  kind: "episode",
                  seriesImdbId: finishing.p.imdbId,
                  season: finishing.p.season,
                  episode: finishing.p.episode,
                  fixed: true,
                  airDate: undefined,
                  name: finishing.title,
                }
              : { kind: "movie", imdbId: finishing.p.imdbId, releaseDate: undefined, name: finishing.title }
          }
          onLog={(when) => finishPlayback(finishing.p, finishing.title, when)}
          loadReleaseDate={loadPlaybackReleaseDate}
          onClose={() => setFinishing(null)}
        />
      )}
    </PageFrame>
  );
}
