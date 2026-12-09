import { getCacheScope, isFresh, writeCacheForScope } from "./dataCache";
import { PAGE_SIZE as HISTORY_PAGE_SIZE } from "../pages/history-paging";

// Every route but Discover is code-split, so the first visit to one spends
// a network round trip fetching its chunk *before* the page mounts and can even
// start requesting data. That round trip is what the spinner after a nav click
// mostly is, and it is entirely avoidable: the chunk can be in memory before the
// click happens.
//
// The `import()` specifiers here are the same ones App.tsx and MediaDetailPanel
// pass to `lazy()`. Rollup resolves both to the same module, so a prefetch and
// the later lazy render share one chunk and one in-flight request — prefetching
// mid-navigation is a dedupe, never a second download.

// Left un-annotated so callers keep the module's real type and can pull the
// named export straight out of a prefetch loader in `lazy()`.
type Loader = () => Promise<unknown>;

// The Shelf ("/") has no loader on purpose. App.tsx imports it statically — it
// is the landing route, so it ships in the entry bundle — and a dynamic import
// of a statically-imported module can't be split out, so Rollup folds the chunk
// back in and warns about the mixed import for every build. There is nothing to
// prefetch: the code is already loaded before any nav link exists to hover.

export const loadSearchPage = () => import("../pages/SearchPage");
export const loadDiscoverPage = () => import("../pages/DiscoverPage");
export const loadListsPage = () => import("../pages/ListsPage");
export const loadCalendarPage = () => import("../pages/CalendarPage");
export const loadHistoryPage = () => import("../pages/HistoryPage");
export const loadStatsPage = () => import("../pages/StatsPage");
export const loadSettingsPage = () => import("../pages/SettingsPage");
export const loadProfilePage = () => import("../pages/ProfilePage");
export const loadPairPage = () => import("../pages/PairPage");
export const loadHelpPage = () => import("../pages/HelpPage");
export const loadHelpSessionPage = () => import("../pages/HelpSessionPage");
export const loadShareSetupPage = () => import("../pages/ShareSetupPage");
export const loadImportSetupPage = () => import("../pages/ImportSetupPage");
export const loadSharedSetupPage = () => import("../pages/SharedSetupPage");
export const loadLinkPage = () => import("../pages/LinkPage");
export const loadTvPage = () => import("../pages/TvPage");
export const loadTvSetupPage = () => import("../pages/TvSetupPage");
export const loadNotFoundPage = () => import("../pages/NotFoundPage");
export const loadProfileSwitcher = () => import("../pages/ProfileSwitcher");
export const loadSetupWizard = () => import("../pages/SetupWizard");
export const loadLandingPage = () => import("../pages/LandingPage");
export const loadDetailPanel = () => import("../components/media-detail/DetailPanel");
export const loadCommandPalette = () => import("../components/CommandPalette");

/**
 * The agenda's cache key: its range *and* the day it starts on.
 *
 * The agenda is "the next N days from today", so the same range asked on
 * another day is another question. Keyed on the range alone, a fresh entry
 * from just before midnight answered for the day after, and the newly
 * in-range last day was never asked for. Local day, as the page counts days.
 */
export function calendarAgendaCacheKey(days: number, today: Date = new Date()): string {
  const day = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, "0")}-${String(today.getDate()).padStart(2, "0")}`;
  return `calendar:entries:${day}:${days}`;
}

/**
 * Whether the server had more history past the cached first page under
 * `history:events:<filter>` — kept beside the rows because the rows on screen
 * can be edited locally (a delete) and stop saying so.
 */
export const historyHasMoreCacheKey = (filter: string): string => `history:more:${filter}`;

// Warming the chunk only removes half the wait: the page still mounts with an
// empty cache and starts its requests from zero. These fill the data cache under
// the same keys the pages read, so arriving finds both the code and the answer
// already there — and `useCachedState` paints it in the first frame.
//
// Deliberately only the one query each page opens with. Prefetching a page's
// every section would spend a hover on requests the user may never look at.
// Each warmer captures the active profile scope before it awaits and writes
// under that scope, not whichever is active when the response lands. Without it,
// switching profile mid-flight files the previous profile's lists or history
// under the new one.
const ROUTE_DATA_WARMERS: Record<string, (scope: string) => Promise<void>> = {
  // What the Shelf already holds under the same keys: hovering Discover from
  // the Shelf costs nothing, because the Shelf fetched both of these on mount.
  // `isFresh` below is what turns that into a skipped request rather than a
  // duplicated one.
  "/discover": async (scope) => {
    const { api } = await import("../api");
    const [progress, history] = await Promise.all([
      api.getSeriesProgress(),
      api.getWatchHistory(20),
    ]);
    writeCacheForScope(scope, "dash:progress", progress);
    writeCacheForScope(scope, "dash:history", history);
  },
  "/lists": async (scope) => {
    const { api } = await import("../api");
    const { lists } = await api.getLists(undefined, { covers: true });
    writeCacheForScope(scope, "lists:all", lists);
  },
  // 30 days is the calendar's default agenda range, so this is the answer the
  // page opens with. Pick another range and it fetches that one itself.
  "/calendar": async (scope) => {
    const { api } = await import("../api");
    // The key is taken before the request, for the day the request is asked on.
    const key = calendarAgendaCacheKey(30);
    const { agendaWindow } = await import("./calendarDate");
    const range = agendaWindow(30);
    const { calendar } = await api.getCalendar(range.days, range.start);
    writeCacheForScope(scope, key, calendar ?? []);
  },
  // Unfiltered, which is the filter the page opens with — hence the `:all`. Any
  // other filter is a different question with a key of its own, so warming this
  // one can't seed a movies-only list into a view showing everything.
  //
  // One page exactly, taken from the page's own constant rather than a number
  // that happens to be near it: the page counts its next offset from the rows
  // it is holding, so warming it with more than a page seeded a first page no
  // request would ever have returned — and one that visibly shrank to 25 rows
  // the moment the page's own load landed. The constant lives in a module of its
  // own so reading it costs nothing: taken off `HistoryPage`, the request could
  // not leave until that chunk had arrived and run, which is the wait this
  // warm-up is supposed to overlap rather than stand behind.
  "/history": async (scope) => {
    const { api } = await import("../api");
    const page = await api.getWatchHistory(HISTORY_PAGE_SIZE);
    writeCacheForScope(scope, "history:events:all", page);
    // A raw server page, so its length still says whether more exist.
    writeCacheForScope(scope, historyHasMoreCacheKey("all"), page.length >= HISTORY_PAGE_SIZE);
  },
  "/stats": async (scope) => {
    const { api } = await import("../api");
    const [summary, detailed] = await Promise.all([api.getWatchStats(), api.getDetailedStats()]);
    writeCacheForScope(scope, "stats:summary", summary);
    writeCacheForScope(scope, "stats:detailed", detailed);
  },
};

/** Keyed by the `to` of every nav link that points at a code-split route. */
const ROUTE_LOADERS: Record<string, Loader> = {
  "/search": loadSearchPage,
  "/discover": loadDiscoverPage,
  "/lists": loadListsPage,
  "/calendar": loadCalendarPage,
  "/history": loadHistoryPage,
  "/stats": loadStatsPage,
  "/settings": loadSettingsPage,
  "/profile": loadProfilePage,
  "/tv": loadTvPage,
  "/tv/setup": loadTvSetupPage,
};

const started = new Set<Loader>();

function start(loader: Loader): void {
  if (started.has(loader)) return;
  started.add(loader);
  // A prefetch is a hint, not a requirement — a failed one must not reject into
  // an unhandled rejection, and must not poison the later real render, so drop
  // it from the set and let `lazy()` retry the import on its own terms.
  void loader().catch(() => started.delete(loader));
}

/**
 * Warms the chunk behind a route. Call on hover, focus or touch-start: those
 * lead a click by 100–300 ms, which is usually the whole chunk fetch on a warm
 * connection. Unknown paths and repeat calls are no-ops.
 */
export function prefetchRoute(path: string): void {
  // A speculative chunk download is as unwelcome as a speculative request on a
  // metered connection. This gate covered the idle pass and the data warmers but
  // not the hover-triggered chunk fetch, which is the most frequent of the three.
  if (!prefetchIsWelcome()) return;

  const loader = ROUTE_LOADERS[path];
  if (loader) start(loader);

  warmRouteData(path);
}

// The key whose freshness stands in for "this page already has what it opens
// with". Hovering a page visited a moment ago should cost no request at all.
// A function where the key depends on the day it is asked.
const PRIMARY_DATA_KEY: Record<string, string | (() => string)> = {
  "/discover": "dash:progress",
  "/lists": "lists:all",
  "/calendar": () => calendarAgendaCacheKey(30),
  "/history": "history:events:all",
  "/stats": "stats:summary",
};

const warmersInFlight = new Set<string>();

function warmRouteData(path: string): void {
  const warmer = ROUTE_DATA_WARMERS[path];
  if (!warmer) return;
  if (warmersInFlight.has(path)) return;
  // A route with no primary key has nothing to call fresh, so it is warmed.
  const primary = PRIMARY_DATA_KEY[path];
  const dataKey = typeof primary === "function" ? primary() : primary;
  if (dataKey !== undefined && isFresh(dataKey)) return;
  // A hover shouldn't spend a request on a metered connection any more than the
  // idle pass should.
  if (!prefetchIsWelcome()) return;

  warmersInFlight.add(path);
  const scope = getCacheScope();
  // Cleared on settle rather than kept forever, so a hover after the data has
  // gone stale warms it again instead of being permanently written off.
  void warmer(scope)
    .catch(() => { /* a warm-up is a hint; the page's own load still runs */ })
    .finally(() => warmersInFlight.delete(path));
}

// Prefetching costs data, which is the wrong trade on a metered or slow
// connection where the user has told the browser as much.
function prefetchIsWelcome(): boolean {
  const connection = (
    navigator as Navigator & {
      connection?: { saveData?: boolean; effectiveType?: string };
    }
  ).connection;
  if (!connection) return true;
  if (connection.saveData) return false;
  return connection.effectiveType !== "slow-2g" && connection.effectiveType !== "2g";
}

function onIdle(run: () => void): void {
  if (typeof requestIdleCallback === "function") requestIdleCallback(run, { timeout: 3000 });
  else setTimeout(run, 1200);
}

// Route chunks are fetched only when a visit is announced: a hover, a focus or
// the touchstart that comes ~100ms before a tap's click. Nothing downloads a
// page the visitor hasn't gone near. The idle pass warms only the two overlays
// that open with no warning at all and from every page:
export const IDLE_PREFETCH: readonly Loader[] = [
  // A title tap is the most common first action on a cold load and nothing
  // warns before it. Without this the first tap waits on a ~13 kB (gzip)
  // chunk and looks like it did nothing.
  loadDetailPanel,
  // ⌘K expects to be instant, and there is no hover to warm it on.
  loadCommandPalette,
];

let idleScheduled = false;

/** Idempotent: safe to call from an effect that may re-run. */
export function schedulePrefetchOnIdle(): void {
  if (idleScheduled) return;
  idleScheduled = true;
  if (!prefetchIsWelcome()) return;
  onIdle(() => {
    for (const loader of IDLE_PREFETCH) start(loader);
  });
}

/** Test seam — prefetches are process-wide and would otherwise leak between cases. */
export function resetPrefetchStateForTests(): void {
  started.clear();
  warmersInFlight.clear();
  idleScheduled = false;
}

export { ROUTE_LOADERS };
