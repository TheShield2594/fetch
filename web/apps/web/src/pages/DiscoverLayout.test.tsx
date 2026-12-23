import { render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import { ToastProvider } from "../hooks/useToast";
import { resetDataCacheForTests } from "../utils/dataCache";
import { DiscoverPage } from "./DiscoverPage";

/*
 * What Discover draws while it doesn't know yet: a section waits for those
 * above it, so one that turns out empty doesn't move the page, and the
 * Watchlist rail stays a rail however long the list is.
 */

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getSeriesProgress: vi.fn(async () => []),
      getWatchHistory: vi.fn(async () => []),
      getWatchedTitles: vi.fn(async () => ({ movies: [], series: [] })),
      getCheckin: vi.fn(async () => ({ checkin: null })),
      getNowPlaying: vi.fn(async () => ({ sessions: [] })),
      getTrending: vi.fn(),
      getAnime: vi.fn(async () => ({ metas: [] })),
      getLists: vi.fn(async () => ({ lists: [{ id: "w1", name: "Watchlist", kind: "watchlist" }] })),
      getListItems: vi.fn(),
      getAllListItems: vi.fn(async () => ({ items: [] })),
      getRecommendationsFor: vi.fn(async () => ({ metas: [] })),
      getAiConfig: vi.fn(async () => ({ configured: false, lastGeneratedAt: null })),
      getAiRecommendations: vi.fn(async () => ({ metas: [] })),
      getCalendar: vi.fn(),
    },
  };
});
vi.mock("../components/MediaDetailPanel", () => ({ DetailPanel: () => null }));

const { api, ApiError, runtimeConfig } = await import("../api");

const saved = (count: number) => ({
  items: Array.from({ length: count }, (_, i) => ({
    listId: "w1",
    type: "movie",
    imdbId: `tt${100 + i}`,
    addedAt: "2026-01-01T00:00:00Z",
    title: `Saved ${i}`,
    metadata: { name: `Saved ${i}` },
  })),
});
const noKey = () => new ApiError("TMDB is not configured", 503, "tmdb_not_configured");
const NOTE = "Trending isn't on yet";
const RAIL = "From your Watchlist";

const discover = () =>
  render(
    <MemoryRouter>
      <ToastProvider>
        <DiscoverPage />
      </ToastProvider>
    </MemoryRouter>
  );

beforeEach(() => {
  resetDataCacheForTests();
  window.localStorage.clear();
  runtimeConfig.setProfileId("first-profile");
  vi.mocked(api.getTrending).mockReset().mockResolvedValue({ metas: [] });
  vi.mocked(api.getCalendar).mockReset().mockResolvedValue({ calendar: [] } as never);
  vi.mocked(api.getListItems).mockReset().mockResolvedValue(saved(3) as never);
});

describe("Discover while its sections load", () => {
  it("holds what is below Trending until it has answered", async () => {
    let refuse!: (error: Error) => void;
    // The films' answer is the one that says; the shows' fails at once.
    vi.mocked(api.getTrending).mockImplementation((type) =>
      type === "movie" ? new Promise((_, reject) => { refuse = reject; }) : Promise.reject(noKey())
    );
    discover();
    await waitFor(() => expect(api.getListItems).toHaveBeenCalled());
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(screen.queryByText(RAIL)).toBeNull();

    refuse(noKey());
    expect(await screen.findByText(RAIL)).toBeInTheDocument();
    expect(screen.getByText(NOTE)).toBeInTheDocument();
  });

  it("holds the Watchlist until Coming up, which may be left out, has answered", async () => {
    let answer!: (value: never) => void;
    vi.mocked(api.getCalendar).mockImplementation(() => new Promise((resolve) => { answer = resolve; }));
    discover();
    expect(await screen.findByText("Coming up")).toBeInTheDocument();
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(screen.queryByText(RAIL)).toBeNull();

    answer({ calendar: [] } as never);
    expect(await screen.findByText(RAIL)).toBeInTheDocument();
    expect(screen.queryByText("Coming up")).toBeNull();
  });

  it("keeps the rows below while an empty Coming up is asked for again", async () => {
    const first = discover();
    expect(await screen.findByText(RAIL)).toBeInTheDocument();
    first.unmount();

    // Past the freshness window, so the return visit asks again.
    const later = vi.spyOn(Date, "now").mockReturnValue(Date.now() + 10 * 60_000);
    const asked = vi.mocked(api.getCalendar).mock.calls.length;
    vi.mocked(api.getCalendar).mockImplementation(() => new Promise(() => {}));
    discover();
    await waitFor(() => expect(vi.mocked(api.getCalendar).mock.calls.length).toBeGreaterThan(asked));
    expect(screen.getByText(RAIL)).toBeInTheDocument();
    later.mockRestore();
  });

  it("opens on the note when TMDB had no key last time, and forgets it once there is one", async () => {
    vi.mocked(api.getTrending).mockRejectedValue(noKey());
    const first = discover();
    expect(await screen.findByText(NOTE)).toBeInTheDocument();
    first.unmount();
    resetDataCacheForTests();

    let answer!: (value: { metas: [] }) => void;
    vi.mocked(api.getTrending).mockImplementation((type) =>
      type === "movie" ? new Promise((resolve) => { answer = resolve; }) : Promise.resolve({ metas: [] })
    );
    discover();
    expect(screen.getByText(NOTE)).toBeInTheDocument();

    answer({ metas: [] });
    await waitFor(() => expect(screen.queryByText(NOTE)).toBeNull());
    expect(window.localStorage.getItem("fetch:discover-needs-tmdb")).toBeNull();
  });
});

describe("Discover's Watchlist rail", () => {
  it("shows the first 24 of a long list and links to the rest", async () => {
    vi.mocked(api.getListItems).mockResolvedValue(saved(100) as never);
    discover();
    expect(await screen.findByRole("link", { name: /Full watchlist/ })).toHaveAttribute("href", "/lists?list=w1");
    expect(screen.getAllByText("Saved 23")).not.toHaveLength(0);
    expect(screen.queryByText("Saved 24")).toBeNull();
  });

  it("shows all of a short one", async () => {
    discover();
    expect(await screen.findByRole("link", { name: /All lists/ })).toHaveAttribute("href", "/lists");
    expect(screen.getAllByText("Saved 2")).not.toHaveLength(0);
  });
});
