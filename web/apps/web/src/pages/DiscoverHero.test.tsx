import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import type { TrendingMeta, WatchEvent } from "../api";
import { ToastProvider } from "../hooks/useToast";
import { resetDataCacheForTests, writeCache } from "../utils/dataCache";
import { FEATURE_GRACE_MS } from "../components/discover/featureCandidates";
import { DiscoverPage } from "./DiscoverPage";
import { cacheKeys } from "../utils/cacheKeys";

/*
 * Which titles Discover's lead holds, and when it decides (#1083).
 *
 * The lead used to be recomputed as the watched titles and the watchlist
 * landed after trending, so the page painted one film and cut to another a
 * moment later. It now waits for those sources (briefly), then keeps the list
 * it chose however they change afterwards.
 */

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getSeriesProgress: vi.fn(),
      getWatchHistory: vi.fn(),
      getWatchedTitles: vi.fn(),
      getCheckin: vi.fn(),
      getNowPlaying: vi.fn(),
      getTrending: vi.fn(),
      getAnime: vi.fn(async () => ({ metas: [] })),
      getLists: vi.fn(),
      getListItems: vi.fn(),
      getRecommendationsFor: vi.fn(async () => ({ metas: [] })),
      getWatchProviders: vi.fn(async () => ({ providers: { link: null, flatrate: [], free: [], ads: [] } })),
      getAiConfig: vi.fn(),
      getAiRecommendations: vi.fn(),
      getCalendar: vi.fn(),
      endCheckin: vi.fn(),
      markNextEpisodeWatched: vi.fn(),
      addToList: vi.fn(),
    },
  };
});

vi.mock("../components/MediaDetailPanel", () => ({
  DetailPanel: () => null,
}));

const { api, ApiError, runtimeConfig } = await import("../api");

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

const film = (name: string): TrendingMeta => ({
  id: `tt-${name.toLowerCase()}`,
  name,
  type: "movie",
  background: `https://img.example/${name}.jpg`,
});
const show = (name: string): TrendingMeta => ({ ...film(name), type: "series" });

const ARRIVAL = film("Arrival");
const SOLARIS = film("Solaris");
const STALKER = film("Stalker");
const DARK = show("Dark");
const FARGO = show("Fargo");

const renderDiscover = () =>
  render(
    <MemoryRouter>
      <ToastProvider>
        <DiscoverPage />
      </ToastProvider>
    </MemoryRouter>
  );

/** The lead's dots, by title: the list it is rotating through. */
const featureList = () =>
  screen
    .queryAllByRole("button", { name: /^Show .*, \d+ of \d+$/ })
    .map((b) => b.getAttribute("aria-label")!.replace(/^Show (.*), \d+ of \d+$/, "$1"));
const leadHeading = () => screen.queryByRole("heading", { level: 2, name: /^(Arrival|Solaris|Stalker|Dark|Fargo)$/ });
const skeleton = () => document.querySelector(".skeleton.rounded-3xl");

beforeEach(() => {
  resetDataCacheForTests();
  runtimeConfig.setProfileId("profile-1");
  vi.mocked(api.getSeriesProgress).mockResolvedValue([]);
  vi.mocked(api.getWatchHistory).mockResolvedValue([]);
  vi.mocked(api.getWatchedTitles).mockResolvedValue({ movies: [], series: [] });
  vi.mocked(api.getCheckin).mockResolvedValue({ checkin: null } as never);
  vi.mocked(api.getNowPlaying).mockResolvedValue({ sessions: [] } as never);
  vi.mocked(api.getCalendar).mockResolvedValue({ calendar: [] } as never);
  vi.mocked(api.getAiConfig).mockResolvedValue({ configured: false, lastGeneratedAt: null } as never);
  vi.mocked(api.getLists).mockResolvedValue({ lists: [] } as never);
  vi.mocked(api.getListItems).mockResolvedValue({ items: [] } as never);
  vi.mocked(api.getTrending).mockImplementation(async (type) => ({
    metas: type === "movie" ? [ARRIVAL, SOLARIS, STALKER] : [DARK, FARGO],
  }) as never);
});

describe("Discover's lead", () => {
  it("rotates through several trending titles, films and shows alternately", async () => {
    renderDiscover();

    await waitFor(() => expect(featureList()).toEqual(["Arrival", "Dark", "Solaris", "Fargo", "Stalker"]));
    expect(leadHeading()).toHaveTextContent("Arrival");
  });

  it("loads again when the watched titles aren't cached, even with the rest fresh", async () => {
    // An earlier visit cached everything but the watched titles (that request failed).
    writeCache(cacheKeys.progress, []);
    writeCache(cacheKeys.history, []);
    writeCache(cacheKeys.checkin, null);
    writeCache(cacheKeys.nowPlaying, []);
    vi.mocked(api.getWatchedTitles).mockResolvedValue({ movies: [ARRIVAL.id], series: [] });
    renderDiscover();

    await waitFor(() => expect(api.getWatchedTitles).toHaveBeenCalled());
    await waitFor(() => expect(featureList().length).toBeGreaterThan(0));
    expect(featureList()).not.toContain("Arrival");
  });

  it("waits for the watched titles rather than showing one it then takes back", async () => {
    const watched = deferred<{ movies: string[]; series: string[] }>();
    vi.mocked(api.getWatchedTitles).mockReturnValue(watched.promise);
    renderDiscover();

    // Trending is in, but what the viewer has seen is not: hold the slot.
    await waitFor(() => expect(api.getTrending).toHaveBeenCalledTimes(2));
    await screen.findByRole("heading", { name: "Trending films" });
    await act(async () => {});
    expect(skeleton()).not.toBeNull();
    expect(leadHeading()).toBeNull();
    // Nor do the rails draw ahead of it (#1735): their posters would hold up
    // the lead's picture. (Rail cards and the lead share this label.)
    expect(screen.queryByRole("button", { name: "Open details for Solaris" })).toBeNull();

    await act(async () => watched.resolve({ movies: [ARRIVAL.id], series: [] }));

    await waitFor(() => expect(leadHeading()).toHaveTextContent("Dark"));
    expect(featureList()).not.toContain("Arrival");
    expect(screen.getAllByRole("button", { name: "Open details for Solaris" }).length).toBeGreaterThan(0);
  });

  it("keeps the list it chose when the watchlist and watched titles land late", async () => {
    const watched = deferred<{ movies: string[]; series: string[] }>();
    const lists = deferred<{ lists: { id: string; name: string; kind: string }[] }>();
    vi.mocked(api.getWatchedTitles).mockReturnValue(watched.promise);
    vi.mocked(api.getLists).mockReturnValue(lists.promise as never);
    vi.mocked(api.getListItems).mockResolvedValue({
      items: [{ imdbId: ARRIVAL.id, type: "movie", title: "Arrival" }],
    } as never);
    renderDiscover();

    // Neither has answered within the grace period, so the lead goes ahead.
    await waitFor(() => expect(leadHeading()).toHaveTextContent("Arrival"), { timeout: FEATURE_GRACE_MS + 2000 });
    const chosen = featureList();
    expect(chosen).toEqual(["Arrival", "Dark", "Solaris", "Fargo", "Stalker"]);

    // Both now say Arrival is out — saved, and Dark watched — but the lead the
    // viewer is already looking at stays put.
    await act(async () => {
      watched.resolve({ movies: [], series: [DARK.id] });
      lists.resolve({ lists: [{ id: "wl", name: "Watchlist", kind: "watchlist" }] });
    });
    await waitFor(() => expect(api.getListItems).toHaveBeenCalled());
    // Dark leaves its rail; its slide in the lead is hidden, so nothing exposes it.
    await waitFor(() => expect(screen.queryByRole("button", { name: "Open details for Dark" })).toBeNull());

    expect(leadHeading()).toHaveTextContent("Arrival");
    expect(featureList()).toEqual(chosen);
  });

  it("holds the slot while the other rail loads when one fails fast, then shows its titles", async () => {
    const series = deferred<{ metas: TrendingMeta[] }>();
    vi.mocked(api.getTrending).mockImplementation(((type: string) =>
      type === "movie" ? Promise.reject(new ApiError("Bad gateway", 502)) : series.promise) as never);
    renderDiscover();

    await screen.findByText("Couldn't load trending films.");
    expect(skeleton()).not.toBeNull();

    await act(async () => series.resolve({ metas: [DARK, FARGO] }));

    await waitFor(() => expect(leadHeading()).toHaveTextContent("Dark"));
    expect(featureList()).toEqual(["Dark", "Fargo"]);
    expect(skeleton()).toBeNull();
  });

  it("draws a rail that has its titles after the grace period, though trending hasn't answered", async () => {
    vi.mocked(api.getTrending).mockReturnValue(new Promise(() => {}) as never);
    vi.mocked(api.getAnime).mockResolvedValueOnce({ metas: [DARK] } as never);
    renderDiscover();

    await screen.findByRole("button", { name: "Open details for Dark" }, { timeout: FEATURE_GRACE_MS + 2000 });
    expect(skeleton()).not.toBeNull();
  });
});

// #1084: a "Because you watched" title leads, saying so, and the slide on
// show says where it streams.
describe("Discover's lead, personally", () => {
  const DUNE = film("Dune");
  const history = [
    { id: "ev-1", imdbId: "tt-fargo", type: "series", name: "Fargo", watchedAt: "2026-11-01T00:00:00.000Z" },
  ] as unknown as WatchEvent[];

  it("leads with a Because you watched title and its reason, then trending", async () => {
    vi.mocked(api.getWatchHistory).mockResolvedValue(history);
    vi.mocked(api.getRecommendationsFor).mockResolvedValue({ metas: [ARRIVAL, DUNE] } as never);
    vi.mocked(api.getWatchedTitles).mockResolvedValue({ movies: [], series: [] });
    // Arrival is saved, so the first one the viewer hasn't met is Dune.
    vi.mocked(api.getLists).mockResolvedValue({ lists: [{ id: "wl", name: "Watchlist", kind: "watchlist" }] } as never);
    vi.mocked(api.getListItems).mockResolvedValue({
      items: [{ listId: "wl", type: "movie", imdbId: ARRIVAL.id, addedAt: "2026-11-01T00:00:00.000Z", metadata: { name: "Arrival", poster: null, year: null, genres: [], rating: null } }],
    } as never);
    vi.mocked(api.getWatchProviders).mockResolvedValue({
      providers: { link: null, flatrate: [{ id: 8, name: "Netflix", logo: null }], free: [{ id: 8, name: "Netflix", logo: null }, { id: 9, name: "Pluto", logo: null }], ads: [] },
    });
    renderDiscover();

    // Fargo is the watch it is seeded from, so it is seen and not offered.
    await waitFor(() => expect(featureList()).toEqual(["Dune", "Dark", "Solaris", "Stalker"]));
    const slide = screen.getByRole("group", { name: "Dune" });
    expect(slide).toHaveTextContent("Because you watched Fargo");
    // Each service once, for the slide on show.
    await waitFor(() =>
      expect(within(slide).getByRole("list", { name: "Where to watch" })).toHaveTextContent("NetflixPluto")
    );
    expect(api.getWatchProviders).toHaveBeenCalledTimes(1);
    expect(api.getWatchProviders).toHaveBeenCalledWith("movie", DUNE.id, expect.any(AbortSignal));
  });

  // #1361: a title saved from a card this visit is saved, for the lead too.
  it("doesn't lead with a title just saved from its card", async () => {
    const series = deferred<{ metas: TrendingMeta[] }>();
    vi.mocked(api.getTrending).mockImplementation(((type: string) =>
      type === "movie" ? Promise.resolve({ metas: [ARRIVAL, SOLARIS, STALKER] }) : series.promise) as never);
    vi.mocked(api.getWatchHistory).mockResolvedValue(history);
    vi.mocked(api.getRecommendationsFor).mockResolvedValue({ metas: [DUNE] } as never);
    vi.mocked(api.getLists).mockResolvedValue({ lists: [{ id: "wl", name: "Watchlist", kind: "watchlist" }] } as never);
    vi.mocked(api.addToList).mockResolvedValue(undefined as never);
    renderDiscover();

    // The lead is still waiting on the trending shows when Dune is saved.
    const actions = await screen.findByRole("group", { name: "Quick actions for Dune" });
    expect(leadHeading()).toBeNull();
    fireEvent.click(within(actions).getByRole("button", { name: "Add Dune to Watchlist" }));
    await act(async () => series.resolve({ metas: [DARK] }));

    await waitFor(() => expect(featureList().length).toBeGreaterThan(0));
    expect(featureList()).not.toContain("Dune");
  });

  // #1361: a rail cached for an older watch doesn't settle the lead for the
  // newest one before that one has been asked about.
  describe("on a return visit with the rail cached for an older watch", () => {
    const newer = [
      { id: "ev-2", imdbId: "tt-dark", type: "series", name: "Dark", watchedAt: "2026-11-02T00:00:00.000Z" },
      ...history,
    ] as unknown as WatchEvent[];
    beforeEach(() => {
      writeCache(cacheKeys.because, { seed: { imdbId: "tt-fargo", type: "series", name: "Fargo" }, metas: [SOLARIS] });
      vi.mocked(api.getWatchHistory).mockResolvedValue(newer);
    });

    it("waits for the newest watch's picks, then leads with one", async () => {
      const recs = deferred<{ metas: TrendingMeta[] }>();
      vi.mocked(api.getRecommendationsFor).mockReturnValue(recs.promise as never);
      renderDiscover();

      await waitFor(() => expect(api.getRecommendationsFor).toHaveBeenCalledWith("series", "tt-dark"));
      expect(leadHeading()).toBeNull();
      expect(featureList()).toEqual([]);

      await act(async () => recs.resolve({ metas: [DUNE] }));

      await waitFor(() => expect(featureList()[0]).toBe("Dune"));
      expect(screen.getByRole("group", { name: "Dune" })).toHaveTextContent("Because you watched Dark");
    });

    it("goes ahead without waiting out the grace period when the newest watch's request fails", async () => {
      const recs = deferred<{ metas: TrendingMeta[] }>();
      vi.mocked(api.getRecommendationsFor).mockReturnValue(recs.promise as never);
      renderDiscover();

      await waitFor(() => expect(api.getRecommendationsFor).toHaveBeenCalledWith("series", "tt-dark"));
      expect(featureList()).toEqual([]);

      await act(async () => recs.reject(new Error("boom")));

      // Well inside the grace period: the failure is an answer.
      await waitFor(() => expect(featureList()).toEqual(["Arrival", "Solaris", "Stalker"]), {
        timeout: FEATURE_GRACE_MS / 2,
      });
    });
  });

  it("is the trending lead it always was without a personal pick", async () => {
    renderDiscover();

    await waitFor(() => expect(featureList()).toEqual(["Arrival", "Dark", "Solaris", "Fargo", "Stalker"]));
    expect(screen.getByRole("group", { name: "Arrival" })).toHaveTextContent("Trending this week · Film");
  });
});
