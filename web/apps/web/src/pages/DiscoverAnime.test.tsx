import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import type { TrendingMeta } from "../api";
import { ToastProvider } from "../hooks/useToast";
import { resetDataCacheForTests } from "../utils/dataCache";
import { DiscoverPage } from "./DiscoverPage";

/*
 * The anime rail (#1296): TMDB's catalog from /anime, on Discover after the
 * trending rails and under their rules — a watched title steps aside, a
 * failure is that rail's Retry alone, and a catalog with nothing unseen in
 * it draws nothing rather than saying the week has no anime.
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
      getLists: vi.fn(async () => ({ lists: [] })),
      getListItems: vi.fn(async () => ({ items: [] })),
      getRecommendationsFor: vi.fn(async () => ({ metas: [] })),
      unmarkEpisodeWatched: vi.fn(async () => undefined),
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
const getAnime = vi.mocked(api.getAnime);

const film = (name: string): TrendingMeta => ({
  id: `tt-${name.toLowerCase()}`,
  name,
  type: "movie",
  background: `https://img.example/${name}.jpg`,
});
const show = (name: string): TrendingMeta => ({ ...film(name), type: "series" });

// Trending, so the rail under test sits among the page's usual rows.
const TRENDING_FILMS = [film("Arrival"), film("Solaris")];
const TRENDING_SHOWS = [show("Dark")];

// What /anime answers with — series, the endpoint's own default.
const BEBOP = show("Cowboy Bebop");
const FRIEREN = show("Frieren");
const MONSTER = show("Monster");

const discover = () => (
  <MemoryRouter>
    <ToastProvider>
      <DiscoverPage />
    </ToastProvider>
  </MemoryRouter>
);

const anyCardFor = (name: string) => screen.queryAllByRole("button", { name: `Open details for ${name}` });

beforeEach(() => {
  resetDataCacheForTests();
  runtimeConfig.setProfileId("first-profile");
  vi.mocked(api.getSeriesProgress).mockResolvedValue([]);
  vi.mocked(api.getWatchHistory).mockResolvedValue([]);
  vi.mocked(api.getCheckin).mockResolvedValue({ checkin: null } as never);
  vi.mocked(api.getNowPlaying).mockResolvedValue({ sessions: [] } as never);
  vi.mocked(api.getTrending).mockImplementation(async (type) =>
    ({ metas: type === "movie" ? TRENDING_FILMS : TRENDING_SHOWS }) as never
  );
  vi.mocked(api.getCalendar).mockResolvedValue({ calendar: [] } as never);
  vi.mocked(api.getAiConfig).mockResolvedValue({ configured: false, lastGeneratedAt: null } as never);
  vi.mocked(api.getAiRecommendations).mockResolvedValue({ metas: [] } as never);
});

describe("Discover's anime rail", () => {
  it("fills from /anime after the trending rails, and drops watched titles", async () => {
    getAnime.mockResolvedValue({ metas: [BEBOP, FRIEREN] });
    // Watched long ago — only the rail's own filter keeps it out.
    vi.mocked(api.getWatchedTitles).mockResolvedValue({ movies: [], series: [BEBOP.id] } as never);
    render(discover());

    const heading = await screen.findByRole("heading", { name: "Anime" });
    expect(heading).toBeInTheDocument();
    expect(screen.getByText("Popular anime series")).toBeInTheDocument();
    // After both trending rails, where the issue puts it.
    const showsHeading = screen.getByRole("heading", { name: "Trending shows" });
    expect(showsHeading.compareDocumentPosition(heading) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    // The catalog's unseen title is offered; the watched one is not.
    expect(await screen.findByRole("button", { name: `Open details for ${FRIEREN.name}` })).toBeInTheDocument();
    expect(anyCardFor(BEBOP.name)).toHaveLength(0);
  });

  it("offers a Retry on that rail alone when /anime fails", async () => {
    const user = userEvent.setup();
    getAnime.mockRejectedValueOnce(new ApiError("Bad gateway", 502));
    render(discover());

    expect(await screen.findByText("Couldn't load anime.")).toBeInTheDocument();
    // The rest of the page answered: trending is on screen, and no other
    // rail claims a failure.
    expect(screen.getByRole("button", { name: "Open details for Solaris" })).toBeInTheDocument();
    expect(screen.queryByText("Couldn't load trending films.")).toBeNull();

    getAnime.mockResolvedValue({ metas: [MONSTER] });
    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByRole("button", { name: `Open details for ${MONSTER.name}` })).toBeInTheDocument();
    expect(screen.queryByText("Couldn't load anime.")).toBeNull();
  });

  it("steps aside when everything in it has been seen", async () => {
    getAnime.mockResolvedValue({ metas: [BEBOP, MONSTER] });
    vi.mocked(api.getWatchedTitles).mockResolvedValue({ movies: [], series: [BEBOP.id, MONSTER.id] } as never);
    render(discover());

    // The page answered and drew its usual rails; only the anime row, with
    // nothing unseen left to offer, is gone.
    expect(await screen.findByRole("button", { name: "Open details for Solaris" })).toBeInTheDocument();
    await waitFor(() => {
      expect(getAnime).toHaveBeenCalled();
      expect(screen.queryByRole("heading", { name: "Anime" })).toBeNull();
    });
    expect(screen.queryByText("Popular anime series")).toBeNull();
    expect(screen.queryByText("Couldn't load anime.")).toBeNull();
  });
});
