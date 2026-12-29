import { useEffect, useState, useCallback, useMemo, useRef } from "react";
import { Clock, Sparkles } from "lucide-react";
import {
  api,
  ApiError,
  type CalendarEntry,
  type CheckIn,
  type ListItemWithMeta,
  runtimeConfig,
  type ScrobbleSession,
  type SearchResult,
  type SeriesProgress,
  type TrendingMeta,
  type WatchEvent,
  WATCH_STATE_STALE_EVENT,
} from "../api";
import { Link } from "react-router";
import { useOnTitleClose, useTitlePanel } from "../components/media-detail/titlePanel";
import { historyItemImdbId, watchEventTitle } from "../utils/watchEvents";
import { timeUntil } from "../utils/timeAgo";
import { loadErrorMessage } from "../utils/loadError";
import { useIsKidsProfile } from "../hooks/useProfile";
import { useAccount } from "../hooks/useAccount";
import { useCachedState } from "../hooks/useCachedState";
import { useRefreshOnReturn } from "../hooks/useRefreshOnReturn";
import { useRefreshWhileVisible, WATCH_STATE_REFRESH_MS } from "../hooks/useRefreshWhileVisible";
import { allFresh, getCacheScope, isFresh, readCache } from "../utils/dataCache";
import { usePullToRefresh } from "../hooks/usePullToRefresh";
import { useToast } from "../hooks/useToast";
import { endCheckinOrToast } from "../utils/checkout";
import { useCheckoutBusy } from "../hooks/useCheckoutBusy";
import { useListMembership } from "../hooks/useListMembership";
import { SectionHeader } from "../components/SectionHeader";
import { SectionError } from "../components/SectionError";
import { LoadErrorBanner } from "../components/LoadErrorBanner";
import { useDiscoverSection } from "../hooks/useDiscoverSection";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { EmptyState, EMPTY_STATE_ACTION } from "../components/EmptyState";
import { SegmentedControl, type SegmentedOption } from "../components/SegmentedControl";
import { DiscoverFeature } from "../components/discover/DiscoverFeature";
import {
  type FeatureCandidate,
  type PersonalPick,
  pickFeatureCandidates,
  useFrozenCandidates,
  FEATURE_GRACE_MS,
} from "../components/discover/featureCandidates";
import { DiscoverRail } from "../components/discover/DiscoverRail";
import { interleave } from "../components/discover/interleave";
import { GenreRails } from "../components/discover/GenreRails";
import { ProviderRails } from "../components/discover/ProviderRails";
import type { DiscoveryCardState, DiscoveryItem } from "../components/discover/DiscoveryCard";
import { NowPlayingList } from "../components/discover/NowPlayingList";
import { NowWatchingHero } from "../components/discover/NowWatchingHero";
import { UpcomingTimeline } from "../components/discover/UpcomingTimeline";
import { agendaWindow } from "../utils/calendarDate";
import { cacheKeys, storageKeys, type BecauseYouWatched, type DiscoverWatchlist, type ListMembershipState, type TrendingWindow } from "../utils/cacheKeys";

/*
 * Discover: things the viewer has not seen.
 *
 * It used to open on a greeting and five stat chips, then lead with the show
 * the viewer was already watching, then spend two-thirds of the page on the
 * same in-progress shows the Shelf opens with — under a "Continue Watching"
 * that meant something else on the Shelf, with a different progress bar and a
 * different kind of feedback for the same tap.
 *
 * "What's mine and what's next" belongs to the Shelf, whose Up next is the one
 * place to pick something up. Discover gives the page to a lead title the
 * viewer hasn't seen and rails that each say why they are there.
 */

/** What `GET /recommendations/ai` answers with. */
type AiRecommendationsResponse = { metas: TrendingMeta[]; reasons?: Record<string, string> | undefined };

/** The watchlist, if the profile has one, and what is on it. */
type Watchlist = DiscoverWatchlist;


/** Whether `value` has been true yet, for this `resetKey`. */
const useOnceTrue = (value: boolean, resetKey: string | null): boolean => {
  const [trueFor, setTrueFor] = useState<{ key: string | null } | null>(null);
  const already = trueFor !== null && trueFor.key === resetKey;
  // During render, as `useFrozenCandidates` does, so no frame misses it.
  if (value && !already) setTrueFor({ key: resetKey });
  return value || already;
};

const NO_TITLES: TrendingMeta[] = [];

let listsAsked: ReturnType<typeof api.getLists> | null = null;
/**
 * The profile's lists, asked for once by the two sections that want them in the
 * same moment. Never shared any longer: a read after a list changed has to be a
 * new one.
 */
const getListsOnce = () => {
  if (!listsAsked) {
    listsAsked = api.getLists();
    queueMicrotask(() => {
      listsAsked = null;
    });
  }
  return listsAsked;
};

const fromListItem = (item: ListItemWithMeta): TrendingMeta => ({
  id: item.imdbId,
  type: item.type,
  name: item.metadata?.name ?? item.title ?? item.imdbId,
  poster: item.metadata?.poster ?? undefined,
  year: item.metadata?.year ?? undefined,
  genres: item.metadata?.genres,
  rating: item.metadata?.rating ?? undefined,
});

/** The newest watch, as the title a "Because you watched" rail is about. */
function seedFrom(history: WatchEvent[]): BecauseYouWatched["seed"] {
  const latest = history[0];
  if (!latest) return null;
  return {
    imdbId: historyItemImdbId(latest),
    type: latest.type === "movie" ? "movie" : "series",
    name: watchEventTitle(latest),
  };
}

/*
 * Which trending window both rails are asked for (#1299): today, or the whole
 * week TMDB keeps. `getTrending` takes it straight; the section keys name it,
 * so a switch is a different question with its own cache entry rather than an
 * overwrite of the one answer kept so far.
 */
const TRENDING_WINDOW_OPTIONS: readonly SegmentedOption<TrendingWindow>[] = [
  { value: "day", label: "Today" },
  { value: "week", label: "This week" },
];

/** The words the chosen window becomes in copy — "Trending today", not "Trending day". */
const windowWords = (window: TrendingWindow) => (window === "day" ? "today" : "this week");

/*
 * The choice is a preference rather than data, so it is kept per profile in
 * this browser the way the recent searches are — under the cache scope, so
 * another profile's choice is never read — and guarded the same way: storage
 * that refuses (private mode, a full quota) costs the memory of the choice,
 * never the page.
 */
/**
 * Whether TMDB had no key the last time Trending was asked, kept in the browser
 * so the next visit opens on the note about it rather than on placeholders for
 * a lead and rails that never come.
 */
const loadNeedsTmdb = () => {
  try {
    return window.localStorage.getItem(storageKeys.discoverNeedsTmdb) === "1";
  } catch {
    return false;
  }
};
const saveNeedsTmdb = (needs: boolean) => {
  try {
    if (needs) window.localStorage.setItem(storageKeys.discoverNeedsTmdb, "1");
    else window.localStorage.removeItem(storageKeys.discoverNeedsTmdb);
  } catch {
    // Storage refused: the next visit finds out again.
  }
};

/** The Watchlist rail's most cards: a taste of it. All of a long one is thousands of elements, off screen. */
const WATCHLIST_RAIL_MAX = 24;

const trendingWindowKey = () => storageKeys.discoverTrendingWindow(getCacheScope());

function loadTrendingWindow(): TrendingWindow {
  try {
    return window.localStorage.getItem(trendingWindowKey()) === "day" ? "day" : "week";
  } catch {
    return "week";
  }
}

function saveTrendingWindow(next: TrendingWindow): void {
  try {
    window.localStorage.setItem(trendingWindowKey(), next);
  } catch {
    // Storage unavailable — the choice just isn't remembered.
  }
}

/**
 * What the page opens with, cached under these keys. All of them fresh and the
 * mount asks for none of them again (#976); see `allFresh`.
 */
const AI_CONFIG_CACHE_KEY = cacheKeys.aiConfig;
/** Shared with the Shelf, which asks the same question. */
const CHECKIN_CACHE_KEY = cacheKeys.checkin;
const NOW_PLAYING_CACHE_KEY = cacheKeys.nowPlaying;
// The watched titles are one of `load`'s answers too: with them missing (an
// earlier request for them failed), the page loads again rather than letting
// the lead settle without them (#1083).
const MAIN_LOAD_KEYS = [cacheKeys.progress, cacheKeys.history, cacheKeys.watchedTitles, CHECKIN_CACHE_KEY, NOW_PLAYING_CACHE_KEY] as const;

export function DiscoverPage() {
  const { isAdmin } = useAccount();
  // Each section keeps its data in the shared cache, so leaving Discover and
  // coming back paints the same content in the first frame rather than
  // spinning while the requests it already made are made again.
  const [progress, setProgress, progressMeta] = useCachedState<SeriesProgress[]>(cacheKeys.progress, []);
  const [history, setHistory, historyMeta] = useCachedState<WatchEvent[]>(cacheKeys.history, []);
  // Every title ever watched, for `seen`. `history` is only the newest page, the
  // seed for "Because you watched": a film watched before it would otherwise
  // come back as the lead or in a trending rail.
  const [watchedTitles, setWatchedTitles, watchedTitlesMeta] = useCachedState<string[]>(cacheKeys.watchedTitles, []);
  // Whether `seen` stands on an answer — cached or from this mount's load,
  // successful or not — so the lead can choose its titles (#1083). The cached
  // fast path needs every list `seen` is built from: progress and history
  // alone would let the lead freeze before the watched titles could take a
  // watched film out of it.
  const [seenSettled, setSeenSettled] = useState(
    () => progressMeta.hadCachedValue && historyMeta.hadCachedValue && watchedTitlesMeta.hadCachedValue
  );

  const [error, setError] = useState<string | null>(null);

  const [trendingNeedsTmdb, setNeedsTmdb] = useState(loadNeedsTmdb);
  const setTrendingNeedsTmdb = useCallback((needs: boolean) => {
    setNeedsTmdb(needs);
    saveNeedsTmdb(needs);
  }, []);
  // Today or this week, one choice for both trending rails (#1299). Read once
  // per mount — per profile, via the scope in the key — and written through on
  // every change; it never goes near the section cache, which is for answers.
  const [trendingWindow, setTrendingWindow] = useState(loadTrendingWindow);
  const trendingWords = windowWords(trendingWindow);
  const chooseTrendingWindow = useCallback((next: TrendingWindow) => {
    setTrendingWindow(next);
    saveTrendingWindow(next);
  }, []);
  // Cached beside the sections they describe, so a return visit that skips
  // its requests (the cache is fresh — see `allFresh`) still has the AI state,
  // the "why this" lines, the check-in and what is playing.
  const [aiConfig, setAiConfig] = useCachedState<{ configured: boolean; lastGeneratedAt: string | null }>(
    AI_CONFIG_CACHE_KEY,
    { configured: false, lastGeneratedAt: null }
  );
  // The server never asks an AI provider about a kids profile, so the account
  // having one doesn't make these AI picks there.
  const isKids = useIsKidsProfile();
  const aiActive = aiConfig.configured && !isKids;
  const aiLastGeneratedAt = aiConfig.lastGeneratedAt;
  const [movieReasons, setMovieReasons] = useCachedState<Record<string, string>>(cacheKeys.movieRecReasons, {});
  const [seriesReasons, setSeriesReasons] = useCachedState<Record<string, string>>(cacheKeys.seriesRecReasons, {});

  const [activeCheckin, setActiveCheckin] = useCachedState<CheckIn | null>(CHECKIN_CACHE_KEY, null);
  const [nowPlaying, setNowPlaying] = useCachedState<ScrobbleSession[]>(NOW_PLAYING_CACHE_KEY, []);

  const { showToast } = useToast();
  const checkoutBusy = useCheckoutBusy();
  const listMembership = useListMembership(showToast);
  const { setMembership, isPending } = listMembership;

  // Each rail loads, fails and retries on its own. See `useDiscoverSection`.
  const isTmdbMissing = useCallback(
    (err: unknown) =>
      (err instanceof ApiError && err.code === "tmdb_not_configured") || (err instanceof Error && /tmdb/i.test(err.message)),
    []
  );

  const trendingMovies = useDiscoverSection<TrendingMeta[], { metas: TrendingMeta[] }>(
    // The window names the question (#1299), so each one keeps its own answer:
    // a cached day never stands in for a cached week, and a switch back to a
    // window visited moments ago paints what it had without asking again.
    cacheKeys.trendingMovies(trendingWindow),
    [],
    useCallback(() => api.getTrending("movie", trendingWindow), [trendingWindow]),
    {
      apply: (res, set) => {
        set(res.metas ?? []);
        // A key added in Settings since the last failure: without this the
        // "needs a TMDB API key" note outlived the key it asked for.
        setTrendingNeedsTmdb(false);
      },
      // An unconfigured TMDB key is the one failure worth naming: the page then
      // says what to go and set rather than offering a Retry that cannot work.
      onError: useCallback((err: unknown) => setTrendingNeedsTmdb(isTmdbMissing(err)), [isTmdbMissing, setTrendingNeedsTmdb]),
    },
  );

  const trendingSeries = useDiscoverSection<TrendingMeta[], { metas: TrendingMeta[] }>(
    cacheKeys.trendingSeries(trendingWindow),
    [],
    useCallback(() => api.getTrending("series", trendingWindow), [trendingWindow]),
    { apply: (res, set) => set(res.metas ?? []) },
  );

  // The anime rail asks with the trending pair: the same TMDB feed, and the
  // same questions about it — whether it answered, and what has been seen.
  const anime = useDiscoverSection<TrendingMeta[], { metas: TrendingMeta[] }>(
    cacheKeys.anime,
    [],
    useCallback(() => api.getAnime(), []),
    { apply: (res, set) => set(res.metas ?? []) },
  );

  const watchlistSection = useDiscoverSection<Watchlist>(
    cacheKeys.watchlist,
    { list: null, items: [] },
    useCallback(async () => {
      const { lists } = await getListsOnce();
      const list = lists.find((l) => l.kind === "watchlist");
      if (!list) return { list: null, items: [] };
      const { items } = await api.getListItems(list.id);
      return { list: { id: list.id, name: list.name }, items: items.map(fromListItem) };
    }, []),
  );

  const seed = useMemo(() => seedFrom(history), [history]);
  // The seed the newest "Because you watched" request asked about, and the
  // seed whose request last failed. The lead waits for the current seed's
  // answer either way; a cached rail for an older seed is not one, and nor is
  // a failure left over from it.
  const becauseAskedFor = useRef<string | null>(null);
  const [becauseFailedFor, setBecauseFailedFor] = useState<string | null>(null);
  const because = useDiscoverSection<BecauseYouWatched>(
    cacheKeys.because,
    { seed: null, metas: [] },
    useCallback(async () => {
      becauseAskedFor.current = seed?.imdbId ?? null;
      if (!seed) return { seed: null, metas: [] };
      const res = await api.getRecommendationsFor(seed.type, seed.imdbId);
      return { seed, metas: res.metas ?? [] };
    }, [seed]),
    // Only the newest request's failure lands here, and that request was the
    // last to write `becauseAskedFor`.
    { onError: () => setBecauseFailedFor(becauseAskedFor.current) },
  );

  const movieRecs = useDiscoverSection<TrendingMeta[], AiRecommendationsResponse>(
    cacheKeys.movieRecs,
    [],
    useCallback(() => api.getAiRecommendations("movie", 20), []),
    {
      apply: useCallback((res: AiRecommendationsResponse, set: (v: TrendingMeta[]) => void) => {
        set(res.metas ?? []);
        setMovieReasons(res.reasons ?? {});
      }, [setMovieReasons]),
    },
  );

  const seriesRecsSection = useDiscoverSection<TrendingMeta[], AiRecommendationsResponse>(
    cacheKeys.seriesRecs,
    [],
    useCallback(() => api.getAiRecommendations("series", 20), []),
    {
      apply: useCallback((res: AiRecommendationsResponse, set: (v: TrendingMeta[]) => void) => {
        set(res.metas ?? []);
        setSeriesReasons(res.reasons ?? {});
      }, [setSeriesReasons]),
    },
  );

  const calendar = useDiscoverSection<CalendarEntry[], { calendar: CalendarEntry[] }>(
    cacheKeys.calendar,
    [],
    useCallback(() => {
      // From the reader's own date, not the server's UTC midnight (#985).
      const range = agendaWindow(14);
      return api.getCalendar(range.days, range.start);
    }, []),
    { apply: (res, set) => set(res.calendar ?? []) },
  );

  const { openTitle } = useTitlePanel();

  const toSearchResult = useCallback((imdbId: string, type: "movie" | "series", name: string, opts?: {
    poster?: string | null | undefined;
    year?: number | null | undefined;
    description?: string | null | undefined;
    genres?: string[] | undefined;
    rating?: number | null | undefined;
    background?: string | null | undefined;
  }): SearchResult => ({
    imdbId, type, name,
    year: opts?.year ?? null,
    poster: opts?.poster ?? null,
    description: opts?.description ?? null,
    genres: opts?.genres ?? [],
    rating: opts?.rating ?? null,
    inWatchlist: false,
    lists: [],
    background: opts?.background ?? null,
  }), []);

  const openMeta = useCallback(
    (i: DiscoveryItem | TrendingMeta) =>
      openTitle(
        toSearchResult(i.id, i.type === "series" ? "series" : "movie", i.name, {
          poster: i.poster,
          year: i.year,
          description: i.description,
          genres: i.genres,
          rating: i.rating,
          background: "background" in i ? i.background : undefined,
        })
      ),
    [openTitle, toSearchResult]
  );

  // Where the lead's slide on show streams (#1084): flat-rate and free, each
  // service once. Async, so a client without the call fails quietly into no
  // chips rather than throwing in the hero's effect.
  const featureProviders = useCallback(async (item: TrendingMeta, signal: AbortSignal) => {
    const { providers } = await api.getWatchProviders(item.type === "series" ? "series" : "movie", item.id, signal);
    const ids = new Set<number>();
    return [...providers.flatrate, ...providers.free].filter((p) => !ids.has(p.id) && Boolean(ids.add(p.id)));
  }, []);

  // What is playing — the check-in, a media server's session — opens the
  // title it belongs to (#1110): the show for an episode, else the film —
  // the same rule as the Shelf's `checkinTitleId`.
  const openPlaying = useCallback(
    (
      type: "movie" | "episode",
      seriesImdbId: string | null,
      imdbId: string,
      name: string,
      art: { poster?: string | null | undefined; background?: string | null | undefined }
    ) =>
      openTitle(
        toSearchResult(type === "episode" ? (seriesImdbId ?? imdbId) : imdbId, type === "episode" ? "series" : "movie", name, art)
      ),
    [openTitle, toSearchResult]
  );

  // Takes the signal the mount effect cancels on unmount: requests that outlive
  // the page are answers arriving for a profile that may no longer be the one
  // on screen.
  const load = useCallback(async (signal?: AbortSignal) => {
    try {
      const [progressRes, historyRes, watchedRes, checkinRes, nowPlayingRes] = await Promise.all([
        api.getSeriesProgress(signal),
        api.getWatchHistory(20, 0, { signal }),
        // Best-effort: an API from before /watch/titles leaves `seen` to the
        // newest page of history and progress, as it always was.
        api.getWatchedTitles(signal).catch(() => null),
        api.getCheckin(signal).catch(() => ({ checkin: null })),
        api.getNowPlaying(signal).catch(() => ({ sessions: [] })),
      ]);
      if (signal?.aborted) return;
      setProgress(progressRes ?? []);
      setHistory(historyRes ?? []);
      if (watchedRes) setWatchedTitles([...watchedRes.movies, ...watchedRes.series]);
      setActiveCheckin(checkinRes.checkin);
      setNowPlaying(nowPlayingRes.sessions ?? []);
      setError(null);
    } catch (err) {
      if (signal?.aborted) return;
      setError(loadErrorMessage(err, "Discover"));
    } finally {
      if (!signal?.aborted) setSeenSettled(true);
    }
  }, [setProgress, setHistory, setWatchedTitles, setActiveCheckin, setNowPlaying]);

  // A mark and its Undo each refresh, and the two can overlap: only the
  // newest refresh's answer is applied, so an older one landing late can't
  // put back a card the Undo already moved.
  const refreshGeneration = useRef(0);
  // The refresh on return and the half-minute one (below). A mark calls off
  // one in flight: it read the server before the mark, and landing after it
  // would put the card back where the mark moved it from.
  const returnLoad = useRef<AbortController | null>(null);
  const refreshProgress = useCallback(async () => {
    returnLoad.current?.abort();
    const generation = ++refreshGeneration.current;
    try {
      const progressRes = await api.getSeriesProgress();
      if (generation !== refreshGeneration.current) return;
      setProgress(progressRes ?? []);
    } catch { /* keep showing the last known list */ }
  }, [setProgress]);

  // Every list and which of them each title is in, for the cards' every-list
  // control (#1009), read once the way Search's trending reads it: the lists,
  // and every list row the profile has. Best-effort — without it the cards
  // keep the watchlist bookmark alone. The watchlist's own membership stays
  // with the watchlist rail's read (`onWatchlist` below), so the bookmark and
  // the panel agree.
  //
  // Cached like every other section (#976), under a "lists:" key so that any
  // list write drops it.
  const [listState, setListState, listStateMeta] = useCachedState<ListMembershipState | null>(
    cacheKeys.listsDiscoverMembership,
    null
  );
  const allLists = listState?.lists ?? null;
  const listMembers = listState?.members;
  const loadListMembership = useCallback(
    async (signal?: AbortSignal) => {
      const scope = getCacheScope();
      try {
        const [{ lists }, { items }] = await Promise.all([getListsOnce(), api.getAllListItems(signal)]);
        if (signal?.aborted || scope !== getCacheScope()) return;
        const members: Record<string, string[]> = {};
        for (const row of items) {
          const key = `${row.type}:${row.imdbId}`;
          (members[key] ??= []).push(row.listId);
        }
        setListState({ lists, members });
      } catch {
        /* the cards keep the watchlist bookmark alone */
      }
    },
    [setListState]
  );
  const listStateFresh = listStateMeta.isFresh;

  // The panel can mark episodes watched and change lists, which moves the rows
  // on this page.
  const loadWatchlist = watchlistSection.load;
  useOnTitleClose(({ wrote }) => {
    if (!wrote) return;
    void refreshProgress();
    void loadWatchlist();
    void loadListMembership();
  });

  const profileId = runtimeConfig.getProfileId();

  // Asked once per profile, unless read moments ago.
  useEffect(() => {
    if (listStateFresh()) return;
    const controller = new AbortController();
    void loadListMembership(controller.signal);
    return () => controller.abort();
  }, [profileId, listStateFresh, loadListMembership]);

  // AI config gates both rails: a failure here means neither can be fetched, so
  // it surfaces as a failure on both rather than as two empty rows.
  //
  // Destructured rather than closing over the two section objects: those are
  // rebuilt on every render, and the effect that calls this runs on its identity.
  const {
    claim: claimMovieRecs,
    isCurrent: movieRecsIsCurrent,
    load: loadMovieRecs,
    setLoading: setMovieRecsLoading,
    setFailed: setMovieRecsFailed,
  } = movieRecs;
  const {
    claim: claimSeriesRecs,
    isCurrent: seriesRecsIsCurrent,
    load: loadSeriesRecs,
    setLoading: setSeriesRecsLoading,
    setFailed: setSeriesRecsFailed,
  } = seriesRecsSection;

  const loadAiSection = useCallback(async () => {
    // Both rails restart from here, so both tokens move.
    const movieToken = claimMovieRecs();
    const seriesToken = claimSeriesRecs();
    const superseded = () => !movieRecsIsCurrent(movieToken) || !seriesRecsIsCurrent(seriesToken);
    setMovieRecsLoading(true);
    setSeriesRecsLoading(true);
    setMovieRecsFailed(false);
    setSeriesRecsFailed(false);
    try {
      const configRes = await api.getAiConfig();
      if (superseded()) return;
      setAiConfig({ configured: configRes.configured, lastGeneratedAt: configRes.lastGeneratedAt ?? null });

      if (!configRes.configured || isKids) {
        setMovieRecsLoading(false);
        setSeriesRecsLoading(false);
        return;
      }

      void loadMovieRecs();
      void loadSeriesRecs();
    } catch (err) {
      console.error("Failed to fetch AI config:", err);
      if (superseded()) return;
      setMovieRecsFailed(true);
      setSeriesRecsFailed(true);
      setMovieRecsLoading(false);
      setSeriesRecsLoading(false);
    }
  }, [
    claimMovieRecs,
    claimSeriesRecs,
    movieRecsIsCurrent,
    seriesRecsIsCurrent,
    loadMovieRecs,
    loadSeriesRecs,
    setMovieRecsLoading,
    setSeriesRecsLoading,
    setMovieRecsFailed,
    setSeriesRecsFailed,
    setAiConfig,
    isKids,
  ]);

  // The mount's version: nothing asked when the config — and, if AI is on,
  // both rails and their reasons — were read moments ago.
  const loadAiSectionIfStale = useCallback(async () => {
    const railsFresh = allFresh([
      cacheKeys.movieRecs,
      cacheKeys.seriesRecs,
      cacheKeys.movieRecReasons,
      cacheKeys.seriesRecReasons,
    ]);
    const config = readCache(AI_CONFIG_CACHE_KEY);
    if (isFresh(AI_CONFIG_CACHE_KEY) && config && (!config.configured || railsFresh)) {
      setMovieRecsLoading(false);
      setSeriesRecsLoading(false);
      return;
    }
    await loadAiSection();
  }, [loadAiSection, setMovieRecsLoading, setSeriesRecsLoading]);

  // On mount, each section asks only if what it has cached is no longer fresh
  // (#976) — coming back to Discover a few seconds later costs no requests.
  // The trending pair is its own effect: its keys name the chosen window, so
  // switching (#1299) re-runs this and nothing else. The anime rail rides
  // along — its answer has no window, so a switch costs it nothing while
  // what it asked for moments ago is still fresh.
  const loadTrendingMovies = trendingMovies.load;
  const loadTrendingSeries = trendingSeries.load;
  const loadAnime = anime.load;
  const loadCalendar = calendar.load;
  const loadTrendingMoviesIfStale = trendingMovies.loadIfStale;
  const loadTrendingSeriesIfStale = trendingSeries.loadIfStale;
  const loadAnimeIfStale = anime.loadIfStale;
  const loadWatchlistIfStale = watchlistSection.loadIfStale;
  const loadCalendarIfStale = calendar.loadIfStale;
  useEffect(() => {
    void loadTrendingMoviesIfStale();
    void loadTrendingSeriesIfStale();
    void loadAnimeIfStale();
  }, [profileId, loadTrendingMoviesIfStale, loadTrendingSeriesIfStale, loadAnimeIfStale]);
  useEffect(() => {
    void loadWatchlistIfStale();
    void loadAiSectionIfStale();
    void loadCalendarIfStale();
  }, [profileId, loadWatchlistIfStale, loadAiSectionIfStale, loadCalendarIfStale]);

  // Asked again whenever the newest watch changes, which is what it is about.
  const loadBecause = because.load;
  const loadBecauseIfStale = because.loadIfStale;
  const seedId = seed?.imdbId ?? null;
  // The cached rail is only good for the seed it was asked about. Its landing
  // re-runs this with the two equal, which the freshness check then ends.
  const becauseSeedId = because.value.seed?.imdbId ?? null;
  useEffect(() => {
    if (!seedId) return;
    void (becauseSeedId === seedId ? loadBecauseIfStale() : loadBecause());
  }, [profileId, seedId, becauseSeedId, loadBecause, loadBecauseIfStale]);

  useEffect(() => {
    if (allFresh(MAIN_LOAD_KEYS)) return;
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load, profileId]);

  // Coming back to Discover left open (another tab, the installed app in the
  // background, the connection back): every section that is no longer fresh
  // asks again, as on mount (#1104). One refresh at a time, ended with the page.
  useEffect(() => () => returnLoad.current?.abort(), []);
  // Left open on screen beside the TV: the watch state (Up next, what is
  // playing) is asked again every half minute, so an episode finished on the
  // TV moves its show on without a reload. Only that; the other sections
  // follow on return as before.
  useRefreshWhileVisible(() => {
    if (allFresh(MAIN_LOAD_KEYS, WATCH_STATE_REFRESH_MS / 2)) return;
    returnLoad.current?.abort();
    const controller = new AbortController();
    returnLoad.current = controller;
    void load(controller.signal);
  });
  // A watch logged, unmarked or checked out from the title panel over this
  // page (or a queued write the API refused): ask now, not at the next tick.
  useEffect(() => {
    const onStale = () => {
      returnLoad.current?.abort();
      const controller = new AbortController();
      returnLoad.current = controller;
      void load(controller.signal);
    };
    window.addEventListener(WATCH_STATE_STALE_EVENT, onStale);
    return () => window.removeEventListener(WATCH_STATE_STALE_EVENT, onStale);
  }, [load]);
  useRefreshOnReturn(() => {
    if (!allFresh(MAIN_LOAD_KEYS)) {
      returnLoad.current?.abort();
      const controller = new AbortController();
      returnLoad.current = controller;
      void load(controller.signal);
    }
    void loadTrendingMoviesIfStale();
    void loadTrendingSeriesIfStale();
    void loadAnimeIfStale();
    void loadWatchlistIfStale();
    void loadAiSectionIfStale();
    void loadCalendarIfStale();
    if (seedId && becauseSeedId === seedId) void loadBecauseIfStale();
  });

  // Pulled down in the installed app. The same loads a return makes, asked for
  // by hand: what plays and what trends always, the slower rails when stale.
  usePullToRefresh(() => {
    returnLoad.current?.abort();
    const controller = new AbortController();
    returnLoad.current = controller;
    return Promise.all([
      load(controller.signal),
      loadTrendingMovies(),
      loadTrendingSeries(),
      loadAnimeIfStale(),
      loadWatchlistIfStale(),
      loadAiSectionIfStale(),
      loadCalendarIfStale(),
      seedId && becauseSeedId === seedId ? loadBecauseIfStale() : null,
    ]);
  });

  /*
   * Whether the page has anything true to show without this load: a cached
   * answer from an earlier visit, or one this mount already received. A failed
   * refresh with that in hand is a banner above the cached sections; with
   * nothing in hand, the error is the page.
   */
  const hasContent =
    progressMeta.hadCachedValue || historyMeta.hadCachedValue || progress.length > 0 || history.length > 0;

  const retryLoad = () => {
    setError(null);
    void load();
  };

  /* ── What the viewer has already met, so the page can leave it out ── */

  const watchlist = watchlistSection.value;
  // Titles added here (true) or taken off from a card (false) since the
  // watchlist was last read. A fresh read is the authority — it has the
  // changes that stuck and not the ones undone in the title panel — so the
  // overlay is dropped whenever one lands.
  const [added, setAdded] = useState<{ base: TrendingMeta[]; ids: ReadonlyMap<string, boolean> }>(() => ({
    base: watchlist.items,
    ids: new Map(),
  }));
  if (added.base !== watchlist.items) setAdded({ base: watchlist.items, ids: new Map() });
  const watchlistOverlay = added.ids;
  const seen = useMemo(() => {
    const ids = new Set<string>(watchedTitles);
    // Still folded in: a watch logged since `watchedTitles` was read shows up
    // here first.
    for (const s of progress) ids.add(s.imdbId);
    for (const e of history) ids.add(historyItemImdbId(e));
    return ids;
  }, [watchedTitles, progress, history]);
  const onWatchlist = useMemo(() => {
    const ids = new Set(watchlist.items.map((i) => i.id));
    for (const [id, member] of watchlistOverlay) {
      if (member) ids.add(id);
      else ids.delete(id);
    }
    return ids;
  }, [watchlist.items, watchlistOverlay]);

  const trending = useMemo(
    () => interleave(trendingMovies.value, trendingSeries.value),
    [trendingMovies.value, trendingSeries.value]
  );
  // What could lead the lead instead of trending (#1084), in the order it
  // would: the "Because you watched" rail, then the AI picks, each with the
  // line that says why. `pickFeatureCandidates` takes the first the viewer
  // hasn't watched or saved.
  const becauseValue = because.value;
  const movieRecsValue = movieRecs.value;
  const seriesRecsValue = seriesRecsSection.value;
  const personalPicks = useMemo((): PersonalPick[] => {
    const picks: PersonalPick[] = [];
    const from = becauseValue.seed;
    if (from && from.imdbId === seedId) {
      for (const item of becauseValue.metas) picks.push({ item, reason: `Because you watched ${from.name}` });
    }
    if (aiActive) {
      // The series rail's picks are shows whatever their feed says, as its
      // cards treat them.
      const shows = seriesRecsValue.map((m) => ({ ...m, type: "series" as const }));
      for (const item of interleave(movieRecsValue, shows)) {
        const reason = (item.type === "series" ? seriesReasons : movieReasons)[item.id]?.trim();
        picks.push({ item, reason: `AI pick · ${reason || "Picked for you"}` });
      }
    }
    return picks;
  }, [becauseValue, seedId, aiActive, movieRecsValue, seriesRecsValue, movieReasons, seriesReasons]);
  // The lead: a few trending titles the viewer has neither watched nor saved,
  // those with a backdrop to draw on first — after a personal pick, if any.
  const liveFeatures = useMemo(
    () => pickFeatureCandidates(trending, seen, onWatchlist, personalPicks),
    [trending, seen, onWatchlist, personalPicks]
  );
  // Chosen once (#1083). Each source counts as answered once it has stopped
  // loading — whether it succeeded or failed — or has a cached answer to stand
  // on meanwhile: the watched titles, the watchlist and both trending rails,
  // since any of them can still add a title to the lead or take one out, and
  // "Because you watched" for the newest watch, which can put one first
  // (#1084) — answered only by that seed's own request, landed or failed: a
  // rail cached for an older seed starts out not loading, and would otherwise
  // settle the lead before the new seed was even asked. The grace period
  // still caps the wait for it. The AI picks are not
  // waited for — a provider can take seconds — and count only if they are in
  // by then: one landing later never swaps the title on show.
  const featureSourcesSettled =
    seenSettled &&
    (!watchlistSection.loading || watchlist.list !== null || watchlist.items.length > 0) &&
    (!trendingMovies.loading || trendingMovies.value.length > 0) &&
    (!trendingSeries.loading || trendingSeries.value.length > 0) &&
    (!seedId || becauseValue.seed?.imdbId === seedId || becauseFailedFor === seedId);
  const features = useFrozenCandidates(liveFeatures, {
    settled: featureSourcesSettled,
    // The chosen window is part of the question the lead answers from (#1299):
    // like a profile switch, it re-picks the list, so the title under a
    // "Trending today" line is one today's feed actually offered.
    resetKey: `${profileId ?? ""}|${trendingWindow}`,
  });
  // Waiting while any source could still supply a title: one rail failing
  // fast no longer leaves the slot empty while the other is still loading.
  const featurePending =
    features === null && (trendingMovies.loading || trendingSeries.loading || liveFeatures.length > 0);
  const lead = features?.[0] ?? null;
  // The rails under the lead draw with it, not before. Their posters used to
  // start over a second ahead of the lead's picture and hold the connection it
  // then needed, and the title chosen to lead dropped out of its rail on screen.
  // Once drawn they stay: the lead is chosen again when the window changes.
  // A rail that failed doesn't wait to say so, and one with titles waits no
  // longer than the lead itself would: with trending slow there may be no lead.
  const [railsDueFor, setRailsDueFor] = useState<{ profileId: string | null } | null>(null);
  const leadAnswered = useOnceTrue(!featurePending || railsDueFor?.profileId === profileId, profileId);
  const railWaiting =
    !leadAnswered && [trendingMovies, trendingSeries, anime].some((section) => section.value.length > 0);
  useEffect(() => {
    if (!railWaiting) return;
    const timer = setTimeout(() => setRailsDueFor({ profileId }), FEATURE_GRACE_MS);
    return () => clearTimeout(timer);
  }, [railWaiting, profileId]);

  // Every title the trending and anime rails were given, which the genre
  // rails leave out (#1297) so a title is offered once.
  const railedAbove = useMemo(
    () => new Set([...trendingMovies.value, ...trendingSeries.value, ...anime.value].map((m) => m.id)),
    [trendingMovies.value, trendingSeries.value, anime.value]
  );

  const unseen = useCallback(
    (items: TrendingMeta[]) => items.filter((m) => !seen.has(m.id) && m.id !== lead?.id),
    [seen, lead]
  );

  // Whether each section is here at all is unknown until it has answered: with
  // no TMDB key the lead and its rails give way to a short note, and "Because
  // you watched" and "Coming up" are left out with nothing to show. So each
  // one waits for those above it, and is drawn once in its place instead of
  // jumping up or down the page. With a lead, all of them start below the fold.
  // Once open, a section stays: a later refresh, or a switch of the trending
  // window, is no reason to take away what is being looked at.
  const trendingAnswered = useOnceTrue(
    trendingNeedsTmdb || !trendingMovies.loading || trendingMovies.value.length > 0,
    profileId
  );
  const becauseAnswered = useOnceTrue(
    trendingAnswered &&
      seenSettled &&
      (!seedId || becauseValue.seed?.imdbId === seedId || becauseFailedFor === seedId),
    profileId
  );
  const upcomingAnswered = useOnceTrue(becauseAnswered && (!calendar.loading || calendar.value.length > 0), profileId);
  const watchlistAnswered = useOnceTrue(
    upcomingAnswered && (!watchlistSection.loading || watchlist.list !== null),
    profileId
  );

  if (error && !hasContent) {
    return (
      <PageFrame>
        <PageHeader title="Discover" />
        {/* Where the API is, and the way to check it, are the admin's: a
            friend gets the error and Retry. */}
        <SectionError variant="page" message={error} onRetry={retryLoad}>
          {isAdmin && (
            <>
              <p className="mt-2 text-sm text-ink-dim">
                API base: <span className="font-mono">{runtimeConfig.getApiBase()}</span>
              </p>
              <Link
                to="/settings"
                className="mt-1 inline-flex items-center py-1 text-sm font-medium text-accent-text underline-offset-2 transition-colors hover:underline [@media(pointer:coarse)]:min-h-11"
              >
                Check the connection in Settings &rarr;
              </Link>
            </>
          )}
        </SectionError>
      </PageFrame>
    );
  }

  // The buttons and the failure toast's Retry share one guard (#1107).
  const handleCheckout = (logWatch: boolean): Promise<void> =>
    checkoutBusy.guard(logWatch, async () => {
      const name = activeCheckin?.name ?? "this title";
      const result = await endCheckinOrToast(
        () => api.endCheckin(logWatch, activeCheckin?.startedAt),
        logWatch,
        name,
        showToast,
        () => void handleCheckout(logWatch)
      );
      if (result === "gone") {
        // Show what is open now, if anything, in place of the one that went.
        void api.getCheckin().then(({ checkin }) => setActiveCheckin(checkin), () => setActiveCheckin(null));
        return;
      }
      if (result === "failed") return;
      setActiveCheckin(null);
      if (logWatch) void load();
    });

  const setOnWatchlist = (id: string, member: boolean) =>
    setAdded((prev) => {
      const ids = new Map(prev.ids);
      ids.set(id, member);
      return { ...prev, ids };
    });

  const addFeatureToWatchlist = (item: TrendingMeta) => {
    const list = watchlist.list;
    if (!list) return;
    void setMembership(
      list,
      { type: item.type, imdbId: item.id, name: item.name },
      true,
      (member) => setOnWatchlist(item.id, member)
    ).then((stuck) => {
      // Read it back, so the rail below gains the title and the overlay
      // above gives way to the server's answer.
      if (stuck) void loadWatchlist();
    });
  };

  // A title marked watched from a card joins `seen` at once, which is what
  // the page is built on: it leaves every rail that only offers the unseen —
  // the AI picks included (#1109) — and gains its tick on the watchlist rail
  // until the next read moves it on.
  const markWatchedFromCard = (id: string) =>
    setWatchedTitles((prev) => (prev.includes(id) ? prev : [...prev, id]));

  /**
   * A rail card's marks and quick actions (#1089): the watched tick, the
   * watchlist bookmark, and the cluster and sheet — whose bookmark is the
   * rails' quick add, through the same membership call the lead's button
   * makes. The overlay carries the change until the watchlist is next read;
   * a card taken off the watchlist from its own rail stays put, unmarked,
   * rather than vanishing from under the pointer.
   */
  const setListMember = (key: string, listId: string, member: boolean) =>
    setListState((prev) => {
      if (!prev) return prev;
      const current = prev.members[key] ?? [];
      if (current.includes(listId) === member) return prev;
      return {
        ...prev,
        members: { ...prev.members, [key]: member ? [...current, listId] : current.filter((id) => id !== listId) },
      };
    });

  const cardState = (item: TrendingMeta): DiscoveryCardState => {
    const list = watchlist.list;
    const member = onWatchlist.has(item.id);
    const type = item.type === "series" ? "series" : "movie";
    const key = `${type}:${item.id}`;
    // The watchlist from the rail's read and its overlay, every other list
    // from the membership read and the toggles made since.
    const otherIds = (listMembers?.[key] ?? []).filter((id) => id !== list?.id);
    const memberIds = list && member ? [list.id, ...otherIds] : otherIds;
    const listNames = allLists
      ? allLists.filter((l) => memberIds.includes(l.id)).map((l) => l.name)
      : list && member
        ? [list.name]
        : [];
    return {
      watched: seen.has(item.id),
      inLists: listNames,
      addToList: allLists
        ? {
            title: { type, imdbId: item.id, name: item.name },
            lists: allLists,
            memberIds,
            onMemberChange: (listId, next) => {
              if (list && listId === list.id) setOnWatchlist(item.id, next);
              else setListMember(key, listId, next);
            },
            onListCreated: (created) =>
              setListState((prev) =>
                prev && !prev.lists.some((l) => l.id === created.id) ? { ...prev, lists: [...prev.lists, created] } : prev
              ),
            notify: showToast,
            membership: listMembership,
          }
        : undefined,
      actions: {
        title: { type, imdbId: item.id, name: item.name },
        watchlist: list
          ? {
              list,
              member,
              onChange: (next) => {
                setOnWatchlist(item.id, next);
              },
              // Again once it has stuck: a watchlist read that began before
              // the write and landed during it drops the overlay, and its
              // answer predates the change. The card stays where it is.
              onSaved: (next) => {
                setOnWatchlist(item.id, next);
              },
            }
          : null,
        watched: seen.has(item.id),
        onWatched: () => {
          markWatchedFromCard(item.id);
          if (type === "series") void refreshProgress();
        },
        // An Undo can leave the show with other plays or with none, and
        // `seen` folds in progress and history as well, so all of it is read
        // again rather than the id dropped.
        onUnwatched: () => void load(),
        onOpen: () => openMeta({ ...item, type }),
        membership: listMembership,
      },
    };
  };

  const watchlistRail = watchlist.items.filter((i) => !seen.has(i.id));
  const becauseRail = because.value.seed?.imdbId === seedId ? unseen(because.value.metas) : [];
  // The AI picks answer to the same filter as every other rail (#1109): a
  // title already watched, or the one the lead is showing, is not a pick. The
  // reasons are looked up by id, so they need no filtering of their own.
  const movieRecsRail = unseen(movieRecs.value);
  const seriesRecsRail = unseen(seriesRecsSection.value);
  // A pick list the filter emptied because you've watched it all says so,
  // rather than vanishing as if the provider had nothing to offer. One whose
  // only pick is the lead steps aside, as the trending rails do.
  const allSeen = (picks: TrendingMeta[]) =>
    picks.length > 0 && picks.every((m) => seen.has(m.id)) ? (
      <EmptyState size="section" title="You've seen all of these" />
    ) : undefined;
  const trendingFailed = trendingMovies.failed && trendingSeries.failed;
  const hasUpcoming = calendar.loading || calendar.value.length > 0 || calendar.failed;

  const aiMarker = (
    <span className="inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-2xs font-semibold text-white" style={{ background: "rgba(0,0,0,0.6)" }}>
      <Sparkles aria-hidden="true" className="h-2.5 w-2.5" />
      AI
    </span>
  );
  const aiRefresh = aiActive && aiLastGeneratedAt ? (() => {
    const nextRefresh = new Date(new Date(aiLastGeneratedAt).getTime() + 7 * 24 * 60 * 60 * 1000);
    return nextRefresh <= new Date() ? "refresh due" : `refreshes ${timeUntil(nextRefresh.toISOString())}`;
  })() : null;
  const aiReason = (
    <span className="inline-flex items-center gap-1.5">
      Chosen by your AI provider from what you watch
      {aiRefresh && (
        <>
          <span aria-hidden="true">&middot;</span>
          <Clock aria-hidden="true" size={12} />
          {aiRefresh}
        </>
      )}
    </span>
  );

  const seeAll = (to: string, label: string) => (
    <Link to={to} className="tap-target whitespace-nowrap rounded text-sm font-medium text-accent-text underline-offset-2 transition-colors hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-focus">
      {label} &rarr;
    </Link>
  );

  return (
    <PageFrame className="space-y-9">
      <PageHeader title="Discover" className="" />

      {/* A refresh that failed over a cached page: the sections below keep the
          last answer, and this says it is not the newest one. */}
      {error && <LoadErrorBanner message={error} onRetry={retryLoad} className="" />}

      {/* ── The lead: something new ── */}
      {trendingNeedsTmdb && trending.length === 0 ? (
        // The key is the admin's to set; anyone else is told who can, not
        // handed a Settings link to a section they can't see.
        <EmptyState
          title="Trending isn't on yet"
          action={
            isAdmin ? (
              <Link to="/settings?section=tmdb" className={EMPTY_STATE_ACTION}>Add a TMDB key in Settings &rarr;</Link>
            ) : undefined
          }
        >
          {isAdmin
            ? "What's trending comes from TMDB, which needs a free key."
            : "Whoever runs your Fetch can turn it on."}
        </EmptyState>
      ) : featurePending ? (
        <div className="skeleton min-h-[26rem] rounded-3xl sm:min-h-[50vh] lg:min-h-[min(60vh,42rem)]" aria-hidden="true" />
      ) : features && features.length > 0 ? (
        <DiscoverFeature<FeatureCandidate>
          // A new list (another profile) starts again from its first title.
          key={features.map((f) => f.id).join(" ")}
          items={features}
          reasonFor={(item) => item.pickReason ?? `Trending ${trendingWords} · ${item.type === "series" ? "Show" : "Film"}`}
          onOpen={openMeta}
          providersFor={featureProviders}
          watchlistFor={(item) => {
            const list = watchlist.list;
            if (!list) return null;
            return {
              state: onWatchlist.has(item.id)
                ? "added"
                : isPending(list.id, { type: item.type, imdbId: item.id })
                  ? "busy"
                  : "idle",
              onAdd: () => addFeatureToWatchlist(item),
            };
          }}
        />
      ) : null}

      {/* ── Yours, briefly: what's playing now. Where you left off is the
          Shelf's Up next, and only the Shelf's. ── */}
      {activeCheckin && (
        <NowWatchingHero
          checkin={activeCheckin}
          onCheckout={(logWatch) => void handleCheckout(logWatch)}
          busy={checkoutBusy.busy}
          onOpen={() => openPlaying(activeCheckin.type, activeCheckin.seriesImdbId ?? null, activeCheckin.imdbId, activeCheckin.name, {
            poster: activeCheckin.poster,
            background: activeCheckin.background,
          })}
        />
      )}
      <NowPlayingList
        sessions={nowPlaying}
        onOpen={(session) =>
          openPlaying(session.type, session.seriesImdbId, session.imdbId, session.name ?? session.imdbId, { poster: session.poster })
        }
      />

      {/* ── Rails, each with its reason ── */}
      {!trendingNeedsTmdb && (
        <>
          {/* A row that only empties because you've seen everything in it
              (or its one title is the lead above) steps aside: a "Nothing
              trending" note under a trending lead was untrue. Only a feed
              that answered with nothing says so. */}
          {!(trendingMovies.value.length > 0 && unseen(trendingMovies.value).length === 0) && (
          <DiscoverRail
            title="Trending films"
            reason={`What people are watching ${trendingWords}`}
            items={leadAnswered ? unseen(trendingMovies.value) : NO_TITLES}
            loading={trendingMovies.value.length > 0 ? !leadAnswered : trendingMovies.loading}
            failed={trendingMovies.failed && trendingMovies.value.length === 0}
            onRetry={() => void loadTrendingMovies()}
            empty={trendingFailed ? undefined : <EmptyState size="section" title={`Nothing trending ${trendingWords}`} />}
            onSelect={openMeta}
            cardState={cardState}
            // One choice drives both rails (#1299); it lives here, beside the
            // first rail, rather than once per rail.
            action={
              <SegmentedControl
                label="Trending window"
                options={TRENDING_WINDOW_OPTIONS}
                value={trendingWindow}
                onChange={chooseTrendingWindow}
                className="w-44"
              />
            }
          />
          )}
          {!(trendingSeries.value.length > 0 && unseen(trendingSeries.value).length === 0) && (
          <DiscoverRail
            title="Trending shows"
            reason={`The series everyone is talking about ${trendingWords}`}
            items={leadAnswered ? unseen(trendingSeries.value) : NO_TITLES}
            loading={trendingSeries.value.length > 0 ? !leadAnswered : trendingSeries.loading}
            failed={trendingSeries.failed && trendingSeries.value.length === 0}
            onRetry={() => void loadTrendingSeries()}
            onSelect={openMeta}
            cardState={cardState}
          />
          )}
          {/* The anime rail answers under the trending rails' rules: seen
              titles step aside (or its one title is the lead), and a missing
              TMDB key is the pair's note above rather than a Retry here. An
              answer with nothing in it draws nothing at all. */}
          {!(anime.value.length > 0 && unseen(anime.value).length === 0) && (
          <DiscoverRail
            title="Anime"
            reason="Popular anime series"
            items={leadAnswered ? unseen(anime.value) : NO_TITLES}
            loading={anime.value.length > 0 ? !leadAnswered : anime.loading}
            failed={anime.failed && anime.value.length === 0}
            onRetry={() => void loadAnime()}
            onSelect={openMeta}
            cardState={cardState}
          />
          )}
          {/* The services the account chose in Settings (#1298), one rail
              each; none chosen, nothing here and no request for them. */}
          <ProviderRails unseen={unseen} onSelect={openMeta} cardState={cardState} />
          {/* The profile's two most-watched genres (#1297), once its history
              has ten watches to go on. */}
          <GenreRails exclude={railedAbove} unseen={unseen} onSelect={openMeta} cardState={cardState} />
        </>
      )}

      {trendingAnswered && seed && (
        <DiscoverRail
          title={`Because you watched ${seed.name}`}
          reason="Titles people who liked it went on to watch"
          items={becauseRail}
          loading={because.loading}
          failed={because.failed}
          onRetry={() => void loadBecause()}
          onSelect={openMeta}
          cardState={cardState}
        />
      )}

      {becauseAnswered && hasUpcoming && (
        <section>
          <SectionHeader title="Coming up">
            {seeAll("/calendar", "Full calendar")}
          </SectionHeader>
          <p className="-mt-2 mb-3 text-sm text-ink-dim">
            New episodes and releases from your library in the next two weeks
          </p>
          {calendar.loading && calendar.value.length === 0 ? (
            <div className="flex gap-4 overflow-hidden" aria-hidden="true">
              {Array.from({ length: 4 }).map((_, i) => (
                <div key={i} className="skeleton aspect-video w-[15rem] flex-none rounded-2xl" />
              ))}
            </div>
          ) : calendar.failed && calendar.value.length === 0 ? (
            <SectionError message="Couldn't load upcoming episodes." onRetry={() => void loadCalendar()} />
          ) : (
            <UpcomingTimeline
              entries={calendar.value}
              onOpen={(entry) =>
                openTitle(
                  toSearchResult(entry.seriesImdbId, entry.kind === "movie" ? "movie" : "series", entry.seriesName, {
                    poster: entry.poster,
                    background: entry.backdrop,
                  })
                )
              }
            />
          )}
        </section>
      )}

      {upcomingAnswered && (watchlist.list || watchlistSection.failed) && (
        <DiscoverRail
          title="From your Watchlist"
          reason="Saved and not started yet"
          items={watchlistRail.slice(0, WATCHLIST_RAIL_MAX)}
          loading={watchlistSection.loading}
          failed={watchlistSection.failed}
          onRetry={() => void loadWatchlist()}
          action={
            watchlist.list && watchlistRail.length > WATCHLIST_RAIL_MAX
              ? seeAll(`/lists?list=${watchlist.list.id}`, "Full watchlist")
              : seeAll("/lists", "All lists")
          }
          onSelect={openMeta}
          cardState={cardState}
        />
      )}

      {watchlistAnswered && !isKids && (
        <>
          <DiscoverRail
            title="Films picked for you"
            reason={aiReason}
            items={movieRecsRail}
            loading={movieRecs.loading && aiActive}
            failed={movieRecs.failed}
            onRetry={() => void (aiActive ? loadMovieRecs() : loadAiSection())}
            empty={allSeen(movieRecs.value)}
            reasons={movieReasons}
            marker={aiMarker}
            onSelect={openMeta}
            cardState={cardState}
          />
          <DiscoverRail
            title="Shows picked for you"
            reason={aiReason}
            items={seriesRecsRail}
            loading={seriesRecsSection.loading && aiActive}
            failed={seriesRecsSection.failed}
            onRetry={() => void (aiActive ? loadSeriesRecs() : loadAiSection())}
            empty={allSeen(seriesRecsSection.value)}
            reasons={seriesReasons}
            marker={aiMarker}
            onSelect={(i) => openMeta({ ...i, type: "series" })}
            cardState={(i) => cardState({ ...i, type: "series" })}
          />
        </>
      )}
    </PageFrame>
  );
}
