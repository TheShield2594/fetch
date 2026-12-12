import { afterEach, describe, expect, it, vi } from "vitest";
import {
  IDLE_PREFETCH,
  ROUTE_LOADERS,
  loadDetailPanel,
  prefetchRoute,
  resetPrefetchStateForTests,
} from "./routePrefetch";
import { readCache, resetDataCacheForTests } from "./dataCache";
import { PAGE_SIZE } from "../pages/history-paging";
import { MORE_NAV_ITEMS, PRIMARY_NAV_ITEMS } from "../components/MobileTabBar";
import { SIDEBAR_NAV_ITEMS } from "../components/Sidebar";
import { cacheKeys } from "./cacheKeys";

// A nav item with no loader still navigates — it just pays for its chunk on the
// click instead of on the approach, silently, which is the delay this module
// exists to remove. Adding a destination has to mean adding a loader, so pin it.
//
// The exception is a route already in the entry bundle: there is no chunk to
// warm, so it declares itself eager instead of carrying a loader that would
// only make the build warn about a mixed static/dynamic import (see the note
// above the loaders in routePrefetch.ts).
const EAGER_ROUTES = new Set(["/"]);
const isCovered = (to: string) => EAGER_ROUTES.has(to) || typeof ROUTE_LOADERS[to] === "function";

// Prefetch state is process-wide, and a stubbed `api` would otherwise be the
// one the next file's dynamic import resolves to.
afterEach(() => {
  vi.doUnmock("../api");
  resetPrefetchStateForTests();
  resetDataCacheForTests();
});

// A warm-up starts with a dynamic import, and `prefetchRoute` has just started
// the route's own chunk alongside it — on a CI runner sharing its cores with
// every other suite, resolving those can outlast the one second `waitFor` allows
// by default. The assertions are unchanged; only the patience is, and it stays
// under the 5s test timeout so a genuine hang still reports as this assertion
// rather than as the runner giving up on the case.
const WARM_UP = { timeout: 4000 };

// Vitest only queues a `doMock`; the next module fetch registers it, and does so
// asynchronously. `prefetchRoute` fires the route's chunk import and the warmer's
// `import("../api")` back to back, so the chunk's fetch drains the queue and the
// warmer's, arriving before the mock is in place, loads the real client — whose
// network error the warmer then swallows. Importing it here first lets the mock
// land before anything races it.
const mockApi = async (api: Record<string, unknown>) => {
  vi.doMock("../api", () => ({ api }));
  await import("../api");
};

describe("route prefetch coverage", () => {
  it("has a loader for every sidebar destination", () => {
    for (const item of SIDEBAR_NAV_ITEMS) {
      expect(isCovered(item.to), `no prefetch loader for ${item.to}`).toBe(true);
    }
  });

  // A title tap has no hover to warn of it, so the panel's chunk is only warm
  // before the first tap if the idle pass fetches it.
  it("warms the title panel on idle", () => {
    expect(IDLE_PREFETCH).toContain(loadDetailPanel);
  });

  // Pages download when a visit is announced (hover, focus, touchstart), never
  // because the session went idle.
  it("warms no page on idle", () => {
    for (const loader of Object.values(ROUTE_LOADERS)) {
      expect(IDLE_PREFETCH).not.toContain(loader);
    }
  });

  it("has a loader for every mobile tab destination, including the ones behind More", () => {
    for (const item of [...PRIMARY_NAV_ITEMS, ...MORE_NAV_ITEMS]) {
      expect(isCovered(item.to), `no prefetch loader for ${item.to}`).toBe(true);
    }
  });

  /*
   * A warmer is only worth running if the page reads what it wrote. History is
   * keyed by its filter (`history:events:<filter>`) because a filtered page is
   * a different answer; the warmer fetches unfiltered, so `:all` — under the
   * bare `history:events` it wrote a key nobody reads, and under a filtered one
   * it would seed the wrong list.
   */
  it("warms the history page under the key its unfiltered view reads", async () => {
    resetDataCacheForTests();
    resetPrefetchStateForTests();
    const events = [{ id: "ev-1", imdbId: "tt1", type: "movie", name: "Alien" }];
    await mockApi({ getWatchHistory: async () => events });

    prefetchRoute("/history");
    await vi.waitFor(() => expect(readCache(cacheKeys.historyEvents("all"))).toEqual(events), WARM_UP);
  });

  // The page counts the offset of its next request from the rows it is holding,
  // so a warm-up of any other size seeds a first page no request would have
  // returned — and one that visibly resizes when the page's own load lands.
  it("warms exactly the page of history the page itself would ask for", async () => {
    resetDataCacheForTests();
    resetPrefetchStateForTests();
    const getWatchHistory = vi.fn(async () => []);
    await mockApi({ getWatchHistory });

    prefetchRoute("/history");

    await vi.waitFor(() => expect(getWatchHistory).toHaveBeenCalledWith(PAGE_SIZE), WARM_UP);
  });

  // The page reuses a fresh first page without asking, and whether older
  // events exist is read from beside it — so the warmer has to say.
  it("records whether more history exists past the warmed page", async () => {
    resetDataCacheForTests();
    resetPrefetchStateForTests();
    const full = Array.from({ length: PAGE_SIZE }, (_, i) => ({ id: `ev-${i}` }));
    await mockApi({ getWatchHistory: async () => full });

    prefetchRoute("/history");
    await vi.waitFor(() => expect(readCache(cacheKeys.historyHasMore("all"))).toBe(true), WARM_UP);
  });

  // The agenda is "the next 30 days from today", so the day is part of the
  // question — warmed under the day it was asked, which is the key the page
  // reads that day and no other.
  it("warms the calendar under today's agenda key", async () => {
    resetDataCacheForTests();
    resetPrefetchStateForTests();
    const calendar = [{ seriesImdbId: "tt1" }];
    await mockApi({ getCalendar: async () => ({ calendar }) });

    prefetchRoute("/calendar");
    await vi.waitFor(() => expect(readCache(cacheKeys.calendarAgenda(30))).toEqual(calendar), WARM_UP);
    const tomorrow = new Date();
    tomorrow.setDate(tomorrow.getDate() + 1);
    expect(cacheKeys.calendarAgenda(30, tomorrow)).not.toBe(cacheKeys.calendarAgenda(30));
  });

  it("ignores paths it doesn't know rather than throwing at them", () => {
    // Nav handlers call this on hover for whatever they are given; a route the
    // map has never heard of must cost nothing and break nothing.
    expect(() => prefetchRoute("/not-a-route")).not.toThrow();
    expect(() => prefetchRoute("")).not.toThrow();
  });
});
