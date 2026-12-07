import { act, render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import type { TrendingMeta } from "../api";
import { ToastProvider } from "../hooks/useToast";
import { resetDataCacheForTests, writeCache } from "../utils/dataCache";
import { FEATURE_GRACE_MS } from "../components/discover/featureCandidates";
import { DiscoverPage } from "./DiscoverPage";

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
      getAiConfig: vi.fn(),
      getAiRecommendations: vi.fn(),
      getCalendar: vi.fn(),
      endCheckin: vi.fn(),
      markNextEpisodeWatched: vi.fn(),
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
    writeCache("dash:progress", []);
    writeCache("dash:history", []);
    writeCache("dash:checkin", null);
    writeCache("dash:now-playing", []);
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
    // (Rail cards and the lead share the "Open details for" label.)
    await screen.findByRole("button", { name: "Open details for Solaris" });
    expect(skeleton()).not.toBeNull();
    expect(leadHeading()).toBeNull();

    await act(async () => watched.resolve({ movies: [ARRIVAL.id], series: [] }));

    await waitFor(() => expect(leadHeading()).toHaveTextContent("Dark"));
    expect(featureList()).not.toContain("Arrival");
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
});
