import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import type { CatalogList, ListItemWithMeta, TrendingMeta } from "../api";
import { ToastProvider } from "../hooks/useToast";
import { resetDataCacheForTests } from "../utils/dataCache";
import { DiscoverPage } from "./DiscoverPage";

/*
 * #1009: Discover's rail cards offer every list, as Search's cards do, not
 * only the watchlist — and the panel stays open for several toggles.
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
      getLists: vi.fn(),
      getListItems: vi.fn(async () => ({ items: [] })),
      getAllListItems: vi.fn(),
      getRecommendationsFor: vi.fn(async () => ({ metas: [] })),
      getAiConfig: vi.fn(async () => ({ configured: false, lastGeneratedAt: null })),
      getAiRecommendations: vi.fn(),
      getCalendar: vi.fn(async () => ({ calendar: [] })),
      endCheckin: vi.fn(),
      markNextEpisodeWatched: vi.fn(),
      addToList: vi.fn(async () => undefined),
      removeFromList: vi.fn(async () => undefined),
    },
  };
});

vi.mock("../components/MediaDetailPanel", () => ({
  DetailPanel: () => null,
}));

const { api, runtimeConfig } = await import("../api");

const film = (name: string): TrendingMeta => ({
  id: `tt-${name.toLowerCase().replace(/\s+/g, "-")}`,
  name,
  type: "movie",
  background: `https://img.example/${name}.jpg`,
});

const LEAD = film("Arrival");
const RAIL = film("Solaris");
const WATCHLIST: CatalogList = { id: "l-watch", name: "Watchlist", kind: "watchlist", itemCount: 0 };
const SCIFI: CatalogList = { id: "l-scifi", name: "Sci-Fi Night", kind: "custom", itemCount: 1 };
const SLOW: CatalogList = { id: "l-slow", name: "Slow Cinema", kind: "custom", itemCount: 0 };

const row = (list: CatalogList, imdbId: string): ListItemWithMeta => ({
  listId: list.id,
  type: "movie",
  imdbId,
  addedAt: "2026-01-01T00:00:00.000Z",
  metadata: null,
});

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
  vi.clearAllMocks();
  runtimeConfig.setProfileId("profile-1");
  vi.mocked(api.getTrending).mockImplementation(async (type) => ({ metas: type === "movie" ? [LEAD, RAIL] : [] }) as never);
  vi.mocked(api.getLists).mockResolvedValue({ lists: [WATCHLIST, SCIFI, SLOW] });
  vi.mocked(api.getAllListItems).mockResolvedValue({ items: [row(SCIFI, RAIL.id)] });
});

describe("Discover's add-to-list control", () => {
  it("offers every list on a rail card, with the lists the title is in ticked", async () => {
    const user = userEvent.setup();
    renderDiscover();

    const [trigger] = await screen.findAllByRole("button", { name: "Add Solaris to a list" });
    await user.click(trigger!);
    const panel = within(screen.getByRole("group", { name: "Add Solaris to a list" }));

    expect(panel.getByRole("button", { name: "Watchlist" })).toHaveAttribute("aria-pressed", "false");
    expect(panel.getByRole("button", { name: "Sci-Fi Night" })).toHaveAttribute("aria-pressed", "true");
    expect(panel.getByRole("button", { name: "Slow Cinema" })).toHaveAttribute("aria-pressed", "false");
    // The card says so, from the one membership read.
    expect(screen.getAllByText("In Sci-Fi Night").length).toBeGreaterThan(0);
  });

  it("adds one title to several lists from one open panel, and marks the card", async () => {
    const user = userEvent.setup();
    renderDiscover();

    const [trigger] = await screen.findAllByRole("button", { name: "Add Solaris to a list" });
    await user.click(trigger!);
    const panel = within(screen.getByRole("group", { name: "Add Solaris to a list" }));
    await user.click(panel.getByRole("button", { name: "Slow Cinema" }));
    await user.click(panel.getByRole("button", { name: "Watchlist" }));

    expect(api.addToList).toHaveBeenCalledWith(SLOW.id, expect.objectContaining({ imdbId: RAIL.id }));
    expect(api.addToList).toHaveBeenCalledWith(WATCHLIST.id, expect.objectContaining({ imdbId: RAIL.id }));
    // Still open, both now ticked.
    expect(panel.getByRole("button", { name: "Slow Cinema" })).toHaveAttribute("aria-pressed", "true");
    expect(panel.getByRole("button", { name: "Watchlist" })).toHaveAttribute("aria-pressed", "true");
    await waitFor(() =>
      expect(screen.getAllByText("In Watchlist, Sci-Fi Night, Slow Cinema").length).toBeGreaterThan(0)
    );

    await user.click(panel.getByRole("button", { name: "Done" }));
    expect(screen.queryByRole("group", { name: "Add Solaris to a list" })).not.toBeInTheDocument();
    expect(trigger).toHaveFocus();
  });

  it("keeps the watchlist bookmark alone when the lists can't be read", async () => {
    vi.mocked(api.getAllListItems).mockRejectedValue(new Error("offline"));
    renderDiscover();

    expect(await screen.findAllByRole("button", { name: "Open details for Solaris" })).not.toHaveLength(0);
    expect(screen.queryByRole("button", { name: "Add Solaris to a list" })).not.toBeInTheDocument();
  });
});
