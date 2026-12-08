import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import type { SeriesProgress, TrendingMeta } from "../api";
import { ToastProvider } from "../hooks/useToast";
import { resetDataCacheForTests } from "../utils/dataCache";
import { DiscoverPage } from "./DiscoverPage";

/*
 * The trending window choice (#1299): one Today / This week toggle drives both
 * trending rails and the lead, is remembered per profile across visits, and a
 * window visited moments ago answers from its own cache without asking again.
 *
 * The lead rotates through every unseen trending title, hidden slides and all,
 * so its window line is asserted with queryAll/findAll and the active title by
 * its own heading.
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
      getAnime: vi.fn(async () => ({ metas: [] })),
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

const { api, runtimeConfig } = await import("../api");
const getTrending = vi.mocked(api.getTrending);

const severance: SeriesProgress = {
  imdbId: "tt11280740",
  name: "Severance",
  lastSeason: 1,
  lastEpisode: 3,
  nextSeason: 1,
  nextEpisode: 4,
};

const film = (name: string): TrendingMeta => ({
  id: `tt-${name.toLowerCase()}`,
  name,
  type: "movie",
  background: `https://img.example/${name}.jpg`,
});
const show = (name: string): TrendingMeta => ({ ...film(name), type: "series" });

// Two films and a show per window: the lead takes the first title and both
// rails keep enough to be seen.
const WEEK_FILMS = [film("Arrival"), film("Solaris")];
const WEEK_SHOWS = [show("Dark")];
const DAY_FILMS = [film("Tenet"), film("Dunkirk")];
const DAY_SHOWS = [show("Wolf Hall")];

const discover = () => (
  <MemoryRouter>
    <ToastProvider>
      <DiscoverPage />
    </ToastProvider>
  </MemoryRouter>
);

const weekLeads = () => screen.findByRole("heading", { name: "Arrival" });
const dayLeads = () => screen.findByRole("heading", { name: "Tenet" });

beforeEach(() => {
  resetDataCacheForTests();
  runtimeConfig.setProfileId("first-profile");
  vi.mocked(api.getSeriesProgress).mockResolvedValue([severance]);
  vi.mocked(api.getWatchHistory).mockResolvedValue([]);
  vi.mocked(api.getCheckin).mockResolvedValue({ checkin: null } as never);
  vi.mocked(api.getNowPlaying).mockResolvedValue({ sessions: [] } as never);
  // Each window answers with its own titles, so a rail that still shows the
  // other window's is a rail that didn't switch.
  getTrending.mockImplementation(async (type, window) =>
    window === "day"
      ? { metas: type === "movie" ? DAY_FILMS : DAY_SHOWS }
      : { metas: type === "movie" ? WEEK_FILMS : WEEK_SHOWS },
  );
  vi.mocked(api.getCalendar).mockResolvedValue({ calendar: [] } as never);
  vi.mocked(api.getAiConfig).mockResolvedValue({ configured: false, lastGeneratedAt: null } as never);
  vi.mocked(api.getAiRecommendations).mockResolvedValue({ metas: [] } as never);
});

describe("Discover's trending window", () => {
  it("drives both rails: the day asks for the day, and every line names the chosen window", async () => {
    const user = userEvent.setup();
    render(discover());

    // The fresh visit sees the week.
    expect(await weekLeads()).toBeInTheDocument();
    expect(screen.getByText("What people are watching this week")).toBeInTheDocument();
    expect(screen.getByText("The series everyone is talking about this week")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Today" })).toHaveAttribute("aria-pressed", "false");
    expect(screen.getByRole("button", { name: "This week" })).toHaveAttribute("aria-pressed", "true");

    // Only the trending pair should ask again for the other window.
    const calendarCalls = vi.mocked(api.getCalendar).mock.calls.length;

    await user.click(screen.getByRole("button", { name: "Today" }));

    // Both rails asked for the day.
    await waitFor(() => {
      expect(getTrending).toHaveBeenCalledWith("movie", "day");
      expect(getTrending).toHaveBeenCalledWith("series", "day");
    });
    // No copy still answers for the week.
    expect(await dayLeads()).toBeInTheDocument();
    expect(screen.getByText("What people are watching today")).toBeInTheDocument();
    expect(screen.getByText("The series everyone is talking about today")).toBeInTheDocument();
    expect(screen.queryAllByText("Trending this week · Film")).toHaveLength(0);
    expect(screen.queryAllByText("Trending this week · Show")).toHaveLength(0);
    expect(screen.queryByText("What people are watching this week")).not.toBeInTheDocument();
    expect(screen.queryByText("The series everyone is talking about this week")).not.toBeInTheDocument();
    expect((await screen.findAllByText("Trending today · Film")).length).toBeGreaterThan(0);
    expect(screen.getByRole("button", { name: "Today" })).toHaveAttribute("aria-pressed", "true");
    // The day's own titles, not the week's.
    expect(screen.getAllByText("Dunkirk").length).toBeGreaterThan(0);
    expect(screen.queryAllByText("Solaris")).toHaveLength(0);
    // And the switch asked only the trending pair: the calendar kept its answer.
    expect(vi.mocked(api.getCalendar).mock.calls.length).toBe(calendarCalls);
  });

  it("remembers the choice per profile on a fresh visit", async () => {
    const user = userEvent.setup();
    const first = render(discover());
    expect(await weekLeads()).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Today" }));
    expect(await dayLeads()).toBeInTheDocument();
    first.unmount();

    // Past freshness (#976): the return visit asks again, so what it asks for
    // is the remembered choice, not an answer still in the cache.
    const later = Date.now() + 31_000;
    vi.spyOn(Date, "now").mockReturnValue(later);
    getTrending.mockClear();
    const second = render(discover());

    expect(await screen.findByRole("button", { name: "Today" })).toHaveAttribute("aria-pressed", "true");
    expect(await dayLeads()).toBeInTheDocument();
    expect(screen.queryAllByText("Trending this week · Film")).toHaveLength(0);
    await waitFor(() => {
      expect(getTrending).toHaveBeenCalledWith("movie", "day");
      expect(getTrending).toHaveBeenCalledWith("series", "day");
    });
    second.unmount();
    vi.mocked(Date.now).mockRestore();
  });

  it("answers a switch back to this week from its own cache", async () => {
    const user = userEvent.setup();
    render(discover());
    expect(await weekLeads()).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Today" }));
    expect(await dayLeads()).toBeInTheDocument();

    getTrending.mockClear();
    await user.click(screen.getByRole("button", { name: "This week" }));

    // The week's own answer from moments ago is still fresh (#976): both
    // rails paint it again without a single request.
    expect(await weekLeads()).toBeInTheDocument();
    expect(screen.getByText("What people are watching this week")).toBeInTheDocument();
    expect(screen.getAllByText("Solaris").length).toBeGreaterThan(0);
    expect(screen.queryAllByText("Dunkirk")).toHaveLength(0);
    expect(getTrending).not.toHaveBeenCalled();
  });
});
