import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import type { SearchResult, TrendingMeta } from "../api";
import { pickGenres } from "../components/discover/GenreRails";
import { ToastProvider } from "../hooks/useToast";
import { resetDataCacheForTests } from "../utils/dataCache";
import { DiscoverPage } from "./DiscoverPage";

/*
 * Genre rails (#1297): the profile's two most-watched genres, films and shows
 * mixed from Search's browse, once the history has ten watches. A title the
 * trending or anime rails already offer, or one the profile watched, is left
 * out; a failure is that rail's Retry.
 */

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getSeriesProgress: vi.fn(),
      getWatchHistory: vi.fn(),
      getWatchedTitles: vi.fn(async () => ({ movies: [], series: [] })),
      getCheckin: vi.fn(),
      getNowPlaying: vi.fn(),
      getTrending: vi.fn(),
      getAnime: vi.fn(),
      getPreferences: vi.fn(async () => ({ language: "en-US", region: "US", spoilerProtection: false, streamingProviders: [] })),
      getWatchStats: vi.fn(),
      getDetailedStats: vi.fn(),
      browseSearch: vi.fn(),
      getLists: vi.fn(async () => ({ lists: [] })),
      getListItems: vi.fn(async () => ({ items: [] })),
      getRecommendationsFor: vi.fn(async () => ({ metas: [] })),
      getAiConfig: vi.fn(),
      getAiRecommendations: vi.fn(),
      getCalendar: vi.fn(),
      endCheckin: vi.fn(),
    },
  };
});

vi.mock("../components/MediaDetailPanel", () => ({
  DetailPanel: () => null,
}));

const { api, ApiError, runtimeConfig } = await import("../api");
const browseSearch = vi.mocked(api.browseSearch);
const getWatchStats = vi.mocked(api.getWatchStats);
const getDetailedStats = vi.mocked(api.getDetailedStats);

const idOf = (name: string) => `tt-${name.toLowerCase().replace(/\W+/g, "-")}`;
const film = (name: string): TrendingMeta => ({ id: idOf(name), name, type: "movie" });
const show = (name: string): TrendingMeta => ({ ...film(name), type: "series" });
const result = (name: string, type: "movie" | "series"): SearchResult => ({
  imdbId: idOf(name),
  type,
  name,
  year: 2020,
  poster: null,
  description: null,
  genres: [],
  rating: null,
  inWatchlist: false,
  lists: [],
});

const TRENDING_FILMS = [film("Arrival"), film("Solaris")];
const TRENDING_SHOWS = [show("Dark")];
const ANIME = [show("Frieren")];

// Search's browse, by genre and type, most popular first.
const BROWSE: Record<string, { movie: string[]; series: string[] }> = {
  Comedy: { movie: ["Barbie", "Booksmart"], series: ["Abbott Elementary", "Frieren"] },
  "Sci-Fi": { movie: ["Arrival", "Dune"], series: ["Severance", "Abbott Elementary"] },
  Horror: { movie: ["Hereditary"], series: [] },
};

const stats = (watches: number) => ({ totalMovies: watches - 4, totalEpisodes: 4, totalPlays: watches, playsThisWeek: 0 });
const genres = (...rows: [string, number][]) =>
  ({ genreDistribution: rows.map(([genre, count]) => ({ genre, count })) }) as never;

const discover = () => (
  <MemoryRouter>
    <ToastProvider>
      <DiscoverPage />
    </ToastProvider>
  </MemoryRouter>
);

const cardNames = (section: HTMLElement) =>
  within(section)
    .queryAllByRole("button", { name: /^Open details for / })
    .map((b) => b.getAttribute("aria-label")!.replace("Open details for ", ""));

const railFor = async (title: string) => (await screen.findByRole("heading", { name: title })).closest("section")!;

beforeEach(() => {
  resetDataCacheForTests();
  vi.spyOn(console, "error").mockImplementation(() => {});
  runtimeConfig.setProfileId("first-profile");
  vi.mocked(api.getSeriesProgress).mockResolvedValue([]);
  vi.mocked(api.getWatchHistory).mockResolvedValue([]);
  vi.mocked(api.getWatchedTitles).mockResolvedValue({ movies: [], series: [] } as never);
  vi.mocked(api.getCheckin).mockResolvedValue({ checkin: null } as never);
  vi.mocked(api.getNowPlaying).mockResolvedValue({ sessions: [] } as never);
  vi.mocked(api.getTrending).mockImplementation(async (type) =>
    ({ metas: type === "movie" ? TRENDING_FILMS : TRENDING_SHOWS }) as never
  );
  vi.mocked(api.getAnime).mockResolvedValue({ metas: ANIME });
  vi.mocked(api.getCalendar).mockResolvedValue({ calendar: [] } as never);
  vi.mocked(api.getAiConfig).mockResolvedValue({ configured: false, lastGeneratedAt: null } as never);
  vi.mocked(api.getAiRecommendations).mockResolvedValue({ metas: [] } as never);
  getWatchStats.mockReset().mockResolvedValue(stats(42));
  getDetailedStats.mockReset().mockResolvedValue(genres(["Science Fiction", 30], ["Comedy", 12], ["Drama", 3]));
  browseSearch.mockReset().mockImplementation(async (type, { genre }) => ({
    results: (BROWSE[genre!]?.[type] ?? []).map((name) => result(name, type)),
    page: 1,
    nextPage: null,
  }));
});

describe("Discover's genre rails", () => {
  it("draws none, and browses nothing, for a history under ten watches", async () => {
    getWatchStats.mockResolvedValue(stats(9));
    render(discover());

    expect(await screen.findByRole("button", { name: "Open details for Solaris" })).toBeInTheDocument();
    await waitFor(() => expect(getWatchStats).toHaveBeenCalled());
    // Settled: the stats answered, and nothing followed them.
    await screen.findByRole("heading", { name: "Anime" });
    expect(getDetailedStats).not.toHaveBeenCalled();
    expect(browseSearch).not.toHaveBeenCalled();
    expect(screen.queryByText(/^Because you watch a lot of/)).toBeNull();
  });

  it("counts plays, not watch rows, toward the ten", async () => {
    // Ten plays of one film can be a single same-day row.
    getWatchStats.mockResolvedValue({ totalMovies: 1, totalEpisodes: 0, totalPlays: 10, playsThisWeek: 0 } as never);
    render(discover());

    expect(await railFor("Science Fiction")).toBeInTheDocument();
  });

  it("draws the two most-watched genres, films and shows mixed, after the anime rail", async () => {
    render(discover());

    const scifi = await railFor("Science Fiction");
    expect(within(scifi).getByText("Because you watch a lot of science fiction")).toBeInTheDocument();
    // Arrival is in Trending films, so only the rest are offered here.
    await waitFor(() => expect(cardNames(scifi)).toEqual(["Severance", "Dune", "Abbott Elementary"]));
    const comedy = await railFor("Comedy");
    // Frieren is the anime rail's, and Abbott Elementary the rail above's.
    await waitFor(() => expect(cardNames(comedy)).toEqual(["Barbie", "Booksmart"]));

    // "Science Fiction" is browsed as Search's "Sci-Fi"; most popular first,
    // which is the browse's default order.
    expect(browseSearch).toHaveBeenCalledWith("movie", { genre: "Sci-Fi" });
    expect(browseSearch).toHaveBeenCalledWith("series", { genre: "Sci-Fi" });
    expect(browseSearch).toHaveBeenCalledWith("movie", { genre: "Comedy" });
    expect(browseSearch).not.toHaveBeenCalledWith(expect.anything(), { genre: "Drama" });

    const anime = screen.getByRole("heading", { name: "Anime" });
    expect(anime.compareDocumentPosition(scifi) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(scifi.compareDocumentPosition(comedy) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it("leaves out what the profile has watched", async () => {
    vi.mocked(api.getWatchedTitles).mockResolvedValue({ movies: [idOf("Dune")], series: [] } as never);
    render(discover());

    const scifi = await railFor("Science Fiction");
    await waitFor(() => expect(cardNames(scifi)).toEqual(["Severance", "Abbott Elementary"]));
  });

  it("offers a Retry on the failing genre's rail alone", async () => {
    const user = userEvent.setup();
    const browse = browseSearch.getMockImplementation()!;
    browseSearch.mockImplementation(async (type, params) => {
      if (params.genre === "Comedy") throw new ApiError("Bad gateway", 502);
      return browse(type, params);
    });
    render(discover());

    expect(await screen.findByText("Couldn't load comedy.")).toBeInTheDocument();
    const scifi = await railFor("Science Fiction");
    await waitFor(() => expect(cardNames(scifi)).toHaveLength(3));

    browseSearch.mockImplementation(browse);
    await user.click(within(await railFor("Comedy")).getByRole("button", { name: "Retry" }));

    await waitFor(async () => expect(cardNames(await railFor("Comedy"))).toEqual(["Barbie", "Booksmart"]));
    expect(screen.queryByText("Couldn't load comedy.")).toBeNull();
  });
});

describe("pickGenres", () => {
  it("maps Science Fiction to the Sci-Fi browse genre and keeps the first two, most watched first", () => {
    expect(pickGenres([
      { genre: "Comedy", count: 4 },
      { genre: "Science Fiction", count: 9 },
      { genre: "Drama", count: 2 },
    ])).toEqual([
      { genre: "Science Fiction", browse: "Sci-Fi" },
      { genre: "Comedy", browse: "Comedy" },
    ]);
  });

  it("passes over a genre Search can't browse for the next one", () => {
    expect(pickGenres([
      { genre: "Soap", count: 9 },
      { genre: "Horror", count: 5 },
      { genre: "Western", count: 1 },
    ])).toEqual([
      { genre: "Horror", browse: "Horror" },
      { genre: "Western", browse: "Western" },
    ]);
  });
});
