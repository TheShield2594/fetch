import type {
  CalendarEntry,
  CatalogList,
  CheckIn,
  DetailedWatchStats,
  ListItemWithMeta,
  MediaType,
  PlaybackProgress,
  ScrobbleSession,
  SeriesProgress,
  TrendingMeta,
  WatchEvent,
  WatchStats,
} from "../api";

/**
 * Every key the app reads and writes by name, in one place (#1439): the
 * in-memory data cache's keys (`dataCache`, `useCachedState`), the prefixes a
 * write drops, and the keys of `localStorage` and `sessionStorage`.
 *
 * A key written out where it is used fails silently when it is mistyped: a
 * cache miss, or a value another page wrote under a key it meant to be its own.
 * Built here, a data-cache key also names the type of what is stored under it,
 * so `readCache(cacheKeys.listsAll)` is a `CatalogList[]` without being told,
 * and two pages that share a key cannot store different shapes under it.
 *
 * The strings themselves must never change: they are what users already have
 * cached or stored, and a renamed key forgets it.
 */

declare const cachedValue: unique symbol;
declare const cachePrefixBrand: unique symbol;

/**
 * A data-cache key, and the type of the value kept under it. Only built here.
 * Invariant in `T`: a key for `X` is not a key for `X | null`, which would let
 * a caller write `null` where every other reader expects an `X`.
 */
export type CacheKey<T> = string & { readonly [cachedValue]: (value: T) => T };
/** Any data-cache key, for what doesn't touch the value: freshness, subscriptions, dropping. */
export type AnyCacheKey = string & { readonly [cachedValue]: unknown };
/** The start of a family of data-cache keys, which `invalidate` drops together. */
export type CachePrefix = string & { readonly [cachePrefixBrand]: true };

const key = <T>(raw: string): CacheKey<T> => raw as CacheKey<T>;
const prefix = (raw: string): CachePrefix => raw as CachePrefix;

// ─── What some cached values are, where the shape is the cache's own ───

/** Discover's watchlist rail: one list's items, copied under their own key. */
export type DiscoverWatchlist = { list: Pick<CatalogList, "id" | "name"> | null; items: TrendingMeta[] };
/** Every list the profile has, and which of them each title is in. */
export type ListMembershipState = { lists: CatalogList[]; members: Record<string, string[]> };
/** Discover's "Because you watched" rail and the title it was built from. */
export type BecauseYouWatched = { seed: { imdbId: string; type: MediaType; name: string } | null; metas: TrendingMeta[] };
/** A genre rail Discover picked from the profile's history. */
export type GenrePick = { genre: string; browse: string };
/** The streaming services the account chose, and the region they are in. */
export type StreamingChoice = { region: string; providers: { key: string; name: string }[] };
/** Whether an AI provider is set up for Discover's rails, and when it last answered. */
export type AiConfigState = { configured: boolean; lastGeneratedAt: string | null };
/** Why each AI-recommended title was picked, by title id. */
export type RecommendationReasons = Record<string, string>;
/** Today's or this week's trending (#1299). */
export type TrendingWindow = "day" | "week";

/** History's filter by type, as its cache keys name it. */
export type HistoryFilter = string;

const pad = (n: number) => String(n).padStart(2, "0");

export const cachePrefixes = {
  /** Discover's sections, and the watch answers it shares with the Shelf. */
  dash: prefix("dash:"),
  /** The profile's lists, its shared lists and Discover's list membership. */
  lists: prefix("lists:"),
  /** The Shelf's library, lists and playback. */
  shelf: prefix("shelf:"),
  /** The Stats page's two summaries. */
  stats: prefix("stats:"),
  /** History's first pages and whether each has more. */
  history: prefix("history:"),
  /** The Calendar's windows. */
  calendar: prefix("calendar:"),
} as const;

export const cacheKeys = {
  // ─── Lists ───
  /** The profile's own lists (`GET /lists`): the rail, the Lists page, ⌘K. */
  listsAll: key<CatalogList[]>("lists:all"),
  /** Lists other profiles shared with this one (`GET /lists/shared`). */
  listsShared: key<CatalogList[]>("lists:shared"),
  /** Discover's and the person page's list marks. Under "lists:" so any list write drops it. */
  listsDiscoverMembership: key<ListMembershipState | null>("lists:discover-membership"),

  // ─── Discover (and what the Shelf shares with it) ───
  progress: key<SeriesProgress[]>("dash:progress"),
  history: key<WatchEvent[]>("dash:history"),
  /** Every title ever watched, for watched marks. */
  watchedTitles: key<string[]>("dash:watched-titles"),
  checkin: key<CheckIn | null>("dash:checkin"),
  nowPlaying: key<ScrobbleSession[]>("dash:now-playing"),
  aiConfig: key<AiConfigState>("dash:ai-config"),
  /** Discover's "Coming up", which the Shelf's hero also reads. */
  calendar: key<CalendarEntry[]>("dash:calendar"),
  /** The newest watch, for the Shelf. Under "dash:" so a watch logged anywhere drops it. */
  lastEvent: key<WatchEvent | null>("dash:last-event"),
  anime: key<TrendingMeta[]>("dash:anime"),
  because: key<BecauseYouWatched>("dash:because"),
  watchlist: key<DiscoverWatchlist>("dash:watchlist"),
  genrePicks: key<GenrePick[]>("dash:genre-picks"),
  streamingChoice: key<StreamingChoice>("dash:streaming-choice"),
  movieRecs: key<TrendingMeta[]>("dash:recs:movie"),
  seriesRecs: key<TrendingMeta[]>("dash:recs:series"),
  movieRecReasons: key<RecommendationReasons>("dash:recs:movie:reasons"),
  seriesRecReasons: key<RecommendationReasons>("dash:recs:series:reasons"),
  /** A trending rail for one window (#1299): a cached day never answers for a week. */
  trendingMovies: (window: TrendingWindow) => key<TrendingMeta[]>(`dash:trending:${window}`),
  trendingSeries: (window: TrendingWindow) => key<TrendingMeta[]>(`dash:trending:series:${window}`),
  /** One genre's rail, by its browse path. */
  genre: (browse: string) => key<TrendingMeta[]>(`dash:genre:${browse}`),
  /** One streaming service's rail. */
  provider: (providerKey: string) => key<TrendingMeta[]>(`dash:provider:${providerKey}`),

  // ─── Shelf ───
  /** The Shelf's library — every title in every list. The ⌘K palette reads it too (#1208). */
  shelfItems: key<ListItemWithMeta[]>("shelf:items"),
  shelfLists: key<CatalogList[]>("shelf:lists"),
  shelfPlayback: key<PlaybackProgress[]>("shelf:playback"),

  // ─── Stats ───
  statsSummary: key<WatchStats | null>("stats:summary"),
  statsDetailed: key<DetailedWatchStats | null>("stats:detailed"),

  // ─── History ───
  /** History's first page for one type filter. */
  historyEvents: (filter: HistoryFilter) => key<WatchEvent[]>(`history:events:${filter}`),
  /**
   * Whether the server had more history past the cached first page — kept
   * beside the rows because the rows on screen can be edited locally (a
   * delete) and stop saying so.
   */
  historyHasMore: (filter: HistoryFilter) => key<boolean>(`history:more:${filter}`),

  // ─── Calendar ───
  /**
   * The agenda: its range *and* the day it starts on. The agenda is "the next
   * N days from today", so the same range asked on another day is another
   * question. Local day, as the page counts days.
   */
  calendarAgenda: (days: number, today: Date = new Date()) =>
    key<CalendarEntry[]>(
      `calendar:entries:${today.getFullYear()}-${pad(today.getMonth() + 1)}-${pad(today.getDate())}:${days}`
    ),
  calendarMonth: (start: string) => key<CalendarEntry[]>(`calendar:entries:month:${start}`),
  calendarWeek: (start: string) => key<CalendarEntry[]>(`calendar:entries:week:${start}`),
  /** The week behind, for "Aired, not watched" (#1313). */
  calendarPast: (start: string) => key<CalendarEntry[]>(`calendar:entries:past:${start}`),
} as const;

/**
 * `localStorage` and `sessionStorage` keys. Plain strings: what is stored is
 * text, and each module that owns one parses its own. Some are older than the
 * `fetch:` naming and keep their `fetch_` spelling, since renaming one would
 * forget what browsers already hold under it.
 */
export const storageKeys = {
  // ─── Account and session (api/runtime) ───
  profileId: "fetch_profile_id",
  /** This tab's session (sessionStorage). */
  sessionId: "fetch_session_id",
  sessionAccount: "fetch_session_account",
  endedAccount: "fetch_ended_account",
  endedProfile: "fetch_ended_profile",
  /** Tokens from before sessions; read once at sign-in and removed. */
  legacyToken: "fetch_token",
  legacyProfileToken: "fetch_profile_token",
  /** Minutes of idle before the app locks; absent for never. */
  idleLockMinutes: "fetch_idle_lock_minutes",
  /** When the app last saw activity, shared across tabs. */
  idleLastActivity: "fetch_idle_last_activity",
  /** The last time a failed chunk load reloaded the page (sessionStorage). */
  chunkReloadAt: "fetch:chunk-reload-at",
  /** A shared list's copy waiting for sign-in (sessionStorage). */
  pendingSharedCopy: "fetch:pending-shared-copy",
  /** A setup wizard left part-way. */
  setupProgress: "fetch_setup_progress",

  // ─── Appearance and language ───
  theme: "fetch:theme",
  themePicked: "fetch:theme-picked",
  contrast: "fetch:contrast",
  motion: "fetch:motion",
  textSize: "fetch:text-size",
  singleKeyShortcuts: "fetch:single-key-shortcuts",
  uiLanguage: "fetch:ui-language",
  weekStart: "fetch_week_start",

  // ─── Things seen and dismissed ───
  installBannerDismissed: "fetch:install-banner-dismissed",
  sidebarPinned: "fetch:sidebar-pinned",
  sidebarHintSeen: "fetch:sidebar-hint-seen",
  homeFoldersIntroHidden: "fetch:home-folders-intro-hidden",
  skipWatchDate: "fetch:skipWatchDate",
  /** "1" while Trending last answered that TMDB has no key. */
  discoverNeedsTmdb: "fetch:discover-needs-tmdb",

  // ─── Per-feature memory ───
  /** The addon each collection came from, by collection id. */
  collectionAddonUrls: "fetch:collection-addon-urls",
  /** The website this browser went on to last time, from /link. */
  linkSite: "fetch_link_site",
  /** A list's sort from before the list kept it (#1190); carried over once, then removed. */
  legacyListSort: (listId: string) => `fetch:list-sort:${listId}`,
  /** A list's sort direction, when flipped (#1266). */
  listSortDirection: (listId: string) => `fetch:list-sort-dir:${listId}`,
  /** The last few titles opened, per profile (`scope` is the data cache's). */
  recentTitles: (scope: string) => `fetch:recent-titles:${scope}`,
  /** The last few searches, per profile. */
  recentSearches: (scope: string) => `fetch:recent-searches:${scope}`,
  /** Discover's trending window (#1299), per profile. */
  discoverTrendingWindow: (scope: string) => `fetch:discover-trending-window:${scope}`,
} as const;
