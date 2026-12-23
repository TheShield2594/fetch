import { describe, expect, it } from "vitest";
import { cacheKeys, cachePrefixes, storageKeys } from "./cacheKeys";

// The strings are what browsers already hold. A key whose text changes forgets
// a stored preference, or misses every cached answer until it is refilled, so
// each one is pinned here: changing one should be a decision, not a side effect.
describe("cacheKeys", () => {
  it("keeps the data cache's keys exactly as they were", () => {
    expect({
      listsAll: cacheKeys.listsAll,
      listsShared: cacheKeys.listsShared,
      listsDiscoverMembership: cacheKeys.listsDiscoverMembership,
      progress: cacheKeys.progress,
      history: cacheKeys.history,
      watchedTitles: cacheKeys.watchedTitles,
      checkin: cacheKeys.checkin,
      nowPlaying: cacheKeys.nowPlaying,
      aiConfig: cacheKeys.aiConfig,
      calendar: cacheKeys.calendar,
      lastEvent: cacheKeys.lastEvent,
      anime: cacheKeys.anime,
      because: cacheKeys.because,
      watchlist: cacheKeys.watchlist,
      genrePicks: cacheKeys.genrePicks,
      streamingChoice: cacheKeys.streamingChoice,
      movieRecs: cacheKeys.movieRecs,
      seriesRecs: cacheKeys.seriesRecs,
      movieRecReasons: cacheKeys.movieRecReasons,
      seriesRecReasons: cacheKeys.seriesRecReasons,
      shelfItems: cacheKeys.shelfItems,
      shelfLists: cacheKeys.shelfLists,
      shelfPlayback: cacheKeys.shelfPlayback,
      statsSummary: cacheKeys.statsSummary,
      statsDetailed: cacheKeys.statsDetailed,
    }).toEqual({
      listsAll: "lists:all",
      listsShared: "lists:shared",
      listsDiscoverMembership: "lists:discover-membership",
      progress: "dash:progress",
      history: "dash:history",
      watchedTitles: "dash:watched-titles",
      checkin: "dash:checkin",
      nowPlaying: "dash:now-playing",
      aiConfig: "dash:ai-config",
      calendar: "dash:calendar",
      lastEvent: "dash:last-event",
      anime: "dash:anime",
      because: "dash:because",
      watchlist: "dash:watchlist",
      genrePicks: "dash:genre-picks",
      streamingChoice: "dash:streaming-choice",
      movieRecs: "dash:recs:movie",
      seriesRecs: "dash:recs:series",
      movieRecReasons: "dash:recs:movie:reasons",
      seriesRecReasons: "dash:recs:series:reasons",
      shelfItems: "shelf:items",
      shelfLists: "shelf:lists",
      shelfPlayback: "shelf:playback",
      statsSummary: "stats:summary",
      statsDetailed: "stats:detailed",
    });
  });

  it("builds the keys that carry a value the same way as before", () => {
    expect(cacheKeys.trendingMovies("day")).toBe("dash:trending:day");
    expect(cacheKeys.trendingSeries("week")).toBe("dash:trending:series:week");
    expect(cacheKeys.genre("comedy")).toBe("dash:genre:comedy");
    expect(cacheKeys.provider("nfx")).toBe("dash:provider:nfx");
    expect(cacheKeys.historyEvents("all")).toBe("history:events:all");
    expect(cacheKeys.historyHasMore("movie")).toBe("history:more:movie");
    expect(cacheKeys.calendarAgenda(30, new Date(2026, 0, 5))).toBe("calendar:entries:2026-01-05:30");
    expect(cacheKeys.calendarMonth("2026-01-01")).toBe("calendar:entries:month:2026-01-01");
    expect(cacheKeys.calendarWeek("2026-01-04")).toBe("calendar:entries:week:2026-01-04");
    expect(cacheKeys.calendarPast("2025-12-29")).toBe("calendar:entries:past:2025-12-29");
  });

  it("puts every key under the prefix a write drops it by", () => {
    // `invalidatedCachePrefixes` drops families by these prefixes; a key that
    // left its family would outlive the writes that change it.
    expect(cacheKeys.listsAll.startsWith(cachePrefixes.lists)).toBe(true);
    expect(cacheKeys.listsDiscoverMembership.startsWith(cachePrefixes.lists)).toBe(true);
    expect(cacheKeys.lastEvent.startsWith(cachePrefixes.dash)).toBe(true);
    expect(cacheKeys.shelfItems.startsWith(cachePrefixes.shelf)).toBe(true);
    expect(cacheKeys.statsSummary.startsWith(cachePrefixes.stats)).toBe(true);
    expect(cacheKeys.historyHasMore("all").startsWith(cachePrefixes.history)).toBe(true);
    expect(cacheKeys.calendarPast("2025-12-29").startsWith(cachePrefixes.calendar)).toBe(true);
  });
});

describe("storageKeys", () => {
  it("keeps the browser storage keys exactly as they were", () => {
    const fixed = Object.fromEntries(Object.entries(storageKeys).filter(([, value]) => typeof value === "string"));
    expect(fixed).toEqual({
      profileId: "fetch_profile_id",
      sessionId: "fetch_session_id",
      sessionAccount: "fetch_session_account",
      endedAccount: "fetch_ended_account",
      endedProfile: "fetch_ended_profile",
      legacyToken: "fetch_token",
      legacyProfileToken: "fetch_profile_token",
      idleLockMinutes: "fetch_idle_lock_minutes",
      idleLastActivity: "fetch_idle_last_activity",
      chunkReloadAt: "fetch:chunk-reload-at",
      pendingSharedCopy: "fetch:pending-shared-copy",
      setupProgress: "fetch_setup_progress",
      theme: "fetch:theme",
      themePicked: "fetch:theme-picked",
      contrast: "fetch:contrast",
      motion: "fetch:motion",
      textSize: "fetch:text-size",
      singleKeyShortcuts: "fetch:single-key-shortcuts",
      uiLanguage: "fetch:ui-language",
      weekStart: "fetch_week_start",
      installBannerDismissed: "fetch:install-banner-dismissed",
      sidebarPinned: "fetch:sidebar-pinned",
      sidebarHintSeen: "fetch:sidebar-hint-seen",
      homeFoldersIntroHidden: "fetch:home-folders-intro-hidden",
      skipWatchDate: "fetch:skipWatchDate",
      discoverNeedsTmdb: "fetch:discover-needs-tmdb",
      collectionAddonUrls: "fetch:collection-addon-urls",
      linkSite: "fetch_link_site",
    });
  });

  it("builds the per-list and per-profile keys the same way as before", () => {
    expect(storageKeys.legacyListSort("l1")).toBe("fetch:list-sort:l1");
    expect(storageKeys.listSortDirection("l1")).toBe("fetch:list-sort-dir:l1");
    expect(storageKeys.recentTitles("p#0")).toBe("fetch:recent-titles:p#0");
    expect(storageKeys.recentSearches("p#0")).toBe("fetch:recent-searches:p#0");
    expect(storageKeys.discoverTrendingWindow("p#0")).toBe("fetch:discover-trending-window:p#0");
  });
});
