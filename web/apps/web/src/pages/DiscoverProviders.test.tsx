import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import type { TrendingMeta, UserPreferences } from "../api";
import { ToastProvider } from "../hooks/useToast";
import { resetDataCacheForTests } from "../utils/dataCache";
import { DiscoverPage } from "./DiscoverPage";

/*
 * "On <service>" rails (#1298): one per streaming service the account chose
 * in Settings, films and shows mixed from /streaming in the account's region.
 * None chosen is today's page, without a single /streaming request; a service
 * with nothing in the region draws nothing; a failure is that rail's Retry.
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
      getPreferences: vi.fn(),
      getStreaming: vi.fn(),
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
const getStreaming = vi.mocked(api.getStreaming);
const getPreferences = vi.mocked(api.getPreferences);

const film = (name: string): TrendingMeta => ({
  id: `tt-${name.toLowerCase().replace(/\W+/g, "-")}`,
  name,
  type: "movie",
  background: `https://img.example/${name}.jpg`,
});
const show = (name: string): TrendingMeta => ({ ...film(name), type: "series" });

const TRENDING_FILMS = [film("Arrival"), film("Solaris")];
const TRENDING_SHOWS = [show("Dark")];

const CATALOG: UserPreferences["availableProviders"] = [
  { key: "netflix", id: 8, name: "Netflix" },
  { key: "hulu", id: 15, name: "Hulu" },
  { key: "disney", id: 337, name: "Disney+" },
];

const prefs = (streamingProviders: string[]): UserPreferences => ({
  language: "en-US",
  region: "GB",
  spoilerProtection: false,
  streamingProviders,
  availableProviders: CATALOG,
});

// What each service carries, by type.
const CARRIES: Record<string, { movie: TrendingMeta[]; series: TrendingMeta[] }> = {
  netflix: { movie: [film("Roma"), film("Okja")], series: [show("Stranger Things")] },
  hulu: { movie: [], series: [] },
  disney: { movie: [film("Soul")], series: [show("Andor"), show("Loki")] },
};

const discover = () => (
  <MemoryRouter>
    <ToastProvider>
      <DiscoverPage />
    </ToastProvider>
  </MemoryRouter>
);

const cardNames = (section: HTMLElement) =>
  within(section)
    .getAllByRole("button", { name: /^Open details for / })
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
  vi.mocked(api.getCalendar).mockResolvedValue({ calendar: [] } as never);
  vi.mocked(api.getAiConfig).mockResolvedValue({ configured: false, lastGeneratedAt: null } as never);
  vi.mocked(api.getAiRecommendations).mockResolvedValue({ metas: [] } as never);
  getPreferences.mockReset().mockResolvedValue(prefs([]));
  getStreaming.mockReset().mockImplementation(async (provider, type) => ({
    metas: CARRIES[provider]![type === "movie" ? "movie" : "series"],
    provider: CATALOG!.find((p) => p.key === provider)!.name,
  }));
});

describe("Discover's streaming-service rails", () => {
  it("asks /streaming for nothing while no service is chosen", async () => {
    render(discover());

    expect(await screen.findByRole("button", { name: "Open details for Solaris" })).toBeInTheDocument();
    await waitFor(() => expect(getPreferences).toHaveBeenCalled());
    expect(getStreaming).not.toHaveBeenCalled();
    expect(screen.queryByRole("heading", { name: /^On / })).toBeNull();
  });

  it("draws one rail per chosen service, films and shows mixed, after the trending rails", async () => {
    getPreferences.mockResolvedValue(prefs(["netflix", "disney"]));
    render(discover());

    const netflix = await railFor("On Netflix");
    await waitFor(() => expect(cardNames(netflix)).toEqual(["Roma", "Stranger Things", "Okja"]));
    // The region by name, in the browser's language ("United Kingdom" here).
    expect(within(netflix).getByText(/^Popular in (United Kingdom|GB)$/)).toBeInTheDocument();
    const disney = await railFor("On Disney+");
    await waitFor(() => expect(cardNames(disney)).toEqual(["Soul", "Andor", "Loki"]));

    // In the order chosen, after the trending rails.
    const trendingShows = screen.getByRole("heading", { name: "Trending shows" });
    expect(trendingShows.compareDocumentPosition(netflix) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(netflix.compareDocumentPosition(disney) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(getStreaming).toHaveBeenCalledWith("netflix", "movie");
    expect(getStreaming).toHaveBeenCalledWith("netflix", "series");
    expect(getStreaming).toHaveBeenCalledTimes(4);
  });

  it("draws nothing for a service with no titles in the region, or none unseen", async () => {
    getPreferences.mockResolvedValue(prefs(["hulu", "disney"]));
    vi.mocked(api.getWatchedTitles).mockResolvedValue({ movies: ["tt-soul"], series: ["tt-andor", "tt-loki"] } as never);
    render(discover());

    await waitFor(() => expect(getStreaming).toHaveBeenCalledTimes(4));
    expect(await screen.findByRole("button", { name: "Open details for Solaris" })).toBeInTheDocument();
    await waitFor(() => {
      expect(screen.queryByRole("heading", { name: "On Hulu" })).toBeNull();
      expect(screen.queryByRole("heading", { name: "On Disney+" })).toBeNull();
    });
  });

  it("offers a Retry on the failing service's rail alone", async () => {
    const user = userEvent.setup();
    getPreferences.mockResolvedValue(prefs(["netflix", "disney"]));
    const carries = getStreaming.getMockImplementation()!;
    getStreaming.mockImplementation(async (provider, type) => {
      if (provider === "netflix") throw new ApiError("Bad gateway", 502);
      return carries(provider, type);
    });
    render(discover());

    expect(await screen.findByText("Couldn't load what's on Netflix.")).toBeInTheDocument();
    const disney = await railFor("On Disney+");
    await waitFor(() => expect(cardNames(disney)).toHaveLength(3));

    getStreaming.mockImplementation(carries);
    await user.click(within(await railFor("On Netflix")).getByRole("button", { name: "Retry" }));

    const netflix = await railFor("On Netflix");
    await waitFor(() => expect(cardNames(netflix)).toEqual(["Roma", "Stranger Things", "Okja"]));
    expect(screen.queryByText("Couldn't load what's on Netflix.")).toBeNull();
  });
});
