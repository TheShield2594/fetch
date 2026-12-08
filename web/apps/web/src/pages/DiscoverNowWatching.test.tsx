import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import { ToastProvider } from "../hooks/useToast";
import { resetDataCacheForTests } from "../utils/dataCache";
import { DiscoverPage } from "./DiscoverPage";

/*
 * What is playing opens the title it belongs to (#1110): the check-in hero and
 * each "Playing now" row, the show for an episode and the film otherwise.
 */

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getSeriesProgress: vi.fn(async () => []),
      getWatchHistory: vi.fn(async () => []),
      getWatchedTitles: vi.fn(async () => ({ movies: [], series: [] })),
      getCheckin: vi.fn(),
      getNowPlaying: vi.fn(),
      getTrending: vi.fn(async () => ({ metas: [] })),
      getAnime: vi.fn(async () => ({ metas: [] })),
      getLists: vi.fn(async () => ({ lists: [] })),
      getListItems: vi.fn(async () => ({ items: [] })),
      getRecommendationsFor: vi.fn(async () => ({ metas: [] })),
      getAiConfig: vi.fn(async () => ({ configured: false, lastGeneratedAt: null })),
      getAiRecommendations: vi.fn(),
      getCalendar: vi.fn(async () => ({ calendar: [] })),
      endCheckin: vi.fn(),
    },
  };
});

const openTitle = vi.hoisted(() => vi.fn());
vi.mock("../components/media-detail/titlePanel", () => ({
  useTitlePanel: () => ({ openTitle, current: null }),
  useOnTitleClose: () => {},
}));

const { api, runtimeConfig } = await import("../api");

const renderDiscover = () =>
  render(
    <MemoryRouter>
      <ToastProvider>
        <DiscoverPage />
      </ToastProvider>
    </MemoryRouter>
  );

beforeEach(() => {
  resetDataCacheForTests();
  openTitle.mockReset();
  runtimeConfig.setProfileId("profile-1");
  vi.mocked(api.getCheckin).mockResolvedValue({
    checkin: {
      type: "episode",
      imdbId: "tt-episode",
      seriesImdbId: "tt0903747",
      name: "Breaking Bad",
      poster: "https://img.example/bb.jpg",
      season: 2,
      episode: 5,
      startedAt: "2026-09-21T00:00:00Z",
    },
  });
  vi.mocked(api.getNowPlaying).mockResolvedValue({
    sessions: [
      {
        id: "s1",
        type: "movie",
        imdbId: "tt-arrival",
        seriesImdbId: null,
        season: null,
        episode: null,
        status: "playing",
        progress: 30,
        startedAt: "2026-09-21T00:00:00Z",
        updatedAt: "2026-09-21T00:10:00Z",
        name: "Arrival",
        poster: null,
      },
    ],
  });
});

describe("Discover's now watching", () => {
  it("opens the show a checked-in episode belongs to", async () => {
    const user = userEvent.setup();
    renderDiscover();

    await user.click(await screen.findByRole("button", { name: "Open details for Breaking Bad" }));
    expect(openTitle).toHaveBeenCalledWith(
      expect.objectContaining({ imdbId: "tt0903747", type: "series", name: "Breaking Bad", poster: "https://img.example/bb.jpg" })
    );
  });

  it("opens the film a media server is playing", async () => {
    const user = userEvent.setup();
    renderDiscover();

    await user.click(await screen.findByRole("button", { name: "Open details for Arrival, playing" }));
    expect(openTitle).toHaveBeenCalledWith(expect.objectContaining({ imdbId: "tt-arrival", type: "movie", name: "Arrival" }));
  });
});
