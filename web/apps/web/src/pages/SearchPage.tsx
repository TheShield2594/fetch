import { userMessage } from "../utils/userMessage";
import { DotSpinner } from "../components/DotSpinner";
import { type FormEvent, useCallback, useEffect, useId, useMemo, useRef, useState } from "react";
import { Link } from "react-router";
import { ChevronDown, ChevronUp, Clock, Search, SlidersHorizontal, X } from "lucide-react";
import {
  api,
  type CatalogList,
  type Certification,
  type ListItem,
  type SearchPerson,
  type SearchResult,
  type TrendingMeta,
} from "../api";
import { useOnTitleClose, useTitlePanel } from "../components/media-detail/titlePanel";
import { type ShowToast, useToast } from "../hooks/useToast";
import { useAddToList } from "../components/AddToListControl";
import { useCardActions } from "../components/CardQuickActions";
import { type ListMembership, useListMembership } from "../hooks/useListMembership";
import { useAccount } from "../hooks/useAccount";
import { useCachedState } from "../hooks/useCachedState";
import { mergeByRelevance } from "../utils/mergeSearchResults";
import { clearRecentSearches, forgetSearch, loadRecentSearches, rememberSearch } from "../utils/recentSearches";
import {
  useSearchFilters,
  type FilterType,
  type SortOption,
  BROWSE_RELEVANCE_LABEL,
  GENRE_OPTIONS,
  LANGUAGE_CODES,
  LENGTH_OPTIONS,
  SORT_LABELS,
  STREAMING_SERVICES,
  browseOnlyHint,
} from "../hooks/useSearchFilters";
import { SECTION_TITLE, MICRO_LABEL, KICKER } from "../components/typography";
import { EmptyState, EMPTY_STATE_ACTION } from "../components/EmptyState";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { SegmentedControl, type SegmentedOption } from "../components/SegmentedControl";
import { SelectField } from "../components/SelectField";
import { PosterGrid } from "../components/PosterGrid";
import { kindWord, metaRun, PosterCard, PosterCardSkeleton } from "../components/PosterCard";
import { cacheKeys } from "../utils/cacheKeys";

/*
 * Search.
 *
 * Every filter is a question for TMDB, not a sieve over what one page
 * returned: the page asks `/search/browse` once per media type, and the API
 * either scans TMDB search pages for matches (when something is typed) or
 * runs a `/discover` query (when only filters are set). "Horror, 1980–1989"
 * therefore finds eighties horror rather than narrowing twenty results to two.
 *
 * With nothing typed and no filter set, the page is a place to start: recent
 * searches, genres and decades that run a real browse, and what is trending.
 */

type MediaKey = "movie" | "series";

const typesFor = (filter: FilterType): MediaKey[] => (filter === "all" ? ["movie", "series"] : [filter]);

const resultKey = (r: SearchResult) => `${r.type}:${r.imdbId}`;

const dedupe = (results: SearchResult[]): SearchResult[] => {
  const seen = new Set<string>();
  return results.filter((r) => {
    const key = resultKey(r);
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
};

/** Films and shows one for one — the order each arrived in is already TMDB's. */
const interleave = (a: SearchResult[], b: SearchResult[]): SearchResult[] => {
  const out: SearchResult[] = [];
  for (let i = 0; i < Math.max(a.length, b.length); i++) {
    if (a[i]) out.push(a[i]!);
    if (b[i]) out.push(b[i]!);
  }
  return out;
};

/**
 * The order a batch of loaded results is shown in. Relevance is the order they
 * arrived in; anything else is applied over what it is given — the whole list
 * when the sort control itself changed, the newly arrived batch when "Show
 * more" appended one below rows already read (#1123).
 */
function sortResults(results: SearchResult[], sort: SortOption): SearchResult[] {
  switch (sort) {
    case "rating":
      return [...results].sort((a, b) => (b.rating ?? 0) - (a.rating ?? 0));
    case "year_desc":
      return [...results].sort((a, b) => (b.year ?? 0) - (a.year ?? 0));
    case "year_asc":
      return [...results].sort((a, b) => (a.year ?? 9999) - (b.year ?? 9999));
    case "title":
      return [...results].sort((a, b) => a.name.localeCompare(b.name));
    case "relevance":
    default:
      return results;
  }
}

const trendingToResult = (meta: TrendingMeta): SearchResult => ({
  imdbId: meta.id,
  type: meta.type,
  name: meta.name,
  year: meta.year ?? null,
  poster: meta.poster ?? null,
  description: meta.description ?? null,
  genres: meta.genres ?? [],
  rating: meta.rating ?? null,
  inWatchlist: false,
  // Trending rows don't carry membership; the browse load fills it in from
  // the profile's list rows, and an add made here still marks the card.
  lists: [],
});

const DECADES = [2020, 2010, 2000, 1990, 1980, 1970, 1960, 1950];

/* ─── Main Component ─── */

export function SearchPage() {
  const { isAdmin } = useAccount();
  const { filters, setFilters, clearFilters, hasActiveFilters, activeFilterCount } = useSearchFilters();
  const query = filters.query.trim();
  const active = query !== "" || hasActiveFilters;

  const [results, setResults] = useState<SearchResult[] | null>(null);
  // The order the loaded results are shown in (#1123). With a text query and a
  // sort TMDB cannot apply, each new batch is sorted on its own and lands
  // below the rows already read — "Show more" must not reshuffle what is on
  // screen. Null the rest of the time: the whole-list sort below (`shown`)
  // covers those, and a change of the sort control re-sorts what is loaded.
  const [rows, setRows] = useState<SearchResult[] | null>(null);
  const [nextPages, setNextPages] = useState<Partial<Record<MediaKey, number | null>>>({});
  // (#1302) The people a query's titles were borrowed from when it matched no
  // title itself: "villeneuve" answers with his films, and says so.
  const [matchedPeople, setMatchedPeople] = useState<SearchPerson[]>([]);
  const [needsTmdb, setNeedsTmdb] = useState(false);
  // Held as state rather than left to the toast: the toast fades, and the page
  // it fades off said "No results found" — a search that failed reported for
  // the rest of the session as a search that came back empty.
  const [searchError, setSearchError] = useState<string | null>(null);
  const [isSearching, setIsSearching] = useState(false);
  const [isLoadingMore, setIsLoadingMore] = useState(false);
  const [lists, setLists] = useState<CatalogList[]>([]);
  const [trending, setTrending] = useState<SearchResult[] | null>(null);
  // #1124: the trending row has an explicit state. Loading shows the heading
  // with the grid's own skeleton, both calls failing shows a Retry, and one
  // call failing alone still shows the other type's results.
  const [trendingStatus, setTrendingStatus] = useState<"loading" | "ready" | "failed">("loading");
  const [recent, setRecent] = useState<string[]>(() => loadRecentSearches());
  const { showToast } = useToast();
  const [filtersOpen, setFiltersOpen] = useState(hasActiveFilters);
  // (#1124) Years are committed whole: a half-typed year is not yet a
  // question for TMDB. The drafts hold what the inputs show and commit empty
  // or once the fourth digit makes a year in 1900-2100 — on blur as well.
  const [yearMinDraft, setYearMinDraft] = useState(filters.yearMin);
  const [yearMaxDraft, setYearMaxDraft] = useState(filters.yearMax);
  // The filters can change from elsewhere — a decade chip, Clear — and the
  // drafts must show what was committed, not what was last typed. Adjusting
  // during render (rather than in an effect) keeps the input in step without a
  // cascading second render.
  const committedYears = `${filters.yearMin}|${filters.yearMax}`;
  const [draftYears, setDraftYears] = useState(committedYears);
  if (draftYears !== committedYears) {
    setDraftYears(committedYears);
    setYearMinDraft(filters.yearMin);
    setYearMaxDraft(filters.yearMax);
  }
  /** Commits a year draft: only empty or a 1900-2100 year, and never a From after To. */
  const commitYear = (field: "yearMin" | "yearMax", draft: string) => {
    const year = /^\d{4}$/.test(draft) ? Number(draft) : null;
    if (draft !== "" && (year === null || year < 1900 || year > 2100)) return;
    const min = field === "yearMin" ? draft : filters.yearMin;
    const max = field === "yearMax" ? draft : filters.yearMax;
    if (min !== "" && max !== "" && Number(min) > Number(max)) return;
    setFilters(field === "yearMin" ? { yearMin: draft } : { yearMax: draft });
  };
  // An invalid pair is refused rather than silently clamped, and said so
  // under the Year field (#1124).
  const yearsReversed =
    /^\d{4}$/.test(yearMinDraft) && /^\d{4}$/.test(yearMaxDraft) && Number(yearMinDraft) > Number(yearMaxDraft);
  const advancedFiltersId = useId();
  const sortId = useId();
  const { openTitle } = useTitlePanel();
  const requestIdRef = useRef(0);
  const abortRef = useRef<AbortController | null>(null);

  // (#1310) TMDB has age ratings only on /discover/movie: films, nothing typed.
  const certificationApplies = filters.filter === "movie" && query === "";
  const certificationHint =
    filters.filter !== "movie"
      ? "Age ratings filter films only"
      : query !== ""
        ? browseOnlyHint("age rating")
        : undefined;
  // The account's region's ratings, asked for the first time the panel opens,
  // or straight away when the URL already holds one. None (no system for the
  // region) hides the filter. A failed lookup leaves them unknown rather than
  // empty, so opening the panel again asks again.
  const [certifications, setCertifications] = useState<Certification[] | null>(null);
  const certificationsWanted = filtersOpen || filters.certification !== "";
  useEffect(() => {
    if (!certificationsWanted || certifications !== null) return;
    const controller = new AbortController();
    api
      .getCertifications(controller.signal)
      .then((res) => setCertifications(res.certifications))
      .catch(() => {
        /* unknown until the panel is opened again */
      });
    return () => controller.abort();
  }, [certificationsWanted, filtersOpen, certifications]);
  // A rating the region doesn't have (a link from another region's account)
  // would only get the browse refused: it goes, and the other filters stay.
  useEffect(() => {
    if (certifications === null || filters.certification === "") return;
    if (!certifications.some((c) => c.certification === filters.certification)) setFilters({ certification: "" });
  }, [certifications, filters.certification, setFilters]);

  // What a first page is a page *of*. With something typed the sort is applied
  // here over what has loaded; with nothing typed it is part of the TMDB query.
  const runKey = JSON.stringify({
    filter: filters.filter,
    query,
    genre: filters.genre,
    yearMin: filters.yearMin,
    yearMax: filters.yearMax,
    ratingMin: filters.ratingMin,
    provider: query ? null : filters.provider,
    language: filters.language,
    length: query ? null : filters.length,
    certification: certificationApplies ? filters.certification : null,
    sort: query ? null : filters.sort,
  });
  // What the loaded results answer — compared against `runKey` to know when
  // "Show more" would append a page of the wrong question.
  const loadedKeyRef = useRef<string | null>(null);

  useEffect(() => {
    void (async () => {
      try {
        const { lists: loaded } = await api.getLists();
        setLists(loaded);
      } catch (err) {
        console.error(err);
        showToast(userMessage(err, "Failed to load lists"), "error");
      }
    })();
  }, [showToast]);

  useEffect(() => () => abortRef.current?.abort(), []);

  // What has been watched, for the cards' ticks (#1089) — the answer Discover
  // keeps for its own `seen`, under its key, so either page reuses the
  // other's. Best-effort: without it the cards simply carry no tick.
  const [watchedTitles, setWatchedTitles, watchedMeta] = useCachedState<string[]>(cacheKeys.watchedTitles, []);
  const watchedFresh = watchedMeta.isFresh;
  useEffect(() => {
    if (watchedFresh()) return;
    const controller = new AbortController();
    api
      .getWatchedTitles(controller.signal)
      .then((res) => setWatchedTitles([...res.movies, ...res.series]))
      .catch(() => undefined);
    return () => controller.abort();
  }, [watchedFresh, setWatchedTitles]);
  const watchedSet = useMemo(() => new Set(watchedTitles), [watchedTitles]);
  const markWatched = (imdbId: string) => setWatchedTitles((prev) => (prev.includes(imdbId) ? prev : [...prev, imdbId]));
  // Asked again rather than patched when a watch is taken back: a show leaves
  // the set only once its last play is gone, which only the server knows.
  const refreshWatched = useCallback(() => {
    api
      .getWatchedTitles()
      .then((res) => setWatchedTitles([...res.movies, ...res.series]))
      .catch(() => undefined);
  }, [setWatchedTitles]);
  // One for every card's list controls, so a pending add is pending on all.
  const membership = useListMembership(showToast);
  const watchlistList = useMemo(() => lists.find((l) => l.kind === "watchlist") ?? null, [lists]);

  // Trending, for the browse state: asked once, the first time the page has
  // nothing else to show. Best-effort — one type failing alone still shows
  // the other, and only both failing leaves a Retry behind (#1124). A Retry
  // re-asks from scratch.
  const trendingAsked = useRef(false);
  // The setters are stable, so the callback still changes identity never —
  // they are listed only because the compiler infers them.
  const askTrending = useCallback(() => {
    trendingAsked.current = true;
    setTrendingStatus("loading");
    void Promise.all([
      api
        .getTrending("movie")
        .then(
          (res) => ({ metas: res.metas, failed: false }),
          () => ({ metas: [] as TrendingMeta[], failed: true })
        ),
      api
        .getTrending("series")
        .then(
          (res) => ({ metas: res.metas, failed: false }),
          () => ({ metas: [] as TrendingMeta[], failed: true })
        ),
      // Trending rows carry no membership, and without it a title already on
      // the watchlist offers "Add" and no list mark. Best-effort, like the rest.
      api.getAllListItems().catch(() => ({ items: [] as ListItem[] })),
    ]).then(([movies, series, rows]) => {
      if (movies.failed && series.failed) {
        setTrendingStatus("failed");
        return;
      }
      const memberOf = new Map<string, string[]>();
      for (const row of rows.items) {
        const key = `${row.type}:${row.imdbId}`;
        memberOf.set(key, [...(memberOf.get(key) ?? []), row.listId]);
      }
      const withLists = (result: SearchResult): SearchResult => ({
        ...result,
        lists: memberOf.get(`${result.type}:${result.imdbId}`) ?? [],
      });
      setTrending(
        interleave(movies.metas.map(trendingToResult), series.metas.map(trendingToResult)).slice(0, 21).map(withLists)
      );
      setTrendingStatus("ready");
    });
  }, [setTrending, setTrendingStatus]);
  useEffect(() => {
    if (active || trendingAsked.current) return;
    askTrending();
  }, [active, askTrending]);

  const listMap = useMemo(() => {
    const map = new Map<string, CatalogList>();
    for (const l of lists) map.set(l.id, l);
    return map;
  }, [lists]);

  /**
   * Fetches a page per media type. `more` appends the next page of what is
   * already loaded; otherwise this is a fresh question and replaces it.
   */
  const run = async (more: boolean) => {
      const key = runKey;
      const types = typesFor(filters.filter);
      const length = LENGTH_OPTIONS.find((o) => o.value === filters.length);
      const pages = types
        .map((type) => [type, more ? nextPages[type] : 1] as const)
        .filter((entry): entry is readonly [MediaKey, number] => typeof entry[1] === "number");
      if (pages.length === 0) return;

      abortRef.current?.abort();
      const controller = new AbortController();
      abortRef.current = controller;
      const requestId = ++requestIdRef.current;
      if (more) setIsLoadingMore(true);
      else setIsSearching(true);
      setNeedsTmdb(false);
      setSearchError(null);

      try {
        const answered = await Promise.all(
          pages.map(([type, page]) =>
            api
              .browseSearch(
                type,
                {
                  query,
                  genre: filters.genre,
                  yearMin: filters.yearMin,
                  yearMax: filters.yearMax,
                  ratingMin: filters.ratingMin,
                  // TMDB filters by service only on a browse; not sent with a query.
                  provider: query ? undefined : filters.provider,
                  language: filters.language,
                  // Runtime too is a /discover filter only.
                  runtimeMin: query ? undefined : length?.min,
                  runtimeMax: query ? undefined : length?.max,
                  // And an age rating is one for films only.
                  certification: certificationApplies ? filters.certification : undefined,
                  sort: query ? undefined : filters.sort,
                  page,
                },
                controller.signal
              )
              .then((res) => [type, res] as const)
          )
        );
        if (requestIdRef.current !== requestId) return;

        const byType = Object.fromEntries(answered.map(([type, res]) => [type, res.results])) as Partial<
          Record<MediaKey, SearchResult[]>
        >;
        const movies = byType.movie ?? [];
        const series = byType.series ?? [];
        const merged = query ? mergeByRelevance(movies, series, query) : interleave(movies, series);

        setResults((prev) => dedupe(more && prev ? [...prev, ...merged] : merged));
        // (#1123) A text query sorted by anything but relevance: the batch is
        // sorted on its own and appended below the rows already shown, not
        // re-sorted under them. Anything else is shown in arrival order or
        // sorted whole by `shown`.
        if (query && filters.sort !== "relevance") {
          const batch = sortResults(merged, filters.sort);
          setRows((prev) => dedupe(more && prev ? [...prev, ...batch] : batch));
        } else {
          setRows(null);
        }
        setNextPages((prev) => {
          const next = more ? { ...prev } : {};
          for (const [type, res] of answered) next[type] = res.nextPage;
          return next;
        });
        // Page one says who the titles came from; a later page keeps it.
        if (!more) {
          const people: SearchPerson[] = [];
          for (const [, res] of answered) {
            for (const person of res.matchedPeople ?? []) {
              if (!people.some((p) => p.id === person.id)) people.push(person);
            }
          }
          setMatchedPeople(people);
        }
        loadedKeyRef.current = key;
        if (!more && query && merged.length > 0) setRecent(rememberSearch(query));
      } catch (err) {
        if (requestIdRef.current !== requestId) return;
        if (err instanceof DOMException && err.name === "AbortError") return;
        const message = userMessage(err, "Search failed");
        if (more) {
          showToast(message, "error");
          return;
        }
        setResults([]);
        setRows(null);
        setNextPages({});
        setMatchedPeople([]);
        setNeedsTmdb(/tmdb/i.test(message));
        // Reported in the page body, where the results would have been — a
        // toast saying the same thing in the corner was the same failure twice.
        setSearchError(message);
      } finally {
        if (requestIdRef.current === requestId) {
          setIsSearching(false);
          setIsLoadingMore(false);
        }
      }
  };

  // A fresh question whenever what is being asked changes, debounced so typing
  // asks once. `run` is deliberately not a dependency: it changes with
  // `nextPages`, and a page landing must not ask the same question again.
  const runRef = useRef(run);
  useEffect(() => {
    runRef.current = run;
  });
  useEffect(() => {
    if (!active) {
      ++requestIdRef.current;
      abortRef.current?.abort();
      loadedKeyRef.current = null;
      setResults(null);
      setRows(null);
      setNextPages({});
      setMatchedPeople([]);
      setSearchError(null);
      setNeedsTmdb(false);
      setIsSearching(false);
      setIsLoadingMore(false);
      return;
    }
    if (loadedKeyRef.current === runKey) return;
    const timer = setTimeout(() => void runRef.current(false), 300);
    return () => clearTimeout(timer);
  }, [runKey, active]);

  const submitSearch = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (active) void run(false);
  };

  // Membership lives on the results themselves (and on trending, which draws
  // the same cards), so a toggle is written to both; the list's count follows.
  const setMember = (imdbId: string, listId: string, member: boolean) => {
    const update = (r: SearchResult) => {
      if (r.imdbId !== imdbId || r.lists.includes(listId) === member) return r;
      return { ...r, lists: member ? [...r.lists, listId] : r.lists.filter((id) => id !== listId) };
    };
    setResults((prev) => prev?.map(update) ?? null);
    setRows((prev) => prev?.map(update) ?? null);
    setTrending((prev) => prev?.map(update) ?? null);
    setLists((prev) =>
      prev.map((l) => (l.id === listId ? { ...l, itemCount: Math.max(0, l.itemCount + (member ? 1 : -1)) } : l))
    );
  };

  /*
   * The title panel adds to and removes from lists too, and the cards here keep
   * their membership in their own rows (#993). A close that wrote asks again for
   * the titles the panel showed — not the whole page of results — and for the
   * lists themselves, whose counts move and one of which may be new.
   */
  useOnTitleClose(({ wrote, titles }) => {
    if (!wrote) return;
    // The panel logs and removes watches too, and the cards' ticks read this.
    refreshWatched();
    api.getLists().then(({ lists: loaded }) => setLists(loaded)).catch(() => { /* best-effort */ });
    for (const title of titles) {
      api.getItemLists(title.imdbId)
        .then(({ lists: memberships }) => {
          // Not smart lists: their titles are TMDB's, not the library's, as
          // the first load (`/lists/items`) already leaves them out.
          const ids = memberships.filter((m) => m.type === title.type && m.listKind !== "smart").map((m) => m.listId);
          const update = (r: SearchResult) =>
            r.imdbId === title.imdbId && r.type === title.type ? { ...r, lists: ids } : r;
          setResults((prev) => prev?.map(update) ?? null);
          setRows((prev) => prev?.map(update) ?? null);
          setTrending((prev) => prev?.map(update) ?? null);
        })
        .catch(() => { /* best-effort: the card keeps what it had */ });
    }
  });

  // A list made from a card's panel stays in every card's panel, even when the
  // add into it failed — retrying should add to it, not make a second one.
  const addCreatedList = (list: CatalogList) => {
    setLists((prev) => (prev.some((l) => l.id === list.id) ? prev : [...prev, list]));
  };

  const filterOptions: SegmentedOption<FilterType>[] = [
    { value: "all", label: "All" },
    { value: "movie", label: "Films" },
    { value: "series", label: "Shows" },
  ];

  // `rows` holds the order a sorted text query is already shown in (#1123);
  // without it the whole loaded list is sorted here, as before.
  const shown = useMemo(() => rows ?? (results ? sortResults(results, filters.sort) : null), [rows, results, filters.sort]);
  const hasMore = Object.values(nextPages).some((page) => typeof page === "number");
  const hasSearched = active && results !== null;
  const noResults = hasSearched && (shown?.length ?? 0) === 0;
  const relevanceLabel = query ? SORT_LABELS.relevance : BROWSE_RELEVANCE_LABEL;

  // Empty until something has actually happened, so the region doesn't announce
  // on mount. Written as whole sentences rather than echoing the labels on
  // screen: the visible copy sits next to an icon and a heading that supply the
  // context, and an announcement arrives with none of that around it.
  const searchStatus = (() => {
    if (isSearching) return "Searching…";
    if (isLoadingMore) return "Loading more results…";
    if (!hasSearched) return "";
    if (needsTmdb) return "A TMDB API key is needed before titles can be searched.";
    if (searchError) return `Search could not run. ${searchError}`;
    const count = shown?.length ?? 0;
    if (count === 0) return "Nothing matched that search.";
    return `Showing ${count} ${count === 1 ? "result" : "results"}${hasMore ? ", with more to load" : ""}.`;
  })();

  const renderCard = (result: SearchResult, index: number) => (
    <ResultCard
      key={resultKey(result)}
      result={result}
      eager={index < 7}
      lists={lists}
      listMap={listMap}
      onMemberChange={setMember}
      onListCreated={addCreatedList}
      notify={showToast}
      onSelect={openTitle}
      watched={watchedSet.has(result.imdbId)}
      onWatched={() => markWatched(result.imdbId)}
      onUnwatched={refreshWatched}
      watchlist={watchlistList}
      membership={membership}
    />
  );

  return (
    <PageFrame className="relative">
      <PageHeader title="Search" />
      <div className="space-y-6">
      {/* Search bar.

          Two radii in this panel, and only two: surfaces are rounded-2xl (this
          form, the advanced-filters grid inside it), controls are pills
          (the query field, the type toggle, the year inputs, the selects). */}
      <form
        onSubmit={submitSearch}
        // Sticks under the app bar at the bar's own height (`--header-h` in
        // index.css) — a number of its own here drifted to a stale 76px and
        // left a see-through gap between the bar and the panel (#1058).
        className="glass-surface sticky top-[var(--header-h)] z-sticky rounded-2xl p-4 backdrop-blur-xl shadow-e1"
        style={{ borderWidth: 1, borderStyle: "solid", borderColor: "var(--border)", background: "color-mix(in srgb, var(--bg-1) 90%, transparent)" }}
      >
        <div className="relative">
          <Search className="pointer-events-none absolute left-5 top-1/2 h-5 w-5 -translate-y-1/2" style={{ color: "var(--text-mute)" }} />
          <input
            value={filters.query}
            onChange={(e) => setFilters({ query: e.target.value })}
            placeholder="Search films & shows…"
            aria-label="Search films and shows"
            // Where "/" puts the cursor on this page (useGlobalShortcuts).
            data-search-input=""
            className="w-full rounded-full py-3.5 pl-14 pr-12 text-base placeholder:text-[var(--text-mute)] field-control transition-[border-color,box-shadow] duration-base"
            style={{ borderWidth: 1, borderStyle: "solid", borderColor: "var(--border-field)", background: "var(--bg-0)", color: "var(--text)" }}
            // Arriving at Search is asking to type, on a phone too (the Search
            // tab put you on <main>, with nothing to type into). Not under a
            // finger when a query is already showing results: a shared link
            // shouldn't open the keyboard over what it came to show.
            autoFocus={
              typeof window !== "undefined" &&
              (!filters.query || !window.matchMedia("(pointer: coarse)").matches)
            }
          />
          {filters.query && (
            <button
              type="button"
              onClick={() => setFilters({ query: "" })}
              aria-label="Clear search"
              className="tap-target absolute right-4 top-1/2 -translate-y-1/2 flex h-6 w-6 items-center justify-center rounded-full text-xs font-bold hover:bg-[var(--border-strong)] transition-colors focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
              style={{ backgroundColor: "var(--border)", color: "var(--text)" }}
            >
              <X aria-hidden="true" className="h-3.5 w-3.5" />
            </button>
          )}
        </div>

        {/* Type toggle + filters */}
        <div className="mt-3 flex flex-wrap items-center gap-2">
          <SegmentedControl
            label="Search films, shows or both"
            options={filterOptions}
            value={filters.filter}
            onChange={(next) => setFilters({ filter: next })}
            className="w-56"
          />

          {/* The word "Filters" is hidden below `sm`, where the button is an
              icon only — so the name comes from `aria-label`, which also carries
              the badge's count. */}
          <button
            type="button"
            onClick={() => setFiltersOpen((v) => !v)}
            aria-expanded={filtersOpen}
            aria-controls={advancedFiltersId}
            aria-label={activeFilterCount > 0 ? `Filters (${activeFilterCount} active)` : "Filters"}
            className={`flex items-center gap-1.5 rounded-full border px-3.5 py-1.5 text-sm font-medium [@media(pointer:coarse)]:min-h-11 transition-[color,background-color,border-color] duration-base ${
              hasActiveFilters
                ? "border-accent-500/50 bg-accent-500/10 text-accent-text"
                : "border-[var(--border-strong)] bg-[var(--surface)] text-[var(--text-mute)] hover:text-[var(--text)]"
            }`}
          >
            <SlidersHorizontal aria-hidden="true" className="h-3.5 w-3.5" />
            <span className="hidden sm:inline">Filters</span>
            {activeFilterCount > 0 && (
              <span aria-hidden="true" className="flex h-5 w-5 items-center justify-center rounded-full bg-accent-500 text-2xs font-bold text-accent-on">
                {activeFilterCount}
              </span>
            )}
            {filtersOpen ? <ChevronUp aria-hidden="true" className="h-3.5 w-3.5" /> : <ChevronDown aria-hidden="true" className="h-3.5 w-3.5" />}
          </button>

          {hasActiveFilters && (
            <button
              type="button"
              onClick={clearFilters}
              className="flex items-center gap-1 rounded-full px-3 py-1.5 text-sm text-[var(--text-mute)] hover:text-[var(--text)] transition-colors"
            >
              <X className="h-3 w-3" />
              Clear filters
            </button>
          )}

          {isSearching && (
            <span className="ml-auto flex items-center gap-2 text-sm" style={{ color: "var(--text-mute)" }}>
              <DotSpinner size={16} />
              Searching…
            </span>
          )}
        </div>

        {/* Filters. Each one is part of the question asked of TMDB. */}
        {filtersOpen && (
          <div id={advancedFiltersId} className="mt-3 grid grid-cols-2 gap-3 rounded-2xl p-3 sm:grid-cols-3" style={{ borderWidth: 1, borderStyle: "solid", borderColor: "var(--border)", background: "var(--surface)" }}>
            <FilterSelect
              label="Genre"
              value={filters.genre}
              onChange={(v) => setFilters({ genre: v })}
              options={[{ value: "", label: "Any genre" }, ...GENRE_OPTIONS.map((g) => ({ value: g, label: g }))]}
            />

            <div className="flex flex-col gap-1">
              <label className={MICRO_LABEL} style={{ color: "var(--text-mute)" }}>Year</label>
              <div className="flex gap-1.5">
                <input
                  type="number"
                  placeholder="From"
                  aria-label="Earliest year"
                  min="1900"
                  max="2100"
                  value={yearMinDraft}
                  onChange={(e) => {
                    // (#1124) commits empty or once four digits make a year;
                    // half a year never reaches TMDB.
                    setYearMinDraft(e.target.value);
                    commitYear("yearMin", e.target.value);
                  }}
                  onBlur={() => commitYear("yearMin", yearMinDraft)}
                  className="w-full min-w-0 rounded-full px-1.5 py-2 text-center text-sm placeholder:text-[var(--text-mute)] field-control"
                  style={{ borderWidth: 1, borderStyle: "solid", borderColor: "var(--border-field)", background: "var(--bg-0)", color: "var(--text)" }}
                />
                <input
                  type="number"
                  placeholder="To"
                  aria-label="Latest year"
                  min="1900"
                  max="2100"
                  value={yearMaxDraft}
                  onChange={(e) => {
                    setYearMaxDraft(e.target.value);
                    commitYear("yearMax", e.target.value);
                  }}
                  onBlur={() => commitYear("yearMax", yearMaxDraft)}
                  className="w-full min-w-0 rounded-full px-1.5 py-2 text-center text-sm placeholder:text-[var(--text-mute)] field-control"
                  style={{ borderWidth: 1, borderStyle: "solid", borderColor: "var(--border-field)", background: "var(--bg-0)", color: "var(--text)" }}
                />
              </div>
              {yearsReversed && (
                // (#1124) refused rather than silently clamped, and said so.
                <p role="alert" className="text-sm text-danger">From must not be after To.</p>
              )}
            </div>

            <FilterSelect
              label="TMDB rating"
              value={filters.ratingMin}
              onChange={(v) => setFilters({ ratingMin: v })}
              options={[
                { value: "", label: "Any rating" },
                { value: "8", label: "8 and up" },
                { value: "7", label: "7 and up" },
                { value: "6", label: "6 and up" },
                { value: "5", label: "5 and up" },
              ]}
            />

            <FilterSelect
              label="Streaming on"
              value={filters.provider}
              onChange={(v) => setFilters({ provider: v })}
              options={[{ value: "", label: "Any service" }, ...STREAMING_SERVICES.map((p) => ({ value: p.key, label: p.name }))]}
              disabled={query !== ""}
              hint={query !== "" ? browseOnlyHint("service") : undefined}
            />

            <FilterSelect
              label="Original language"
              value={filters.language}
              onChange={(v) => setFilters({ language: v })}
              options={[{ value: "", label: "Any language" }, ...LANGUAGE_CODES.map((code) => ({ value: code, label: languageName(code) }))]}
            />

            <FilterSelect
              label="Length"
              value={filters.length}
              onChange={(v) => setFilters({ length: v })}
              options={[{ value: "", label: "Any length" }, ...LENGTH_OPTIONS.map((o) => ({ value: o.value, label: o.label }))]}
              disabled={query !== ""}
              hint={query !== "" ? browseOnlyHint("length") : undefined}
            />

            {certifications !== null && certifications.length > 0 && (
              <FilterSelect
                label="Age rating"
                value={filters.certification}
                onChange={(v) => setFilters({ certification: v })}
                options={[
                  { value: "", label: "Any" },
                  ...certifications.map((c) => ({
                    value: c.certification,
                    label: `Up to ${c.certification}`,
                    ...(c.meaning ? { title: c.meaning } : {}),
                  })),
                ]}
                disabled={!certificationApplies}
                hint={certificationHint}
              />
            )}
          </div>
        )}
      </form>

      {/* One region for every outcome, kept mounted so its text changes rather
          than its subtree — a region that unmounts doesn't announce (SC 4.1.3). */}
      <p className="sr-only" role="status" aria-live="polite" aria-label="Search status">
        {searchStatus}
      </p>

      {/* First question of the session: there is no previous answer to hold on
          to, so the region gets the grid's own skeleton rather than nothing. */}
      {isSearching && results === null && <ResultsSkeleton />}

      {!active && (
        <SearchBrowse
          recent={recent}
          onPickRecent={(q) => setFilters({ query: q })}
          onForgetRecent={(q) => setRecent(forgetSearch(q))}
          onClearRecent={() => {
            clearRecentSearches();
            setRecent([]);
          }}
          onPickGenre={(genre) => {
            setFilters({ genre });
            setFiltersOpen(true);
          }}
          onPickDecade={(start) => {
            setFilters({ yearMin: String(start), yearMax: String(start + 9) });
            setFiltersOpen(true);
          }}
          trending={trending}
          trendingStatus={trendingStatus}
          onRetryTrending={askTrending}
          renderCard={renderCard}
        />
      )}

      {/* Everything a completed search produced — the grid, or the reason there
          isn't one. A re-search leaves it in place but dimmed and marked busy:
          until the new answer lands it describes the previous question. */}
      {active && (
        <div
          data-testid="search-results"
          aria-busy={isSearching && hasSearched}
          // Its own stacking context, so a card's quick actions (z-20) and
          // add-to-list panel (z-30) stack among the cards and pass under the
          // `z-sticky` query panel rather than over it (#1070).
          className={`isolate space-y-5 transition-opacity duration-slow ${isSearching && hasSearched ? "opacity-40" : ""}`}
        >
          {noResults && (
            <EmptyState
              title={needsTmdb ? "Search isn't on yet" : searchError ? "Search failed" : `Nothing found for "${filters.query.trim()}"`}
              action={
                needsTmdb && isAdmin ? (
                  <Link to="/settings?section=tmdb" className={EMPTY_STATE_ACTION}>
                    Add a TMDB key in Settings &rarr;
                  </Link>
                ) : hasActiveFilters && !searchError ? (
                  // Not offered when the search itself failed: there is nothing a
                  // looser filter would find in a request that never ran.
                  <button type="button" onClick={clearFilters} className={EMPTY_STATE_ACTION}>
                    Clear all filters
                  </button>
                ) : !searchError && !needsTmdb ? (
                  // A way on, rather than a dead end.
                  <Link to="/discover" className={EMPTY_STATE_ACTION}>
                    Browse Discover &rarr;
                  </Link>
                ) : undefined
              }
            >
              {needsTmdb
                ? isAdmin
                  ? "Finding films and shows comes from TMDB, which needs a free key."
                  : "Whoever runs your Fetch can turn it on."
                : searchError
                  ? searchError
                  : hasActiveFilters
                    ? "Nothing matches every filter. Try loosening one."
                    : "Check the spelling, or try the original title or just a word of it."}
            </EmptyState>
          )}

          {shown !== null && shown.length > 0 && (
            <>
              {matchedPeople.length > 0 && <MatchedPeopleLine people={matchedPeople} />}
              {/* The one sort control. It used to be in the filter panel and
                  again as a row of pills here, two controls for one setting. */}
              <div className="flex items-center justify-between gap-3">
                <p className="meta-row" style={{ color: "var(--text-mute)" }}>
                  {shown.length} {shown.length === 1 ? "result" : "results"}
                  {hasMore ? " so far" : ""}
                </p>
                <div className="flex items-center gap-2">
                  <label htmlFor={sortId} className="text-xs" style={{ color: "var(--text-mute)" }}>
                    Sort
                  </label>
                  <SelectField
                    id={sortId}
                    value={filters.sort}
                    onChange={(e) => {
                      const sort = e.target.value as SortOption;
                      setFilters({ sort });
                      // (#1123) A change of the sort itself is a fresh
                      // ordering the user asked for: re-sort what is already
                      // on screen. Relevance is the arrival order, which
                      // `shown` keeps on its own.
                      setRows((prev) => (prev && sort !== "relevance" ? sortResults(prev, sort) : null));
                    }}
                    className="rounded-full py-1.5 pl-3 pr-8 text-sm"
                    style={{ color: "var(--text-dim)" }}
                  >
                    {(Object.entries(SORT_LABELS) as [SortOption, string][]).map(([value, label]) => (
                      <option key={value} value={value}>
                        {value === "relevance" ? relevanceLabel : label}
                      </option>
                    ))}
                  </SelectField>
                </div>
              </div>
              {query && filters.sort !== "relevance" && (
                // (#1123) TMDB cannot sort a text search, so the sort covers
                // what has loaded, not everything TMDB could return.
                <p className="meta-row" style={{ color: "var(--text-mute)" }}>
                  Sorted within the results loaded so far.
                </p>
              )}
              <PosterGrid density="results" stagger>{shown.map(renderCard)}</PosterGrid>
              {hasMore && (
                <div className="flex justify-center pt-2">
                  <button
                    type="button"
                    onClick={() => void run(true)}
                    disabled={isLoadingMore || isSearching || loadedKeyRef.current !== runKey}
                    className="btn-secondary btn-sm"
                  >
                    {isLoadingMore ? "Loading…" : "Show more"}
                  </button>
                </div>
              )}
            </>
          )}
        </div>
      )}
      </div>
    </PageFrame>
  );
}

/* ─── Browse state ─── */

/**
 * The page before anything is typed: somewhere to start rather than a large
 * icon and an invitation. Genres and decades set a real filter, which runs a
 * TMDB browse, so they lead to the same results page a typed search does.
 */
function SearchBrowse({
  recent,
  onPickRecent,
  onForgetRecent,
  onClearRecent,
  onPickGenre,
  onPickDecade,
  trending,
  trendingStatus,
  onRetryTrending,
  renderCard,
}: {
  recent: string[];
  onPickRecent: (query: string) => void;
  onForgetRecent: (query: string) => void;
  onClearRecent: () => void;
  onPickGenre: (genre: string) => void;
  onPickDecade: (start: number) => void;
  trending: SearchResult[] | null;
  trendingStatus: "loading" | "ready" | "failed";
  onRetryTrending: () => void;
  renderCard: (result: SearchResult, index: number) => React.ReactNode;
}) {
  const chip =
    "rounded-full px-3 py-1.5 text-sm [@media(pointer:coarse)]:min-h-11 transition-colors duration-base hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus";
  const chipStyle = { border: "1px solid var(--border)", background: "var(--surface)", color: "var(--text-dim)" } as const;

  return (
    // Isolated like the search results, and for the same reason: the trending
    // grid draws the same cards, whose quick actions (z-20) and add-to-list
    // panel (z-30) would otherwise pass over the `z-sticky` query panel.
    <div className="isolate space-y-7">
      {recent.length > 0 && (
        <section aria-labelledby="search-recent">
          <div className="mb-2.5 flex items-center justify-between">
            <h2 id="search-recent" className={KICKER} style={{ color: "var(--text-mute)" }}>
              Recent searches
            </h2>
            <button type="button" onClick={onClearRecent} className="tap-target rounded text-xs hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-focus" style={{ color: "var(--text-mute)" }}>
              Clear
            </button>
          </div>
          <ul className="flex flex-wrap gap-2">
            {recent.map((q) => (
              <li key={q} className="inline-flex items-center rounded-full" style={chipStyle}>
                <button
                  type="button"
                  onClick={() => onPickRecent(q)}
                  className={`${chip} inline-flex items-center gap-1.5 pr-1.5`}
                  style={{ color: "var(--text-dim)" }}
                >
                  <Clock aria-hidden="true" className="h-3.5 w-3.5" />
                  {q}
                </button>
                <button
                  type="button"
                  onClick={() => onForgetRecent(q)}
                  aria-label={`Remove "${q}" from recent searches`}
                  className="mr-1 grid h-7 w-7 place-items-center rounded-full transition-colors duration-base hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
                  style={{ color: "var(--text-mute)" }}
                >
                  <X aria-hidden="true" className="h-3.5 w-3.5" />
                </button>
              </li>
            ))}
          </ul>
        </section>
      )}

      <section aria-labelledby="search-genres">
        <h2 id="search-genres" className={`mb-2.5 ${KICKER}`} style={{ color: "var(--text-mute)" }}>
          Browse by genre
        </h2>
        <ul className="flex flex-wrap gap-2">
          {GENRE_OPTIONS.map((genre) => (
            <li key={genre}>
              <button type="button" onClick={() => onPickGenre(genre)} className={chip} style={chipStyle}>
                {genre}
              </button>
            </li>
          ))}
        </ul>
      </section>

      <section aria-labelledby="search-decades">
        <h2 id="search-decades" className={`mb-2.5 ${KICKER}`} style={{ color: "var(--text-mute)" }}>
          Browse by decade
        </h2>
        <ul className="flex flex-wrap gap-2">
          {DECADES.map((start) => (
            <li key={start}>
              <button type="button" onClick={() => onPickDecade(start)} className={chip} style={chipStyle}>
                {start}s
              </button>
            </li>
          ))}
        </ul>
      </section>

      {trendingStatus === "loading" && (
        // (#1124) the section says what is coming rather than appearing with
        // a jump; the skeleton is the grid's own, so the row lands in place.
        <section aria-labelledby="search-trending">
          <h2 id="search-trending" className={`mb-3 ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>
            Trending this week
          </h2>
          <div aria-hidden="true" data-testid="trending-skeleton">
            <PosterGrid density="results">
              {Array.from({ length: 14 }).map((_, i) => (
                <PosterCardSkeleton key={i} />
              ))}
            </PosterGrid>
          </div>
        </section>
      )}
      {trendingStatus === "failed" && (
        // (#1124) both trending calls failed. The genres and decades still
        // work, so the section offers the one thing it can: asking again.
        <section aria-labelledby="search-trending">
          <h2 id="search-trending" className={`mb-3 ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>
            Trending this week
          </h2>
          <div className="flex flex-wrap items-center gap-3">
            <p className="meta-row" style={{ color: "var(--text-mute)" }}>
              Trending could not be loaded.
            </p>
            <button type="button" onClick={onRetryTrending} className="btn-secondary btn-sm">
              Retry
            </button>
          </div>
        </section>
      )}
      {trendingStatus === "ready" && trending !== null && trending.length > 0 && (
        <section aria-labelledby="search-trending">
          <h2 id="search-trending" className={`mb-3 ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>
            Trending this week
          </h2>
          <PosterGrid density="results">{trending.map(renderCard)}</PosterGrid>
        </section>
      )}
    </div>
  );
}

/* ─── Matched People ─── */

const PERSON_LINK =
  "rounded font-medium text-accent-text underline-offset-2 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-focus";

/**
 * (#1302) Who the results belong to when the query was a person rather than a
 * title: the results are their known-for titles, and their page has the rest.
 * One person names them and links their page; several name the first two,
 * each a link.
 */
function MatchedPeopleLine({ people }: { people: SearchPerson[] }) {
  const [first, second] = people;
  if (!first) return null;
  return (
    <p className="text-sm" style={{ color: "var(--text-dim)" }} data-testid="matched-people">
      Showing titles for{" "}
      {second ? (
        <>
          <Link to={`/person/${first.id}`} className={PERSON_LINK}>
            {first.name}
          </Link>{" "}
          and{" "}
          <Link to={`/person/${second.id}`} className={PERSON_LINK}>
            {second.name}
          </Link>
        </>
      ) : (
        <>
          {first.name} ·{" "}
          <Link to={`/person/${first.id}`} className={PERSON_LINK}>
            Open their page<span className="sr-only">: {first.name}</span>
          </Link>
        </>
      )}
    </p>
  );
}

/* ─── Results Skeleton ─── */

// The same grid the results land in, so they replace it in place. Hidden from
// assistive tech: the live region already says "Searching…".
function ResultsSkeleton() {
  return (
    <div aria-hidden="true" data-testid="search-skeleton">
      <div className="skeleton h-4 w-24 rounded" />
      <PosterGrid density="results" className="mt-5">
        {Array.from({ length: 14 }).map((_, i) => (
          <PosterCardSkeleton key={i} />
        ))}
      </PosterGrid>
    </div>
  );
}

/* ─── Filter Select ─── */

// The app's copy is English, so the language names are too.
let languageNames: Intl.DisplayNames | null = null;
function languageName(code: string): string {
  languageNames ??= new Intl.DisplayNames(["en"], { type: "language" });
  return languageNames.of(code) ?? code;
}

function FilterSelect({
  label,
  value,
  onChange,
  options,
  disabled,
  hint,
}: {
  label: string;
  value: string;
  onChange: (v: string) => void;
  /** `title` is a longer description, shown on hover. */
  options: { value: string; label: string; title?: string }[];
  disabled?: boolean;
  /** One line under the select, e.g. why it is disabled. */
  hint?: string | undefined;
}) {
  const id = useId();
  const hintId = useId();
  return (
    <div className="flex flex-col gap-1">
      <label htmlFor={id} className={MICRO_LABEL} style={{ color: "var(--text-mute)" }}>{label}</label>
      <SelectField
        id={id}
        value={value}
        disabled={disabled}
        aria-describedby={hint ? hintId : undefined}
        onChange={(e) => onChange(e.target.value)}
        className="w-full rounded-full px-3 py-2 text-sm"
        style={{ color: "var(--text-dim)" }}
      >
        {options.map((opt) => (
          <option key={opt.value} value={opt.value} title={opt.title}>{opt.label}</option>
        ))}
      </SelectField>
      {hint && <p id={hintId} className="text-xs" style={{ color: "var(--text-mute)" }}>{hint}</p>}
    </div>
  );
}

/* ─── Result Card ─────────────────────────────────────────── */

function ResultCard({
  result,
  eager = false,
  lists,
  listMap,
  onMemberChange,
  onListCreated,
  notify,
  onSelect,
  watched,
  onWatched,
  onUnwatched,
  watchlist,
  membership,
}: {
  result: SearchResult;
  eager?: boolean;
  lists: CatalogList[];
  listMap: Map<string, CatalogList>;
  onMemberChange: (imdbId: string, listId: string, member: boolean) => void;
  onListCreated: (list: CatalogList) => void;
  notify: ShowToast;
  onSelect: (result: SearchResult) => void;
  watched: boolean;
  onWatched: () => void;
  onUnwatched: () => void;
  /** The profile's watchlist, for the quick actions' bookmark; null when there is none. */
  watchlist: CatalogList | null;
  membership: ListMembership;
}) {
  // The quick actions (#1089): the hover cluster and the long-press sheet.
  // Their bookmark and the + panel below write membership through the same
  // instance and into the same `lists` on the result.
  const quick = useCardActions({
    title: { type: result.type, imdbId: result.imdbId, name: result.name },
    watchlist: watchlist
      ? {
          list: watchlist,
          member: result.lists.includes(watchlist.id),
          onChange: (member) => onMemberChange(result.imdbId, watchlist.id, member),
        }
      : null,
    watched,
    onWatched,
    onUnwatched,
    onOpen: () => onSelect(result),
    membership,
  });

  // The shared add-to-list control, split so its trigger sits over the art and
  // its panel hangs under the caption at the card's full width — anchored to
  // the button, it would run off the left edge of a phone's first column.
  const { trigger, panel } = useAddToList({
    title: { type: result.type, imdbId: result.imdbId, name: result.name },
    lists,
    memberIds: result.lists,
    onMemberChange: (listId, member) => onMemberChange(result.imdbId, listId, member),
    onListCreated,
    notify,
    membership,
    panelClassName: "absolute left-0 right-0",
  });

  const listNames = result.lists
    .map((id) => listMap.get(id)?.name)
    .filter(Boolean) as string[];

  return (
    <PosterCard
      poster={result.poster}
      name={result.name}
      onOpen={() => onSelect(result)}
      eager={eager}
      meta={metaRun(kindWord(result.type), result.year)}
      rating={result.rating != null && result.rating > 0 ? { source: "tmdb", value: result.rating } : null}
      inLists={listNames}
      watched={watched}
      // Visible at rest on every pointer, not only on hover: the one thing
      // Search does that the title panel doesn't is add without opening.
      quickAction={trigger}
      actions={quick.cluster}
      onLongPress={quick.onLongPress}
    >
      {panel && <div className="relative z-30 mt-1">{panel}</div>}
      {quick.overlays}
    </PosterCard>
  );
}
